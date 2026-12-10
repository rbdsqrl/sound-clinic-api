package com.simplehearing.organisation.dto;

import com.simplehearing.organisation.entity.Organisation;
import com.simplehearing.organisation.enums.AiProvider;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public record OrganisationResponse(
        UUID id,
        String name,
        String slug,
        String contactEmail,
        String contactPhone,
        String address,
        String logoUrl,
        String timezone,
        boolean isActive,
        AiProvider aiProvider,
        boolean aiKeyConfigured,
        Set<DayOfWeek> weeklyOffDays,
        Double latitude,
        Double longitude,
        Integer geoFenceRadiusMeters,
        UUID defaultClinicId,
        /** The fixed daily Review Session grid, sorted — see ReviewMeetingService. */
        List<LocalTime> reviewSlotTimes,
        Instant createdAt
) {
    public static OrganisationResponse from(Organisation org) {
        return from(org, true);
    }

    /** {@code includeGeoFence} false blanks the GPS settings — only the Business Owner may see or change them. */
    public static OrganisationResponse from(Organisation org, boolean includeGeoFence) {
        return new OrganisationResponse(
                org.getId(),
                org.getName(),
                org.getSlug(),
                org.getContactEmail(),
                org.getContactPhone(),
                org.getAddress(),
                org.getLogoUrl(),
                org.getTimezone(),
                org.isActive(),
                org.getAiProvider(),
                org.getAiApiKey() != null && !org.getAiApiKey().isBlank(),
                org.getWeeklyOffDays(),
                includeGeoFence ? org.getLatitude() : null,
                includeGeoFence ? org.getLongitude() : null,
                includeGeoFence ? org.getGeoFenceRadiusMeters() : null,
                org.getDefaultClinicId(),
                org.getReviewSlotTimes().stream().sorted().toList(),
                org.getCreatedAt()
        );
    }
}
