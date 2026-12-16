package com.simplehearing.inquiry.dto;

import com.simplehearing.inquiry.enums.InquiryStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Other records that share this inquiry's phone number or email — a likely repeat enquiry or an existing family. */
public record InquiryMatchesResponse(List<InquiryMatch> inquiries, List<AccountMatch> accounts) {

    public record InquiryMatch(UUID id, String name, InquiryStatus status, Instant createdAt, String matchedOn) {}

    public record AccountMatch(UUID userId, String name, String role, String matchedOn, List<PatientRef> patients) {}

    public record PatientRef(UUID id, String name) {}
}
