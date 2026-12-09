package com.simplehearing.attendance.dto;

/**
 * Whether a captured face matches the caller's enrolled one — a preview shown before check-in; nothing is recorded.
 *
 * @param enrolled  false when the caller has no face enrolled yet
 * @param distance  how far the face is from the closest enrolled sample (smaller = closer); null when there was nothing to compare
 */
public record FaceCheckResponse(boolean matched, boolean enrolled, Double distance) {}
