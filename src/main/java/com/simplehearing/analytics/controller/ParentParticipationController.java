package com.simplehearing.analytics.controller;

import com.simplehearing.analytics.dto.ParentParticipationResponse;
import com.simplehearing.analytics.service.ParentParticipationService;
import com.simplehearing.auth.security.UserPrincipal;
import com.simplehearing.common.dto.ApiResponse;
import com.simplehearing.common.exception.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.UUID;

@Tag(name = "Analytics", description = "Parent participation")
@RestController
@RequestMapping("/api/v1/analytics")
public class ParentParticipationController {

    private final ParentParticipationService service;

    public ParentParticipationController(ParentParticipationService service) {
        this.service = service;
    }

    @Operation(summary = "Per-case parent participation — home-plan completion, parent-logged practice, media shared, session feedback")
    @PreAuthorize("hasRole('BUSINESS_OWNER')")
    @GetMapping("/parent-participation")
    public ResponseEntity<ApiResponse<ParentParticipationResponse>> parentParticipation(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @AuthenticationPrincipal UserPrincipal principal) {
        UUID orgId = principal.getOrgId();
        if (orgId == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "No organisation on the current account");
        }
        return ResponseEntity.ok(ApiResponse.success(service.get(orgId, from, to)));
    }
}
