package com.simplehearing.attendance.controller;

import com.simplehearing.attendance.dto.AttendanceEditResponse;
import com.simplehearing.attendance.dto.EditAttendanceTimesRequest;
import com.simplehearing.attendance.dto.AttendanceResponse;
import com.simplehearing.attendance.dto.CheckInRequest;
import com.simplehearing.attendance.dto.CheckOutRequest;
import com.simplehearing.attendance.dto.EnrollFaceRequest;
import com.simplehearing.attendance.dto.GeoCheckResponse;
import com.simplehearing.attendance.dto.ReviewOverrideRequest;
import com.simplehearing.attendance.dto.VerifyAttendanceRequest;
import com.simplehearing.attendance.service.AttendanceService;
import com.simplehearing.auth.security.UserPrincipal;
import com.simplehearing.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Tag(name = "Attendance", description = "Attendance check-in, check-out and management")
@RestController
@RequestMapping("/api/v1/attendance")
public class AttendanceController {

    private final AttendanceService attendanceService;

    public AttendanceController(AttendanceService attendanceService) {
        this.attendanceService = attendanceService;
    }

    @Operation(summary = "Check in with optional geo and face verification")
    @PostMapping("/check-in")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PATIENT', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<AttendanceResponse>> checkIn(
            @Valid @RequestBody CheckInRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(attendanceService.checkIn(request, principal)));
    }

    @Operation(summary = "Check out")
    @PostMapping("/check-out")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PATIENT', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<AttendanceResponse>> checkOut(
            @Valid @RequestBody CheckOutRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(attendanceService.checkOut(request, principal)));
    }

    @Operation(summary = "Retry geo and face verification for today's record")
    @PatchMapping("/today/verify")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PATIENT', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<AttendanceResponse>> verifyToday(
            @RequestBody VerifyAttendanceRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(attendanceService.verifyToday(request, principal)));
    }

    @Operation(summary = "Live distance/verified preview against the check-in reference (a clinic, or the organisation's own address when `atOrganisation` — Business Owner only) — no attendance record is touched")
    @GetMapping("/geo-check")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PATIENT', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<GeoCheckResponse>> geoCheck(
            @RequestParam(required = false) UUID clinicId,
            @RequestParam(defaultValue = "false") boolean atOrganisation,
            @RequestParam double latitude,
            @RequestParam double longitude,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(
                attendanceService.previewGeoCheck(clinicId, atOrganisation, latitude, longitude, principal)));
    }

    @Operation(summary = "Get today's attendance record for the caller")
    @GetMapping("/today")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PATIENT', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<AttendanceResponse>> today(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(attendanceService.getToday(principal)));
    }

    @Operation(summary = "The caller's latest earlier day that was never checked out, or null — drives the missed-check-out warning")
    @GetMapping("/pending-checkout")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PATIENT', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<AttendanceResponse>> pendingCheckout(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(attendanceService.getPendingCheckout(principal)));
    }

    @Operation(summary = "List caller's own attendance history")
    @GetMapping("/my")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PATIENT', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<List<AttendanceResponse>>> listMine(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(attendanceService.listMine(principal)));
    }

    @Operation(summary = "List all attendance records in the org — Business Owner only")
    @GetMapping
    @PreAuthorize("hasRole('BUSINESS_OWNER')")
    public ResponseEntity<ApiResponse<List<AttendanceResponse>>> listAll(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(
                attendanceService.listForOrg(principal.getOrgId(), from, to)));
    }

    @Operation(summary = "Enroll face descriptor for the caller (one-time setup)")
    @PostMapping("/enroll-face")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PATIENT', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<Void>> enrollFace(
            @Valid @RequestBody EnrollFaceRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        List<List<Double>> samples = request.faceDescriptors() != null && !request.faceDescriptors().isEmpty()
                ? request.faceDescriptors()
                : (request.faceDescriptor() != null && !request.faceDescriptor().isEmpty() ? List.of(request.faceDescriptor()) : List.of());
        attendanceService.enrollFace(samples, request.faceModel(), principal);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @Operation(summary = "Does this captured face match the caller's enrolled one? A preview shown before check-in — nothing is recorded")
    @PostMapping("/face-check")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PATIENT', 'OFFICE_ADMIN')")
    public ResponseEntity<ApiResponse<com.simplehearing.attendance.dto.FaceCheckResponse>> faceCheck(
            @Valid @RequestBody com.simplehearing.attendance.dto.FaceCheckRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(attendanceService.previewFace(request.faceDescriptor(), request.faceModel(), principal)));
    }

    @Operation(summary = "One attendance record, for the review page linked from the unverified check-in email — Business Owner only")
    @GetMapping("/{id}")
    @PreAuthorize("hasRole('BUSINESS_OWNER')")
    public ResponseEntity<ApiResponse<AttendanceResponse>> getOne(
            @PathVariable UUID id,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(attendanceService.getForReview(id, principal)));
    }

    @Operation(summary = "Review a face-override check-in (approve or reject) — Business Owner only")
    @PatchMapping("/{id}/review-override")
    @PreAuthorize("hasRole('BUSINESS_OWNER')")
    public ResponseEntity<ApiResponse<AttendanceResponse>> reviewOverride(
            @PathVariable UUID id,
            @RequestBody ReviewOverrideRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(
                attendanceService.reviewOverride(id, request.approved(), principal)));
    }

    @Operation(summary = "Correct a record's login / logout time — Business Owner only; the change is kept in the record's edit history")
    @PatchMapping("/{id}/times")
    @PreAuthorize("hasRole('BUSINESS_OWNER')")
    public ResponseEntity<ApiResponse<AttendanceResponse>> editTimes(
            @PathVariable UUID id,
            @Valid @RequestBody EditAttendanceTimesRequest request,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(attendanceService.editTimes(id, request, principal)));
    }

    @Operation(summary = "The manual corrections made to a record, newest first — Business Owner only")
    @GetMapping("/{id}/history")
    @PreAuthorize("hasRole('BUSINESS_OWNER')")
    public ResponseEntity<ApiResponse<List<AttendanceEditResponse>>> editHistory(
            @PathVariable UUID id,
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(ApiResponse.success(attendanceService.editHistory(id, principal)));
    }
}
