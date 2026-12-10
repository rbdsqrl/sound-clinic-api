package com.simplehearing.attendance.entity;

import com.simplehearing.attendance.enums.AttendanceStatus;
import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "attendance")
public class Attendance {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    /** Null when the check-in was at the organisation's own location (see {@link #atOrganisation}). */
    @Column(name = "clinic_id")
    private UUID clinicId;

    /** True when checked in at the organisation's location rather than a clinic — Business Owner only. */
    @Column(name = "at_organisation", nullable = false)
    private boolean atOrganisation = false;

    @Column(name = "attendance_date", nullable = false)
    private LocalDate attendanceDate;

    @Column(name = "check_in_time")
    private Instant checkInTime;

    @Column(name = "check_out_time")
    private Instant checkOutTime;

    @Column(name = "check_in_lat")
    private Double checkInLat;

    @Column(name = "check_in_lon")
    private Double checkInLon;

    @Column(name = "check_out_lat")
    private Double checkOutLat;

    @Column(name = "check_out_lon")
    private Double checkOutLon;

    @Column(name = "geo_verified", nullable = false)
    private boolean geoVerified = false;

    /** Distance between the submitted and enrolled face at check-in / verify — smaller is closer. Null when no face was checked. */
    @Column(name = "face_distance")
    private Double faceDistance;

    /** Why the face check failed at check-in (mismatch distance, camera trouble) — null unless it failed. */
    @Column(name = "face_failure_reason", columnDefinition = "TEXT")
    private String faceFailureReason;

    /** JPEG data URL of the face captured when the check failed — kept only for failures, null otherwise. */
    @Column(name = "face_failure_image", columnDefinition = "TEXT")
    private String faceFailureImage;

    @Column(name = "face_verified", nullable = false)
    private boolean faceVerified = false;

    @Column(name = "face_override", nullable = false)
    private boolean faceOverride = false;

    @Column(name = "override_approved")
    private Boolean overrideApproved;

    @Column(name = "override_reviewed_by")
    private UUID overrideReviewedBy;

    @Column(name = "override_reviewed_at")
    private Instant overrideReviewedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AttendanceStatus status = AttendanceStatus.CHECKED_IN;

    /** True once the Business Owner has corrected the login / logout time by hand (see attendance_edit_history). */
    @Column(name = "manually_edited", nullable = false)
    private boolean manuallyEdited = false;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public Attendance() {}

    public UUID getId() { return id; }
    public UUID getOrgId() { return orgId; }
    public void setOrgId(UUID orgId) { this.orgId = orgId; }
    public UUID getUserId() { return userId; }
    public void setUserId(UUID userId) { this.userId = userId; }
    public UUID getClinicId() { return clinicId; }
    public void setClinicId(UUID clinicId) { this.clinicId = clinicId; }
    public boolean isAtOrganisation() { return atOrganisation; }
    public void setAtOrganisation(boolean atOrganisation) { this.atOrganisation = atOrganisation; }
    public LocalDate getAttendanceDate() { return attendanceDate; }
    public void setAttendanceDate(LocalDate attendanceDate) { this.attendanceDate = attendanceDate; }
    public Instant getCheckInTime() { return checkInTime; }
    public void setCheckInTime(Instant checkInTime) { this.checkInTime = checkInTime; }
    public Instant getCheckOutTime() { return checkOutTime; }
    public void setCheckOutTime(Instant checkOutTime) { this.checkOutTime = checkOutTime; }
    public Double getCheckInLat() { return checkInLat; }
    public void setCheckInLat(Double checkInLat) { this.checkInLat = checkInLat; }
    public Double getCheckInLon() { return checkInLon; }
    public void setCheckInLon(Double checkInLon) { this.checkInLon = checkInLon; }
    public Double getCheckOutLat() { return checkOutLat; }
    public void setCheckOutLat(Double checkOutLat) { this.checkOutLat = checkOutLat; }
    public Double getCheckOutLon() { return checkOutLon; }
    public void setCheckOutLon(Double checkOutLon) { this.checkOutLon = checkOutLon; }
    public boolean isGeoVerified() { return geoVerified; }
    public void setGeoVerified(boolean geoVerified) { this.geoVerified = geoVerified; }
    public Double getFaceDistance() { return faceDistance; }
    public void setFaceDistance(Double faceDistance) { this.faceDistance = faceDistance; }
    public String getFaceFailureReason() { return faceFailureReason; }
    public void setFaceFailureReason(String faceFailureReason) { this.faceFailureReason = faceFailureReason; }
    public String getFaceFailureImage() { return faceFailureImage; }
    public void setFaceFailureImage(String faceFailureImage) { this.faceFailureImage = faceFailureImage; }
    public boolean isFaceVerified() { return faceVerified; }
    public void setFaceVerified(boolean faceVerified) { this.faceVerified = faceVerified; }
    public boolean isFaceOverride() { return faceOverride; }
    public void setFaceOverride(boolean faceOverride) { this.faceOverride = faceOverride; }
    public Boolean getOverrideApproved() { return overrideApproved; }
    public void setOverrideApproved(Boolean overrideApproved) { this.overrideApproved = overrideApproved; }
    public UUID getOverrideReviewedBy() { return overrideReviewedBy; }
    public void setOverrideReviewedBy(UUID overrideReviewedBy) { this.overrideReviewedBy = overrideReviewedBy; }
    public Instant getOverrideReviewedAt() { return overrideReviewedAt; }
    public void setOverrideReviewedAt(Instant overrideReviewedAt) { this.overrideReviewedAt = overrideReviewedAt; }
    public AttendanceStatus getStatus() { return status; }
    public void setStatus(AttendanceStatus status) { this.status = status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public boolean isManuallyEdited() { return manuallyEdited; }
    public void setManuallyEdited(boolean v) { this.manuallyEdited = v; }
}
