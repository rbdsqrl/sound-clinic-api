package com.simplehearing.inquiry.controller;

import org.slf4j.LoggerFactory;
import org.slf4j.Logger;
import com.simplehearing.auth.security.UserPrincipal;
import com.simplehearing.common.dto.ApiResponse;
import com.simplehearing.common.exception.ResourceNotFoundException;
import com.simplehearing.inquiry.dto.*;
import com.simplehearing.inquiry.entity.Inquiry;
import com.simplehearing.inquiry.entity.InquiryLog;
import com.simplehearing.inquiry.enums.InquiryLogType;
import com.simplehearing.inquiry.enums.InquiryLostReason;
import com.simplehearing.inquiry.enums.InquirySource;
import com.simplehearing.inquiry.enums.InquiryStatus;
import com.simplehearing.common.exception.ApiException;
import com.simplehearing.inquiry.repository.InquiryLogRepository;
import com.simplehearing.inquiry.repository.InquiryRepository;
import com.simplehearing.invitation.service.InvitationService;
import com.simplehearing.notification.EmailService;
import com.simplehearing.organisation.repository.OrganisationRepository;
import com.simplehearing.patient.entity.Patient;
import com.simplehearing.patient.enums.PatientStage;
import com.simplehearing.patient.repository.PatientParentRepository;
import com.simplehearing.patient.repository.PatientRepository;
import com.simplehearing.common.util.PhoneNormalizer;
import com.simplehearing.user.entity.User;
import com.simplehearing.user.enums.Role;
import com.simplehearing.user.repository.UserRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Tag(name = "Inquiries", description = "Public inquiry submission and admin management")
@RestController
@RequestMapping("/api/v1/inquiries")
public class InquiryController {

    private static final Logger log = LoggerFactory.getLogger(InquiryController.class);

    private final InquiryRepository inquiryRepository;
    private final InquiryLogRepository inquiryLogRepository;
    private final OrganisationRepository organisationRepository;
    private final PatientRepository patientRepository;
    private final InvitationService invitationService;
    private final UserRepository userRepository;
    private final EmailService emailService;
    private final PatientParentRepository patientParentRepository;
    private static final Set<Role> ASSIGNEE_ROLES = EnumSet.of(Role.BUSINESS_OWNER, Role.CLINIC_HEAD, Role.OFFICE_ADMIN);

    @Value("${app.org-id:}")
    private String defaultOrgId;

    public InquiryController(InquiryRepository inquiryRepository,
                             InquiryLogRepository inquiryLogRepository,
                             OrganisationRepository organisationRepository,
                             PatientRepository patientRepository,
                             InvitationService invitationService,
                             UserRepository userRepository,
                             EmailService emailService,
                             PatientParentRepository patientParentRepository) {
        this.inquiryRepository = inquiryRepository;
        this.inquiryLogRepository = inquiryLogRepository;
        this.organisationRepository = organisationRepository;
        this.patientRepository = patientRepository;
        this.invitationService = invitationService;
        this.userRepository = userRepository;
        this.emailService = emailService;
        this.patientParentRepository = patientParentRepository;
    }

    // ── Analytics ─────────────────────────────────────────────────────────────

    @Operation(summary = "Aggregated inquiry analytics for the organisation")
    @GetMapping("/analytics")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<InquiryAnalyticsResponse>> analytics(
            @AuthenticationPrincipal UserPrincipal principal) {

        UUID orgId = principal.getOrgId();
        List<Inquiry> all = orgId != null
                ? inquiryRepository.findByOrgIdOrderByCreatedAtDesc(orgId)
                : inquiryRepository.findAllByOrderByCreatedAtDesc();

        int total     = all.size();
        int converted = (int) all.stream().filter(i -> i.getStatus() == InquiryStatus.CONVERTED).count();
        double conversionRate = total > 0 ? Math.round((double) converted / total * 1000.0) / 10.0 : 0.0;

        Instant cutoff = Instant.now().minus(24, ChronoUnit.HOURS);
        int overdue = (int) all.stream()
                .filter(i -> i.getStatus() == InquiryStatus.NEW && i.getCreatedAt().isBefore(cutoff))
                .count();

        int readyToConvert = (int) all.stream()
                .filter(i -> i.getStatus() == InquiryStatus.VISITED)
                .count();

        // Count by status
        Map<String, Integer> byStatus = all.stream()
                .collect(Collectors.groupingBy(
                        i -> i.getStatus().name(),
                        Collectors.collectingAndThen(Collectors.counting(), Long::intValue)
                ));

        // Avg response time: createdAt → first activity log entry
        Double avgResponseHours = null;
        if (!all.isEmpty()) {
            List<UUID> ids = all.stream().map(Inquiry::getId).toList();
            List<InquiryLog> logs = inquiryLogRepository.findByInquiryIdInOrderByCreatedAtAsc(ids);

            // First log timestamp per inquiry
            Map<UUID, Instant> firstLogTime = new LinkedHashMap<>();
            for (InquiryLog log : logs) {
                firstLogTime.putIfAbsent(log.getInquiryId(), log.getCreatedAt());
            }

            Map<UUID, Instant> inquiryCreatedAt = all.stream()
                    .collect(Collectors.toMap(Inquiry::getId, Inquiry::getCreatedAt));

            OptionalDouble avg = firstLogTime.entrySet().stream()
                    .filter(e -> inquiryCreatedAt.containsKey(e.getKey()))
                    .mapToDouble(e -> {
                        Duration d = Duration.between(inquiryCreatedAt.get(e.getKey()), e.getValue());
                        return d.toMinutes() / 60.0;
                    })
                    .average();

            if (avg.isPresent()) {
                avgResponseHours = Math.round(avg.getAsDouble() * 10.0) / 10.0;
            }
        }

        // Per-channel conversion — every source is listed even at zero, so a channel
        // that has stopped producing leads is visible rather than simply absent.
        List<InquiryAnalyticsResponse.SourceBreakdown> bySource =
                java.util.Arrays.stream(InquirySource.values())
                        .map(src -> {
                            List<Inquiry> ofSource = all.stream()
                                    .filter(i -> i.getSource() == src)
                                    .toList();
                            int n = ofSource.size();
                            int conv = (int) ofSource.stream()
                                    .filter(i -> i.getStatus() == InquiryStatus.CONVERTED)
                                    .count();
                            double rate = n > 0 ? Math.round((double) conv / n * 1000.0) / 10.0 : 0.0;
                            return new InquiryAnalyticsResponse.SourceBreakdown(src.name(), n, conv, rate);
                        })
                        .toList();

        Map<String, Integer> lostReasons = all.stream()
                .filter(i -> i.getStatus() == InquiryStatus.DROPPED || i.getStatus() == InquiryStatus.DISCONTINUED)
                .collect(Collectors.groupingBy(
                        i -> i.getLostReason() != null ? i.getLostReason().name() : "UNSPECIFIED",
                        Collectors.collectingAndThen(Collectors.counting(), Long::intValue)));

        return ResponseEntity.ok(ApiResponse.success(new InquiryAnalyticsResponse(
                total, converted, conversionRate, avgResponseHours,
                overdue, readyToConvert, byStatus, bySource, lostReasons
        )));
    }

    // ── Add an inquiry by hand (staff) ────────────────────────────────────────

    @Operation(
        summary = "Add an inquiry recorded by staff",
        description = "For a walk-in at the front desk or a call taken by hand. The organisation "
                    + "comes from the signed-in user rather than the request body, and an activity "
                    + "log entry records who added it."
    )
    @PostMapping("/manual")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<InquiryResponse>> addManual(
            @Valid @RequestBody CreateManualInquiryRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        // Converting or dropping is a separate action with its own rules, so only the
        // early stages can be chosen here.
        InquiryStatus status = request.status() != null ? request.status() : InquiryStatus.VISITED;
        if (status != InquiryStatus.NEW
                && status != InquiryStatus.CONTACTED
                && status != InquiryStatus.VISITED) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "An inquiry can only be added as New, Contacted or Visited");
        }

        InquirySource source = request.source() != null ? request.source() : InquirySource.WALK_IN;
        if (source == InquirySource.WEBSITE) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "WEBSITE is reserved for inquiries submitted through the public form");
        }

        Inquiry inquiry = new Inquiry();
        inquiry.setOrgId(principal.getOrgId());
        inquiry.setSource(source);
        inquiry.setName(request.name().trim());
        inquiry.setPhone(request.phone().trim());
        inquiry.setEmail(request.email() != null && !request.email().isBlank()
                ? request.email().trim() : null);
        inquiry.setReason(request.reason());
        inquiry.setPreferredTime(request.preferredTime());
        inquiry.setStatus(status);
        // Whoever is handling it — the person adding it unless they pick someone else.
        User assignee = request.assignedTo() != null
                ? resolveAssignee(request.assignedTo(), principal.getOrgId())
                : principal.getUser();
        inquiry.setAssignedTo(assignee.getId());

        Inquiry saved = inquiryRepository.save(inquiry);

        String actorName = principal.getUser().getFirstName() + " " + principal.getUser().getLastName();
        addLog(saved.getId(), InquiryLogType.NOTE,
                (source == InquirySource.WALK_IN ? "Walk-in" : "Phone enquiry")
                        + " recorded by " + actorName,
                principal.getId(), actorName);
        if (!assignee.getId().equals(principal.getId())) {
            addLog(saved.getId(), InquiryLogType.NOTE,
                    "Assigned to " + assignee.getFirstName() + " " + assignee.getLastName(),
                    principal.getId(), actorName);
        }

        log.info("Manual inquiry {} added by {} — source {}, status {}",
                saved.getId(), actorName, source, status);

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Inquiry added", InquiryResponse.from(saved)));
    }

    // ── Submit inquiry (public — no auth) ─────────────────────────────────────

    @Operation(summary = "Submit a new inquiry from the public website", security = {})
    @PostMapping
    public ResponseEntity<ApiResponse<InquiryResponse>> submit(
            @Valid @RequestBody CreateInquiryRequest request) {

        Inquiry inquiry = new Inquiry();
        inquiry.setName(request.name());
        inquiry.setEmail(request.email());
        inquiry.setPhone(request.phone());
        inquiry.setReason(request.reason());
        inquiry.setPreferredTime(request.preferredTime());
        inquiry.setStatus(InquiryStatus.NEW);
        inquiry.setSource(InquirySource.WEBSITE);

        // Resolve org: 1) from request body, 2) from app config, 3) first org in DB
        UUID resolvedOrgId = request.orgId();
        if (resolvedOrgId == null && defaultOrgId != null && !defaultOrgId.isBlank()) {
            try { resolvedOrgId = UUID.fromString(defaultOrgId); } catch (IllegalArgumentException ignored) {}
        }
        if (resolvedOrgId == null) {
            resolvedOrgId = organisationRepository.findAll().stream()
                    .findFirst().map(org -> org.getId()).orElse(null);
        }
        inquiry.setOrgId(resolvedOrgId);

        Inquiry saved = inquiryRepository.save(inquiry);

        // Notify all admins asynchronously
        final UUID orgIdForEmail = resolvedOrgId;
        if (orgIdForEmail != null) {
            String orgName = organisationRepository.findById(orgIdForEmail)
                    .map(o -> o.getName()).orElse("Simple Hearing");
            List<String> adminEmails = userRepository.findByOrgIdAndRoleIn(
                    orgIdForEmail,
                    List.of(Role.BUSINESS_OWNER, Role.CLINIC_HEAD)
            ).stream().map(u -> u.getEmail()).filter(e -> e != null && !e.isBlank()).toList();
            if (!adminEmails.isEmpty()) {
                String preferredTime = saved.getPreferredTime() != null ? saved.getPreferredTime().name() : null;
                emailService.sendNewInquiryNotification(adminEmails, saved.getName(), saved.getPhone(),
                        saved.getEmail(), saved.getReason(), preferredTime, orgName);
            }
        }

        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(InquiryResponse.from(saved)));
    }

    // ── List inquiries (admin roles) ──────────────────────────────────────────

    @Operation(summary = "List all inquiries for the organisation")
    @GetMapping
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<List<InquiryResponse>>> list(
            @RequestParam(required = false) InquiryStatus status,
            @AuthenticationPrincipal UserPrincipal principal) {

        List<Inquiry> inquiries;
        UUID orgId = principal.getOrgId();

        if (orgId != null) {
            inquiries = (status != null)
                    ? inquiryRepository.findByOrgIdAndStatusOrderByCreatedAtDesc(orgId, status)
                    : inquiryRepository.findByOrgIdOrderByCreatedAtDesc(orgId);
        } else {
            inquiries = (status != null)
                    ? inquiryRepository.findAllByStatusOrderByCreatedAtDesc(status)
                    : inquiryRepository.findAllByOrderByCreatedAtDesc();
        }

        Map<UUID, Instant> lastActivity = new HashMap<>();
        if (!inquiries.isEmpty()) {
            inquiryLogRepository.lastLogByInquiryIdIn(inquiries.stream().map(Inquiry::getId).toList())
                    .forEach(r -> lastActivity.put(r.getItemId(), r.getLastAt()));
        }

        return ResponseEntity.ok(ApiResponse.success(
                inquiries.stream().map(i -> InquiryResponse.from(i, lastActivity.get(i.getId()))).toList()));
    }

    // ── The caller's own appointments (dashboard + calendar badge) ────────────

    @Operation(summary = "Inquiry appointments assigned to the caller within a time window")
    @GetMapping("/my-appointments")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<List<InquiryResponse>>> myAppointments(
            @RequestParam Instant from,
            @RequestParam Instant to,
            @AuthenticationPrincipal UserPrincipal principal) {

        List<InquiryResponse> rows = inquiryRepository
                .findByOrgIdAndAssignedToAndAppointmentDateGreaterThanEqualAndAppointmentDateLessThanOrderByAppointmentDateAsc(
                        principal.getOrgId(), principal.getId(), from, to)
                .stream().map(InquiryResponse::from).toList();
        return ResponseEntity.ok(ApiResponse.success(rows));
    }

    // ── Get one inquiry (admin roles) ─────────────────────────────────────────

    @Operation(summary = "Get a single inquiry by id")
    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<InquiryResponse>> getOne(
            @PathVariable UUID id,
            @AuthenticationPrincipal UserPrincipal principal) {

        Inquiry inquiry = inquiryRepository.findById(id)
                .filter(i -> principal.getOrgId() == null || principal.getOrgId().equals(i.getOrgId()))
                .orElseThrow(() -> new ResourceNotFoundException("Inquiry not found"));
        return ResponseEntity.ok(ApiResponse.success(InquiryResponse.from(inquiry)));
    }

    // ── Update inquiry status / notes / appointment ───────────────────────────

    @Operation(summary = "Update inquiry status, admin notes, and appointment")
    @PatchMapping("/{id}")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<InquiryResponse>> update(
            @PathVariable UUID id,
            @RequestBody UpdateInquiryRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        Inquiry inquiry = inquiryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Inquiry not found"));

        String actorName = principal.getUser().getFirstName() + " " + principal.getUser().getLastName();

        // Prevent reverting a converted inquiry's status
        if (inquiry.getStatus() == InquiryStatus.CONVERTED
                && request.status() != null
                && request.status() != InquiryStatus.CONVERTED) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Cannot change the status of a converted inquiry");
        }

        // Status change → auto-log
        if (request.status() != null && request.status() != inquiry.getStatus()) {
            InquiryStatus oldStatus = inquiry.getStatus();
            inquiry.setStatus(request.status());
            addLog(inquiry.getId(), InquiryLogType.STATUS_CHANGED,
                    "Status changed from " + oldStatus + " to " + request.status(),
                    principal.getId(), actorName);
        }

        applyLostReason(inquiry, request.lostReason());

        // Contact details
        List<String> edited = new ArrayList<>();
        if (request.name() != null && !request.name().trim().equals(inquiry.getName())) {
            if (request.name().isBlank()) throw new ApiException(HttpStatus.BAD_REQUEST, "Name cannot be empty");
            inquiry.setName(request.name().trim());
            edited.add("name");
        }
        if (request.phone() != null && !request.phone().trim().equals(inquiry.getPhone())) {
            if (request.phone().isBlank()) throw new ApiException(HttpStatus.BAD_REQUEST, "Phone cannot be empty");
            inquiry.setPhone(request.phone().trim());
            edited.add("phone");
        }
        if (request.email() != null) {
            String email = request.email().isBlank() ? null : request.email().trim();
            if (!Objects.equals(email, inquiry.getEmail())) { inquiry.setEmail(email); edited.add("email"); }
        }
        if (request.reason() != null) {
            String reason = request.reason().isBlank() ? null : request.reason().trim();
            if (!Objects.equals(reason, inquiry.getReason())) { inquiry.setReason(reason); edited.add("reason"); }
        }
        if (request.preferredTime() != null && request.preferredTime() != inquiry.getPreferredTime()) {
            inquiry.setPreferredTime(request.preferredTime());
            edited.add("preferred time");
        }
        if (!edited.isEmpty()) {
            addLog(inquiry.getId(), InquiryLogType.NOTE, "Contact details updated (" + String.join(", ", edited) + ")",
                    principal.getId(), actorName);
        }

        // Assignment
        if (Boolean.TRUE.equals(request.clearAssignee())) {
            if (inquiry.getAssignedTo() != null) {
                inquiry.setAssignedTo(null);
                addLog(inquiry.getId(), InquiryLogType.NOTE, "Unassigned", principal.getId(), actorName);
            }
        } else if (request.assignedTo() != null && !request.assignedTo().equals(inquiry.getAssignedTo())) {
            User assignee = resolveAssignee(request.assignedTo(), inquiry.getOrgId());
            inquiry.setAssignedTo(assignee.getId());
            addLog(inquiry.getId(), InquiryLogType.NOTE,
                    "Assigned to " + assignee.getFirstName() + " " + assignee.getLastName(), principal.getId(), actorName);
        }

        // Follow-up date
        if (Boolean.TRUE.equals(request.clearFollowUp())) {
            if (inquiry.getFollowUpDate() != null) {
                inquiry.setFollowUpDate(null);
                addLog(inquiry.getId(), InquiryLogType.NOTE, "Follow-up date cleared", principal.getId(), actorName);
            }
        } else if (request.followUpDate() != null && !request.followUpDate().equals(inquiry.getFollowUpDate())) {
            inquiry.setFollowUpDate(request.followUpDate());
            addLog(inquiry.getId(), InquiryLogType.NOTE, "Follow-up set for " + request.followUpDate(),
                    principal.getId(), actorName);
        }

        if (request.adminNotes() != null) {
            inquiry.setAdminNotes(request.adminNotes());
        }

        // Appointment: explicit clear takes priority, then a new date value
        if (Boolean.TRUE.equals(request.clearAppointment())) {
            inquiry.setAppointmentDate(null);
            inquiry.setAppointmentNotes(null);
            addLog(inquiry.getId(), InquiryLogType.APPOINTMENT_CANCELLED,
                    "Pre-appointment cancelled", principal.getId(), actorName);
        } else if (request.appointmentDate() != null) {
            inquiry.setAppointmentDate(request.appointmentDate());
            String apptNotes = request.appointmentNotes() != null ? " — " + request.appointmentNotes() : "";
            addLog(inquiry.getId(), InquiryLogType.APPOINTMENT_SCHEDULED,
                    "Pre-appointment scheduled for " + request.appointmentDate() + apptNotes,
                    principal.getId(), actorName);
        }

        if (request.appointmentNotes() != null && !Boolean.TRUE.equals(request.clearAppointment())) {
            inquiry.setAppointmentNotes(request.appointmentNotes());
        }

        if (!Boolean.TRUE.equals(request.clearAssignee())) claimIfUnassigned(inquiry, principal);

        Inquiry saved = inquiryRepository.save(inquiry);
        return ResponseEntity.ok(ApiResponse.success(InquiryResponse.from(saved)));
    }

    // ── Activity log ──────────────────────────────────────────────────────────

    @Operation(summary = "Get all activity logs for an inquiry")
    @GetMapping("/{id}/logs")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<List<InquiryLogResponse>>> getLogs(
            @PathVariable UUID id) {

        if (!inquiryRepository.existsById(id)) {
            throw new ResourceNotFoundException("Inquiry not found");
        }

        List<InquiryLogResponse> logs = inquiryLogRepository
                .findByInquiryIdOrderByCreatedAtAsc(id)
                .stream()
                .map(InquiryLogResponse::from)
                .toList();

        return ResponseEntity.ok(ApiResponse.success(logs));
    }

    @Operation(summary = "Add an activity log entry to an inquiry")
    @PostMapping("/{id}/logs")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<InquiryLogResponse>> addLogEntry(
            @PathVariable UUID id,
            @Valid @RequestBody CreateInquiryLogRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        Inquiry inquiry = inquiryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Inquiry not found"));

        String actorName = principal.getUser().getFirstName() + " " + principal.getUser().getLastName();
        InquiryLog log = addLog(id, request.logType(), request.notes(), principal.getId(), actorName);
        if (inquiry.getAssignedTo() == null) {
            claimIfUnassigned(inquiry, principal);
            inquiryRepository.save(inquiry);
        }

        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(InquiryLogResponse.from(log)));
    }

    // ── Convert inquiry to patient ────────────────────────────────────────────

    @Operation(summary = "Convert an inquiry into a patient record")
    @PostMapping("/{id}/convert")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<ConvertInquiryResponse>> convert(
            @PathVariable UUID id,
            @Valid @RequestBody ConvertInquiryRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        Inquiry inquiry = inquiryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Inquiry not found"));

        if (inquiry.getStatus() == InquiryStatus.CONVERTED) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "This inquiry has already been converted to a patient");
        }

        // Create the patient record
        Patient patient = new Patient();
        patient.setOrgId(principal.getOrgId());
        patient.setClinicId(request.clinicId());
        patient.setFirstName(request.firstName());
        patient.setLastName(request.lastName() == null ? "" : request.lastName().trim());
        patient.setStage(PatientStage.INQUIRY_CONVERTED);
        patient.setActive(true);

        // Carry over notes from inquiry reason if present
        if (inquiry.getReason() != null && !inquiry.getReason().isBlank()) {
            patient.setNotes("Inquiry reason: " + inquiry.getReason());
        }

        Patient savedPatient = patientRepository.save(patient);

        // Optionally invite the inquiry submitter and auto-link them to the new patient.
        // The case itself is already created at this point — a failure here (e.g. the
        // email already belongs to an existing account) must not fail the whole request
        // or leave the inquiry re-convertible, which would create a second, duplicate
        // patient the next time this endpoint is called. It's reported back instead, so
        // the caller can link that person to the case by hand from its profile.
        String linkedUserInviteLink = null;
        String linkedUserError = null;
        if (request.linkedUserEmail() != null && !request.linkedUserEmail().isBlank()) {
            Role linkedRole = request.linkedUserRole() != null ? request.linkedUserRole() : Role.PARENT;
            try {
                linkedUserInviteLink = invitationService.createLinkedInvitation(
                        request.linkedUserEmail().trim(),
                        linkedRole,
                        request.clinicId(),
                        savedPatient.getId(),
                        principal.getOrgId(),
                        principal.getId()
                );
            } catch (ApiException e) {
                log.warn("Could not link {} to new patient {}: {}",
                        request.linkedUserEmail(), savedPatient.getId(), e.getMessage());
                linkedUserError = e.getMessage() + " — link them to this case from its profile instead.";
            }
        }

        // Mark inquiry as CONVERTED
        inquiry.setStatus(InquiryStatus.CONVERTED);
        claimIfUnassigned(inquiry, principal);
        inquiryRepository.save(inquiry);

        // Auto-log the conversion
        String actorName = principal.getUser().getFirstName() + " " + principal.getUser().getLastName();
        addLog(inquiry.getId(), InquiryLogType.CONVERTED,
                "Converted to patient: " + savedPatient.getFirstName() + " " + savedPatient.getLastName()
                        + " (patient ID: " + savedPatient.getId() + ")"
                        + (linkedUserError != null ? " — linked user setup failed: " + linkedUserError : ""),
                principal.getId(), actorName);

        ConvertInquiryResponse response = new ConvertInquiryResponse(
                savedPatient.getId(),
                savedPatient.getFirstName() + " " + savedPatient.getLastName(),
                linkedUserInviteLink,
                linkedUserError
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(response));
    }

    // ── Next action (state machine) ───────────────────────────────────────────

    @Operation(summary = "Execute a next-action transition on an inquiry")
    @PostMapping("/{id}/next-action")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<InquiryResponse>> nextAction(
            @PathVariable UUID id,
            @Valid @RequestBody NextActionRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        Inquiry inquiry = inquiryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Inquiry not found"));

        String actorName = principal.getUser().getFirstName() + " " + principal.getUser().getLastName();
        String suffix    = request.notes() != null && !request.notes().isBlank()
                           ? ". " + request.notes() : "";

        InquiryStatus oldStatus = inquiry.getStatus();
        InquiryStatus newStatus;
        InquiryLogType logType;
        String logMessage;

        switch (request.outcome()) {

            case NO_ANSWER -> {
                newStatus  = InquiryStatus.ATTEMPTED_CONTACT;
                logType    = InquiryLogType.CALL;
                logMessage = "Called — no answer" + suffix;
            }
            case SPOKE_NO_PROGRESS -> {
                newStatus  = InquiryStatus.CONTACTED;
                logType    = InquiryLogType.CALL;
                logMessage = "Called — spoke to patient, follow-up needed" + suffix;
            }
            case APPOINTMENT_BOOKED -> {
                if (request.appointmentDate() == null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "appointmentDate is required for APPOINTMENT_BOOKED");
                }
                newStatus  = InquiryStatus.CONSULTATION_SCHEDULED;
                logType    = InquiryLogType.CALL;
                logMessage = "Called — appointment booked" + suffix;
                inquiry.setAppointmentDate(request.appointmentDate());
                if (request.appointmentNotes() != null) inquiry.setAppointmentNotes(request.appointmentNotes());
                addLog(inquiry.getId(), InquiryLogType.APPOINTMENT_SCHEDULED,
                        "Pre-appointment scheduled for " + request.appointmentDate() + suffix,
                        principal.getId(), actorName);
            }
            case REMINDER_SENT -> {
                newStatus  = oldStatus; // stays CONSULTATION_SCHEDULED
                logType    = InquiryLogType.NOTE;
                logMessage = "Reminder sent to patient" + suffix;
            }
            case VISITED -> {
                newStatus  = InquiryStatus.VISITED;
                logType    = InquiryLogType.NOTE;
                logMessage = "Patient attended consultation" + suffix;
            }
            case NO_SHOW -> {
                newStatus  = InquiryStatus.CONTACTED;
                logType    = InquiryLogType.NOTE;
                logMessage = "No show — patient did not attend appointment" + suffix;
            }
            case CANCELLED -> {
                newStatus  = InquiryStatus.DROPPED;
                logType    = InquiryLogType.NOTE;
                logMessage = "Appointment cancelled" + suffix;
            }
            case SCHEDULE_FOLLOWUP -> {
                if (request.appointmentDate() == null) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "appointmentDate is required for SCHEDULE_FOLLOWUP");
                }
                newStatus  = InquiryStatus.CONSULTATION_SCHEDULED;
                logType    = InquiryLogType.NOTE;
                logMessage = "Follow-up consultation scheduled" + suffix;
                inquiry.setAppointmentDate(request.appointmentDate());
                if (request.appointmentNotes() != null) inquiry.setAppointmentNotes(request.appointmentNotes());
                addLog(inquiry.getId(), InquiryLogType.APPOINTMENT_SCHEDULED,
                        "Follow-up appointment scheduled for " + request.appointmentDate() + suffix,
                        principal.getId(), actorName);
            }
            case DROPPED -> {
                newStatus  = InquiryStatus.DROPPED;
                logType    = InquiryLogType.NOTE;
                logMessage = "Marked as dropped" + suffix;
            }
            case REOPEN -> {
                newStatus  = InquiryStatus.NEW;
                logType    = InquiryLogType.NOTE;
                logMessage = "Reopened" + suffix;
            }
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, "Unknown outcome: " + request.outcome());
        }

        // Apply status change
        inquiry.setStatus(newStatus);
        applyLostReason(inquiry, request.lostReason());
        claimIfUnassigned(inquiry, principal);

        // Log the main activity
        addLog(inquiry.getId(), logType, logMessage, principal.getId(), actorName);

        // Auto-log the status transition (if changed)
        if (newStatus != oldStatus) {
            addLog(inquiry.getId(), InquiryLogType.STATUS_CHANGED,
                    "Status: " + oldStatus + " → " + newStatus,
                    principal.getId(), actorName);
        }

        Inquiry saved = inquiryRepository.save(inquiry);
        return ResponseEntity.ok(ApiResponse.success(InquiryResponse.from(saved)));
    }

    // ── Assignees ─────────────────────────────────────────────────────────────

    @Operation(summary = "Staff an inquiry can be assigned to (active admin-role users in the organisation)")
    @GetMapping("/assignees")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<List<InquiryAssigneeResponse>>> assignees(
            @AuthenticationPrincipal UserPrincipal principal) {
        List<InquiryAssigneeResponse> out = userRepository.findByOrgId(principal.getOrgId()).stream()
                .filter(User::isActive)
                .filter(u -> u.getAllRoles().stream().anyMatch(ASSIGNEE_ROLES::contains))
                .sorted(Comparator.comparing(User::getFirstName, String.CASE_INSENSITIVE_ORDER))
                .map(u -> new InquiryAssigneeResponse(u.getId(), u.getFirstName(), u.getLastName(), u.getRole().name()))
                .toList();
        return ResponseEntity.ok(ApiResponse.success(out));
    }

    // ── Duplicate / existing-family detection ─────────────────────────────────

    @Operation(summary = "Other inquiries and accounts sharing this inquiry's phone number or email")
    @GetMapping("/{id}/matches")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<InquiryMatchesResponse>> matches(
            @PathVariable UUID id,
            @AuthenticationPrincipal UserPrincipal principal) {

        Inquiry inquiry = inquiryRepository.findById(id)
                .filter(i -> principal.getOrgId() == null || principal.getOrgId().equals(i.getOrgId()))
                .orElseThrow(() -> new ResourceNotFoundException("Inquiry not found"));

        String phoneKey = phoneKey(inquiry.getPhone());
        String email = inquiry.getEmail() == null || inquiry.getEmail().isBlank() ? null : inquiry.getEmail().trim().toLowerCase();

        List<InquiryMatchesResponse.InquiryMatch> inquiries = new ArrayList<>();
        for (Inquiry other : inquiryRepository.findByOrgIdOrderByCreatedAtDesc(inquiry.getOrgId())) {
            if (other.getId().equals(inquiry.getId())) continue;
            String on = matchedOn(phoneKey, email, other.getPhone(), other.getEmail());
            if (on != null) inquiries.add(new InquiryMatchesResponse.InquiryMatch(
                    other.getId(), other.getName(), other.getStatus(), other.getCreatedAt(), on));
        }

        List<InquiryMatchesResponse.AccountMatch> accounts = new ArrayList<>();
        for (User u : userRepository.findByOrgId(inquiry.getOrgId())) {
            String on = matchedOn(phoneKey, email, u.getPhone(), u.getEmail());
            if (on == null) continue;
            List<UUID> patientIds = patientParentRepository.findById_ParentId(u.getId()).stream()
                    .map(pp -> pp.getId().getPatientId()).toList();
            List<InquiryMatchesResponse.PatientRef> patients = patientRepository.findAllById(patientIds).stream()
                    .map(p -> new InquiryMatchesResponse.PatientRef(p.getId(), (p.getFirstName() + " " + p.getLastName()).trim()))
                    .toList();
            accounts.add(new InquiryMatchesResponse.AccountMatch(
                    u.getId(), u.getFirstName() + " " + u.getLastName(), u.getRole().name(), on, patients));
        }
        return ResponseEntity.ok(ApiResponse.success(new InquiryMatchesResponse(inquiries, accounts)));
    }

    /** Last 10 digits — equates "+91 97665 80164", "097665-80164" and "9766580164". Null if too short to be meaningful. */
    private static String phoneKey(String phone) {
        String n = PhoneNormalizer.normalize(phone);
        if (n == null) return null;
        String digits = n.replaceAll("[^0-9]", "");
        if (digits.length() < 7) return null;
        return digits.length() > 10 ? digits.substring(digits.length() - 10) : digits;
    }

    private static String matchedOn(String phoneKey, String email, String otherPhone, String otherEmail) {
        boolean phone = phoneKey != null && phoneKey.equals(phoneKey(otherPhone));
        boolean mail = email != null && otherEmail != null && email.equalsIgnoreCase(otherEmail.trim());
        if (phone && mail) return "phone and email";
        if (phone) return "phone";
        if (mail) return "email";
        return null;
    }

    // ── Internal helper ───────────────────────────────────────────────────────

    /** An active user of the inquiry's organisation holding an admin role — who an inquiry may be assigned to. */
    private User resolveAssignee(UUID userId, UUID orgId) {
        return userRepository.findById(userId)
                .filter(u -> u.isActive() && Objects.equals(u.getOrgId(), orgId))
                .filter(u -> u.getAllRoles().stream().anyMatch(ASSIGNEE_ROLES::contains))
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST,
                        "That person cannot be assigned inquiries"));
    }

    /**
     * The first person to act on an unassigned inquiry (a website enquiry nobody has picked up yet) becomes its
     * assignee. Does not save the inquiry — the caller already does.
     */
    private void claimIfUnassigned(Inquiry inquiry, UserPrincipal principal) {
        if (inquiry.getAssignedTo() != null) return;
        inquiry.setAssignedTo(principal.getId());
        String actorName = principal.getUser().getFirstName() + " " + principal.getUser().getLastName();
        addLog(inquiry.getId(), InquiryLogType.NOTE, "Assigned to " + actorName + " (first to respond)",
                principal.getId(), actorName);
    }

    /**
     * The lost reason only means something while the inquiry is dropped/discontinued: record the one given
     * when it is, and clear any stale one when it isn't (e.g. after a reopen).
     */
    private static void applyLostReason(Inquiry inquiry, InquiryLostReason reason) {
        boolean lost = inquiry.getStatus() == InquiryStatus.DROPPED || inquiry.getStatus() == InquiryStatus.DISCONTINUED;
        if (!lost) inquiry.setLostReason(null);
        else if (reason != null) inquiry.setLostReason(reason);
    }

    private InquiryLog addLog(UUID inquiryId, InquiryLogType type, String notes,
                               UUID createdBy, String createdByName) {
        InquiryLog log = new InquiryLog();
        log.setInquiryId(inquiryId);
        log.setLogType(type);
        log.setNotes(notes);
        log.setCreatedBy(createdBy);
        log.setCreatedByName(createdByName);
        return inquiryLogRepository.save(log);
    }
}
