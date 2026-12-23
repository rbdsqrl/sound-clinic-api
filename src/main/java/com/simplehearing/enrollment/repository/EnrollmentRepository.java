package com.simplehearing.enrollment.repository;

import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;
import com.simplehearing.enrollment.entity.Enrollment;
import com.simplehearing.enrollment.enums.EnrollmentStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface EnrollmentRepository extends JpaRepository<Enrollment, UUID> {

    /** All enrollments for a patient within the org, newest first */
    List<Enrollment> findByOrgIdAndPatientIdOrderByCreatedAtDesc(UUID orgId, UUID patientId);

    /** A patient's enrollments currently under a given therapist, in a given status — the
     *  reassignment cascade's scope for one case. */
    List<Enrollment> findByOrgIdAndPatientIdAndTherapistIdAndStatus(
            UUID orgId, UUID patientId, UUID therapistId, EnrollmentStatus status);

    /** All active enrollments for a therapist within the org */
    List<Enrollment> findByOrgIdAndTherapistId(UUID orgId, UUID therapistId);

    /** Every enrollment in the org — used for org-wide rollups (duration, program breakdown). */
    List<Enrollment> findByOrgId(UUID orgId);

    /** The patient's current, still-open discharge episode — every enrollment not yet claimed by a past discharge. */
    List<Enrollment> findByOrgIdAndPatientIdAndDischargedInRecordIdIsNull(UUID orgId, UUID patientId);

    /** Every enrollment closed by a specific discharge episode — for building/re-reading its report. */
    List<Enrollment> findByDischargedInRecordId(UUID dischargeRecordId);

    /** Every enrollment tied to a subscription — normally one, but not assumed. Used by
     *  EnrollmentPaymentActivationService to flip awaitingPayment once payment clears. */
    List<Enrollment> findBySubscriptionId(UUID subscriptionId);

    void deleteByPatientId(UUID patientId);

    /** (startDate, endDate) of enrollments that have ended — all the average-duration figure needs. */
    @Query("SELECT e.startDate, e.endDate FROM Enrollment e WHERE e.orgId = :orgId AND e.endDate IS NOT NULL")
    List<Object[]> findEndedSpans(@Param("orgId") UUID orgId);

    /** (programName, distinct patients, enrollments) across the org, resolved through subscription -> program. */
    @Query("SELECT p.name, COUNT(DISTINCT e.patientId), COUNT(e) FROM Enrollment e, Subscription s, Program p "
         + "WHERE e.orgId = :orgId AND s.id = e.subscriptionId AND p.id = s.programId GROUP BY p.name")
    List<Object[]> countByProgramName(@Param("orgId") UUID orgId);

    /** (distinct patients, enrollments) whose subscription or program can't be resolved. */
    @Query("SELECT COUNT(DISTINCT e.patientId), COUNT(e) FROM Enrollment e WHERE e.orgId = :orgId "
         + "AND NOT EXISTS (SELECT 1 FROM Subscription s, Program p WHERE s.id = e.subscriptionId AND p.id = s.programId)")
    List<Object[]> countWithoutProgram(@Param("orgId") UUID orgId);

    /** Ids of enrollments running a given program (via their subscription). */
    @Query("SELECT e.id FROM Enrollment e, Subscription s WHERE e.orgId = :orgId AND s.id = e.subscriptionId AND s.programId = :programId")
    List<UUID> findIdsByProgram(@Param("orgId") UUID orgId, @Param("programId") UUID programId);

    /** Programs an admin has marked Needs Renewal (status Renewal Due) — the only ones reminders go out for — that are
     *  still running (or just finished) and end on or before the cut-off (3 days from today). */
    @Query("SELECT e FROM Enrollment e WHERE e.status IN (com.simplehearing.enrollment.enums.EnrollmentStatus.ACTIVE, "
         + "com.simplehearing.enrollment.enums.EnrollmentStatus.COMPLETED) "
         + "AND e.programStatus = com.simplehearing.enrollment.enums.ProgramStatus.RENEWAL_DUE "
         + "AND e.dischargedInRecordId IS NULL AND e.endDate IS NOT NULL AND e.endDate <= :cutoff")
    List<Enrollment> findDueForRenewalReminder(@Param("cutoff") java.time.LocalDate cutoff);

    /** Running programs in their last days that no admin has decided on yet — the Renewals task list. Programs that
     *  that ended before {@code from} are left out; they can still be renewed or re-statused from the Case page. */
    @Query("SELECT e FROM Enrollment e WHERE e.orgId = :orgId AND e.status = com.simplehearing.enrollment.enums.EnrollmentStatus.ACTIVE "
         + "AND e.programStatus <> com.simplehearing.enrollment.enums.ProgramStatus.COMPLETED_DISCONTINUED "
         + "AND e.renewalOutcome IS NULL AND e.dischargedInRecordId IS NULL "
         + "AND e.endDate IS NOT NULL AND e.endDate >= :from AND e.endDate <= :to ORDER BY e.endDate ASC")
    List<Enrollment> findAwaitingRenewalDecision(@Param("orgId") java.util.UUID orgId,
                                                 @Param("from") java.time.LocalDate from,
                                                 @Param("to") java.time.LocalDate to);

    /** (patientId, distinct therapies) across each given patient's active enrollments — the Cases tab's "Therapies" column. */
    @Query("SELECT e.patientId, COUNT(DISTINCT s.programId) FROM Enrollment e, Subscription s "
         + "WHERE e.subscriptionId = s.id AND e.orgId = :orgId AND e.patientId IN :ids "
         + "AND e.status = com.simplehearing.enrollment.enums.EnrollmentStatus.ACTIVE GROUP BY e.patientId")
    List<Object[]> countActiveTherapiesByPatientIds(@Param("orgId") UUID orgId, @Param("ids") java.util.Collection<UUID> ids);
}
