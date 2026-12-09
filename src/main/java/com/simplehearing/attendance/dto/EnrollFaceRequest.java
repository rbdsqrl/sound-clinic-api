package com.simplehearing.attendance.dto;

import java.util.List;

/**
 * Face enrolment. Send several samples ({@code faceDescriptors}, captured over a few seconds) — matching against several
 * is far more forgiving of lighting, angle and camera differences than one. {@code faceDescriptor} (a single sample) is
 * still accepted for older clients.
 */
public record EnrollFaceRequest(
        List<Double> faceDescriptor,
        List<List<Double>> faceDescriptors,
        /** Which model produced the samples: "sface" or "dlib" (the default, for older clients). */
        String faceModel
) {}
