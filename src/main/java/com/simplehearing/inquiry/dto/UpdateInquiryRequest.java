package com.simplehearing.inquiry.dto;

import com.simplehearing.inquiry.enums.InquiryLostReason;
import com.simplehearing.inquiry.enums.InquiryStatus;
import com.simplehearing.inquiry.enums.PreferredTime;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Every field is optional; null means "leave unchanged" unless a clear* flag says otherwise. */
public record UpdateInquiryRequest(
        InquiryStatus status,
        String adminNotes,
        Instant appointmentDate,
        String appointmentNotes,
        Boolean clearAppointment,
        // contact details (blank email clears it)
        String name,
        String phone,
        String email,
        String reason,
        PreferredTime preferredTime,
        // assignment / follow-up / lost reason
        UUID assignedTo,
        Boolean clearAssignee,
        LocalDate followUpDate,
        Boolean clearFollowUp,
        InquiryLostReason lostReason
) {}
