package com.simplehearing.enrollment.controller;

import com.simplehearing.auditlog.service.AuditLogService;
import com.simplehearing.enrollment.dto.ChangeTherapistRequest;
import com.simplehearing.review.entity.ReviewMeeting;
import com.simplehearing.review.enums.ReviewMeetingStatus;
import com.simplehearing.review.repository.ReviewMeetingRepository;
import com.simplehearing.session.enums.TherapySessionStatus;
import com.simplehearing.session.repository.TherapySessionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.simplehearing.auth.security.UserPrincipal;
import com.simplehearing.clinic.repository.ClinicRepository;
import com.simplehearing.common.dto.ApiResponse;
import com.simplehearing.common.exception.ApiException;
import com.simplehearing.common.exception.ResourceNotFoundException;
import com.simplehearing.enrollment.dto.AvailableTherapistResponse;
import com.simplehearing.enrollment.dto.CreateEnrollmentRequest;
import com.simplehearing.enrollment.ProgramMonths;
import com.simplehearing.enrollment.ProgramRuns;
import com.simplehearing.enrollment.dto.RenewEnrollmentRequest;
import com.simplehearing.enrollment.dto.RenewalDueResponse;
import com.simplehearing.enrollment.dto.RenewalOutcomeRequest;
import com.simplehearing.enrollment.dto.UpdateProgramStatusRequest;
import com.simplehearing.enrollment.enums.RenewalOutcome;
import com.simplehearing.patient.entity.Patient;
import com.simplehearing.enrollment.enums.ProgramStatus;
import com.simplehearing.enrollment.dto.EnrollmentResponse;
import com.simplehearing.enrollment.dto.TherapistSignoffRequest;
import com.simplehearing.enrollment.dto.UpdateCareStatusRequest;
import com.simplehearing.enrollment.dto.UpdateEnrollmentScheduleRequest;
import com.simplehearing.enrollment.entity.Enrollment;
import com.simplehearing.enrollment.enums.EnrollmentCareStatus;
import com.simplehearing.enrollment.enums.EnrollmentStatus;
import com.simplehearing.enrollment.repository.EnrollmentRepository;
import java.math.BigDecimal;
import java.time.Instant;
import com.simplehearing.leave.entity.Leave;
import com.simplehearing.leave.enums.LeaveStatus;
import com.simplehearing.leave.repository.LeaveRepository;
import com.simplehearing.patient.entity.TherapistPatient;
import com.simplehearing.patient.enums.PatientStage;
import com.simplehearing.patient.repository.PatientRepository;
import com.simplehearing.patient.repository.TherapistPatientRepository;
import com.simplehearing.program.entity.Program;
import com.simplehearing.program.repository.ProgramRepository;
import com.simplehearing.review.service.ReviewMeetingService;
import com.simplehearing.session.entity.TherapySession;
import com.simplehearing.session.service.SessionGenerationService;
import com.simplehearing.subscription.entity.Subscription;
import com.simplehearing.subscription.enums.SubscriptionStatus;
import com.simplehearing.subscription.service.EnrollmentCancellationService;
import com.simplehearing.subscription.service.SubscriptionPaymentService;
import com.simplehearing.subscription.enums.SubscriptionPaymentStatus;
import com.simplehearing.subscription.repository.SubscriptionRepository;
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
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.*;
import java.util.stream.Collectors;

@Tag(name = "Enrollments", description = "Session enrollment and therapist availability")
@RestController
@RequestMapping("/api/v1/enrollments")
public class EnrollmentController {

    private static final Logger log = LoggerFactory.getLogger(EnrollmentController.class);

    private final EnrollmentRepository enrollmentRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final ProgramRepository programRepository;
    private final PatientRepository patientRepository;
    private final com.simplehearing.enrollment.service.EnrollmentPlanPdfService enrollmentPlanPdfService;
    private final UserRepository userRepository;
    private final ClinicRepository clinicRepository;
    private final LeaveRepository leaveRepository;
    private final SessionGenerationService sessionGenerationService;
    private final TherapistPatientRepository therapistPatientRepository;
    private final ReviewMeetingService reviewMeetingService;
    private final TherapySessionRepository therapySessionRepository;
    private final ReviewMeetingRepository reviewMeetingRepository;
    private final AuditLogService auditLog;
    private final SubscriptionPaymentService paymentService;
    private final EnrollmentCancellationService enrollmentCancellationService;

    public EnrollmentController(
            EnrollmentRepository enrollmentRepository,
            SubscriptionRepository subscriptionRepository,
            ProgramRepository programRepository,
            PatientRepository patientRepository,
            com.simplehearing.enrollment.service.EnrollmentPlanPdfService enrollmentPlanPdfService,
            UserRepository userRepository,
            ClinicRepository clinicRepository,
            LeaveRepository leaveRepository,
            SessionGenerationService sessionGenerationService,
            TherapistPatientRepository therapistPatientRepository,
            ReviewMeetingService reviewMeetingService,
            TherapySessionRepository therapySessionRepository,
            ReviewMeetingRepository reviewMeetingRepository,
            AuditLogService auditLog,
            SubscriptionPaymentService paymentService,
            EnrollmentCancellationService enrollmentCancellationService) {
        this.enrollmentRepository = enrollmentRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.programRepository = programRepository;
        this.patientRepository = patientRepository;
        this.enrollmentPlanPdfService = enrollmentPlanPdfService;
        this.userRepository = userRepository;
        this.clinicRepository = clinicRepository;
        this.leaveRepository = leaveRepository;
        this.sessionGenerationService = sessionGenerationService;
        this.therapistPatientRepository = therapistPatientRepository;
        this.reviewMeetingService = reviewMeetingService;
        this.therapySessionRepository = therapySessionRepository;
        this.reviewMeetingRepository = reviewMeetingRepository;
        this.auditLog = auditLog;
        this.paymentService = paymentService;
        this.enrollmentCancellationService = enrollmentCancellationService;
    }

    private String programNameOf(Enrollment e) {
        return subscriptionRepository.findById(e.getSubscriptionId())
                .flatMap(s -> programRepository.findById(s.getProgramId()))
                .map(Program::getName)
                .orElse("a program");
    }

    private static String fullName(User u) {
        return (u.getFirstName() + " " + u.getLastName()).trim();
    }

    // ── Available therapists for a given slot ─────────────────────────────────

    @Operation(summary = "Find therapists available for the given time/duration (any day)")
    @GetMapping("/available-therapists")
    @PreAuthorize("hasAnyRole('CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<List<AvailableTherapistResponse>>> availableTherapists(
            @RequestParam LocalTime startTime,
            @RequestParam int durationMinutes,
            @RequestParam LocalDate startDate,
            @AuthenticationPrincipal UserPrincipal principal) {

        // 1. All therapists in the org
        List<User> therapists = userRepository.findByOrgIdAndRoleIn(
                principal.getOrgId(), List.of(Role.THERAPIST));

        if (therapists.isEmpty()) {
            return ResponseEntity.ok(ApiResponse.success(List.of()));
        }

        // 2. Exclude those on approved leave on startDate
        Set<UUID> onLeave = leaveRepository
                .findByOrgIdAndLeaveDateAndStatus(principal.getOrgId(), startDate, LeaveStatus.APPROVED)
                .stream()
                .map(Leave::getTherapistId)
                .collect(Collectors.toSet());

        List<User> available = therapists.stream()
                .filter(User::isActive)
                .filter(u -> !onLeave.contains(u.getId()))
                .toList();

        if (available.isEmpty()) {
            return ResponseEntity.ok(ApiResponse.success(List.of()));
        }

        // 3. Fetch clinic names
        Set<UUID> clinicIds = available.stream()
                .map(User::getClinicId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, String> clinicNames = clinicRepository.findAllById(clinicIds).stream()
                .collect(Collectors.toMap(c -> c.getId(), c -> c.getName()));

        List<AvailableTherapistResponse> result = available.stream()
                .map(u -> {
                    UUID clinicId = u.getClinicId();
                    String clinicName = clinicId != null ? clinicNames.getOrDefault(clinicId, "") : "";
                    return new AvailableTherapistResponse(u.getId(), u.getFirstName(), u.getLastName(), clinicId, clinicName);
                })
                .sorted(Comparator.comparing(AvailableTherapistResponse::firstName))
                .toList();

        return ResponseEntity.ok(ApiResponse.success(result));
    }

    // ── List enrollments for a patient ────────────────────────────────────────

    @Operation(summary = "List enrollments for a patient")
    @GetMapping
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PARENT', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<List<EnrollmentResponse>>> list(
            @RequestParam UUID patientId,
            @AuthenticationPrincipal UserPrincipal principal) {

        List<Enrollment> enrollments = enrollmentRepository
                .findByOrgIdAndPatientIdOrderByCreatedAtDesc(principal.getOrgId(), patientId);

        List<EnrollmentResponse> result = enrichEnrollments(enrollments);
        return ResponseEntity.ok(ApiResponse.success(result));
    }

    // ── Therapy plan PDF ──────────────────────────────────────────────────────

    @Operation(summary = "Download a simple PDF plan for one therapy",
               description = "The therapy's schedule and therapist, its IEP goals and the home activities linked to it. "
                           + "Built fresh on every call from live data — nothing is stored.")
    @GetMapping("/{id}/plan-pdf")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PARENT', 'OFFICE_ADMIN')")
    public ResponseEntity<byte[]> planPdf(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal principal) {
        var pdf = enrollmentPlanPdfService.generate(id, principal);
        return ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + pdf.filename() + "\"")
                .contentType(org.springframework.http.MediaType.APPLICATION_PDF)
                .body(pdf.bytes());
    }

    // ── Schedule preview ──────────────────────────────────────────────────────

    @Operation(
        summary = "Preview how many sessions a schedule produces — nothing is saved",
        description = "Counts sessions with the same rules enrollment uses (public holidays, weekly off days, the chosen "
                    + "weekdays). Give either `sessions` (the last date is where that many land) or `endDate` (every valid "
                    + "day up to and including it counts). Used to quote the session count and price when a program or a "
                    + "renewal is set up by month."
    )
    @GetMapping("/schedule-preview")
    @PreAuthorize("hasAnyRole('CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<SessionGenerationService.SchedulePreview>> schedulePreview(
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) Set<java.time.DayOfWeek> sessionDays,
            @RequestParam(required = false) Integer sessions,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) LocalDate endDate,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(
                sessionGenerationService.preview(principal.getOrgId(), startDate, sessionDays, sessions, endDate)));
    }

    // ── Create enrollment ─────────────────────────────────────────────────────

    @Operation(summary = "Create an enrollment for a subscription")
    @PostMapping
    @PreAuthorize("hasAnyRole('CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<EnrollmentResponse>> create(
            @Valid @RequestBody CreateEnrollmentRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        // Payment is no longer a precondition for enrolling — sessions are generated and
        // scheduled immediately below, held awaitingPayment until this subscription reaches PAID.
        Subscription sub = subscriptionRepository.findById(request.subscriptionId())
                .orElseThrow(() -> new ResourceNotFoundException("Subscription not found"));

        if (!sub.getOrgId().equals(principal.getOrgId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Access denied");
        }

        // One live enrollment per subscription — a repeat submit (double-click, retry after a slow
        // response) would otherwise create a duplicate with its own full set of sessions.
        if (enrollmentRepository.findBySubscriptionId(sub.getId()).stream()
                .anyMatch(e -> e.getStatus() == EnrollmentStatus.ACTIVE)) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "This program is already enrolled — refresh to see the existing enrollment");
        }

        boolean awaitingPayment = sub.getPaymentStatus() != SubscriptionPaymentStatus.PAID;

        // Validate therapist exists and belongs to org
        User therapist = userRepository.findById(request.therapistId())
                .orElseThrow(() -> new ResourceNotFoundException("Therapist not found"));

        if (!therapist.getOrgId().equals(principal.getOrgId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Therapist does not belong to this organisation");
        }

        // Review meetings are opt-in, but when requested they need at least one valid Clinic
        // Head up front — fail before creating the enrollment/sessions rather than partway through.
        Set<UUID> clinicHeadIds = request.reviewSchedule() != null
                ? reviewMeetingService.requireClinicHeads(request.reviewSchedule().participantIds(), principal)
                : Set.of();

        // Create enrollment — day_of_week derived from start date (sessions are daily)
        Enrollment enrollment = new Enrollment();
        enrollment.setOrgId(principal.getOrgId());
        enrollment.setSubscriptionId(request.subscriptionId());
        enrollment.setPatientId(request.patientId());
        enrollment.setTherapistId(request.therapistId());
        enrollment.setSessionDurationMinutes(request.sessionDurationMinutes());
        enrollment.setStartDate(request.startDate());
        enrollment.setDayOfWeek(request.startDate().getDayOfWeek());
        if (request.sessionDays() != null) {
            enrollment.setSessionDays(new HashSet<>(request.sessionDays()));
        }
        enrollment.setStartTime(request.startTime());
        enrollment.setAwaitingPayment(awaitingPayment);
        enrollment.setCreatedBy(principal.getId());

        Enrollment saved = enrollmentRepository.save(enrollment);

        // Auto-link therapist to patient so they appear in the therapist's patient list
        therapistPatientRepository.findByPatientIdAndTherapistId(request.patientId(), request.therapistId())
                .ifPresentOrElse(tp -> {
                    if (!tp.isActive()) {
                        tp.setActive(true);
                        therapistPatientRepository.save(tp);
                    }
                }, () -> {
                    TherapistPatient link = new TherapistPatient();
                    link.setPatientId(request.patientId());
                    link.setTherapistId(request.therapistId());
                    link.setAssignedBy(principal.getId());
                    therapistPatientRepository.save(link);
                });

        // Advance patient stage to ENROLLED if currently at ENROLLMENT — or if they were previously
        // discharged and are now starting a new episode of care, so the funnel stays accurate.
        patientRepository.findById(request.patientId()).ifPresent(patient -> {
            if (patient.getStage() == PatientStage.ENROLLMENT || patient.getStage() == PatientStage.DISCHARGED) {
                patient.setStage(PatientStage.ENROLLED);
                patientRepository.save(patient);
            }
        });

        // Generate individual session records
        List<TherapySession> sessions = sessionGenerationService.generateSessions(saved, sub.getNumSessions(), awaitingPayment);

        // The plan's end is whatever the caller gave us, else the date the last session lands on
        LocalDate endDate = request.endDate();
        if (endDate == null && !sessions.isEmpty()) {
            endDate = sessions.get(sessions.size() - 1).getSessionDate();
        }
        if (endDate != null) {
            saved.setEndDate(endDate);
            saved = enrollmentRepository.save(saved);
        }

        // Payments taken before the program had dates now belong to this run.
        paymentService.stampOpenPayments(sub.getId(), saved.getStartDate(), saved.getEndDate());

        // Review meetings are opt-in — only generated when the setup flow asked for them
        if (request.reviewSchedule() != null) {
            reviewMeetingService.generateForEnrollment(saved, request.reviewSchedule(), clinicHeadIds, principal.getId());
        }

        // Build response with enriched names
        Program program = programRepository.findById(sub.getProgramId()).orElse(null);
        String programName = program != null ? program.getName() : "Unknown Program";

        auditLog.recordCase(principal.getOrgId(), saved.getPatientId(), principal.getId(), "PROGRAM_ASSIGNED",
                "Program assigned: " + programName + " with " + fullName(therapist), null);
        auditLog.recordUser(principal.getOrgId(), therapist.getId(), principal.getId(), "PROGRAM_ASSIGNED",
                "Assigned to " + programName + " for a case", null);

        EnrollmentResponse response = EnrollmentResponse.from(
                saved,
                therapist.getFirstName(),
                therapist.getLastName(),
                programName,
                0, // freshly created — no sessions can be completed yet
                sub.getNumSessions(),
                ProgramMonths.current(therapySessionRepository.findByEnrollmentIdOrderBySessionNumberAsc(saved.getId()),
                        LocalDate.now()),
                lastScheduledDate(therapySessionRepository.findByEnrollmentIdOrderBySessionNumberAsc(saved.getId())),
                ProgramRuns.of(therapySessionRepository.findByEnrollmentIdOrderBySessionNumberAsc(saved.getId())));

        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(response));
    }

    // ── Change the assigned therapist ─────────────────────────────────────────

    @Operation(
        summary = "Hand an ongoing plan to a different therapist",
        description = "Moves the enrollment and everything still ahead of it — scheduled sessions and "
                    + "upcoming review meetings — to the new therapist. Sessions already completed, "
                    + "cancelled or marked no-show keep the therapist who actually took them, so the "
                    + "clinical history stays accurate."
    )
    @PatchMapping("/{id}/therapist")
    @PreAuthorize("hasAnyRole('CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<EnrollmentResponse>> changeTherapist(
            @PathVariable UUID id,
            @Valid @RequestBody ChangeTherapistRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        Enrollment enrollment = enrollmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Enrollment not found"));

        if (!enrollment.getOrgId().equals(principal.getOrgId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Access denied");
        }
        if (enrollment.getStatus() == EnrollmentStatus.CANCELLED) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "This plan is cancelled — reassigning a therapist would have no effect");
        }
        if (enrollment.getTherapistId().equals(request.therapistId())) {
            throw new ApiException(HttpStatus.CONFLICT, "That therapist is already assigned to this plan");
        }

        User therapist = userRepository.findById(request.therapistId())
                .orElseThrow(() -> new ResourceNotFoundException("Therapist not found"));
        if (!therapist.getOrgId().equals(principal.getOrgId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Therapist belongs to another organisation");
        }
        if (!therapist.isActive()) {
            throw new ApiException(HttpStatus.CONFLICT, "That therapist is deactivated");
        }
        if (!therapist.hasRole(Role.THERAPIST)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "That user is not a therapist");
        }

        UUID previousTherapistId = enrollment.getTherapistId();
        enrollment.setTherapistId(therapist.getId());
        Enrollment saved = enrollmentRepository.save(enrollment);

        // Only what is still ahead moves across; the past keeps its own record.
        LocalDate today = LocalDate.now();
        List<TherapySession> sessions = therapySessionRepository.findByEnrollmentIdOrderBySessionNumberAsc(id);
        int movedSessions = 0;
        for (TherapySession session : sessions) {
            if (session.getStatus() == TherapySessionStatus.SCHEDULED
                    && !session.getSessionDate().isBefore(today)) {
                session.setTherapistId(therapist.getId());
                therapySessionRepository.save(session);
                movedSessions++;
            }
        }

        int movedMeetings = 0;
        for (ReviewMeeting meeting : reviewMeetingRepository.findByEnrollmentIdOrderByMeetingNumberAsc(id)) {
            if (meeting.getStatus() == ReviewMeetingStatus.SCHEDULED
                    && !meeting.getMeetingDate().isBefore(today)) {
                meeting.setTherapistId(therapist.getId());
                reviewMeetingRepository.save(meeting);
                movedMeetings++;
            }
        }

        // Keep the caseload link in step so the new therapist sees the patient.
        therapistPatientRepository
                .findByPatientIdAndTherapistId(enrollment.getPatientId(), therapist.getId())
                .ifPresentOrElse(existing -> {
                    if (!existing.isActive()) {
                        existing.setActive(true);
                        therapistPatientRepository.save(existing);
                    }
                }, () -> {
                    TherapistPatient link = new TherapistPatient();
                    link.setPatientId(enrollment.getPatientId());
                    link.setTherapistId(therapist.getId());
                    link.setAssignedBy(principal.getId());
                    therapistPatientRepository.save(link);
                });

        log.info("Enrollment {} moved from therapist {} to {} — {} session(s), {} review meeting(s)",
                id, previousTherapistId, therapist.getId(), movedSessions, movedMeetings);

        String previousName = userRepository.findById(previousTherapistId).map(EnrollmentController::fullName).orElse("Unknown");
        auditLog.recordCase(principal.getOrgId(), enrollment.getPatientId(), principal.getId(), "THERAPIST_CHANGED",
                programNameOf(enrollment) + ": therapist changed",
                List.of(AuditLogService.change("Therapist", previousName, fullName(therapist))));

        List<EnrollmentResponse> enriched = enrichEnrollments(List.of(saved));
        return ResponseEntity.ok(ApiResponse.success(enriched.get(0)));
    }

    // ── Cancel enrollment ─────────────────────────────────────────────────────

    @Operation(summary = "Cancel an enrollment")
    @PatchMapping("/{id}/cancel")
    @PreAuthorize("hasAnyRole('CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<EnrollmentResponse>> cancel(
            @PathVariable UUID id,
            @AuthenticationPrincipal UserPrincipal principal) {

        Enrollment enrollment = enrollmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Enrollment not found"));

        if (!enrollment.getOrgId().equals(principal.getOrgId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Access denied");
        }

        if (enrollment.getStatus() == EnrollmentStatus.CANCELLED) {
            throw new ApiException(HttpStatus.CONFLICT, "Enrollment is already cancelled");
        }

        // Also cancels the still-ahead sessions and review meetings, so none linger on the calendar.
        enrollmentCancellationService.cancelEnrollment(enrollment);
        Enrollment saved = enrollment;
        auditLog.recordCase(principal.getOrgId(), enrollment.getPatientId(), principal.getId(), "PROGRAM_CANCELLED",
                "Program cancelled: " + programNameOf(enrollment), null);

        List<EnrollmentResponse> enriched = enrichEnrollments(List.of(saved));
        return ResponseEntity.ok(ApiResponse.success(enriched.get(0)));
    }

    // ── Edit an ongoing plan's schedule ───────────────────────────────────────

    @Operation(
        summary = "Edit an ongoing plan's schedule",
        description = "Changes the start time and/or which weekdays sessions land on, effective from a chosen "
                    + "date — sessions before that date keep their existing date/time; sessions on/after it are "
                    + "re-dated using the new day pattern (same placement rules as plan creation), keeping the "
                    + "same session numbers and total count. Can also hand the plan to a different therapist in "
                    + "the same call, mirroring PATCH /{id}/therapist for the sessions/review meetings still ahead."
    )
    @PatchMapping("/{id}/schedule")
    @PreAuthorize("hasAnyRole('CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<EnrollmentResponse>> updateSchedule(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateEnrollmentScheduleRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        Enrollment enrollment = enrollmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Enrollment not found"));

        if (!enrollment.getOrgId().equals(principal.getOrgId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Access denied");
        }
        if (enrollment.getStatus() != EnrollmentStatus.ACTIVE) {
            throw new ApiException(HttpStatus.CONFLICT, "Only an active plan's schedule can be edited");
        }
        if (request.startTime() == null && request.sessionDays() == null && request.therapistId() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Provide a new time, day schedule, or therapist to change");
        }
        if (request.effectiveDate().isBefore(LocalDate.now())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Effective date can't be in the past");
        }

        User newTherapist = null;
        if (request.therapistId() != null && !request.therapistId().equals(enrollment.getTherapistId())) {
            newTherapist = userRepository.findById(request.therapistId())
                    .orElseThrow(() -> new ResourceNotFoundException("Therapist not found"));
            if (!newTherapist.getOrgId().equals(principal.getOrgId())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "Therapist belongs to another organisation");
            }
            if (!newTherapist.isActive()) {
                throw new ApiException(HttpStatus.CONFLICT, "That therapist is deactivated");
            }
            if (!newTherapist.hasRole(Role.THERAPIST)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "That user is not a therapist");
            }
        }

        if (request.startTime() != null) {
            enrollment.setStartTime(request.startTime());
        }
        if (request.sessionDays() != null) {
            enrollment.setSessionDays(request.sessionDays());
        }
        UUID previousTherapistId = enrollment.getTherapistId();
        if (newTherapist != null) {
            enrollment.setTherapistId(newTherapist.getId());
        }

        // Only what is still SCHEDULED on or after the effective date gets re-dated; anything
        // earlier (including already-past-but-still-SCHEDULED sessions before today, an edge
        // case for an overdue plan) keeps its existing date/time.
        List<TherapySession> future = therapySessionRepository.findByEnrollmentIdOrderBySessionNumberAsc(id).stream()
                .filter(s -> s.getStatus() == TherapySessionStatus.SCHEDULED
                        && !s.getSessionDate().isBefore(request.effectiveDate()))
                .collect(Collectors.toList());

        if (!future.isEmpty()) {
            if (newTherapist != null) {
                for (TherapySession s : future) {
                    s.setTherapistId(newTherapist.getId());
                }
            }
            List<TherapySession> rescheduled =
                    sessionGenerationService.rescheduleFutureSessions(enrollment, request.effectiveDate(), future);
            enrollment.setEndDate(rescheduled.get(rescheduled.size() - 1).getSessionDate());
        }

        int movedMeetings = 0;
        if (newTherapist != null) {
            LocalDate today = LocalDate.now();
            for (ReviewMeeting meeting : reviewMeetingRepository.findByEnrollmentIdOrderByMeetingNumberAsc(id)) {
                if (meeting.getStatus() == ReviewMeetingStatus.SCHEDULED
                        && !meeting.getMeetingDate().isBefore(today)) {
                    meeting.setTherapistId(newTherapist.getId());
                    reviewMeetingRepository.save(meeting);
                    movedMeetings++;
                }
            }

            final User finalNewTherapist = newTherapist;
            therapistPatientRepository
                    .findByPatientIdAndTherapistId(enrollment.getPatientId(), finalNewTherapist.getId())
                    .ifPresentOrElse(existing -> {
                        if (!existing.isActive()) {
                            existing.setActive(true);
                            therapistPatientRepository.save(existing);
                        }
                    }, () -> {
                        TherapistPatient link = new TherapistPatient();
                        link.setPatientId(enrollment.getPatientId());
                        link.setTherapistId(finalNewTherapist.getId());
                        link.setAssignedBy(principal.getId());
                        therapistPatientRepository.save(link);
                    });
        }

        Enrollment saved = enrollmentRepository.save(enrollment);

        log.info("Enrollment {} schedule updated effective {} — {} session(s) re-dated, "
                        + "therapist {} -> {}, {} review meeting(s) moved",
                id, request.effectiveDate(), future.size(), previousTherapistId,
                newTherapist != null ? newTherapist.getId() : previousTherapistId, movedMeetings);

        List<EnrollmentResponse> enriched = enrichEnrollments(List.of(saved));
        return ResponseEntity.ok(ApiResponse.success(enriched.get(0)));
    }

    // ── Update care status ────────────────────────────────────────────────────

    @Operation(
        summary = "Set the clinical-health signal on an active enrollment",
        description = "PROGRAM_COMPLETED also flips the enrollment's status to COMPLETED, overriding the "
                    + "normal completion path (finishing every session) — only CLINIC_HEAD, OFFICE_ADMIN, "
                    + "and BUSINESS_OWNER may set it; the assigned THERAPIST can set the other three. "
                    + "Any of the enrollment's sessions still SCHEDULED/PENDING_RESCHEDULE/CANCELLATION_REQUESTED "
                    + "on or after today are cancelled along with it. "
                    + "Does not touch the patient's own stage — discharge is a patient-level event, not a program one."
    )
    @PatchMapping("/{id}/care-status")
    @PreAuthorize("hasAnyRole('THERAPIST', 'CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<EnrollmentResponse>> updateCareStatus(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateCareStatusRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        Enrollment enrollment = enrollmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Enrollment not found"));

        if (!enrollment.getOrgId().equals(principal.getOrgId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Access denied");
        }
        boolean isAdminTier = principal.getUser().hasRole(Role.CLINIC_HEAD)
                || principal.getUser().hasRole(Role.BUSINESS_OWNER)
                || principal.getUser().hasRole(Role.OFFICE_ADMIN);
        if (!isAdminTier && !enrollment.getTherapistId().equals(principal.getId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You are not the assigned therapist for this plan");
        }
        if (request.careStatus() == EnrollmentCareStatus.PROGRAM_COMPLETED && !isAdminTier) {
            throw new ApiException(HttpStatus.FORBIDDEN,
                    "Only Clinic Head, Office Admin, or Business Owner can mark a program completed");
        }
        if (enrollment.getStatus() != EnrollmentStatus.ACTIVE) {
            throw new ApiException(HttpStatus.CONFLICT, "Care status can only be set on an active enrollment");
        }

        enrollment.setCareStatus(request.careStatus());
        enrollment.setCareStatusNote(request.note());
        enrollment.setCareStatusUpdatedBy(principal.getId());
        enrollment.setCareStatusUpdatedAt(Instant.now());
        if (request.careStatus() == EnrollmentCareStatus.PROGRAM_COMPLETED) {
            enrollment.setStatus(EnrollmentStatus.COMPLETED);

            // The program is closed early — any of its sessions still ahead on the
            // calendar no longer make sense and would otherwise sit there forever as
            // "upcoming" on a completed program.
            LocalDate today = LocalDate.now();
            List<TherapySession> stillAhead = therapySessionRepository
                    .findByEnrollmentIdOrderBySessionNumberAsc(id).stream()
                    .filter(s -> !s.getSessionDate().isBefore(today))
                    .filter(s -> s.getStatus() == TherapySessionStatus.SCHEDULED
                            || s.getStatus() == TherapySessionStatus.PENDING_RESCHEDULE
                            || s.getStatus() == TherapySessionStatus.CANCELLATION_REQUESTED)
                    .toList();
            stillAhead.forEach(s -> {
                s.setStatus(TherapySessionStatus.CANCELLED);
                s.setCancelledByProgramCompletion(true);
            });
            therapySessionRepository.saveAll(stillAhead);
            enrollmentCancellationService.cancelUpcomingMeetings(id, "Program completed");

            // Manual entry for the discharge success criteria that would otherwise never
            // arrive on a program closed this way — each left null (unset) is skipped, so
            // an admin filling in only one of the three doesn't clobber the others.
            if (request.manualGoalMasteryPct() != null) {
                enrollment.setManualGoalMasteryPct(request.manualGoalMasteryPct());
            }
            if (request.manualParentSatisfactionPct() != null) {
                enrollment.setManualParentSatisfactionPct(request.manualParentSatisfactionPct());
            }
            if (Boolean.TRUE.equals(request.therapistSignedOff())) {
                enrollment.setTherapistSignedOff(true);
                enrollment.setTherapistSignoffBy(principal.getId());
                enrollment.setTherapistSignoffAt(Instant.now());
            }
        }

        Enrollment saved = enrollmentRepository.save(enrollment);

        List<EnrollmentResponse> enriched = enrichEnrollments(List.of(saved));
        return ResponseEntity.ok(ApiResponse.success(enriched.get(0)));
    }

    // ── Reactivate a force-completed enrollment ───────────────────────────────

    @Operation(
        summary = "Undo a \"Mark as Completed\" override — resume the program",
        description = "Only reverses a program that was force-completed via the care-status "
                    + "override, never one closed by a patient discharge (those carry a "
                    + "discharged-in-record id and are a bigger, separate thing to undo). "
                    + "Sets status back to ACTIVE, care status back to ON_TRACK, clears the manual "
                    + "goal-mastery/parent-satisfaction overrides, and restores to SCHEDULED exactly "
                    + "the sessions that the completion auto-cancelled — no others."
    )
    @PatchMapping("/{id}/reactivate")
    @PreAuthorize("hasAnyRole('CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<EnrollmentResponse>> reactivate(
            @PathVariable UUID id,
            @AuthenticationPrincipal UserPrincipal principal) {

        Enrollment enrollment = enrollmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Enrollment not found"));

        if (!enrollment.getOrgId().equals(principal.getOrgId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Access denied");
        }
        if (enrollment.getStatus() != EnrollmentStatus.COMPLETED) {
            throw new ApiException(HttpStatus.CONFLICT, "Only a completed enrollment can be reactivated");
        }
        if (enrollment.getDischargedInRecordId() != null) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "This program was closed by a patient discharge, not the completion override — "
                            + "it can't be reactivated on its own");
        }

        enrollment.setStatus(EnrollmentStatus.ACTIVE);
        enrollment.setCareStatus(EnrollmentCareStatus.ON_TRACK);
        enrollment.setCareStatusNote(null);
        enrollment.setCareStatusUpdatedBy(principal.getId());
        enrollment.setCareStatusUpdatedAt(Instant.now());
        enrollment.setManualGoalMasteryPct(null);
        enrollment.setManualParentSatisfactionPct(null);

        List<TherapySession> toRestore = therapySessionRepository
                .findByEnrollmentIdOrderBySessionNumberAsc(id).stream()
                .filter(TherapySession::isCancelledByProgramCompletion)
                .filter(s -> !s.getSessionDate().isBefore(LocalDate.now()))
                .toList();
        toRestore.forEach(s -> {
            s.setStatus(TherapySessionStatus.SCHEDULED);
            s.setCancelledByProgramCompletion(false);
        });
        therapySessionRepository.saveAll(toRestore);

        Enrollment saved = enrollmentRepository.save(enrollment);
        auditLog.recordCase(principal.getOrgId(), enrollment.getPatientId(), principal.getId(), "PROGRAM_REACTIVATED",
                "Program reactivated: " + programNameOf(enrollment), null);

        List<EnrollmentResponse> enriched = enrichEnrollments(List.of(saved));
        return ResponseEntity.ok(ApiResponse.success(enriched.get(0)));
    }

    // ── Renew (add more sessions) ─────────────────────────────────────────────

    @Operation(
        summary = "Renew a program — add more sessions to the same plan",
        description = "Extends the plan in place: the subscription's session total goes up, the new sessions are "
                    + "numbered after the existing ones and placed after the last session (or from the given date) "
                    + "with the same therapist, time and weekdays. A program that was marked completed is reopened. "
                    + "An optional payment is added to what has already been paid; the payment status is "
                    + "recalculated against the larger total. Not available for a cancelled plan or one closed by discharge."
    )
    @PostMapping("/{id}/renew")
    @PreAuthorize("hasAnyRole('CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    @Transactional
    public ResponseEntity<ApiResponse<EnrollmentResponse>> renew(
            @PathVariable UUID id,
            @Valid @RequestBody RenewEnrollmentRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        Enrollment enrollment = enrollmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Enrollment not found"));
        if (!enrollment.getOrgId().equals(principal.getOrgId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Access denied");
        }
        if (enrollment.getStatus() == EnrollmentStatus.CANCELLED) {
            throw new ApiException(HttpStatus.CONFLICT, "A cancelled program can't be renewed");
        }
        if (enrollment.getDischargedInRecordId() != null) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "This program was closed by a patient discharge — start a new program instead");
        }
        Subscription sub = subscriptionRepository.findById(enrollment.getSubscriptionId())
                .orElseThrow(() -> new ResourceNotFoundException("Subscription not found"));
        if (sub.getStatus() == SubscriptionStatus.CANCELLED) {
            throw new ApiException(HttpStatus.CONFLICT, "A cancelled plan can't be renewed");
        }

        LocalDate today = LocalDate.now();
        if (request.startDate() != null && request.startDate().isBefore(today)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "The new sessions can't start in the past");
        }

        List<TherapySession> existing = therapySessionRepository.findByEnrollmentIdOrderBySessionNumberAsc(id);
        int lastNumber = existing.stream().mapToInt(TherapySession::getSessionNumber).max().orElse(0);
        LocalDate lastDate = existing.stream().map(TherapySession::getSessionDate).max(LocalDate::compareTo).orElse(null);
        // New sessions must start after the program's last scheduled session — an earlier start would put a second
        // session on days that already have one.
        LocalDate lastScheduled = lastScheduledDate(existing);
        if (request.startDate() != null && lastScheduled != null && !request.startDate().isAfter(lastScheduled)) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "The current program's last session is on " + lastScheduled
                            + " — the new sessions must start after that date");
        }
        LocalDate from = request.startDate() != null ? request.startDate()
                : (lastDate != null && !lastDate.plusDays(1).isBefore(today) ? lastDate.plusDays(1) : today);

        // A program marked completed is reopened — same reset as the reactivate override, except the
        // sessions that override auto-cancelled stay cancelled (the new ones replace them).
        if (enrollment.getStatus() == EnrollmentStatus.COMPLETED) {
            enrollment.setStatus(EnrollmentStatus.ACTIVE);
            enrollment.setCareStatus(EnrollmentCareStatus.ON_TRACK);
            enrollment.setCareStatusNote(null);
            enrollment.setCareStatusUpdatedBy(principal.getId());
            enrollment.setCareStatusUpdatedAt(Instant.now());
            enrollment.setManualGoalMasteryPct(null);
            enrollment.setManualParentSatisfactionPct(null);
        }
        if (sub.getStatus() == SubscriptionStatus.COMPLETED) {
            sub.setStatus(SubscriptionStatus.ACTIVE);
        }

        // New sessions follow the plan's own hold state — a renewal never adds a hold of its own.
        List<TherapySession> added = sessionGenerationService.generateAdditionalSessions(
                enrollment, lastNumber + 1, from, request.additionalSessions(), enrollment.isAwaitingPayment());

        enrollment.setEndDate(added.get(added.size() - 1).getSessionDate());
        enrollment.setModuleStartDate(added.get(0).getSessionDate());
        // Renewing completes the renewal — the reminders stop and the label goes back to Active.
        enrollment.setProgramStatus(ProgramStatus.ACTIVE);
        enrollment.setRenewalReminderLastSlot(null);
        enrollment.setRenewalOutcome(null);
        enrollment.setRenewalOutcomeAt(null);
        enrollment.setRenewalOutcomeBy(null);
        Enrollment saved = enrollmentRepository.save(enrollment);

        // More sessions means a larger total due, so the payment status is re-derived — a fully paid
        // plan becomes partly paid until the extra is covered.
        BigDecimal totalBefore = SubscriptionPaymentService.totalDue(sub);
        sub.setNumSessions(sub.getNumSessions() + request.additionalSessions());
        // The new total is what the caller agreed, else the old total plus the added sessions at the usual
        // rate. It is stored as an agreed total only when it differs from what the rate and discount give.
        BigDecimal newTotal = request.planTotal() != null
                ? request.planTotal().setScale(0, java.math.RoundingMode.HALF_UP)
                : totalBefore.add(SubscriptionPaymentService.formulaTotalFor(sub, request.additionalSessions()));
        sub.setTotalOverride(newTotal.compareTo(SubscriptionPaymentService.formulaTotal(sub)) == 0 ? null : newTotal);
        var pay = request.payment();
        if (pay != null) {
            sub = paymentService.addPayment(sub, pay.amount(), pay.paidOn(), pay.mode(), pay.note(), principal.getId());
        } else {
            sub = paymentService.refreshStatus(sub);
        }

        String programName = programNameOf(saved);
        auditLog.recordCase(principal.getOrgId(), saved.getPatientId(), principal.getId(), "PROGRAM_RENEWED",
                "Program renewed: " + programName + " — " + request.additionalSessions() + " more session"
                        + (request.additionalSessions() == 1 ? "" : "s") + " (" + sub.getNumSessions() + " in total)"
                        + (pay != null ? ", payment of ₹" + pay.amount().stripTrailingZeros().toPlainString() + " recorded" : ""),
                null);

        return ResponseEntity.ok(ApiResponse.success(enrichEnrollments(List.of(saved)).get(0)));
    }

    // ── Renewals task list ────────────────────────────────────────────────────

    /** Programs this many days (or fewer) from their last session are asked about on the Renewals task list. */
    public static final int RENEWAL_TASK_DAYS = 5;
    /** A program stays on the list this many days after its last session; after that it is off the list (the Case page still offers Renew and status changes). */
    public static final int RENEWAL_TASK_OVERDUE_DAYS = 5;

    @Operation(
        summary = "Programs in their last week that still need a decision",
        description = "Running programs ending within 5 days, or that ended in the last 5 days, that no admin has marked Completed, "
                    + "Discontinued or Needs Renewal yet. Acting on one removes it from this list."
    )
    @GetMapping("/renewals-due")
    @PreAuthorize("hasAnyRole('CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    @Transactional(readOnly = true)
    public ResponseEntity<ApiResponse<List<RenewalDueResponse>>> renewalsDue(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(renewalsDueFor(principal.getOrgId())));
    }

    /** Also used by the dashboard's attention counts. */
    public List<RenewalDueResponse> renewalsDueFor(UUID orgId) {
        LocalDate today = LocalDate.now();
        List<Enrollment> due = enrollmentRepository.findAwaitingRenewalDecision(
                orgId, today.minusDays(RENEWAL_TASK_OVERDUE_DAYS), today.plusDays(RENEWAL_TASK_DAYS));
        if (due.isEmpty()) return List.of();

        Map<UUID, Patient> patients = patientRepository.findAllById(
                due.stream().map(Enrollment::getPatientId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Patient::getId, p -> p));
        Map<UUID, User> therapists = userRepository.findAllById(
                due.stream().map(Enrollment::getTherapistId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(User::getId, u -> u));
        Map<UUID, List<TherapySession>> sessions = therapySessionRepository
                .findByEnrollmentIdIn(due.stream().map(Enrollment::getId).toList()).stream()
                .collect(Collectors.groupingBy(TherapySession::getEnrollmentId));

        return due.stream().map(e -> {
            Patient p = patients.get(e.getPatientId());
            User t = therapists.get(e.getTherapistId());
            int left = (int) sessions.getOrDefault(e.getId(), List.of()).stream()
                    .filter(s -> s.isCountsTowardPlan() && !s.getSessionDate().isBefore(today)
                            && (s.getStatus() == TherapySessionStatus.SCHEDULED
                                || s.getStatus() == TherapySessionStatus.PENDING_RESCHEDULE
                                || s.getStatus() == TherapySessionStatus.CANCELLATION_REQUESTED))
                    .count();
            return new RenewalDueResponse(
                    e.getId(), e.getPatientId(),
                    p != null ? p.getFirstName() : "", p != null ? p.getLastName() : "",
                    programNameOf(e),
                    t != null ? t.getFirstName() : "", t != null ? t.getLastName() : "",
                    e.getEndDate(), (int) java.time.temporal.ChronoUnit.DAYS.between(today, e.getEndDate()), left);
        }).toList();
    }

    @Operation(
        summary = "Record the decision on a program in its last week — Completed, Discontinued or Needs Renewal",
        description = "Takes the program off the Renewals task list. Discontinued sets the program status "
                    + "to Completed/Discontinued straight away; Completed keeps it Active until its last session date has passed, then it shows as Completed. Both stop the renewal reminder emails; Needs Renewal sets it to "
                    + "Renewal Due and the reminders carry on until the program is renewed. Sessions are not changed. "
                    + "Renewing the program clears the decision."
    )
    @PostMapping("/{id}/renewal-outcome")
    @PreAuthorize("hasAnyRole('CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    @Transactional
    public ResponseEntity<ApiResponse<EnrollmentResponse>> recordRenewalOutcome(
            @PathVariable UUID id,
            @Valid @RequestBody RenewalOutcomeRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        Enrollment enrollment = enrollmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Enrollment not found"));
        if (!enrollment.getOrgId().equals(principal.getOrgId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Access denied");
        }
        // Completed is only a decision until the last session date has passed — the program stays Active (reminders
        // stop) and shows as Completed from the day after. Discontinued (the family is stopping) and Needs Renewal
        // take effect straight away.
        boolean ended = enrollment.getEndDate() != null && enrollment.getEndDate().isBefore(LocalDate.now());
        ProgramStatus status = switch (request.outcome()) {
            case NEEDS_RENEWAL -> ProgramStatus.RENEWAL_DUE;
            case DISCONTINUED  -> ProgramStatus.COMPLETED_DISCONTINUED;
            case COMPLETED     -> ended ? ProgramStatus.COMPLETED_DISCONTINUED : ProgramStatus.ACTIVE;
        };
        enrollment.setRenewalOutcome(request.outcome());
        enrollment.setRenewalOutcomeAt(Instant.now());
        enrollment.setRenewalOutcomeBy(principal.getId());
        enrollment.setProgramStatus(status);
        enrollment.setRenewalReminderLastSlot(null);
        enrollmentRepository.save(enrollment);

        auditLog.recordCase(principal.getOrgId(), enrollment.getPatientId(), principal.getId(), "PROGRAM_RENEWAL_DECISION",
                "End of program decision for " + programNameOf(enrollment) + ": "
                        + request.outcome().name().toLowerCase().replace('_', ' ')
                        + (request.outcome() == RenewalOutcome.COMPLETED && !ended
                            ? " (shows as completed after its last session on " + enrollment.getEndDate() + ")" : ""), null);
        return ResponseEntity.ok(ApiResponse.success(enrichEnrollments(List.of(enrollment)).get(0)));
    }

    // ── Program status ────────────────────────────────────────────────────────

    @Operation(
        summary = "Set a program's status — Active, Renewal Due or Completed/Discontinued",
        description = "Completed/Discontinued stops the renewal reminder emails to the parents. Renewing a program "
                    + "puts it back to Active. Does not change the program's sessions."
    )
    @PatchMapping("/{id}/program-status")
    @PreAuthorize("hasAnyRole('CLINIC_HEAD', 'BUSINESS_OWNER', 'OFFICE_ADMIN')")
    @Transactional
    public ResponseEntity<ApiResponse<EnrollmentResponse>> updateProgramStatus(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateProgramStatusRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        Enrollment enrollment = enrollmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Enrollment not found"));
        if (!enrollment.getOrgId().equals(principal.getOrgId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Access denied");
        }
        ProgramStatus before = enrollment.getProgramStatus();
        if (before != request.status()) {
            enrollment.setProgramStatus(request.status());
            enrollment.setRenewalReminderLastSlot(null);
            enrollmentRepository.save(enrollment);
            auditLog.recordCase(principal.getOrgId(), enrollment.getPatientId(), principal.getId(),
                    "PROGRAM_STATUS_CHANGED",
                    "Program status of " + programNameOf(enrollment) + ": " + before + " → " + request.status(), null);
        }
        return ResponseEntity.ok(ApiResponse.success(enrichEnrollments(List.of(enrollment)).get(0)));
    }

    // ── Therapist sign-off ────────────────────────────────────────────────────

    @Operation(
        summary = "Assigned therapist confirms the program's goals were met",
        description = "One of the three discharge success criteria. Only available once the "
                    + "enrollment's care status is REVIEW or PROGRAM_COMPLETED."
    )
    @PatchMapping("/{id}/therapist-signoff")
    @PreAuthorize("hasAnyRole('THERAPIST')")
    public ResponseEntity<ApiResponse<EnrollmentResponse>> therapistSignoff(
            @PathVariable UUID id,
            @RequestBody(required = false) TherapistSignoffRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {

        Enrollment enrollment = enrollmentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Enrollment not found"));

        if (!enrollment.getOrgId().equals(principal.getOrgId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Access denied");
        }
        if (!enrollment.getTherapistId().equals(principal.getId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You are not the assigned therapist for this plan");
        }
        if (enrollment.getCareStatus() != EnrollmentCareStatus.REVIEW
                && enrollment.getCareStatus() != EnrollmentCareStatus.PROGRAM_COMPLETED) {
            throw new ApiException(HttpStatus.CONFLICT,
                    "Sign-off is only available once this program's care status is Review or Program Completed");
        }

        enrollment.setTherapistSignedOff(true);
        enrollment.setTherapistSignoffBy(principal.getId());
        enrollment.setTherapistSignoffAt(Instant.now());
        enrollment.setTherapistSignoffNotes(request != null ? request.notes() : null);

        Enrollment saved = enrollmentRepository.save(enrollment);

        List<EnrollmentResponse> enriched = enrichEnrollments(List.of(saved));
        return ResponseEntity.ok(ApiResponse.success(enriched.get(0)));
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    /** Date of the last session still on the calendar — cancelled sessions free their slot and extra (ad hoc)
     *  sessions sit outside the plan's own run, so neither counts. Null when there is none. */
    private static LocalDate lastScheduledDate(List<TherapySession> sessions) {
        return sessions.stream()
                .filter(s -> s.getStatus() != TherapySessionStatus.CANCELLED && !s.isAdHoc())
                .map(TherapySession::getSessionDate)
                .max(LocalDate::compareTo)
                .orElse(null);
    }

    private List<EnrollmentResponse> enrichEnrollments(List<Enrollment> enrollments) {
        if (enrollments.isEmpty()) return List.of();

        Set<UUID> therapistIds = enrollments.stream().map(Enrollment::getTherapistId).collect(Collectors.toSet());
        Set<UUID> subscriptionIds = enrollments.stream().map(Enrollment::getSubscriptionId).collect(Collectors.toSet());

        Map<UUID, User> userMap = userRepository.findAllById(therapistIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u));

        Map<UUID, String> programNames = new HashMap<>();
        for (UUID subId : subscriptionIds) {
            subscriptionRepository.findById(subId).ifPresent(sub ->
                    programRepository.findById(sub.getProgramId()).ifPresent(prog ->
                            programNames.put(subId, prog.getName())));
        }

        // total sessions per subscription
        Map<UUID, Integer> totalSessions = new HashMap<>();
        for (UUID subId : subscriptionIds) {
            subscriptionRepository.findById(subId).ifPresent(sub ->
                    totalSessions.put(subId, sub.getNumSessions()));
        }

        // One batched read of every session, folded into each plan's current-month counts.
        Map<UUID, List<TherapySession>> sessionsByEnrollment = therapySessionRepository
                .findByEnrollmentIdIn(enrollments.stream().map(Enrollment::getId).toList()).stream()
                .collect(Collectors.groupingBy(TherapySession::getEnrollmentId));
        LocalDate today = LocalDate.now();

        return enrollments.stream().map(e -> {
            User therapist = userMap.get(e.getTherapistId());
            String fn = therapist != null ? therapist.getFirstName() : "";
            String ln = therapist != null ? therapist.getLastName() : "";
            String prog = programNames.getOrDefault(e.getSubscriptionId(), "Unknown Program");
            int total = totalSessions.getOrDefault(e.getSubscriptionId(), 0);
            int completed = therapySessionRepository.countByEnrollmentIdAndStatusAndCountsTowardPlanTrue(
                    e.getId(), TherapySessionStatus.COMPLETED);
            List<TherapySession> own = sessionsByEnrollment.getOrDefault(e.getId(), List.of());
            return EnrollmentResponse.from(e, fn, ln, prog, completed, total,
                    ProgramMonths.current(own, today), lastScheduledDate(own), ProgramRuns.of(own));
        }).toList();
    }
}
