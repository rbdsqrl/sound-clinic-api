package com.simplehearing.organisation.service;

import com.simplehearing.auth.security.UserPrincipal;
import com.simplehearing.clinic.repository.ClinicRepository;
import com.simplehearing.common.exception.ApiException;
import com.simplehearing.organisation.dto.OrganisationResponse;
import com.simplehearing.organisation.dto.UpdateOrganisationRequest;
import com.simplehearing.organisation.entity.Organisation;
import com.simplehearing.organisation.repository.OrganisationRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DayOfWeek;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

@Service
@Transactional
public class OrganisationService {

    private final OrganisationRepository organisationRepository;

    private final ClinicRepository clinicRepository;

    public OrganisationService(OrganisationRepository organisationRepository, ClinicRepository clinicRepository) {
        this.organisationRepository = organisationRepository;
        this.clinicRepository = clinicRepository;
    }

    public OrganisationResponse getMyOrg(UserPrincipal principal) {
        Organisation org = organisationRepository.findById(principal.getOrgId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Organisation not found"));
        return OrganisationResponse.from(org, isBusinessOwner(principal));
    }

    /** GPS (geo-fence) settings belong to the Business Owner alone. */
    private static boolean isBusinessOwner(UserPrincipal principal) {
        return principal.getUser().hasRole(com.simplehearing.user.enums.Role.BUSINESS_OWNER);
    }

    /**
     * Just the weekly off days — a narrower read than {@link #getMyOrg} so roles that can
     * schedule sessions (Clinic Head, Office Admin) but not see the full org profile can
     * still default a new plan's Session Days away from days that would never generate one.
     */
    /** The organisation's default clinic, or null if none is set. Readable by any signed-in user. */
    @Transactional(readOnly = true)
    public UUID getDefaultClinicId(UserPrincipal principal) {
        return organisationRepository.findById(principal.getOrgId())
                .map(Organisation::getDefaultClinicId)
                .orElse(null);
    }

    public Set<DayOfWeek> getWeeklyOffDays(UserPrincipal principal) {
        return organisationRepository.findById(principal.getOrgId())
                .map(Organisation::getWeeklyOffDays)
                .orElse(EnumSet.noneOf(DayOfWeek.class));
    }

    public OrganisationResponse updateMyOrg(UpdateOrganisationRequest request, UserPrincipal principal) {
        Organisation org = organisationRepository.findById(principal.getOrgId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Organisation not found"));

        if (request.name() != null)         org.setName(request.name());
        if (request.contactEmail() != null) org.setContactEmail(request.contactEmail());
        if (request.contactPhone() != null) org.setContactPhone(request.contactPhone());
        if (request.address() != null)      org.setAddress(request.address());
        if (request.logoUrl() != null)      org.setLogoUrl(request.logoUrl());
        if (request.timezone() != null)     org.setTimezone(request.timezone());
        if (request.aiProvider() != null)   org.setAiProvider(request.aiProvider());
        if (request.aiApiKey() != null)     org.setAiApiKey(request.aiApiKey().isBlank() ? null : request.aiApiKey().trim());
        if (request.weeklyOffDays() != null) {
            org.getWeeklyOffDays().clear();
            org.getWeeklyOffDays().addAll(request.weeklyOffDays());
        }
        boolean owner = isBusinessOwner(principal);
        boolean geoChange = (request.latitude() != null && !request.latitude().equals(org.getLatitude()))
                || (request.longitude() != null && !request.longitude().equals(org.getLongitude()))
                || (request.geoFenceRadiusMeters() != null && !request.geoFenceRadiusMeters().equals(org.getGeoFenceRadiusMeters()));
        if (geoChange && !owner) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Only the Business Owner can change the GPS settings");
        }
        if (request.latitude() != null)             org.setLatitude(request.latitude());
        if (request.longitude() != null)             org.setLongitude(request.longitude());
        if (request.geoFenceRadiusMeters() != null)  org.setGeoFenceRadiusMeters(request.geoFenceRadiusMeters());
        if (Boolean.TRUE.equals(request.clearDefaultClinic())) {
            org.setDefaultClinicId(null);
        } else if (request.defaultClinicId() != null) {
            clinicRepository.findByIdAndOrgId(request.defaultClinicId(), org.getId())
                    .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "Default clinic must be a clinic in this organisation"));
            org.setDefaultClinicId(request.defaultClinicId());
        }
        if (request.reviewSlotTimes() != null) {
            if (request.reviewSlotTimes().isEmpty()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Review Session slot grid cannot be empty");
            }
            org.getReviewSlotTimes().clear();
            org.getReviewSlotTimes().addAll(request.reviewSlotTimes());
        }

        return OrganisationResponse.from(organisationRepository.save(org), owner);
    }
}
