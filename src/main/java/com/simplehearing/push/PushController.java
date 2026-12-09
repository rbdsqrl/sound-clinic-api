package com.simplehearing.push;

import com.simplehearing.auth.security.UserPrincipal;
import com.simplehearing.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Tag(name = "Push notifications", description = "Browser / mobile-browser notification subscriptions")
@RestController
@RequestMapping("/api/v1/push")
public class PushController {

    public record SubscribeRequest(@NotBlank String endpoint, @NotBlank String p256dh, @NotBlank String auth) {}
    public record UnsubscribeRequest(@NotBlank String endpoint) {}

    private final PushService pushService;

    public PushController(PushService pushService) {
        this.pushService = pushService;
    }

    @Operation(summary = "VAPID public key the browser needs to subscribe; enabled=false when push isn't configured")
    @GetMapping("/public-key")
    public ResponseEntity<ApiResponse<Map<String, Object>>> publicKey() {
        return ResponseEntity.ok(ApiResponse.success(
                Map.of("enabled", pushService.isEnabled(), "publicKey", pushService.isEnabled() ? pushService.publicKey() : "")));
    }

    @Operation(summary = "Register the caller's current browser/device for notifications")
    @PostMapping("/subscriptions")
    public ResponseEntity<ApiResponse<Void>> subscribe(@Valid @RequestBody SubscribeRequest req,
                                                       @AuthenticationPrincipal UserPrincipal principal,
                                                       HttpServletRequest http) {
        pushService.subscribe(principal.getId(), req.endpoint(), req.p256dh(), req.auth(), http.getHeader("User-Agent"));
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @Operation(summary = "Stop notifications on the caller's current browser/device")
    @PostMapping("/subscriptions/remove")
    public ResponseEntity<ApiResponse<Void>> unsubscribe(@Valid @RequestBody UnsubscribeRequest req,
                                                         @AuthenticationPrincipal UserPrincipal principal) {
        pushService.unsubscribe(principal.getId(), req.endpoint());
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
