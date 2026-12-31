package com.simplehearing.inquiry.dto;

import com.simplehearing.inquiry.entity.Inquiry;
import com.simplehearing.inquiry.enums.InquiryLostReason;
import com.simplehearing.inquiry.enums.InquirySource;
import com.simplehearing.inquiry.enums.InquiryStatus;
import com.simplehearing.inquiry.enums.PreferredTime;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record InquiryResponse(
        UUID id,
        UUID orgId,
        String name,
        String email,
        String phone,
        String reason,
        PreferredTime preferredTime,
        InquiryStatus status,
        InquirySource source,
        String adminNotes,
        Instant appointmentDate,
        String appointmentNotes,
        UUID assignedTo,
        LocalDate followUpDate,
        InquiryLostReason lostReason,
        Instant createdAt,
        Instant updatedAt,
        Instant closedAt,
        /** Newest activity-timeline entry. Filled in by the list endpoint only. */
        Instant lastActivityAt
) {
    public static InquiryResponse from(Inquiry inquiry) {
        return from(inquiry, null);
    }

    public static InquiryResponse from(Inquiry inquiry, Instant lastActivityAt) {
        return new InquiryResponse(
                inquiry.getId(),
                inquiry.getOrgId(),
                inquiry.getName(),
                inquiry.getEmail(),
                inquiry.getPhone(),
                inquiry.getReason(),
                inquiry.getPreferredTime(),
                inquiry.getStatus(),
                inquiry.getSource(),
                inquiry.getAdminNotes(),
                inquiry.getAppointmentDate(),
                inquiry.getAppointmentNotes(),
                inquiry.getAssignedTo(),
                inquiry.getFollowUpDate(),
                inquiry.getLostReason(),
                inquiry.getCreatedAt(),
                inquiry.getUpdatedAt(),
                inquiry.getClosedAt(),
                lastActivityAt
        );
    }
}
