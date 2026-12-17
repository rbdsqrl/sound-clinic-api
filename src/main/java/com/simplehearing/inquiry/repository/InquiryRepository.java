package com.simplehearing.inquiry.repository;

import com.simplehearing.inquiry.entity.Inquiry;
import com.simplehearing.inquiry.enums.InquiryStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface InquiryRepository extends JpaRepository<Inquiry, UUID> {
    List<Inquiry> findByOrgIdOrderByCreatedAtDesc(UUID orgId);
    List<Inquiry> findByOrgIdAndStatusOrderByCreatedAtDesc(UUID orgId, InquiryStatus status);
    List<Inquiry> findAllByOrderByCreatedAtDesc();
    List<Inquiry> findAllByStatusOrderByCreatedAtDesc(InquiryStatus status);

    /** Backs the daily inquiry reminder — an organisation's inquiries still in one of the given (open) statuses, oldest first. */
    List<Inquiry> findByOrgIdAndStatusInOrderByCreatedAtAsc(UUID orgId, java.util.Collection<InquiryStatus> statuses);

    /** One person's own inquiry appointments in a window (assigned to them), soonest first — the dashboard's Today's Inquiry Appointments. */
    List<Inquiry> findByOrgIdAndAssignedToAndAppointmentDateGreaterThanEqualAndAppointmentDateLessThanOrderByAppointmentDateAsc(
            UUID orgId, UUID assignedTo, Instant from, Instant to);
}
