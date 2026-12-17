package com.simplehearing.activity.dto;

import java.util.UUID;

/** Links an assignment to a therapy, or clears the link when {@code enrollmentId} is null. */
public record UpdateAssignmentEnrollmentRequest(UUID enrollmentId) {}
