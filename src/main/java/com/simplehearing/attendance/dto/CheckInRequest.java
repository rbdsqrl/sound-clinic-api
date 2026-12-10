package com.simplehearing.attendance.dto;

import java.util.List;
import java.util.UUID;

public record CheckInRequest(
        /** Required unless {@code atOrganisation}. */
        UUID clinicId,
        /** Check in at the organisation's own location instead of a clinic — Business Owner only. */
        boolean atOrganisation,

        Double latitude,
        Double longitude,
        List<Double> faceDescriptor,
        boolean forceCheckIn,
        /** Which model produced {@code faceDescriptor}: "sface" or "dlib" (the default, for older clients). */
        String faceModel,
        /** JPEG data URL of the face captured for this check-in. Kept only if the face does not match. */
        String faceImage,
        /** Things the camera had trouble with while scanning ("Too far away", "Picture isn't clear"…). Kept only if the face does not match. */
        List<String> faceIssues
) {}
