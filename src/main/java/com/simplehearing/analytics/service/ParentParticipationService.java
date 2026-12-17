package com.simplehearing.analytics.service;

import com.simplehearing.analytics.dto.ParentParticipationResponse;
import com.simplehearing.analytics.dto.ParentParticipationResponse.Row;
import com.simplehearing.analytics.dto.ParentParticipationResponse.Totals;
import com.simplehearing.common.exception.ApiException;
import com.simplehearing.patient.entity.PatientParent;
import com.simplehearing.patient.repository.PatientParentRepository;
import com.simplehearing.user.entity.User;
import com.simplehearing.user.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.BiConsumer;

@Service
public class ParentParticipationService {

    private static final int MAX_WINDOW_DAYS = 366;

    @PersistenceContext
    private EntityManager em;

    private final PatientParentRepository patientParentRepository;
    private final UserRepository userRepository;

    public ParentParticipationService(PatientParentRepository patientParentRepository,
                                      UserRepository userRepository) {
        this.patientParentRepository = patientParentRepository;
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public ParentParticipationResponse get(UUID orgId, LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Both 'from' and 'to' are required");
        }
        if (to.isBefore(from)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "'to' must not be before 'from'");
        }
        if (ChronoUnit.DAYS.between(from, to) > MAX_WINDOW_DAYS) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Window must not exceed " + MAX_WINDOW_DAYS + " days");
        }
        Instant start = from.atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant end = to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant();

        @SuppressWarnings("unchecked")
        List<Object[]> patients = em.createQuery(
                "SELECT p.id, p.firstName, p.lastName FROM Patient p "
                + "WHERE p.orgId = :org AND p.isActive = true "
                + "AND p.stage <> com.simplehearing.patient.enums.PatientStage.DISCHARGED "
                + "ORDER BY p.firstName, p.lastName")
                .setParameter("org", orgId).getResultList();

        Map<UUID, Integer> assigned = new HashMap<>(), completed = new HashMap<>(),
                logs = new HashMap<>(), media = new HashMap<>(), feedback = new HashMap<>(),
                concerns = new HashMap<>(), reviews = new HashMap<>();
        Map<UUID, Instant> last = new HashMap<>();

        collect(em.createQuery(
                "SELECT aa.patientId, COUNT(aa) FROM ActivityAssignment aa WHERE aa.orgId = :org "
                + "AND aa.createdAt >= :s AND aa.createdAt < :e "
                + "AND aa.status <> com.simplehearing.activity.enums.AssignmentStatus.DISCONTINUED "
                + "GROUP BY aa.patientId")
                .setParameter("org", orgId).setParameter("s", start).setParameter("e", end).getResultList(),
                (id, n) -> assigned.put(id, n));

        collect(em.createQuery(
                "SELECT aa.patientId, COUNT(aa) FROM ActivityAssignment aa WHERE aa.orgId = :org "
                + "AND aa.updatedAt >= :s AND aa.updatedAt < :e "
                + "AND aa.status = com.simplehearing.activity.enums.AssignmentStatus.COMPLETED "
                + "GROUP BY aa.patientId")
                .setParameter("org", orgId).setParameter("s", start).setParameter("e", end).getResultList(),
                (id, n) -> completed.put(id, n));

        // Attempts logged by one of the child's own parents (therapists can log too — not counted)
        collectWithLast(em.createQuery(
                "SELECT aa.patientId, COUNT(l), MAX(l.createdAt) FROM ActivityAttemptLog l, ActivityAssignment aa "
                + "WHERE aa.id = l.assignmentId AND l.orgId = :org "
                + "AND l.attemptDate >= :from AND l.attemptDate <= :to "
                + "AND l.loggedBy IN (SELECT pp.id.parentId FROM PatientParent pp WHERE pp.id.patientId = aa.patientId) "
                + "GROUP BY aa.patientId")
                .setParameter("org", orgId).setParameter("from", from).setParameter("to", to).getResultList(),
                logs, last);

        collectWithLast(em.createQuery(
                "SELECT m.patientId, COUNT(m), MAX(m.createdAt) FROM SharedMedia m WHERE m.orgId = :org "
                + "AND m.direction = com.simplehearing.sharedmedia.enums.SharedMediaDirection.PARENT_TO_CLINIC "
                + "AND m.createdAt >= :s AND m.createdAt < :e GROUP BY m.patientId")
                .setParameter("org", orgId).setParameter("s", start).setParameter("e", end).getResultList(),
                media, last);

        collectWithLast(em.createQuery(
                "SELECT f.patientId, COUNT(f), MAX(f.createdAt) FROM ParentSessionFeedback f WHERE f.orgId = :org "
                + "AND f.createdAt >= :s AND f.createdAt < :e GROUP BY f.patientId")
                .setParameter("org", orgId).setParameter("s", start).setParameter("e", end).getResultList(),
                feedback, last);

        // Concerns raised by one of the child's own parents
        collectWithLast(em.createQuery(
                "SELECT c.patientId, COUNT(c), MAX(c.raisedAt) FROM EnrollmentConcern c WHERE c.orgId = :org "
                + "AND c.raisedAt >= :s AND c.raisedAt < :e "
                + "AND c.raisedBy IN (SELECT pp.id.parentId FROM PatientParent pp WHERE pp.id.patientId = c.patientId) "
                + "GROUP BY c.patientId")
                .setParameter("org", orgId).setParameter("s", start).setParameter("e", end).getResultList(),
                concerns, last);

        // Review meetings where a parent submitted feedback
        collectWithLast(em.createQuery(
                "SELECT r.patientId, COUNT(r), MAX(r.parentFeedbackAt) FROM ReviewMeeting r WHERE r.orgId = :org "
                + "AND r.parentFeedbackAt >= :s AND r.parentFeedbackAt < :e GROUP BY r.patientId")
                .setParameter("org", orgId).setParameter("s", start).setParameter("e", end).getResultList(),
                reviews, last);

        List<UUID> ids = patients.stream().map(r -> (UUID) r[0]).toList();
        Map<UUID, List<UUID>> parentIdsByPatient = new HashMap<>();
        Map<UUID, String> parentNames = new HashMap<>();
        if (!ids.isEmpty()) {
            for (PatientParent pp : patientParentRepository.findById_PatientIdIn(ids)) {
                parentIdsByPatient.computeIfAbsent(pp.getId().getPatientId(), k -> new ArrayList<>())
                        .add(pp.getId().getParentId());
            }
            Set<UUID> allParents = new HashSet<>();
            parentIdsByPatient.values().forEach(allParents::addAll);
            for (User u : userRepository.findAllById(allParents)) {
                parentNames.put(u.getId(), (u.getFirstName() + " " + u.getLastName()).trim());
            }
        }

        List<Row> rows = new ArrayList<>();
        int withActivity = 0, tAssigned = 0, tCompleted = 0, tLogs = 0, tMedia = 0, tFeedback = 0, tConcerns = 0, tReviews = 0;
        for (Object[] p : patients) {
            UUID id = (UUID) p[0];
            int a = assigned.getOrDefault(id, 0), c = completed.getOrDefault(id, 0),
                    l = logs.getOrDefault(id, 0), m = media.getOrDefault(id, 0), f = feedback.getOrDefault(id, 0),
                    k = concerns.getOrDefault(id, 0), rv = reviews.getOrDefault(id, 0);
            // Only parents who actually took part appear in the report
            if (l + m + f + k + rv == 0) continue;
            List<String> names = parentIdsByPatient.getOrDefault(id, List.of()).stream()
                    .map(parentNames::get).filter(Objects::nonNull).sorted().toList();
            rows.add(new Row(id, ((String) p[1] + " " + (p[2] == null ? "" : p[2])).trim(), names,
                    a, c, l, m, f, k, rv, last.get(id)));
            withActivity++;
            tAssigned += a; tCompleted += c; tLogs += l; tMedia += m; tFeedback += f; tConcerns += k; tReviews += rv;
        }
        return new ParentParticipationResponse(
                new Totals(patients.size(), withActivity, tAssigned, tCompleted, tLogs, tMedia, tFeedback, tConcerns, tReviews), rows);
    }

    private static void collect(List<?> result, BiConsumer<UUID, Integer> sink) {
        for (Object o : result) {
            Object[] r = (Object[]) o;
            sink.accept((UUID) r[0], ((Long) r[1]).intValue());
        }
    }

    private static void collectWithLast(List<?> result, Map<UUID, Integer> counts, Map<UUID, Instant> last) {
        for (Object o : result) {
            Object[] r = (Object[]) o;
            UUID id = (UUID) r[0];
            counts.put(id, ((Long) r[1]).intValue());
            if (r[2] != null) last.merge(id, (Instant) r[2], (x, y) -> x.isAfter(y) ? x : y);
        }
    }
}
