package com.simplehearing.attendance.service;

import com.fasterxml.jackson.core.type.TypeReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.simplehearing.attendance.dto.AttendanceEditResponse;
import com.simplehearing.attendance.dto.AttendanceResponse;
import com.simplehearing.attendance.dto.EditAttendanceTimesRequest;
import com.simplehearing.attendance.dto.CheckInRequest;
import com.simplehearing.attendance.dto.CheckOutRequest;
import com.simplehearing.attendance.dto.GeoCheckResponse;
import com.simplehearing.attendance.dto.GeoCheckResponse.GeoCheckReferenceType;
import com.simplehearing.attendance.dto.VerifyAttendanceRequest;
import com.simplehearing.attendance.entity.Attendance;
import com.simplehearing.attendance.entity.AttendanceEditEntry;
import com.simplehearing.attendance.enums.AttendanceStatus;
import com.simplehearing.attendance.repository.AttendanceEditEntryRepository;
import com.simplehearing.attendance.repository.AttendanceRepository;
import com.simplehearing.auth.security.UserPrincipal;
import com.simplehearing.clinic.entity.Clinic;
import com.simplehearing.clinic.repository.ClinicRepository;
import com.simplehearing.common.exception.ApiException;
import com.simplehearing.common.exception.ResourceNotFoundException;
import com.simplehearing.notification.EmailService;
import com.simplehearing.organisation.entity.Organisation;
import com.simplehearing.organisation.repository.OrganisationRepository;
import com.simplehearing.user.entity.User;
import com.simplehearing.user.enums.Role;
import com.simplehearing.user.repository.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@Transactional
public class AttendanceService {

    /** Euclidean distance below which two faces count as the same person; tune via app.face.match-threshold (face-api's own default is a looser 0.6). */
    @org.springframework.beans.factory.annotation.Value("${app.face.match-threshold:0.55}")
    private double faceMatchThreshold = 0.55;
    /** SFace distance (between L2-normalised vectors) below which two faces are the same person. OpenCV's own balanced default is 1.128; 1.05 is stricter. */
    @org.springframework.beans.factory.annotation.Value("${app.face.sface-threshold:1.05}")
    private double sfaceMatchThreshold = 1.05;
    private static final Logger log = LoggerFactory.getLogger(AttendanceService.class);
    private static final double EARTH_RADIUS_METERS  = 6_371_000.0;
    private static final int FACE_DESCRIPTOR_SIZE = 128;

    private final AttendanceRepository   attendanceRepository;
    private final ClinicRepository       clinicRepository;
    private final UserRepository         userRepository;
    private final OrganisationRepository organisationRepository;
    private final EmailService           emailService;
    private final ObjectMapper           objectMapper;
    private final AttendanceEditEntryRepository editEntryRepository;

    public AttendanceService(AttendanceRepository attendanceRepository,
                             AttendanceEditEntryRepository editEntryRepository,
                             ClinicRepository clinicRepository,
                             UserRepository userRepository,
                             OrganisationRepository organisationRepository,
                             EmailService emailService,
                             ObjectMapper objectMapper) {
        this.attendanceRepository   = attendanceRepository;
        this.editEntryRepository    = editEntryRepository;
        this.clinicRepository       = clinicRepository;
        this.userRepository         = userRepository;
        this.organisationRepository = organisationRepository;
        this.emailService           = emailService;
        this.objectMapper           = objectMapper;
    }

    // ── Check-in ──────────────────────────────────────────────────────────────

    public AttendanceResponse checkIn(CheckInRequest request, UserPrincipal principal) {
        LocalDate today = LocalDate.now();

        if (request.latitude() == null || request.longitude() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Location is required for check-in");
        }

        User currentUser = principal.getUser();

        boolean faceVerified = false;
        Double faceDistance = null;
        boolean faceOverride = false;
        String faceFailureReason = null;
        String faceFailureImage = null;

        if (currentUser.getFaceDescriptor() != null) {
            if (request.faceDescriptor() == null || request.faceDescriptor().isEmpty()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "Face verification is required for check-in");
            }
            FaceMatch match = matchFace(request.faceDescriptor(), request.faceModel(), currentUser);
            faceVerified = match.matched();
            faceDistance = match.distance();
            if (!faceVerified) {
                if (!request.forceCheckIn()) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "FACE_MISMATCH");
                }
                faceOverride = true;
                boolean sface = FaceTemplates.SFACE.equals(FaceTemplates.normaliseModel(request.faceModel()));
                faceFailureReason = describeFaceFailure(faceDistance, sface ? sfaceMatchThreshold : faceMatchThreshold, request.faceIssues());
                faceFailureImage = sanitiseFaceImage(request.faceImage());
            }
        }

        // Where this check-in is — a clinic, or (Business Owner only) the organisation itself.
        Clinic clinic = requireClinicUnlessOrganisation(request.clinicId(), request.atOrganisation(), principal);
        Organisation org = organisationRepository.findById(principal.getOrgId()).orElse(null);
        String placeName = clinic != null ? clinic.getName() : (org != null ? org.getName() : "");

        Attendance attendance = attendanceRepository
                .findByUserIdAndAttendanceDate(principal.getId(), today)
                .orElseGet(Attendance::new);

        if (attendance.getId() != null && attendance.getStatus() == AttendanceStatus.CHECKED_IN) {
            throw new ApiException(HttpStatus.CONFLICT, "Already checked in today");
        }

        attendance.setOrgId(principal.getOrgId());
        attendance.setUserId(principal.getId());
        attendance.setClinicId(clinic != null ? clinic.getId() : null);
        attendance.setAtOrganisation(request.atOrganisation());
        attendance.setAttendanceDate(today);
        attendance.setCheckInTime(Instant.now());
        attendance.setCheckInLat(request.latitude());
        attendance.setCheckInLon(request.longitude());
        attendance.setCheckOutTime(null);
        attendance.setCheckOutLat(null);
        attendance.setCheckOutLon(null);
        GeoFenceTarget geoFenceTarget = resolveGeoFenceTarget(principal, clinic, request.atOrganisation());
        attendance.setGeoVerified(verifyGeoFence(request.latitude(), request.longitude(), geoFenceTarget));
        attendance.setFaceVerified(faceVerified);
        attendance.setFaceDistance(faceDistance);
        attendance.setFaceOverride(faceOverride);
        // A photo is kept only when the face failed; a re-check-in the same day starts clean.
        attendance.setFaceFailureReason(faceFailureReason);
        attendance.setFaceFailureImage(faceFailureImage);
        attendance.setStatus(AttendanceStatus.CHECKED_IN);

        Attendance saved = attendanceRepository.save(attendance);

        if (faceOverride) {
            List<User> businessOwners = userRepository.findByOrgIdAndRoleIn(
                    principal.getOrgId(), List.of(Role.BUSINESS_OWNER));
            List<String> recipients = businessOwners.stream()
                    .map(User::getEmail)
                    .collect(Collectors.toList());
            if (!recipients.isEmpty()) {
                String orgName = org != null ? org.getName() : "";
                String employeeName = currentUser.getFirstName() + " " + currentUser.getLastName();
                String checkInTime = DateTimeFormatter.ofPattern("HH:mm 'UTC'")
                        .withZone(ZoneOffset.UTC)
                        .format(saved.getCheckInTime());
                String attendanceDate = saved.getAttendanceDate().toString();
                emailService.sendUnverifiedCheckInEmail(
                        recipients,
                        employeeName,
                        currentUser.getEmail(),
                        checkInTime,
                        placeName,
                        attendanceDate,
                        orgName,
                        saved.getId().toString(),
                        faceFailureReason,
                        faceFailureImage);
            }
        }

        return AttendanceResponse.from(saved, currentUser.getFirstName(), currentUser.getLastName(), placeName, null, distanceOf(saved));
    }

    // ── Check-out ─────────────────────────────────────────────────────────────

    public AttendanceResponse checkOut(CheckOutRequest request, UserPrincipal principal) {
        LocalDate today = LocalDate.now();

        Attendance attendance = attendanceRepository
                .findByUserIdAndAttendanceDateAndStatus(principal.getId(), today, AttendanceStatus.CHECKED_IN)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "No active check-in found for today"));

        String placeName = placeNameOf(attendance);

        attendance.setCheckOutTime(Instant.now());
        attendance.setCheckOutLat(request.latitude());
        attendance.setCheckOutLon(request.longitude());
        attendance.setStatus(AttendanceStatus.CHECKED_OUT);

        if (!attendance.isFaceVerified() && request.faceDescriptor() != null) {
            FaceMatch match = matchFace(request.faceDescriptor(), request.faceModel(), principal.getUser());
            attendance.setFaceVerified(match.matched());
            if (match.distance() != null) attendance.setFaceDistance(match.distance());
        }

        Attendance saved = attendanceRepository.save(attendance);
        User user = principal.getUser();
        return AttendanceResponse.from(saved, user.getFirstName(), user.getLastName(), placeName, null, distanceOf(saved));
    }

    // ── My attendance ─────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AttendanceResponse> listMine(UserPrincipal principal) {
        List<Attendance> records = attendanceRepository.findByUserIdOrderByAttendanceDateDesc(principal.getId());
        return enrich(records);
    }

    // ── Today's record for the caller ─────────────────────────────────────────

    @Transactional(readOnly = true)
    public AttendanceResponse getToday(UserPrincipal principal) {
        return attendanceRepository
                .findByUserIdAndAttendanceDate(principal.getId(), LocalDate.now())
                .map(a -> enrich(List.of(a)).get(0))
                .orElse(null);
    }

    // ── An earlier day left without a check-out ───────────────────────────────

    /** The caller's most recent earlier-day record that was never checked out, or null. */
    @Transactional(readOnly = true)
    public AttendanceResponse getPendingCheckout(UserPrincipal principal) {
        return attendanceRepository
                .findFirstByUserIdAndStatusAndAttendanceDateBeforeOrderByAttendanceDateDesc(
                        principal.getId(), AttendanceStatus.CHECKED_IN, LocalDate.now())
                .map(a -> enrich(List.of(a)).get(0))
                .orElse(null);
    }

    // ── Retry verification on today's record ─────────────────────────────────

    public AttendanceResponse verifyToday(VerifyAttendanceRequest request, UserPrincipal principal) {
        LocalDate today = LocalDate.now();
        Attendance attendance = attendanceRepository
                .findByUserIdAndAttendanceDate(principal.getId(), today)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "No attendance record found for today"));

        Clinic clinic = attendance.isAtOrganisation() ? null
                : clinicRepository.findById(attendance.getClinicId())
                        .orElseThrow(() -> new ResourceNotFoundException("Clinic not found"));

        if (request.latitude() != null && request.longitude() != null) {
            attendance.setCheckInLat(request.latitude());
            attendance.setCheckInLon(request.longitude());
            GeoFenceTarget geoFenceTarget = resolveGeoFenceTarget(principal, clinic, attendance.isAtOrganisation());
            attendance.setGeoVerified(verifyGeoFence(request.latitude(), request.longitude(), geoFenceTarget));
        }
        if (request.faceDescriptor() != null && !request.faceDescriptor().isEmpty()) {
            FaceMatch match = matchFace(request.faceDescriptor(), request.faceModel(), principal.getUser());
            attendance.setFaceVerified(match.matched());
            if (match.distance() != null) attendance.setFaceDistance(match.distance());
        }

        Attendance saved = attendanceRepository.save(attendance);
        User user = principal.getUser();
        return AttendanceResponse.from(saved, user.getFirstName(), user.getLastName(), placeNameOf(saved), null, distanceOf(saved));
    }

    // ── All org attendance (admin view) ───────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AttendanceResponse> listForOrg(UUID orgId, LocalDate from, LocalDate to) {
        LocalDate resolvedFrom = from != null ? from : LocalDate.now();
        LocalDate resolvedTo   = to   != null ? to   : LocalDate.now();
        List<Attendance> records = attendanceRepository
                .findByOrgIdAndAttendanceDateBetweenOrderByAttendanceDateDescCheckInTimeDesc(
                        orgId, resolvedFrom, resolvedTo);
        return enrich(records);
    }

    // ── Manual correction of login / logout time (Business Owner) ─────────────

    private ZoneId zoneOf(UUID orgId) {
        try {
            return organisationRepository.findById(orgId).map(o -> ZoneId.of(o.getTimezone())).orElse(ZoneId.of("UTC"));
        } catch (DateTimeException | NullPointerException e) {
            return ZoneId.of("UTC");
        }
    }

    /**
     * A time as it goes into the edit history: the exact instant (ISO-8601, UTC), so each viewer's browser shows it in their
     * own timezone — not a pre-formatted string in the organisation's zone, which is UTC unless someone sets it.
     */
    private static String clock(Instant t, ZoneId zone) {
        return t == null ? "—" : t.toString();
    }

    private static final DateTimeFormatter LEGACY_EDIT_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a", java.util.Locale.ENGLISH);

    /**
     * Entries saved before times were stored as instants hold text like "15 Dec 2026, 04:13 AM", written in the organisation's
     * zone at the time. Turn those back into the exact instant so they display like newer ones; anything else passes through.
     */
    private static String legacyToInstant(String v, ZoneId zone) {
        if (v == null) return null;
        try {
            return java.time.LocalDateTime.parse(v, LEGACY_EDIT_FMT).atZone(zone).toInstant().toString();
        } catch (java.time.format.DateTimeParseException ex) {
            return v;
        }
    }

    private static String formatRole(com.simplehearing.user.enums.Role role) {
        StringBuilder sb = new StringBuilder();
        for (String w : role.name().split("_")) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(w.charAt(0)).append(w.substring(1).toLowerCase());
        }
        return sb.toString();
    }

    private static String hours(Instant in, Instant out) {
        if (in == null || out == null) return "—";
        long mins = Duration.between(in, out).toMinutes();
        return (mins / 60) + "h " + String.format("%02d", mins % 60) + "m";
    }

    /**
     * Corrects the login and logout time of a record. The working hours follow from the two times. Every correction is
     * kept in the record's edit history with who made it, when, and the before / after of login, logout and hours.
     */
    @Transactional
    public AttendanceResponse editTimes(UUID id, EditAttendanceTimesRequest request, UserPrincipal principal) {
        Attendance a = attendanceRepository.findById(id)
                .filter(r -> r.getOrgId().equals(principal.getOrgId()))
                .orElseThrow(() -> new ResourceNotFoundException("Attendance record not found"));

        Instant in = request.checkInTime();
        Instant out = request.checkOutTime();
        ZoneId zone = zoneOf(a.getOrgId());

        if (!in.atZone(zone).toLocalDate().equals(a.getAttendanceDate())) {
            throw new ApiException(HttpStatus.BAD_REQUEST,
                    "The login time must be on the record's own day (" + a.getAttendanceDate() + ")");
        }
        if (out != null && !out.isAfter(in)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "The logout time must be after the login time");
        }
        if (out != null && Duration.between(in, out).toHours() >= 24) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "The logout time must be within 24 hours of the login time");
        }
        Instant limit = Instant.now().plus(Duration.ofMinutes(5));
        if (in.isAfter(limit) || (out != null && out.isAfter(limit))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "The times can't be in the future");
        }

        Instant oldIn = a.getCheckInTime();
        Instant oldOut = a.getCheckOutTime();
        if (Objects.equals(oldIn, in) && Objects.equals(oldOut, out)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Nothing to change — the times are the same as saved");
        }

        List<AttendanceEditResponse.FieldChange> changes = new ArrayList<>();
        if (!Objects.equals(oldIn, in)) changes.add(new AttendanceEditResponse.FieldChange("Login time", clock(oldIn, zone), clock(in, zone)));
        if (!Objects.equals(oldOut, out)) changes.add(new AttendanceEditResponse.FieldChange("Logout time", clock(oldOut, zone), clock(out, zone)));
        changes.add(new AttendanceEditResponse.FieldChange("Working hours", hours(oldIn, oldOut), hours(in, out)));

        a.setCheckInTime(in);
        a.setCheckOutTime(out);
        a.setStatus(out != null ? AttendanceStatus.CHECKED_OUT : AttendanceStatus.CHECKED_IN);
        if (out == null) {
            a.setCheckOutLat(null);
            a.setCheckOutLon(null);
        }
        a.setManuallyEdited(true);
        Attendance saved = attendanceRepository.save(a);

        AttendanceEditEntry entry = new AttendanceEditEntry();
        entry.setOrgId(saved.getOrgId());
        entry.setAttendanceId(saved.getId());
        entry.setEditedBy(principal.getId());
        entry.setNote(request.note() != null && !request.note().isBlank() ? request.note().trim() : null);
        try {
            entry.setChanges(objectMapper.writeValueAsString(changes));
        } catch (Exception e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to record the edit history");
        }
        editEntryRepository.save(entry);

        return enrich(List.of(saved)).get(0);
    }

    /** The corrections made to a record, newest first. */
    @Transactional(readOnly = true)
    public List<AttendanceEditResponse> editHistory(UUID id, UserPrincipal principal) {
        Attendance a = attendanceRepository.findById(id)
                .filter(r -> r.getOrgId().equals(principal.getOrgId()))
                .orElseThrow(() -> new ResourceNotFoundException("Attendance record not found"));
        List<AttendanceEditEntry> entries = editEntryRepository.findByAttendanceIdOrderByEditedAtDesc(a.getId());
        Map<UUID, User> editors = userRepository.findAllById(
                        entries.stream().map(AttendanceEditEntry::getEditedBy).filter(Objects::nonNull).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(User::getId, u -> u));
        ZoneId zone = zoneOf(a.getOrgId());
        return entries.stream().map(e -> {
            User u = e.getEditedBy() != null ? editors.get(e.getEditedBy()) : null;
            List<AttendanceEditResponse.FieldChange> changes;
            try {
                changes = objectMapper.readValue(e.getChanges(), new TypeReference<List<AttendanceEditResponse.FieldChange>>() {})
                        .stream().map(c -> new AttendanceEditResponse.FieldChange(c.field(),
                                legacyToInstant(c.from(), zone), legacyToInstant(c.to(), zone))).toList();
            } catch (Exception ex) {
                changes = List.of();
            }
            return new AttendanceEditResponse(e.getId(), e.getEditedBy(),
                    u != null ? u.getFirstName() + " " + u.getLastName() : null,
                    u != null && u.getRole() != null ? formatRole(u.getRole()) : null,
                    u != null ? u.getEmail() : null,
                    e.getEditedAt(), e.getNote(), changes);
        }).toList();
    }

    // ── Live face-match preview (before an actual check-in/verify is submitted) ───

    /** Compares a captured face with the caller's enrolled one so the screen can show the result before they press Check In. Records nothing. */
    @Transactional(readOnly = true)
    public com.simplehearing.attendance.dto.FaceCheckResponse previewFace(List<Double> descriptor, String faceModel, UserPrincipal principal) {
        User user = userRepository.findById(principal.getId()).orElseThrow(() -> new ResourceNotFoundException("User not found"));
        boolean enrolled = user.getFaceDescriptor() != null;
        FaceMatch m = matchFace(descriptor, faceModel, user);
        return new com.simplehearing.attendance.dto.FaceCheckResponse(m.matched(), enrolled, m.distance());
    }

    // ── Face enrollment ───────────────────────────────────────────────────────

    /** Saves one or several face samples for the caller; matching later uses the closest of them. */
    public void enrollFace(List<List<Double>> samples, String faceModel, UserPrincipal principal) {
        if (samples == null || samples.isEmpty() || samples.stream().anyMatch(d -> d == null || d.size() != FACE_DESCRIPTOR_SIZE)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "A face sample was not valid — please try again");
        }
        try {
            User user = userRepository.findById(principal.getId())
                    .orElseThrow(() -> new ResourceNotFoundException("User not found"));
            user.setFaceDescriptor(FaceTemplates.serialise(faceModel, samples));
            userRepository.save(user);
            log.info("Face enrolled for user {} with {} sample(s), model={}", user.getId(), samples.size(), FaceTemplates.normaliseModel(faceModel));
        } catch (ResourceNotFoundException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "Failed to save face descriptor");
        }
    }

    // ── Review face-override check-in ─────────────────────────────────────────

    @Transactional(readOnly = true)
    public AttendanceResponse getForReview(UUID id, UserPrincipal principal) {
        Attendance attendance = attendanceRepository.findById(id)
                .filter(a -> a.getOrgId().equals(principal.getOrgId()))
                .orElseThrow(() -> new ResourceNotFoundException("Attendance record not found"));
        return enrich(List.of(attendance)).get(0);
    }

    public AttendanceResponse reviewOverride(UUID id, boolean approved, UserPrincipal principal) {
        Attendance attendance = attendanceRepository.findById(id)
                .filter(a -> a.getOrgId().equals(principal.getOrgId()))
                .orElseThrow(() -> new ResourceNotFoundException("Attendance record not found"));

        if (attendance.getOverrideApproved() != null) {
            throw new ApiException(HttpStatus.CONFLICT, "Override has already been reviewed");
        }

        attendance.setOverrideApproved(approved);
        // A manager who has looked at the photo and location and approved it has verified this check-in. The failure
        // reason and photo stay on the record as the audit trail.
        // Covers a location outside the geo-fence too: the manager has seen where they were and accepted it.
        if (approved) { attendance.setFaceVerified(true); attendance.setGeoVerified(true); }
        attendance.setOverrideReviewedBy(principal.getId());
        attendance.setOverrideReviewedAt(Instant.now());

        Attendance saved = attendanceRepository.save(attendance);
        return enrich(List.of(saved)).get(0);
    }

    // ── Live geo-fence preview (before an actual check-in/verify is submitted) ───

    /**
     * Distance from the caller's current position to the place they are checking in at — the
     * chosen clinic, or the organisation's own address when {@code atOrganisation} (Business
     * Owner only). Read-only: doesn't touch the attendance record.
     */
    @Transactional(readOnly = true)
    public GeoCheckResponse previewGeoCheck(UUID clinicId, boolean atOrganisation, double latitude, double longitude, UserPrincipal principal) {
        Clinic clinic = requireClinicUnlessOrganisation(clinicId, atOrganisation, principal);
        GeoFenceTarget target = resolveGeoFenceTarget(principal, clinic, atOrganisation);

        if (target.latitude() == null || target.longitude() == null) {
            return new GeoCheckResponse(true, null, target.radiusMeters(), target.label(), target.type());
        }
        double distance = haversineDistance(latitude, longitude, target.latitude(), target.longitude());
        boolean verified = distance <= target.radiusMeters();
        return new GeoCheckResponse(verified, distance, target.radiusMeters(), target.label(), target.type());
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    /** Where a geo-fence check is measured against — a clinic, or the organisation itself. */
    private record GeoFenceTarget(Double latitude, Double longitude, int radiusMeters, String label, GeoCheckReferenceType type) {}

    /**
     * The clinic being checked into, or null for the organisation's own location. Only a Business
     * Owner (judged by primary role, as elsewhere here) may choose the organisation.
     */
    private Clinic requireClinicUnlessOrganisation(UUID clinicId, boolean atOrganisation, UserPrincipal principal) {
        if (atOrganisation) {
            if (principal.getUser().getRole() != Role.BUSINESS_OWNER) {
                throw new ApiException(HttpStatus.FORBIDDEN, "Only a Business Owner can check in at the organisation");
            }
            return null;
        }
        if (clinicId == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "clinicId is required");
        }
        return clinicRepository.findByIdAndOrgId(clinicId, principal.getOrgId())
                .orElseThrow(() -> new ResourceNotFoundException("Clinic not found"));
    }

    private GeoFenceTarget resolveGeoFenceTarget(UserPrincipal principal, Clinic clinic, boolean atOrganisation) {
        if (atOrganisation) {
            Organisation org = organisationRepository.findById(principal.getOrgId())
                    .orElseThrow(() -> new ResourceNotFoundException("Organisation not found"));
            int radius = org.getGeoFenceRadiusMeters() != null ? org.getGeoFenceRadiusMeters() : 200;
            return new GeoFenceTarget(org.getLatitude(), org.getLongitude(), radius, org.getName(), GeoCheckReferenceType.ORGANISATION);
        }
        int radius = clinic.getGeoFenceRadiusMeters() != null ? clinic.getGeoFenceRadiusMeters() : 200;
        return new GeoFenceTarget(clinic.getLatitude(), clinic.getLongitude(), radius, clinic.getName(), GeoCheckReferenceType.CLINIC);
    }

    /** Metres from where a record was checked in to the clinic / organisation it was made at; null when either has no coordinates. */
    private Double distanceOf(Attendance a) {
        Double lat, lon;
        if (a.isAtOrganisation() || a.getClinicId() == null) {
            Organisation o = organisationRepository.findById(a.getOrgId()).orElse(null);
            lat = o == null ? null : o.getLatitude();
            lon = o == null ? null : o.getLongitude();
        } else {
            Clinic c = clinicRepository.findById(a.getClinicId()).orElse(null);
            lat = c == null ? null : c.getLatitude();
            lon = c == null ? null : c.getLongitude();
        }
        return distanceBetween(a.getCheckInLat(), a.getCheckInLon(), lat, lon);
    }

    private Double distanceBetween(Double lat1, Double lon1, Double lat2, Double lon2) {
        if (lat1 == null || lon1 == null || lat2 == null || lon2 == null) return null;
        return haversineDistance(lat1, lon1, lat2, lon2);
    }

    /** The display name of where a record was made — its clinic, or the organisation. */
    private String placeNameOf(Attendance a) {
        if (a.isAtOrganisation() || a.getClinicId() == null) {
            return organisationRepository.findById(a.getOrgId()).map(Organisation::getName).orElse("");
        }
        return clinicRepository.findById(a.getClinicId()).map(Clinic::getName).orElse("");
    }

    private boolean verifyGeoFence(Double lat, Double lon, GeoFenceTarget target) {
        if (lat == null || lon == null) return false;
        if (target.latitude() == null || target.longitude() == null) return true;
        double distance = haversineDistance(lat, lon, target.latitude(), target.longitude());
        return distance <= target.radiusMeters();
    }

    private double haversineDistance(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return EARTH_RADIUS_METERS * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    private static final int MAX_FACE_IMAGE_CHARS = 400_000;
    private static final String FACE_IMAGE_PREFIX = "data:image/jpeg;base64,";

    /** Accepts only a reasonably sized JPEG data URL from the client; anything else is dropped rather than stored. */
    private static String sanitiseFaceImage(String image) {
        if (image == null || !image.startsWith(FACE_IMAGE_PREFIX) || image.length() > MAX_FACE_IMAGE_CHARS) return null;
        String data = image.substring(FACE_IMAGE_PREFIX.length());
        return data.matches("[A-Za-z0-9+/=]+") ? image : null;
    }

    /** A manager-readable reason for a failed face check: the match distance, plus anything the camera struggled with. */
    private static String describeFaceFailure(Double distance, double threshold, List<String> issues) {
        StringBuilder sb = new StringBuilder("Face did not match the registered face");
        if (distance != null) {
            sb.append(String.format(java.util.Locale.ROOT, " (distance %.2f; it must be under %.2f)", distance, threshold));
        }
        sb.append('.');
        if (issues != null) {
            List<String> clean = issues.stream()
                    .filter(i -> i != null && !i.isBlank())
                    .map(i -> i.strip().length() > 120 ? i.strip().substring(0, 120) : i.strip())
                    .distinct().limit(6).toList();
            if (!clean.isEmpty()) sb.append(" The camera also reported: ").append(String.join("; ", clean)).append('.');
        }
        return sb.toString();
    }

    /** Outcome of comparing a submitted face with the enrolled ones: whether it matched, and the closest distance found (null if nothing to compare). */
    private record FaceMatch(boolean matched, Double distance) {}

    private FaceMatch matchFace(List<Double> submitted, String claimedModel, User user) {
        if (submitted == null || submitted.isEmpty()) return new FaceMatch(false, null);
        FaceTemplates.Template template = FaceTemplates.parse(user.getFaceDescriptor());
        if (template == null) return new FaceMatch(false, null);
        String model = FaceTemplates.normaliseModel(claimedModel);
        if (!model.equals(template.model())) {
            // Numbers from different models can't be compared (both are 128 long, so it would silently give nonsense).
            throw new ApiException(HttpStatus.CONFLICT, "FACE_MODEL_MISMATCH");
        }
        try {
            boolean sface = FaceTemplates.SFACE.equals(model);
            double threshold = sface ? sfaceMatchThreshold : faceMatchThreshold;
            List<Double> probe = sface ? normalised(submitted) : submitted;

            List<Double> distances = new java.util.ArrayList<>();
            for (List<Double> stored : template.samples()) {
                if (stored.size() != probe.size()) continue;
                List<Double> sample = sface ? normalised(stored) : stored;
                double sum = 0;
                for (int i = 0; i < sample.size(); i++) {
                    double diff = sample.get(i) - probe.get(i);
                    sum += diff * diff;
                }
                distances.add(Math.sqrt(sum));
            }
            if (distances.isEmpty()) return new FaceMatch(false, null);
            java.util.Collections.sort(distances);
            // The face must be close to at least two of the enrolled samples (one, if that's all there is). Being close to just
            // one of several is easy for a lookalike to manage by chance; being close to two is not.
            int needed = Math.min(2, distances.size());
            double distance = distances.get(needed - 1);
            boolean matched = distance < threshold;
            log.info("Face check for user {}: model={} distance={} (closest={}) threshold={} samples={} matched={}",
                    user.getId(), model, String.format("%.3f", distance), String.format("%.3f", distances.get(0)),
                    threshold, distances.size(), matched);
            return new FaceMatch(matched, distance);
        } catch (Exception e) {
            log.warn("Face check failed for user {}: {}", user.getId(), e.getMessage());
            return new FaceMatch(false, null);
        }
    }

    /** Scales a vector to length 1 — SFace compares directions, and an average of several captures comes out slightly shorter. */
    private static List<Double> normalised(List<Double> v) {
        double norm = 0;
        for (double x : v) norm += x * x;
        norm = Math.sqrt(norm);
        if (norm == 0) return v;
        final double n = norm;
        return v.stream().map(x -> x / n).toList();
    }

    private List<AttendanceResponse> enrich(List<Attendance> records) {
        Set<UUID> userIds   = records.stream().map(Attendance::getUserId).collect(Collectors.toSet());
        Set<UUID> clinicIds = records.stream().map(Attendance::getClinicId)
                .filter(id -> id != null).collect(Collectors.toSet());

        // also collect reviewer UUIDs for override enrichment
        Set<UUID> reviewerIds = records.stream()
                .map(Attendance::getOverrideReviewedBy)
                .filter(id -> id != null)
                .collect(Collectors.toSet());

        Set<UUID> allUserIds = new java.util.HashSet<>(userIds);
        allUserIds.addAll(reviewerIds);

        Map<UUID, User>   userMap   = userRepository.findAllById(allUserIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u));
        Map<UUID, Clinic> clinicMap = clinicRepository.findAllById(clinicIds).stream()
                .collect(Collectors.toMap(Clinic::getId, c -> c));

        // Records made at the organisation have no clinic — they show (and measure against) the organisation.
        Organisation org = records.stream().anyMatch(a -> a.getClinicId() == null)
                ? organisationRepository.findById(records.get(0).getOrgId()).orElse(null)
                : null;
        String orgName = org != null ? org.getName() : "";

        return records.stream().map(a -> {
            User   u = userMap.get(a.getUserId());
            Clinic c = a.getClinicId() != null ? clinicMap.get(a.getClinicId()) : null;
            String reviewerName = null;
            if (a.getOverrideReviewedBy() != null) {
                User reviewer = userMap.get(a.getOverrideReviewedBy());
                if (reviewer != null) {
                    reviewerName = reviewer.getFirstName() + " " + reviewer.getLastName();
                }
            }
            return AttendanceResponse.from(
                    a,
                    u != null ? u.getFirstName() : "",
                    u != null ? u.getLastName()  : "",
                    a.getClinicId() == null ? orgName : (c != null ? c.getName() : ""),
                    reviewerName,
                    a.getClinicId() == null
                            ? (org == null ? null : distanceBetween(a.getCheckInLat(), a.getCheckInLon(), org.getLatitude(), org.getLongitude()))
                            : (c == null ? null : distanceBetween(a.getCheckInLat(), a.getCheckInLon(), c.getLatitude(), c.getLongitude())));
        }).toList();
    }
}
