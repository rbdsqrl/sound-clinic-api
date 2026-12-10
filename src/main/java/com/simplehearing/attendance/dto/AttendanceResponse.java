package com.simplehearing.attendance.dto;

import com.simplehearing.attendance.entity.Attendance;
import com.simplehearing.attendance.enums.AttendanceStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record AttendanceResponse(
        UUID id,
        UUID userId,
        String userFirstName,
        String userLastName,
        UUID clinicId,
        /** The clinic's name — or the organisation's, when {@code atOrganisation}. */
        String clinicName,
        boolean atOrganisation,
        LocalDate attendanceDate,
        Instant checkInTime,
        Instant checkOutTime,
        boolean geoVerified,
        boolean faceVerified,
        /** Distance between the submitted and enrolled face (smaller = closer); null when no face was checked. */
        Double faceDistance,
        boolean faceOverride,
        /** Why the face check failed at check-in; null unless it failed. */
        String faceFailureReason,
        /** JPEG data URL of the face captured when the check failed; null unless it failed. */
        String faceFailureImage,
        Boolean overrideApproved,
        String overrideReviewedByName,
        Instant overrideReviewedAt,
        AttendanceStatus status,
        Instant createdAt,
        /** Where the employee was when they checked in — null when location wasn't available. */
        Double checkInLatitude,
        Double checkInLongitude,
        /** Metres from the check-in point to the clinic (or organisation) it was made at — null when either side has no coordinates. */
        Double checkInDistanceMeters,
        /** True once the Business Owner has corrected this record's times by hand. */
        boolean manuallyEdited
) {
    public static AttendanceResponse from(
            Attendance a,
            String userFirstName,
            String userLastName,
            String clinicName,
            String overrideReviewedByName,
            Double checkInDistanceMeters) {
        return new AttendanceResponse(
                a.getId(),
                a.getUserId(),
                userFirstName,
                userLastName,
                a.getClinicId(),
                clinicName,
                a.isAtOrganisation(),
                a.getAttendanceDate(),
                a.getCheckInTime(),
                a.getCheckOutTime(),
                a.isGeoVerified(),
                a.isFaceVerified(),
                a.getFaceDistance(),
                a.isFaceOverride(),
                a.getFaceFailureReason(),
                a.getFaceFailureImage(),
                a.getOverrideApproved(),
                overrideReviewedByName,
                a.getOverrideReviewedAt(),
                a.getStatus(),
                a.getCreatedAt(),
                a.getCheckInLat(),
                a.getCheckInLon(),
                checkInDistanceMeters,
                a.isManuallyEdited()
        );
    }
}
