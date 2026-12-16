package com.simplehearing.inquiry.dto;

import java.util.UUID;

/** A staff member an inquiry can be assigned to. */
public record InquiryAssigneeResponse(UUID id, String firstName, String lastName, String role) {}
