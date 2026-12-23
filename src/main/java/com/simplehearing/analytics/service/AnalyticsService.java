package com.simplehearing.analytics.service;

import com.simplehearing.activity.entity.Activity;
import com.simplehearing.activity.entity.ActivityAssignment;
import com.simplehearing.activity.entity.ActivityAttemptLog;
import com.simplehearing.activity.entity.ActivitySkill;
import com.simplehearing.activity.entity.Skill;
import com.simplehearing.activity.repository.ActivityAssignmentRepository;
import com.simplehearing.activity.repository.ActivityAttemptLogRepository;
import com.simplehearing.activity.repository.ActivityRepository;
import com.simplehearing.activity.repository.ActivitySkillRepository;
import com.simplehearing.activity.repository.SkillRepository;
import com.simplehearing.analytics.dto.ActivityProgressResponse;
import com.simplehearing.analytics.dto.CaseSummaryResponse;
import com.simplehearing.analytics.dto.CaseTrendResponse;
import com.simplehearing.analytics.dto.CaseloadResponse;
import com.simplehearing.analytics.dto.EngagementOverviewResponse;
import com.simplehearing.analytics.dto.FrequencyResponse;
import com.simplehearing.analytics.dto.MemberSummaryResponse;
import com.simplehearing.analytics.dto.OrgSnapshotResponse;
import com.simplehearing.analytics.dto.ScheduleResponse;
import com.simplehearing.analytics.dto.TimeSeriesResponse;
import com.simplehearing.analytics.dto.TimeSeriesResponse.Bucket;
import com.simplehearing.analytics.dto.TimeSeriesResponse.DomainSeries;
import com.simplehearing.analytics.dto.TimeSeriesResponse.SubjectType;
import com.simplehearing.analytics.dto.TimeSeriesResponse.Totals;
import com.simplehearing.analytics.enums.Granularity;
import com.simplehearing.common.exception.ApiException;
import com.simplehearing.config.CacheConfig;
import com.simplehearing.common.exception.ResourceNotFoundException;
import com.simplehearing.enrollment.entity.Enrollment;
import com.simplehearing.enrollment.repository.EnrollmentRepository;
import com.simplehearing.invitation.entity.Invitation;
import com.simplehearing.invitation.repository.InvitationRepository;
import com.simplehearing.iep.entity.IEPGoal;
import com.simplehearing.iep.entity.IEPGoalProgress;
import com.simplehearing.iep.entity.IEPPlan;
import com.simplehearing.iep.enums.IEPGoalStatus;
import com.simplehearing.iep.repository.IEPGoalProgressRepository;
import com.simplehearing.iep.repository.IEPGoalRepository;
import com.simplehearing.iep.repository.IEPPlanRepository;
import com.simplehearing.organisation.entity.Organisation;
import com.simplehearing.organisation.repository.OrganisationRepository;
import com.simplehearing.patient.entity.Patient;
import com.simplehearing.patient.entity.TherapistPatient;
import com.simplehearing.patient.enums.PatientStage;
import com.simplehearing.patient.repository.PatientRepository;
import com.simplehearing.patient.repository.TherapistPatientRepository;
import com.simplehearing.program.entity.Program;
import com.simplehearing.program.repository.ProgramRepository;
import com.simplehearing.review.entity.ReviewMeeting;
import com.simplehearing.review.repository.ReviewMeetingRepository;
import com.simplehearing.session.entity.TherapySession;
import com.simplehearing.session.enums.TherapySessionStatus;
import com.simplehearing.session.repository.TherapySessionRepository;
import com.simplehearing.subscription.entity.Subscription;
import com.simplehearing.subscription.repository.SubscriptionRepository;
import com.simplehearing.user.entity.User;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.PageRequest;
import com.simplehearing.user.enums.Role;
import com.simplehearing.user.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Builds the daily / weekly / monthly progress series from what therapists already record.
 *
 * <p><b>Why the folding happens in Java rather than SQL.</b> This mirrors the existing
 * precedent in {@code InquiryController.analytics}: fetch the rows for a bounded window,
 * fold them with streams. Keeping the bucketing in {@code java.time} puts ISO week rules and
 * the null-vs-zero distinction in one readable place rather than spreading them across SQL
 * date functions, and the windows are capped at {@link #MAX_WINDOW_DAYS} with supporting
 * indexes from migration 045. Move to SQL {@code GROUP BY date_trunc} with projection
 * interfaces once a single window starts returning tens of thousands of rows.
 */
@Service
public class AnalyticsService {

    /** Widest window a single request may ask for, so one call cannot scan years of rows. */
    private static final int MAX_WINDOW_DAYS = 731;

    private final TherapySessionRepository  sessionRepository;
    private final IEPGoalProgressRepository progressRepository;
    private final IEPGoalRepository         goalRepository;
    private final IEPPlanRepository         planRepository;
    private final ReviewMeetingRepository   reviewMeetingRepository;
    private final PatientRepository         patientRepository;
    private final UserRepository            userRepository;
    private final OrganisationRepository    organisationRepository;
    private final ActivityAssignmentRepository activityAssignmentRepository;
    private final ActivityAttemptLogRepository activityAttemptLogRepository;
    private final EnrollmentRepository      enrollmentRepository;
    private final SubscriptionRepository    subscriptionRepository;
    private final ProgramRepository         programRepository;
    private final InvitationRepository      invitationRepository;
    private final ActivityRepository        activityRepository;
    private final SkillRepository           skillRepository;
    private final ActivitySkillRepository   activitySkillRepository;
    private final TherapistPatientRepository therapistPatientRepository;

    public AnalyticsService(TherapySessionRepository sessionRepository,
                            IEPGoalProgressRepository progressRepository,
                            IEPGoalRepository goalRepository,
                            IEPPlanRepository planRepository,
                            ReviewMeetingRepository reviewMeetingRepository,
                            PatientRepository patientRepository,
                            UserRepository userRepository,
                            OrganisationRepository organisationRepository,
                            ActivityAssignmentRepository activityAssignmentRepository,
                            ActivityAttemptLogRepository activityAttemptLogRepository,
                            EnrollmentRepository enrollmentRepository,
                            SubscriptionRepository subscriptionRepository,
                            ProgramRepository programRepository,
                            InvitationRepository invitationRepository,
                            ActivityRepository activityRepository,
                            SkillRepository skillRepository,
                            ActivitySkillRepository activitySkillRepository,
                            TherapistPatientRepository therapistPatientRepository) {
        this.sessionRepository       = sessionRepository;
        this.progressRepository      = progressRepository;
        this.goalRepository          = goalRepository;
        this.planRepository          = planRepository;
        this.reviewMeetingRepository = reviewMeetingRepository;
        this.patientRepository       = patientRepository;
        this.userRepository          = userRepository;
        this.organisationRepository  = organisationRepository;
        this.activityAssignmentRepository = activityAssignmentRepository;
        this.activityAttemptLogRepository = activityAttemptLogRepository;
        this.enrollmentRepository    = enrollmentRepository;
        this.subscriptionRepository  = subscriptionRepository;
        this.programRepository       = programRepository;
        this.invitationRepository    = invitationRepository;
        this.activityRepository      = activityRepository;
        this.skillRepository         = skillRepository;
        this.activitySkillRepository = activitySkillRepository;
        this.therapistPatientRepository = therapistPatientRepository;
    }

    /** Additive companion to {@link #patientProgress} — activity assignment/attempt counts for
     *  a patient. Kept separate from the mastery/domain folding above (own inputs, own query path). */
    public ActivityProgressResponse patientActivityProgress(UUID orgId, UUID patientId, LocalDate from, LocalDate to) {
        validateWindow(from, to);

        List<ActivityAssignment> assignments = activityAssignmentRepository
                .findByOrgIdAndPatientIdOrderByCreatedAtDesc(orgId, patientId);

        int assigned = 0, inProgress = 0, completed = 0, discontinued = 0;
        for (ActivityAssignment a : assignments) {
            switch (a.getStatus()) {
                case ASSIGNED -> assigned++;
                case IN_PROGRESS -> inProgress++;
                case COMPLETED -> completed++;
                case DISCONTINUED -> discontinued++;
            }
        }
        Double completionRate = assignments.isEmpty() ? null : (100.0 * completed / assignments.size());

        List<UUID> assignmentIds = assignments.stream().map(ActivityAssignment::getId).toList();
        List<ActivityAttemptLog> attempts = assignmentIds.isEmpty() ? List.of() :
                activityAttemptLogRepository.findByOrgIdAndAssignmentIdInAndAttemptDateBetween(orgId, assignmentIds, from, to);

        Map<LocalDate, Integer> byWeek = new TreeMap<>();
        for (ActivityAttemptLog log : attempts) {
            LocalDate weekStart = log.getAttemptDate().with(java.time.DayOfWeek.MONDAY);
            byWeek.merge(weekStart, 1, Integer::sum);
        }
        List<ActivityProgressResponse.WeeklyAttemptPoint> weekly = byWeek.entrySet().stream()
                .map(e -> new ActivityProgressResponse.WeeklyAttemptPoint(e.getKey(), e.getValue()))
                .toList();

        return new ActivityProgressResponse(assigned, inProgress, completed, discontinued, completionRate, weekly);
    }

    /**
     * Session cadence for one patient, folded across every enrollment they have — a patient can
     * have two programs running concurrently, each generating its own sessions on the same week
     * (or even the same day). Attribution is solid by construction: each session belongs to
     * exactly one enrollment already, so summing per week across enrollments is correct — the
     * risk was only ever in presentation, not counting.
     */
    public FrequencyResponse patientSessionFrequency(UUID orgId, UUID patientId, LocalDate from, LocalDate to) {
        validateWindow(from, to);

        List<TherapySession> sessions = sessionRepository
                .findByOrgIdAndPatientIdBetween(orgId, patientId, from, to)
                .stream()
                .filter(s -> s.getStatus() != TherapySessionStatus.CANCELLED)
                .toList();

        Set<UUID> enrollmentIds = sessions.stream().map(TherapySession::getEnrollmentId).collect(Collectors.toSet());
        Map<UUID, Enrollment> enrollmentMap = enrollmentRepository.findAllById(enrollmentIds).stream()
                .collect(Collectors.toMap(Enrollment::getId, e -> e));

        // Batched rather than a subscription + program lookup per enrollment in a loop —
        // same two-step resolution every other method here (schedule(), programBreakdown())
        // already does in bulk.
        Set<UUID> subscriptionIds = enrollmentMap.values().stream()
                .map(Enrollment::getSubscriptionId).collect(Collectors.toSet());
        Map<UUID, Subscription> subscriptionMap = subscriptionRepository.findAllById(subscriptionIds).stream()
                .collect(Collectors.toMap(Subscription::getId, s -> s));
        Set<UUID> programIds = subscriptionMap.values().stream()
                .map(Subscription::getProgramId).collect(Collectors.toSet());
        Map<UUID, String> programNames = programRepository.findAllById(programIds).stream()
                .collect(Collectors.toMap(Program::getId, Program::getName));

        Map<UUID, String> programNameByEnrollment = new HashMap<>();
        for (Enrollment e : enrollmentMap.values()) {
            Subscription sub = subscriptionMap.get(e.getSubscriptionId());
            String name = sub != null ? programNames.get(sub.getProgramId()) : null;
            if (name != null) programNameByEnrollment.put(e.getId(), name);
        }

        Map<LocalDate, List<TherapySession>> byWeek = new TreeMap<>();
        for (TherapySession s : sessions) {
            LocalDate weekStart = s.getSessionDate().with(java.time.DayOfWeek.MONDAY);
            byWeek.computeIfAbsent(weekStart, k -> new ArrayList<>()).add(s);
        }

        List<FrequencyResponse.WeeklyFrequency> weekly = new ArrayList<>();
        for (Map.Entry<LocalDate, List<TherapySession>> entry : byWeek.entrySet()) {
            List<TherapySession> weekSessions = entry.getValue();
            int planCount = (int) weekSessions.stream().filter(s -> !s.isAdHoc()).count();
            int adHocCount = weekSessions.size() - planCount;

            Map<String, Integer> byProgram = new LinkedHashMap<>();
            for (TherapySession s : weekSessions) {
                String programName = programNameByEnrollment.getOrDefault(s.getEnrollmentId(), "Unknown Program");
                byProgram.merge(programName, 1, Integer::sum);
            }
            List<FrequencyResponse.ProgramCount> programCounts = byProgram.entrySet().stream()
                    .map(e -> new FrequencyResponse.ProgramCount(e.getKey(), e.getValue()))
                    .toList();

            weekly.add(new FrequencyResponse.WeeklyFrequency(entry.getKey(), weekSessions.size(), planCount, adHocCount, programCounts));
        }

        Map<String, Integer> totalsByProgram = new LinkedHashMap<>();
        for (TherapySession s : sessions) {
            String programName = programNameByEnrollment.getOrDefault(s.getEnrollmentId(), "Unknown Program");
            totalsByProgram.merge(programName, 1, Integer::sum);
        }
        List<FrequencyResponse.ProgramTotal> byProgramTotals = totalsByProgram.entrySet().stream()
                .map(e -> new FrequencyResponse.ProgramTotal(e.getKey(), e.getValue()))
                .toList();

        return new FrequencyResponse(weekly, byProgramTotals);
    }

    /**
     * Org-wide clinical-outcome rollup: average therapy duration, children by program, and
     * the current admission → discharge funnel. All "right now" figures, not a windowed trend,
     * so this is deliberately separate from {@link #orgOverview}.
     */
    @Cacheable(cacheNames = CacheConfig.ANALYTICS_SNAPSHOT, key = "#orgId", sync = true)
    public OrgSnapshotResponse orgSnapshot(UUID orgId) {
        // Average duration — only enrollments with a known end date have a defined span. Pulls just
        // the two date columns of those enrollments, not every enrollment entity in the org.
        List<Long> durationsDays = new ArrayList<>();
        for (Object[] row : enrollmentRepository.findEndedSpans(orgId)) {
            long days = ChronoUnit.DAYS.between((LocalDate) row[0], (LocalDate) row[1]);
            if (days >= 0) durationsDays.add(days);
        }
        Double avgDurationWeeks = durationsDays.isEmpty() ? null
                : Math.round((durationsDays.stream().mapToLong(Long::longValue).average().orElse(0) / 7.0) * 10.0) / 10.0;

        List<OrgSnapshotResponse.ProgramBreakdown> programBreakdown = orgProgramBreakdown(orgId);

        // Admission -> discharge funnel — every stage shown, zero-filled, in the funnel's own order.
        Map<PatientStage, Integer> counts = new HashMap<>();
        for (Object[] row : patientRepository.countByStage(orgId)) {
            counts.put((PatientStage) row[0], ((Long) row[1]).intValue());
        }
        List<OrgSnapshotResponse.StageCount> stageCounts = List.of(PatientStage.values()).stream()
                .map(st -> new OrgSnapshotResponse.StageCount(st, counts.getOrDefault(st, 0)))
                .toList();

        return new OrgSnapshotResponse(avgDurationWeeks, durationsDays.size(), programBreakdown, stageCounts);
    }

    /** Org-wide {@link #programBreakdown} computed in SQL (grouped by program name) rather than by
     *  loading every enrollment — enrollments whose subscription/program can't be resolved are
     *  reported under "Unknown Program", same as the per-enrollment version. */
    private List<OrgSnapshotResponse.ProgramBreakdown> orgProgramBreakdown(UUID orgId) {
        List<OrgSnapshotResponse.ProgramBreakdown> out = new ArrayList<>();
        for (Object[] row : enrollmentRepository.countByProgramName(orgId)) {
            out.add(new OrgSnapshotResponse.ProgramBreakdown(
                    (String) row[0], ((Long) row[1]).intValue(), ((Long) row[2]).intValue()));
        }
        for (Object[] row : enrollmentRepository.countWithoutProgram(orgId)) {
            long enrollments = (Long) row[1];
            if (enrollments > 0) {
                out.add(new OrgSnapshotResponse.ProgramBreakdown("Unknown Program", ((Long) row[0]).intValue(), (int) enrollments));
            }
        }
        out.sort(Comparator.comparingInt(OrgSnapshotResponse.ProgramBreakdown::patientCount).reversed());
        return out;
    }

    /**
     * Distinct children (and enrollment count) per program/therapy type, resolving
     * subscription -> program in bulk rather than per-enrollment. Shared by {@link #orgSnapshot}
     * (all enrollments in the org) and {@link #therapistCaseload} (one therapist's enrollments).
     */
    private List<OrgSnapshotResponse.ProgramBreakdown> programBreakdown(List<Enrollment> enrollments) {
        Set<UUID> subscriptionIds = enrollments.stream().map(Enrollment::getSubscriptionId).collect(Collectors.toSet());
        Map<UUID, UUID> programIdBySubscription = subscriptionRepository.findAllById(subscriptionIds).stream()
                .collect(Collectors.toMap(Subscription::getId, Subscription::getProgramId));
        Set<UUID> programIds = new HashSet<>(programIdBySubscription.values());
        Map<UUID, String> programNames = programRepository.findAllById(programIds).stream()
                .collect(Collectors.toMap(Program::getId, Program::getName));

        Map<String, Set<UUID>> patientsByProgram = new LinkedHashMap<>();
        Map<String, Integer> enrollmentCountByProgram = new LinkedHashMap<>();
        for (Enrollment e : enrollments) {
            UUID programId = programIdBySubscription.get(e.getSubscriptionId());
            String programName = programId != null ? programNames.getOrDefault(programId, "Unknown Program") : "Unknown Program";
            patientsByProgram.computeIfAbsent(programName, k -> new HashSet<>()).add(e.getPatientId());
            enrollmentCountByProgram.merge(programName, 1, Integer::sum);
        }
        return patientsByProgram.entrySet().stream()
                .map(en -> new OrgSnapshotResponse.ProgramBreakdown(
                        en.getKey(), en.getValue().size(), enrollmentCountByProgram.get(en.getKey())))
                .sorted(Comparator.comparingInt(OrgSnapshotResponse.ProgramBreakdown::patientCount).reversed())
                .toList();
    }

    /** Session count per calendar day in the window — feeds the GitHub-style activity heatmap. */
    @Cacheable(cacheNames = CacheConfig.ANALYTICS_HEATMAP, key = "#orgId + '|' + #from + '|' + #to", sync = true)
    public List<EngagementOverviewResponse.TrendPoint> sessionHeatmap(UUID orgId, LocalDate from, LocalDate to) {
        validateWindow(from, to);
        return sessionRepository.countByDate(orgId, from, to).stream()
                .map(row -> new EngagementOverviewResponse.TrendPoint((LocalDate) row[0], ((Long) row[1]).intValue()))
                .toList();
    }

    private static final List<int[]> AGE_BANDS = List.of(
            new int[]{0, 2}, new int[]{3, 5}, new int[]{6, 8}, new int[]{9, 11},
            new int[]{12, 14}, new int[]{15, Integer.MAX_VALUE});

    /**
     * Org-wide engagement rollup for the "Overview" analytics tab — active/invited user counts,
     * average session length, skills and age-group breakdowns, session/checklist trends, and the
     * activities patients are assigned most. Distinct from {@link #orgSnapshot} (clinical-outcome,
     * point-in-time) and {@link #orgOverview} (goal-mastery trend) — this is activity/engagement.
     */
    @Cacheable(cacheNames = CacheConfig.ANALYTICS_ENGAGEMENT, key = "#orgId + '|' + #from + '|' + #to", sync = true)
    public EngagementOverviewResponse engagementOverview(UUID orgId, LocalDate from, LocalDate to) {
        validateWindow(from, to);

        // Every figure below is a SQL aggregate or a narrow projection — this used to load every
        // patient, invitation, activity, assignment and session in the window as full entities
        // just to count them.

        // Active users
        EngagementOverviewResponse.UserCounts activeUsers = new EngagementOverviewResponse.UserCounts(
                (int) userRepository.countByOrgIdAndRoleIn(orgId,
                        List.of(Role.THERAPIST, Role.CLINIC_HEAD, Role.BUSINESS_OWNER)),
                (int) patientRepository.countByOrgId(orgId));

        // Invited users — pending invitations, split staff vs parent (a parent invite is patient-linked)
        long pendingMembers = 0, pendingCases = 0;
        for (Object[] row : invitationRepository.countByRole(orgId, Invitation.Status.PENDING)) {
            long n = (Long) row[1];
            if (row[0] == Role.PARENT) pendingCases += n; else pendingMembers += n;
        }
        EngagementOverviewResponse.UserCounts invitedUsers =
                new EngagementOverviewResponse.UserCounts((int) pendingMembers, (int) pendingCases);

        // Sessions in window — backs the trend and the total
        Map<LocalDate, Map<String, Integer>> sessionsByDayAndStatus = new TreeMap<>();
        int totalSessions = 0;
        for (Object[] row : sessionRepository.countByDateAndStatus(orgId, from, to)) {
            int n = ((Long) row[2]).intValue();
            sessionsByDayAndStatus
                    .computeIfAbsent((LocalDate) row[0], d -> new LinkedHashMap<>())
                    .put(((TherapySessionStatus) row[1]).name(), n);
            totalSessions += n;
        }
        List<EngagementOverviewResponse.SessionsTrendPoint> sessionsTrend = sessionsByDayAndStatus.entrySet().stream()
                .map(e -> new EngagementOverviewResponse.SessionsTrendPoint(e.getKey(), e.getValue()))
                .toList();

        // Only sessions that actually happened contribute to duration — a scheduled slot's
        // planned length is meaningless once it's cancelled, no-showed, or hasn't happened yet.
        List<Long> durations = new ArrayList<>();
        for (Object[] row : sessionRepository.findCompletedTimes(orgId, from, to)) {
            durations.add(java.time.Duration.between((java.time.LocalTime) row[0], (java.time.LocalTime) row[1]).toMinutes());
        }
        Integer avgDurationMinutes = durations.isEmpty() ? null
                : (int) Math.round(durations.stream().mapToLong(Long::longValue).average().orElse(0));

        // Age groups — zero-filled bands so a thin org doesn't drop a bar silently
        int[] ageCounts = new int[AGE_BANDS.size()];
        LocalDate today = LocalDate.now();
        for (LocalDate dob : patientRepository.findDatesOfBirth(orgId)) {
            int age = java.time.Period.between(dob, today).getYears();
            for (int i = 0; i < AGE_BANDS.size(); i++) {
                if (age >= AGE_BANDS.get(i)[0] && age <= AGE_BANDS.get(i)[1]) { ageCounts[i]++; break; }
            }
        }
        List<EngagementOverviewResponse.NameCount> ageGroups = new ArrayList<>();
        String[] ageLabels = {"0-2", "3-5", "6-8", "9-11", "12-14", "15+"};
        for (int i = 0; i < ageLabels.length; i++) {
            ageGroups.add(new EngagementOverviewResponse.NameCount(ageLabels[i], ageCounts[i]));
        }

        // Skills breakdown — how often each skill's activities have been assigned
        List<EngagementOverviewResponse.NameCount> skillsBreakdown = skillsBreakdown(orgId);

        // Most-assigned activities — the top five by assignment count, resolved to titles.
        List<Object[]> topAssigned = activityAssignmentRepository.countByActivity(orgId, PageRequest.of(0, 5));
        Map<UUID, String> activityTitles = activityRepository
                .findAllById(topAssigned.stream().map(r -> (UUID) r[0]).toList()).stream()
                .collect(Collectors.toMap(Activity::getId, Activity::getTitle));
        List<EngagementOverviewResponse.NameCount> mostAssigned = topAssigned.stream()
                .map(r -> new EngagementOverviewResponse.NameCount(
                        activityTitles.getOrDefault((UUID) r[0], "Unknown Activity"), ((Long) r[1]).intValue()))
                .toList();

        // "Checklist filled" = the per-session feedback checklist (the therapist's "Detailed
        // Feedback Options" on the Session Notes modal) was actually engaged with.
        Map<LocalDate, Integer> checklistByDay = new TreeMap<>();
        for (Object[] row : sessionRepository.countChecklistFilledByDate(orgId, from, to)) {
            checklistByDay.put((LocalDate) row[0], ((Long) row[1]).intValue());
        }
        List<EngagementOverviewResponse.TrendPoint> checklistFilledTrend = checklistByDay.entrySet().stream()
                .map(e -> new EngagementOverviewResponse.TrendPoint(e.getKey(), e.getValue()))
                .toList();

        return new EngagementOverviewResponse(
                activeUsers, invitedUsers, avgDurationMinutes, skillsBreakdown, ageGroups,
                sessionsTrend, totalSessions, checklistFilledTrend, mostAssigned);
    }

    /**
     * One row per active patient for the "Cases" analytics tab. Attended/cancelled are scoped to
     * [from, to]; upcoming is deliberately not — a case list filtered to last month should still
     * show what's next, so it's counted from today over a fixed forward-looking cap instead.
     */
    @Cacheable(cacheNames = CacheConfig.ANALYTICS_CASES, key = "#orgId + '|' + #from + '|' + #to", sync = true)
    public List<CaseSummaryResponse> cases(UUID orgId, LocalDate from, LocalDate to) {
        validateWindow(from, to);

        List<Patient> patients = patientRepository.findByOrgId(orgId).stream()
                .filter(Patient::isActive)
                .toList();
        if (patients.isEmpty()) return List.of();
        List<UUID> patientIds = patients.stream().map(Patient::getId).toList();

        // Every figure below is a SQL aggregate rather than a load-and-tally in Java — this used to
        // pull every assignment, plan, goal and subscription in the org plus the window's full
        // session rows into memory on every Cases tab load.

        // Attended / cancelled — scoped to the requested window.
        Map<UUID, Integer> attended = new HashMap<>();
        Map<UUID, Integer> cancelled = new HashMap<>();
        for (Object[] row : sessionRepository.countByPatientAndStatus(orgId, from, to)) {
            UUID patientId = (UUID) row[0];
            int n = ((Long) row[2]).intValue();
            switch ((TherapySessionStatus) row[1]) {
                case COMPLETED -> attended.merge(patientId, n, Integer::sum);
                case CANCELLED, CANCELLATION_REQUESTED -> cancelled.merge(patientId, n, Integer::sum);
                default -> { }
            }
        }

        // Upcoming — from today, independent of the requested window, capped so the query stays
        // bounded. Counted in SQL rather than fetching every matching session's full row just to
        // tally it — this window can span up to MAX_WINDOW_DAYS (731) forward org-wide.
        LocalDate today = LocalDate.now();
        Map<UUID, Integer> upcoming = toCountMap(
                sessionRepository.countUpcomingByPatient(orgId, today, today.plusDays(MAX_WINDOW_DAYS)));

        // Members assigned — active therapist-patient links.
        Map<UUID, Integer> membersAssigned = toCountMap(therapistPatientRepository.countActiveByPatientIds(patientIds));

        // Activities assigned, grouped via assignment -> patient.
        Map<UUID, Integer> activitiesAssigned = toCountMap(activityAssignmentRepository.countByPatient(orgId));

        // Checklist-filled — sessions in the window whose per-session feedback checklist was
        // actually engaged with, per patient.
        Map<UUID, Integer> checklistFilled = toCountMap(sessionRepository.countChecklistFilledByPatient(orgId, from, to));

        // LT goals — goal count per patient, resolved via their IEP plans.
        Map<UUID, Integer> ltGoals = toCountMap(goalRepository.countByPatient(orgId));

        // Payment status — most recently created subscription per patient.
        Map<UUID, String> paymentStatus = new HashMap<>();
        for (Object[] row : subscriptionRepository.findLatestPaymentStatusByPatient(orgId, patientIds)) {
            paymentStatus.put((UUID) row[0], row[1] == null ? null : ((Enum<?>) row[1]).name());
        }

        return patients.stream()
                .map(p -> new CaseSummaryResponse(
                        p.getId(),
                        p.getFirstName() + " " + p.getLastName(),
                        attended.getOrDefault(p.getId(), 0),
                        upcoming.getOrDefault(p.getId(), 0),
                        cancelled.getOrDefault(p.getId(), 0),
                        membersAssigned.getOrDefault(p.getId(), 0),
                        activitiesAssigned.getOrDefault(p.getId(), 0),
                        checklistFilled.getOrDefault(p.getId(), 0),
                        ltGoals.getOrDefault(p.getId(), 0),
                        paymentStatus.get(p.getId())))
                .toList();
    }

    /**
     * The Cases tab's multi-case trend chart, for every active case in one batched pass — the
     * same buckets {@link #patientProgress} returns for each, minus the per-request cost of one
     * HTTP call and six queries per case (the tab used to fire one request per active case at once).
     * The work is a fixed handful of queries regardless of how many cases there are.
     */
    @Cacheable(cacheNames = CacheConfig.ANALYTICS_TRENDS, key = "#orgId + '|' + #granularity + '|' + #from + '|' + #to + '|' + #domainFilter", sync = true)
    public List<CaseTrendResponse> casesTrends(UUID orgId, Granularity granularity,
                                               LocalDate from, LocalDate to, String domainFilter) {
        validateWindow(from, to);

        List<Patient> patients = patientRepository.findByOrgId(orgId).stream()
                .filter(Patient::isActive)
                .toList();
        if (patients.isEmpty()) return List.of();
        List<UUID> patientIds = patients.stream().map(Patient::getId).toList();

        List<IEPPlan> plans = planRepository.findByOrgIdAndPatientIdIn(orgId, patientIds);
        Map<UUID, UUID> patientByPlan = plans.stream()
                .collect(Collectors.toMap(IEPPlan::getId, IEPPlan::getPatientId, (a, b) -> a));
        List<IEPGoal> allGoals = plans.isEmpty() ? List.of()
                : goalRepository.findByPlanIdIn(new ArrayList<>(patientByPlan.keySet()));

        Map<UUID, List<IEPGoal>> goalsByPatient = new HashMap<>();
        Map<UUID, UUID> patientByGoal = new HashMap<>();
        for (IEPGoal g : allGoals) {
            UUID patientId = patientByPlan.get(g.getPlanId());
            if (patientId == null) continue;
            goalsByPatient.computeIfAbsent(patientId, k -> new ArrayList<>()).add(g);
            patientByGoal.put(g.getId(), patientId);
        }

        // Trial progress for the whole org in the window (one indexed query), dealt out per patient
        // through their goals — avoids an IN list of every goal id in the org.
        Map<UUID, List<IEPGoalProgress>> progressByPatient = new HashMap<>();
        for (IEPGoalProgress p : progressRepository.findByOrgIdAndSessionDateBetween(orgId, from, to)) {
            UUID patientId = patientByGoal.get(p.getGoalId());
            if (patientId != null) progressByPatient.computeIfAbsent(patientId, k -> new ArrayList<>()).add(p);
        }

        Map<UUID, List<TherapySession>> sessionsByPatient = new HashMap<>();
        for (TherapySession s : sessionRepository
                .findByOrgIdAndPatientIdInAndSessionDateBetweenOrderBySessionDateAscStartTimeAsc(orgId, patientIds, from, to)) {
            sessionsByPatient.computeIfAbsent(s.getPatientId(), k -> new ArrayList<>()).add(s);
        }

        Map<UUID, List<ReviewMeeting>> meetingsByPatient = new HashMap<>();
        for (ReviewMeeting m : reviewMeetingRepository.findInRange(orgId, from, to)) {
            if (m.getPatientId() != null) meetingsByPatient.computeIfAbsent(m.getPatientId(), k -> new ArrayList<>()).add(m);
        }

        List<CaseTrendResponse> out = new ArrayList<>(patients.size());
        for (Patient p : patients) {
            Inputs inputs = new Inputs(
                    sessionsByPatient.getOrDefault(p.getId(), List.of()),
                    progressByPatient.getOrDefault(p.getId(), List.of()),
                    goalsByPatient.getOrDefault(p.getId(), List.of()),
                    meetingsByPatient.getOrDefault(p.getId(), List.of()));
            TimeSeriesResponse series = assemble(SubjectType.PATIENT, p.getId(),
                    fullName(p.getFirstName(), p.getLastName()), granularity, from, to, inputs, domainFilter);
            out.add(new CaseTrendResponse(p.getId(), series.buckets()));
        }
        return out;
    }

    private static Map<UUID, Integer> toCountMap(List<Object[]> rows) {
        Map<UUID, Integer> out = new HashMap<>();
        for (Object[] row : rows) {
            if (row[0] != null) out.put((UUID) row[0], ((Long) row[1]).intValue());
        }
        return out;
    }

    @Cacheable(cacheNames = CacheConfig.ANALYTICS_MEMBERS, key = "#orgId + '|' + #from + '|' + #to", sync = true)
    public List<MemberSummaryResponse> members(UUID orgId, LocalDate from, LocalDate to) {
        validateWindow(from, to);

        List<User> staff = userRepository.findByOrgIdAndRoleIn(orgId, List.of(Role.THERAPIST));
        if (staff.isEmpty()) return List.of();
        List<UUID> staffIds = staff.stream().map(User::getId).toList();

        // Cases assigned — active therapist-patient links, current standing count (not windowed).
        Map<UUID, Integer> casesAssigned = new HashMap<>();
        for (Object[] row : therapistPatientRepository.countCasesByTherapistIds(staffIds)) {
            casesAssigned.put((UUID) row[0], ((Long) row[1]).intValue());
        }

        // Every figure below is a SQL GROUP BY count — this endpoint used to load whole tables
        // (all activities, all assignments, the window's sessions, all IEP plans) into memory
        // just to tally them, which is what was exhausting the 512MB instance.

        // Activities created — authored by this member, standing count like casesAssigned above.
        Map<UUID, Integer> activitiesCreated = toCountMap(activityRepository.countCreatedByAuthor(orgId));

        Instant windowStart = from.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant windowEnd = to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();

        // Activities assigned — by this member to a patient, in the window.
        Map<UUID, Integer> activitiesAssigned = toCountMap(
                activityAssignmentRepository.countAssignedByAssigner(orgId, windowStart, windowEnd));

        // Sessions cancelled — this member was the assigned therapist, in the window.
        Map<UUID, Integer> sessionsCancelled = toCountMap(
                sessionRepository.countCancelledByTherapist(orgId, from, to));

        // IEP plans — this member is the therapist of record, plan created in the window. IEPPlan
        // has no createdBy field, so therapistId is the closest honest proxy for "IEP Created".
        Map<UUID, Integer> iepPlans = toCountMap(planRepository.countCreatedByTherapist(orgId, windowStart, windowEnd));

        return staff.stream()
                .map(u -> new MemberSummaryResponse(
                        u.getId(),
                        fullName(u.getFirstName(), u.getLastName()),
                        u.getRole().name(),
                        casesAssigned.getOrDefault(u.getId(), 0),
                        activitiesCreated.getOrDefault(u.getId(), 0),
                        activitiesAssigned.getOrDefault(u.getId(), 0),
                        sessionsCancelled.getOrDefault(u.getId(), 0),
                        iepPlans.getOrDefault(u.getId(), 0)))
                .toList();
    }

    /**
     * The Schedule tab's session log — every filter is optional and narrows the same window
     * the KPI strip is computed from, so the numbers above the table always match its rows.
     */
    @Cacheable(cacheNames = CacheConfig.ANALYTICS_SCHEDULE, key = "#orgId + '|' + #from + '|' + #to + '|' + #patientId + '|' + #therapistId + '|' + #programId", sync = true)
    public ScheduleResponse schedule(UUID orgId, LocalDate from, LocalDate to,
                                      UUID patientId, UUID therapistId, UUID programId) {
        validateWindow(from, to);

        List<TherapySession> sessions = fetchScheduleSessions(orgId, from, to, patientId, therapistId, programId);
        if (sessions.isEmpty()) return emptySchedule();

        Set<UUID> enrollmentIds = sessions.stream().map(TherapySession::getEnrollmentId).collect(Collectors.toSet());
        Map<UUID, Enrollment> enrollmentMap = enrollmentRepository.findAllById(enrollmentIds).stream()
                .collect(Collectors.toMap(Enrollment::getId, e -> e));
        Set<UUID> subscriptionIds = enrollmentMap.values().stream().map(Enrollment::getSubscriptionId).collect(Collectors.toSet());
        Map<UUID, Subscription> subscriptionMap = subscriptionRepository.findAllById(subscriptionIds).stream()
                .collect(Collectors.toMap(Subscription::getId, s -> s));

        // Program isn't on the session itself — it's resolved via enrollment -> subscription.
        Map<UUID, UUID> programIdBySession = new HashMap<>();
        for (TherapySession s : sessions) {
            Enrollment enr = enrollmentMap.get(s.getEnrollmentId());
            Subscription sub = enr != null ? subscriptionMap.get(enr.getSubscriptionId()) : null;
            if (sub != null) programIdBySession.put(s.getId(), sub.getProgramId());
        }

        Set<UUID> patientIds = sessions.stream().map(TherapySession::getPatientId).collect(Collectors.toSet());
        Set<UUID> therapistIds = sessions.stream().map(TherapySession::getTherapistId).collect(Collectors.toSet());
        Set<UUID> programIds = programIdBySession.values().stream().filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, Patient> patientMap = patientRepository.findAllById(patientIds).stream()
                .collect(Collectors.toMap(Patient::getId, p -> p));
        Map<UUID, User> therapistMap = userRepository.findAllById(therapistIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u));
        Map<UUID, Program> programMap = programRepository.findAllById(programIds).stream()
                .collect(Collectors.toMap(Program::getId, p -> p));

        int completed = 0, noShow = 0, cancelled = 0, rescheduled = 0;
        List<Long> durations = new ArrayList<>();
        List<ScheduleResponse.Entry> entries = new ArrayList<>();

        for (TherapySession s : sessions) {
            switch (s.getStatus()) {
                case COMPLETED -> completed++;
                case NO_SHOW -> noShow++;
                case CANCELLED, CANCELLATION_REQUESTED -> cancelled++;
                default -> { }
            }
            if (s.getRescheduleCount() > 0) rescheduled++;

            long durationMinutes = java.time.Duration.between(s.getStartTime(), s.getEndTime()).toMinutes();
            // Total/avg duration are actual therapy time delivered — only completed sessions
            // happened, so only they count toward it (a session's own log row still shows its
            // planned length regardless of status, via durationMinutes below).
            if (s.getStatus() == TherapySessionStatus.COMPLETED) {
                durations.add(durationMinutes);
            }

            Patient patient = patientMap.get(s.getPatientId());
            User therapist = therapistMap.get(s.getTherapistId());
            UUID resolvedProgramId = programIdBySession.get(s.getId());
            Program program = resolvedProgramId != null ? programMap.get(resolvedProgramId) : null;
            Enrollment enr = enrollmentMap.get(s.getEnrollmentId());
            Subscription sub = enr != null ? subscriptionMap.get(enr.getSubscriptionId()) : null;

            entries.add(new ScheduleResponse.Entry(
                    s.getId(),
                    s.getSessionDate(),
                    s.getStartTime().toString(),
                    (int) durationMinutes,
                    program != null ? program.getName() : "Unknown Program",
                    patient != null ? fullName(patient.getFirstName(), patient.getLastName()) : "",
                    therapist != null ? fullName(therapist.getFirstName(), therapist.getLastName()) : "",
                    s.getStatus().name(),
                    sub != null ? sub.getPerSessionCost() : null));
        }

        int total = sessions.size();
        int finalised = completed + noShow + cancelled;
        int totalDuration = (int) durations.stream().mapToLong(Long::longValue).sum();
        Integer avgDuration = durations.isEmpty() ? null
                : (int) Math.round(durations.stream().mapToLong(Long::longValue).average().orElse(0));

        return new ScheduleResponse(
                total,
                pct(cancelled, finalised),
                pct(rescheduled, total),
                pct(completed, finalised),
                totalDuration,
                avgDuration,
                entries);
    }

    /**
     * The sessions the Schedule tab's filters select, narrowed in SQL by the most selective filter
     * given (program, else patient, else therapist) so a one-child or one-therapist view no longer
     * loads every session in the org for the window and filters in Java. Any other filters given
     * are then applied to that already-small set.
     */
    private List<TherapySession> fetchScheduleSessions(UUID orgId, LocalDate from, LocalDate to,
                                                       UUID patientId, UUID therapistId, UUID programId) {
        List<TherapySession> sessions;
        if (programId != null) {
            List<UUID> enrollmentIds = enrollmentRepository.findIdsByProgram(orgId, programId);
            if (enrollmentIds.isEmpty()) return List.of();
            sessions = sessionRepository.findByOrgIdAndEnrollmentIdInBetween(orgId, enrollmentIds, from, to);
        } else if (patientId != null) {
            sessions = sessionRepository.findByOrgIdAndPatientIdBetween(orgId, patientId, from, to);
        } else if (therapistId != null) {
            sessions = sessionRepository.findByOrgIdAndTherapistIdBetween(orgId, therapistId, from, to);
        } else {
            return sessionRepository.findByOrgIdAndSessionDateBetweenOrderBySessionDateAscStartTimeAsc(orgId, from, to);
        }
        if (patientId != null) {
            sessions = sessions.stream().filter(s -> patientId.equals(s.getPatientId())).toList();
        }
        if (therapistId != null) {
            sessions = sessions.stream().filter(s -> therapistId.equals(s.getTherapistId())).toList();
        }
        return sessions;
    }

    private static ScheduleResponse emptySchedule() {
        return new ScheduleResponse(0, null, null, null, 0, null, List.of());
    }

    private List<EngagementOverviewResponse.NameCount> skillsBreakdown(UUID orgId) {
        List<Object[]> rows = activitySkillRepository.countBySkill(orgId);
        if (rows.isEmpty()) return List.of();
        Map<UUID, String> skillNames = skillRepository.findByOrgIdAndIsActiveTrueOrderByNameAsc(orgId).stream()
                .collect(Collectors.toMap(Skill::getId, Skill::getName));
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Object[] row : rows) {
            String name = skillNames.get((UUID) row[0]);
            if (name == null) continue;
            counts.merge(name, ((Long) row[1]).intValue(), Integer::sum);
        }
        return counts.entrySet().stream()
                .map(e -> new EngagementOverviewResponse.NameCount(e.getKey(), e.getValue()))
                .sorted(Comparator.comparingInt(EngagementOverviewResponse.NameCount::count).reversed())
                .toList();
    }

    // ── Public entry points ──────────────────────────────────────────────────

    /** One child's progress: mastery trend, per-domain small multiples, attendance and coverage. */
    public TimeSeriesResponse patientProgress(UUID orgId, UUID patientId, Granularity granularity,
                                              LocalDate from, LocalDate to, String domainFilter) {
        validateWindow(from, to);

        Patient patient = patientRepository.findByIdAndOrgId(patientId, orgId)
                .orElseThrow(() -> new ResourceNotFoundException("Patient not found"));

        List<IEPGoal> goals = goalsForPlans(planRepository.findByOrgIdAndPatientIdOrderByCreatedAtDesc(orgId, patientId));

        Inputs inputs = new Inputs(
                sessionRepository.findByOrgIdAndPatientIdBetween(orgId, patientId, from, to),
                progressForGoals(goals, from, to),
                goals,
                reviewMeetingRepository.findByOrgIdAndPatientIdOrderByMeetingDateAsc(orgId, patientId));

        return assemble(SubjectType.PATIENT, patientId, fullName(patient.getFirstName(), patient.getLastName()),
                granularity, from, to, inputs, domainFilter);
    }

    /** A therapist's whole caseload — their own series plus a row per patient they are assigned to. */
    public CaseloadResponse therapistCaseload(UUID orgId, UUID therapistId, Granularity granularity,
                                              LocalDate from, LocalDate to, String domainFilter) {
        validateWindow(from, to);

        User therapist = userRepository.findById(therapistId)
                .filter(u -> orgId.equals(u.getOrgId()))
                .orElseThrow(() -> new ResourceNotFoundException("Therapist not found"));

        List<IEPPlan>  plans = planRepository.findByOrgIdAndTherapistId(orgId, therapistId);
        List<IEPGoal>  goals = goalsForPlans(plans);

        List<TherapySession> sessions = sessionRepository.findByOrgIdAndTherapistIdBetween(orgId, therapistId, from, to);

        // Not windowed, same as orgSnapshot's — this is a "right now" caseload composition,
        // not a trend over [from, to].
        List<OrgSnapshotResponse.ProgramBreakdown> programBreakdown =
                programBreakdown(enrollmentRepository.findByOrgIdAndTherapistId(orgId, therapistId));

        Inputs inputs = new Inputs(
                sessions,
                progressForGoals(goals, from, to),
                goals,
                reviewMeetingRepository.findByOrgIdAndTherapistIdOrderByMeetingDateAsc(orgId, therapistId));

        TimeSeriesResponse series = assemble(
                SubjectType.THERAPIST, therapistId,
                fullName(therapist.getFirstName(), therapist.getLastName()),
                granularity, from, to, inputs, domainFilter);

        // Per-patient rows. The patient set is everyone the therapist either saw or planned for
        // in the window, so a child with sessions but no IEP still appears.
        Map<UUID, UUID> planToPatient = plans.stream()
                .collect(Collectors.toMap(IEPPlan::getId, IEPPlan::getPatientId, (a, b) -> a));

        List<UUID> patientIds = new ArrayList<>(new java.util.LinkedHashSet<>(
                java.util.stream.Stream.concat(
                        sessions.stream().map(TherapySession::getPatientId),
                        plans.stream().map(IEPPlan::getPatientId)
                ).toList()));

        Map<UUID, String> patientNames = patientRepository.findAllById(patientIds).stream()
                .collect(Collectors.toMap(Patient::getId, p -> fullName(p.getFirstName(), p.getLastName())));

        List<CaseloadResponse.PatientRow> rows = new ArrayList<>();
        for (UUID pid : patientIds) {
            List<IEPGoal> patientGoals = goals.stream()
                    .filter(g -> pid.equals(planToPatient.get(g.getPlanId())))
                    .toList();

            Inputs patientInputs = new Inputs(
                    sessions.stream().filter(s -> pid.equals(s.getPatientId())).toList(),
                    progressForGoals(patientGoals, from, to),
                    patientGoals,
                    List.of());

            TimeSeriesResponse s = assemble(SubjectType.PATIENT, pid,
                    patientNames.getOrDefault(pid, "Unknown"), granularity, from, to, patientInputs, domainFilter);

            rows.add(new CaseloadResponse.PatientRow(
                    pid,
                    patientNames.getOrDefault(pid, "Unknown"),
                    s.totals().masteryPct(),
                    s.totals().masteryDeltaPts(),
                    s.buckets().stream().map(Bucket::masteryPct).toList(),
                    s.totals().sessionsCompleted(),
                    s.totals().sessionsScheduled(),
                    s.totals().sessionsNoShow(),
                    s.totals().coveragePct(),
                    s.totals().goalsTotal(),
                    s.totals().goalsCompleted(),
                    isPlateau(s.totals().masteryDeltaPts(), populatedBuckets(s.buckets()))));
        }

        // Stalled and least-covered patients first — the rows that need attention.
        rows.sort(Comparator
                .comparing(CaseloadResponse.PatientRow::plateau, Comparator.reverseOrder())
                .thenComparing(r -> r.deltaPts() == null ? Double.MAX_VALUE : r.deltaPts()));

        return new CaseloadResponse(therapistId, fullName(therapist.getFirstName(), therapist.getLastName()),
                from, to, series, rows, programBreakdown);
    }

    /** Org-wide rollup. Daily is rejected upstream — day-to-day org churn is noise. */
    public TimeSeriesResponse orgOverview(UUID orgId, Granularity granularity,
                                          LocalDate from, LocalDate to, String domainFilter) {
        validateWindow(from, to);

        String orgName = organisationRepository.findById(orgId)
                .map(Organisation::getName)
                .orElse("Organisation");

        Inputs inputs = new Inputs(
                sessionRepository.findByOrgIdAndSessionDateBetweenOrderBySessionDateAscStartTimeAsc(orgId, from, to),
                progressRepository.findByOrgIdAndSessionDateBetween(orgId, from, to),
                goalRepository.findByOrgId(orgId),
                reviewMeetingRepository.findInRange(orgId, from, to));

        return assemble(SubjectType.ORGANISATION, orgId, orgName, granularity, from, to, inputs, domainFilter);
    }

    // ── Assembly ─────────────────────────────────────────────────────────────

    /** Enrollment id → therapy (program) name, resolved in bulk. Enrollments with no resolvable program are left out. */
    private Map<UUID, String> therapyNamesByEnrollment(Set<UUID> enrollmentIds) {
        if (enrollmentIds.isEmpty()) return Map.of();
        List<Enrollment> enrollments = enrollmentRepository.findAllById(enrollmentIds);
        Map<UUID, UUID> programBySubscription = subscriptionRepository.findAllById(
                        enrollments.stream().map(Enrollment::getSubscriptionId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(Subscription::getId, Subscription::getProgramId));
        Map<UUID, String> names = programRepository.findAllById(new HashSet<>(programBySubscription.values())).stream()
                .collect(Collectors.toMap(Program::getId, Program::getName));
        Map<UUID, String> out = new HashMap<>();
        for (Enrollment e : enrollments) {
            UUID programId = programBySubscription.get(e.getSubscriptionId());
            String name = programId != null ? names.get(programId) : null;
            if (name != null) out.put(e.getId(), name);
        }
        return out;
    }

    /** The raw rows a series is folded from. */
    private record Inputs(List<TherapySession> sessions,
                          List<IEPGoalProgress> progress,
                          List<IEPGoal> goals,
                          List<ReviewMeeting> meetings) {}

    private TimeSeriesResponse assemble(SubjectType type, UUID subjectId, String subjectName,
                                        Granularity g, LocalDate from, LocalDate to,
                                        Inputs in, String domainFilter) {

        // Contiguous, zero-filled bucket spine. A period with no data still gets a slot so the
        // frontend can draw a break rather than joining across the gap.
        List<LocalDate> starts = new ArrayList<>();
        for (LocalDate cur = g.bucketStart(from); !cur.isAfter(to); cur = g.next(cur)) {
            starts.add(cur);
        }
        Map<LocalDate, Integer> indexOf = new HashMap<>();
        for (int i = 0; i < starts.size(); i++) indexOf.put(starts.get(i), i);
        int n = starts.size();

        Map<UUID, IEPGoal> goalsById = in.goals().stream()
                .collect(Collectors.toMap(IEPGoal::getId, Function.identity(), (a, b) -> a));

        List<IEPGoal> scopedGoals = in.goals().stream()
                .filter(goal -> matchesDomain(goal, domainFilter))
                .toList();

        // ── Accumulators ─────────────────────────────────────────────────────
        int[] trialsPassed  = new int[n];
        int[] trialsTotal   = new int[n];
        int[] completed     = new int[n];
        int[] noShow        = new int[n];
        int[] cancelled     = new int[n];
        int[] rescheduled   = new int[n];
        int[] logged        = new int[n];
        int[] scoreCount    = new int[n];
        int[] scoreSum      = new int[n];
        int[] ratingCount   = new int[n];
        int[] ratingSum     = new int[n];
        int[] progressRatingCount = new int[n];
        int[] progressRatingSum   = new int[n];
        int   parentFeedbackCount = 0;

        Map<String, int[]> domainPassed = new LinkedHashMap<>();
        Map<String, int[]> domainTotal  = new LinkedHashMap<>();

        // ── Sessions ─────────────────────────────────────────────────────────
        for (TherapySession s : in.sessions()) {
            Integer i = indexOf.get(g.bucketStart(s.getSessionDate()));
            if (i == null) continue;

            switch (s.getStatus()) {
                case COMPLETED             -> completed[i]++;
                case NO_SHOW               -> noShow[i]++;
                case CANCELLED, CANCELLATION_REQUESTED -> cancelled[i]++;
                case PENDING_RESCHEDULE    -> { /* awaiting action — reported separately */ }
                case SCHEDULED             -> { /* still ahead of us — counted only in scheduled total */ }
            }

            // A move is a fact about the session, whatever state it ended in.
            if (s.getRescheduleCount() > 0) rescheduled[i]++;

            if (s.getStatus() == TherapySessionStatus.COMPLETED && hasTherapistInput(s)) logged[i]++;

            if (s.getPerformanceScore() != null) {
                scoreCount[i]++;
                scoreSum[i] += s.getPerformanceScore();
            }
        }

        // ── IEP trial progress ───────────────────────────────────────────────
        for (IEPGoalProgress p : in.progress()) {
            if (p.getTrialsTotal() == null || p.getTrialsTotal() <= 0) continue;

            IEPGoal goal = goalsById.get(p.getGoalId());
            if (!matchesDomain(goal, domainFilter)) continue;

            Integer i = indexOf.get(g.bucketStart(p.getSessionDate()));
            if (i == null) continue;

            int passed = p.getTrialsPassed() == null ? 0 : Math.min(p.getTrialsPassed(), p.getTrialsTotal());
            trialsPassed[i] += passed;
            trialsTotal[i]  += p.getTrialsTotal();

            if (goal != null && goal.getDomain() != null) {
                String d = goal.domainKey();
                domainPassed.computeIfAbsent(d, k -> new int[n])[i] += passed;
                domainTotal.computeIfAbsent(d, k -> new int[n])[i]  += p.getTrialsTotal();
            }
        }

        // ── Parent ratings from review meetings ──────────────────────────────
        // communicationRating is the successor to the old single-axis parentRating —
        // see 063-review-meeting-rating-axes.sql. Historical rows were backfilled, so
        // this reads correctly across the whole series, not just post-migration data.
        for (ReviewMeeting m : in.meetings()) {
            if (m.getMeetingDate().isBefore(from) || m.getMeetingDate().isAfter(to)) continue;
            if (m.getCommunicationRating() == null && m.getProgressRatingPct() == null) continue;

            Integer i = indexOf.get(g.bucketStart(m.getMeetingDate()));
            if (i == null) continue;

            if (m.getCommunicationRating() != null) {
                ratingCount[i]++;
                ratingSum[i] += m.getCommunicationRating();
            }
            if (m.getProgressRatingPct() != null) {
                progressRatingCount[i]++;
                progressRatingSum[i] += m.getProgressRatingPct();
            }
            parentFeedbackCount++;
        }

        // ── Buckets ──────────────────────────────────────────────────────────
        List<Bucket> buckets = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            buckets.add(new Bucket(
                    starts.get(i),
                    g.label(starts.get(i)),
                    pct(trialsPassed[i], trialsTotal[i]),
                    trialsPassed[i],
                    trialsTotal[i],
                    completed[i],
                    noShow[i],
                    cancelled[i],
                    rescheduled[i],
                    logged[i],
                    mean(scoreSum[i], scoreCount[i]),
                    mean(ratingSum[i], ratingCount[i]),
                    mean(progressRatingSum[i], progressRatingCount[i])));
        }

        // ── Per-domain series ────────────────────────────────────────────────
        List<DomainSeries> domains = new ArrayList<>();
        for (String d : domainPassed.keySet()) {
            int[] dp = domainPassed.get(d);
            int[] dt = domainTotal.get(d);

            List<Double> series = new ArrayList<>(n);
            for (int i = 0; i < n; i++) series.add(pct(dp[i], dt[i]));

            Double delta   = deltaAcross(series);
            int    totalDt = java.util.Arrays.stream(dt).sum();
            int    passDp  = java.util.Arrays.stream(dp).sum();

            domains.add(new DomainSeries(
                    d,
                    series,
                    pct(passDp, totalDt),
                    delta,
                    totalDt,
                    isPlateau(delta, (int) series.stream().filter(java.util.Objects::nonNull).count())));
        }
        domains.sort(Comparator.comparing(DomainSeries::domain));

        // ── Totals ───────────────────────────────────────────────────────────
        int sumPassed    = java.util.Arrays.stream(trialsPassed).sum();
        int sumTotal     = java.util.Arrays.stream(trialsTotal).sum();
        int sumCompleted = java.util.Arrays.stream(completed).sum();
        int sumNoShow    = java.util.Arrays.stream(noShow).sum();
        int sumCancelled = java.util.Arrays.stream(cancelled).sum();
        int sumLogged    = java.util.Arrays.stream(logged).sum();

        int goalsTotal     = scopedGoals.size();
        int goalsCompleted = (int) scopedGoals.stream()
                .filter(goal -> goal.getStatus() == IEPGoalStatus.COMPLETED)
                .count();

        Totals totals = new Totals(
                pct(sumPassed, sumTotal),
                deltaAcross(buckets.stream().map(Bucket::masteryPct).toList()),
                sumPassed,
                sumTotal,
                in.sessions().size(),
                sumCompleted,
                sumNoShow,
                sumCancelled,
                sumLogged,
                pct(sumLogged, sumCompleted),
                goalsTotal,
                goalsCompleted,
                mean(java.util.Arrays.stream(scoreSum).sum(), java.util.Arrays.stream(scoreCount).sum()),
                mean(java.util.Arrays.stream(ratingSum).sum(), java.util.Arrays.stream(ratingCount).sum()),
                mean(java.util.Arrays.stream(progressRatingSum).sum(), java.util.Arrays.stream(progressRatingCount).sum()),
                parentFeedbackCount);

        // Raw per-session scores, in the order they were delivered.
        Map<UUID, String> therapyByEnrollment = therapyNamesByEnrollment(
                in.sessions().stream().map(TherapySession::getEnrollmentId).filter(java.util.Objects::nonNull).collect(Collectors.toSet()));
        List<TimeSeriesResponse.SessionPoint> sessionPoints = in.sessions().stream()
                .filter(x -> x.getPerformanceScore() != null)
                .sorted(Comparator.comparing(TherapySession::getSessionDate)
                        .thenComparing(TherapySession::getSessionNumber))
                .map(x -> new TimeSeriesResponse.SessionPoint(
                        x.getId(), x.getSessionDate(), x.getSessionNumber(),
                        x.getPerformanceScore(), x.isAdHoc(), therapyByEnrollment.get(x.getEnrollmentId())))
                .toList();

        int sessionsMoved   = (int) in.sessions().stream().filter(x -> x.getRescheduleCount() > 0).count();
        int totalMoves      = in.sessions().stream().mapToInt(TherapySession::getRescheduleCount).sum();
        int parentRequested = (int) in.sessions().stream().filter(TherapySession::isParentRescheduleRequested).count();
        int awaitingAction  = (int) in.sessions().stream()
                .filter(x -> x.getStatus() == TherapySessionStatus.PENDING_RESCHEDULE).count();
        // Moves the clinic made off its own bat — the family never asked.
        int clinicInitiated = (int) in.sessions().stream()
                .filter(x -> x.getRescheduleCount() > 0 && !x.isParentRescheduleRequested()).count();

        TimeSeriesResponse.RescheduleStats reschedules = new TimeSeriesResponse.RescheduleStats(
                sessionsMoved, totalMoves, parentRequested, clinicInitiated, awaitingAction);

        return new TimeSeriesResponse(type, subjectId, subjectName, g, from, to,
                buckets, domains, sessionPoints, reschedules, totals);
    }

    // ── Helpers ──────────────────────────────────────────────────────────────

    private void validateWindow(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Both 'from' and 'to' are required");
        }
        if (to.isBefore(from)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "'to' must not be before 'from'");
        }
        if (java.time.temporal.ChronoUnit.DAYS.between(from, to) > MAX_WINDOW_DAYS) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "Window too wide — request at most " + MAX_WINDOW_DAYS + " days");
        }
    }

    private List<IEPGoal> goalsForPlans(List<IEPPlan> plans) {
        if (plans.isEmpty()) return List.of();
        return goalRepository.findByPlanIdIn(plans.stream().map(IEPPlan::getId).toList());
    }

    private List<IEPGoalProgress> progressForGoals(List<IEPGoal> goals, LocalDate from, LocalDate to) {
        if (goals.isEmpty()) return List.of();
        return progressRepository.findByGoalIdInAndSessionDateBetween(
                goals.stream().map(IEPGoal::getId).toList(), from, to);
    }

    private static boolean matchesDomain(IEPGoal goal, String domainFilter) {
        if (domainFilter == null || domainFilter.isBlank()) return true;
        return goal != null && goal.getDomain() != null
                && goal.domainKey().equalsIgnoreCase(domainFilter.trim());
    }

    /** A completed session counts as "logged" once the therapist has written anything into it. */
    private static boolean hasTherapistInput(TherapySession s) {
        return notBlank(s.getNotes())
                || notBlank(s.getProgressReport())
                || notBlank(s.getFeedback())
                || s.getPerformanceScore() != null;
    }

    private static boolean notBlank(String v) { return v != null && !v.isBlank(); }

    private static String fullName(String first, String last) {
        return ((first == null ? "" : first) + " " + (last == null ? "" : last)).trim();
    }

    /**
     * Ratio of sums as a percentage, to one decimal. Null when the denominator is zero —
     * "nothing was logged" must never serialise as 0%, which would read as a total regression.
     */
    private static Double pct(int numerator, int denominator) {
        if (denominator <= 0) return null;
        return Math.round((double) numerator / denominator * 1000.0) / 10.0;
    }

    private static Double mean(int sum, int count) {
        if (count <= 0) return null;
        return Math.round((double) sum / count * 10.0) / 10.0;
    }

    /** Movement from the first populated period to the last. Null unless both ends have data. */
    private static Double deltaAcross(List<Double> series) {
        Double first = null, last = null;
        for (Double v : series) {
            if (v == null) continue;
            if (first == null) first = v;
            last = v;
        }
        if (first == null || last == null || first.equals(last)) return first == null ? null : 0.0;
        return Math.round((last - first) * 10.0) / 10.0;
    }

    private static int populatedBuckets(List<Bucket> buckets) {
        return (int) buckets.stream().filter(b -> b.masteryPct() != null).count();
    }

    /** Flat despite having enough periods to judge — the signal a review meeting should open with. */
    private static boolean isPlateau(Double deltaPts, int populated) {
        return deltaPts != null
                && populated >= DomainSeries.PLATEAU_MIN_BUCKETS
                && Math.abs(deltaPts) < DomainSeries.PLATEAU_THRESHOLD_PTS;
    }

    /** Present so callers can resolve an optional therapist without a second repository. */
    public Optional<User> findStaff(UUID orgId, UUID userId) {
        return userRepository.findById(userId).filter(u -> orgId.equals(u.getOrgId()));
    }
}
