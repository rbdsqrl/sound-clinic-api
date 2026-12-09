package com.simplehearing.leave.controller;

import com.simplehearing.auth.security.UserPrincipal;
import com.simplehearing.common.dto.ApiResponse;
import com.simplehearing.common.exception.ApiException;
import com.simplehearing.common.exception.ResourceNotFoundException;
import com.simplehearing.leave.dto.CreateLeaveRequest;
import com.simplehearing.leave.dto.LeaveResponse;
import com.simplehearing.leave.dto.ReviewLeaveRequest;
import com.simplehearing.leave.entity.Leave;
import com.simplehearing.leave.enums.LeaveStatus;
import com.simplehearing.leave.enums.LeaveType;
import com.simplehearing.leave.repository.LeaveRepository;
import com.simplehearing.notification.EmailService;
import com.simplehearing.organisation.repository.OrganisationRepository;
import com.simplehearing.session.enums.RescheduleReason;
import com.simplehearing.session.enums.TherapySessionStatus;
import com.simplehearing.session.repository.TherapySessionRepository;
import com.simplehearing.user.entity.User;
import com.simplehearing.user.enums.Role;
import com.simplehearing.user.repository.UserRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Tag(name = "Leave", description = "Leave requests and approvals")
@RestController
@RequestMapping("/api/v1/leaves")
public class LeaveController {

    private final LeaveRepository leaveRepository;
    private final UserRepository userRepository;
    private final EmailService emailService;
    private final TherapySessionRepository sessionRepository;
    private final OrganisationRepository organisationRepository;
    private final com.simplehearing.leave.service.LeavePolicyService leavePolicy;

    public LeaveController(LeaveRepository leaveRepository, UserRepository userRepository,
                           EmailService emailService, TherapySessionRepository sessionRepository,
                           OrganisationRepository organisationRepository,
                           com.simplehearing.leave.service.LeavePolicyService leavePolicy) {
        this.leavePolicy = leavePolicy;
        this.leaveRepository = leaveRepository;
        this.userRepository = userRepository;
        this.emailService = emailService;
        this.sessionRepository = sessionRepository;
        this.organisationRepository = organisationRepository;
    }

    // ── Apply for leave ──────────────────────────────────────────────────────

    @Operation(summary = "Apply for leave", description = "endDate defaults to leaveDate for a single-day leave; pass a later endDate to cover a range.")
    @PostMapping
    @PreAuthorize("hasAnyRole('THERAPIST', 'CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<LeaveResponse>> apply(
            @Valid @RequestBody CreateLeaveRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        LocalDate endDate = request.endDate() != null ? request.endDate() : request.leaveDate();
        if (endDate.isBefore(request.leaveDate())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "End date can't be before the start date");
        }

        // When the organisation has leave categories, the request must name one and fit within its yearly
        // allowance; with no categories configured leave works as it always did.
        UUID categoryId = null;
        var categories = leavePolicy.activeCategories(principal.getOrgId());
        if (!categories.isEmpty()) {
            if (request.categoryId() == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Choose a leave type");
            }
            // Only the types switched on for the caller's role can be chosen.
            var allowed = leavePolicy.activeCategoriesForRole(principal.getOrgId(), principal.getUser().getRole());
            if (allowed.isEmpty()) {
                throw new ApiException(HttpStatus.BAD_REQUEST,
                        "No leave types are available for your role — please contact your administrator");
            }
            var category = allowed.stream().filter(c -> c.getId().equals(request.categoryId())).findFirst()
                    .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "That leave type isn't available"));
            if (leavePolicy.workingDays(principal.getOrgId(), request.leaveDate(), endDate) == 0) {
                throw new ApiException(HttpStatus.BAD_REQUEST,
                        "Those dates have no working days — they're all weekly off days or public holidays");
            }
            leavePolicy.assertWithinBalance(principal.getOrgId(), principal.getId(), category, request.leaveDate(), endDate);
            categoryId = category.getId();
        }

        Leave leave = new Leave();
        leave.setCategoryId(categoryId);
        leave.setOrgId(principal.getOrgId());
        leave.setTherapistId(principal.getId());
        leave.setLeaveDate(request.leaveDate());
        leave.setEndDate(endDate);
        leave.setLeaveType(LeaveType.FULL_DAY);
        leave.setReason(request.reason());
        leave.setStatus(LeaveStatus.PENDING);

        Leave saved = leaveRepository.save(leave);
        User therapist = principal.getUser();
        LeaveResponse response = LeaveResponse.from(saved,
                therapist.getFirstName(), therapist.getLastName(),
                null, null);

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(leavePolicy.enrich(principal.getOrgId(), List.of(response)).get(0)));
    }

    // ── Own leaves (all roles) ────────────────────────────────────────────────

    @Operation(summary = "List caller's own leave requests")
    @GetMapping("/my")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<ApiResponse<List<LeaveResponse>>> listMine(
            @AuthenticationPrincipal UserPrincipal principal) {

        List<Leave> leaves = leaveRepository.findByOrgIdAndTherapistIdOrderByLeaveDateDesc(
                principal.getOrgId(), principal.getId());

        Set<UUID> reviewerIds = leaves.stream()
                .filter(l -> l.getReviewedBy() != null)
                .map(Leave::getReviewedBy)
                .collect(Collectors.toSet());

        Map<UUID, User> reviewerMap = reviewerIds.isEmpty()
                ? Map.of()
                : userRepository.findAllById(reviewerIds).stream()
                        .collect(Collectors.toMap(User::getId, u -> u));

        User caller = principal.getUser();
        List<LeaveResponse> result = leaves.stream().map(l -> {
            User reviewer = l.getReviewedBy() != null ? reviewerMap.get(l.getReviewedBy()) : null;
            return LeaveResponse.from(l,
                    caller.getFirstName(), caller.getLastName(),
                    reviewer != null ? reviewer.getFirstName() : null,
                    reviewer != null ? reviewer.getLastName()  : null);
        }).toList();

        return ResponseEntity.ok(ApiResponse.success(leavePolicy.enrich(principal.getOrgId(), result)));
    }

    // ── List leaves (admin management view) ──────────────────────────────────

    @Operation(summary = "List leaves — business owner/admin sees all org leaves")
    @GetMapping
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<List<LeaveResponse>>> list(
            @RequestParam(required = false) LeaveStatus status,
            @AuthenticationPrincipal UserPrincipal principal) {

        User caller = principal.getUser();
        List<Leave> leaves;

        boolean isManager = caller.getRole() == Role.BUSINESS_OWNER || caller.getRole() == Role.CLINIC_HEAD;

        if (isManager) {
            leaves = (status != null)
                    ? leaveRepository.findByOrgIdAndStatusOrderByLeaveDateDesc(principal.getOrgId(), status)
                    : leaveRepository.findByOrgIdOrderByLeaveDateDesc(principal.getOrgId());
        } else {
            leaves = leaveRepository.findByOrgIdAndTherapistIdOrderByLeaveDateDesc(
                    principal.getOrgId(), principal.getId());
        }

        // Collect all user IDs needed for name enrichment
        Set<UUID> userIds = leaves.stream()
                .flatMap(l -> {
                    Set<UUID> ids = new java.util.HashSet<>();
                    ids.add(l.getTherapistId());
                    if (l.getReviewedBy() != null) ids.add(l.getReviewedBy());
                    return ids.stream();
                })
                .collect(Collectors.toSet());

        Map<UUID, User> userMap = userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u));

        List<LeaveResponse> result = leaves.stream().map(l -> {
            User therapist = userMap.get(l.getTherapistId());
            User reviewer  = l.getReviewedBy() != null ? userMap.get(l.getReviewedBy()) : null;
            return LeaveResponse.from(l,
                    therapist != null ? therapist.getFirstName() : "",
                    therapist != null ? therapist.getLastName()  : "",
                    reviewer  != null ? reviewer.getFirstName()  : null,
                    reviewer  != null ? reviewer.getLastName()   : null);
        }).toList();

        return ResponseEntity.ok(ApiResponse.success(leavePolicy.enrich(principal.getOrgId(), result)));
    }

    // ── Review a leave request (approve / reject) ─────────────────────────────

    @Operation(summary = "Approve or reject a leave request")
    @PatchMapping("/{id}/review")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD')")
    public ResponseEntity<ApiResponse<LeaveResponse>> review(
            @PathVariable UUID id,
            @Valid @RequestBody ReviewLeaveRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        Leave leave = leaveRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request not found"));

        if (!leave.getOrgId().equals(principal.getOrgId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Access denied");
        }

        if (leave.getStatus() != LeaveStatus.PENDING) {
            throw new ApiException(HttpStatus.CONFLICT, "Leave request has already been reviewed");
        }

        LeaveStatus newStatus = request.status();
        if (newStatus == LeaveStatus.PENDING) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Review status must be APPROVED or REJECTED");
        }

        leave.setStatus(newStatus);
        leave.setReviewedBy(principal.getId());
        leave.setReviewedAt(Instant.now());

        Leave saved = leaveRepository.save(leave);

        // Flag SCHEDULED sessions across the leave's whole date range as needing reschedule
        if (newStatus == LeaveStatus.APPROVED) {
            List<com.simplehearing.session.entity.TherapySession> affected = sessionRepository
                    .findByOrgIdAndTherapistIdAndSessionDateBetweenAndStatus(
                            saved.getOrgId(), saved.getTherapistId(), saved.getLeaveDate(), saved.getEndDate(),
                            TherapySessionStatus.SCHEDULED);
            affected.forEach(s -> {
                s.setStatus(TherapySessionStatus.PENDING_RESCHEDULE);
                s.setRescheduleReason(RescheduleReason.THERAPIST_LEAVE);
                s.setRescheduleLeaveStartDate(saved.getLeaveDate());
                s.setRescheduleLeaveEndDate(saved.getEndDate());
            });
            sessionRepository.saveAll(affected);
        }

        Set<UUID> userIds = new java.util.HashSet<>();
        userIds.add(saved.getTherapistId());
        userIds.add(saved.getReviewedBy());
        Map<UUID, User> userMap = userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u));

        User therapist = userMap.get(saved.getTherapistId());
        User reviewer  = userMap.get(saved.getReviewedBy());

        if (therapist != null) {
            String reviewerName = (reviewer != null)
                    ? reviewer.getFirstName() + " " + reviewer.getLastName()
                    : "Administrator";
            String orgName = organisationRepository.findById(principal.getOrgId())
                    .map(o -> o.getName()).orElse("Simple Hearing");
            String dateLabel = saved.getEndDate().equals(saved.getLeaveDate())
                    ? saved.getLeaveDate().toString()
                    : saved.getLeaveDate() + " to " + saved.getEndDate();
            emailService.sendLeaveStatusEmail(
                    therapist.getEmail(),
                    therapist.getFirstName() + " " + therapist.getLastName(),
                    dateLabel,
                    saved.getLeaveType().name(),
                    newStatus.name(),
                    reviewerName,
                    orgName
            );
        }

        LeaveResponse reviewed = LeaveResponse.from(saved,
                therapist != null ? therapist.getFirstName() : "",
                therapist != null ? therapist.getLastName()  : "",
                reviewer  != null ? reviewer.getFirstName()  : null,
                reviewer  != null ? reviewer.getLastName()   : null);
        return ResponseEntity.ok(ApiResponse.success(leavePolicy.enrich(principal.getOrgId(), List.of(reviewed)).get(0)));
    }

    // ── Cancel own pending leave ───────────────────────────────────────────────

    @Operation(summary = "Cancel a pending leave request (own leaves only)")
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('THERAPIST', 'CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    public ResponseEntity<Void> cancel(
            @PathVariable UUID id,
            @AuthenticationPrincipal UserPrincipal principal) {

        Leave leave = leaveRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request not found"));

        if (!leave.getTherapistId().equals(principal.getId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only cancel your own leave requests");
        }

        if (leave.getStatus() != LeaveStatus.PENDING) {
            throw new ApiException(HttpStatus.CONFLICT, "Only pending leave requests can be cancelled");
        }

        leaveRepository.delete(leave);
        return ResponseEntity.noContent().build();
    }
}
