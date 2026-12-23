package com.simplehearing.sharedmedia.controller;

import com.simplehearing.auth.security.UserPrincipal;
import com.simplehearing.common.dto.ApiResponse;
import com.simplehearing.common.exception.ApiException;
import com.simplehearing.common.exception.ResourceNotFoundException;
import com.simplehearing.patient.entity.Patient;
import com.simplehearing.patient.repository.PatientParentRepository;
import com.simplehearing.patient.repository.PatientRepository;
import com.simplehearing.patient.repository.TherapistPatientRepository;
import com.simplehearing.sharedmedia.SharedMediaMapper;
import com.simplehearing.sharedmedia.dto.SharedMediaResponse;
import com.simplehearing.sharedmedia.entity.SharedMedia;
import com.simplehearing.sharedmedia.enums.SharedMediaDirection;
import com.simplehearing.sharedmedia.repository.SharedMediaRepository;
import com.simplehearing.storage.StorageService;
import com.simplehearing.user.entity.User;
import com.simplehearing.user.enums.Role;
import com.simplehearing.user.repository.UserRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Tag(name = "Shared Media", description = "Files (videos, images, documents) and notes shared between parents and the care team for a patient")
@RestController
@RequestMapping("/api/v1/patients/{patientId}/shared-media")
public class SharedMediaController {

    private final SharedMediaRepository sharedMediaRepository;
    private final PatientRepository patientRepository;
    private final PatientParentRepository patientParentRepository;
    private final TherapistPatientRepository therapistPatientRepository;
    private final UserRepository userRepository;
    private final StorageService storageService;
    private final SharedMediaMapper mapper;
    private final com.simplehearing.notification.EmailService emailService;
    private final com.simplehearing.organisation.repository.OrganisationRepository organisationRepository;

    public SharedMediaController(SharedMediaRepository sharedMediaRepository,
                                  PatientRepository patientRepository,
                                  PatientParentRepository patientParentRepository,
                                  TherapistPatientRepository therapistPatientRepository,
                                  UserRepository userRepository,
                                  StorageService storageService,
                                  SharedMediaMapper mapper,
                                  com.simplehearing.notification.EmailService emailService,
                                  com.simplehearing.organisation.repository.OrganisationRepository organisationRepository) {
        this.sharedMediaRepository = sharedMediaRepository;
        this.patientRepository = patientRepository;
        this.patientParentRepository = patientParentRepository;
        this.therapistPatientRepository = therapistPatientRepository;
        this.userRepository = userRepository;
        this.storageService = storageService;
        this.mapper = mapper;
        this.emailService = emailService;
        this.organisationRepository = organisationRepository;
    }

    @Operation(summary = "List files/notes shared between the parent and the care team for a patient")
    @GetMapping
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PARENT')")
    public ResponseEntity<ApiResponse<List<SharedMediaResponse>>> list(
            @PathVariable UUID patientId,
            @AuthenticationPrincipal UserPrincipal principal) {

        Patient patient = requireAccessible(patientId, principal);

        List<SharedMedia> items = sharedMediaRepository.findByPatientIdOrderByCreatedAtDesc(patient.getId());

        List<SharedMediaResponse> result = mapper.toResponses(items, Map.of());

        return ResponseEntity.ok(ApiResponse.success(result));
    }

    @Operation(summary = "Share a file and/or a note for a patient — video, document or image; file is optional so a note can be shared alone")
    @PostMapping
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PARENT')")
    public ResponseEntity<ApiResponse<SharedMediaResponse>> upload(
            @PathVariable UUID patientId,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "note", required = false) String note,
            @RequestParam(value = "replyTo", required = false) UUID replyTo,
            @AuthenticationPrincipal UserPrincipal principal) throws IOException {

        Patient patient = requireAccessible(patientId, principal);

        boolean hasFile = file != null && !file.isEmpty();
        boolean hasNote = StringUtils.hasText(note);
        if (!hasFile && !hasNote) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Add a file, a note, or both");
        }
        if (hasFile && !isSupportedContentType(file.getContentType())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Unsupported file type — videos, images and documents (PDF, Word, Excel, PowerPoint, text) are supported");
        }

        if (replyTo != null) {
            SharedMedia original = sharedMediaRepository.findById(replyTo)
                    .orElseThrow(() -> new ResourceNotFoundException("Shared media not found"));
            if (!original.getPatientId().equals(patient.getId())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "You can only reply to a post about the same child");
            }
        }

        User actor = principal.getUser();
        SharedMediaDirection direction = actor.hasRole(Role.PARENT)
                ? SharedMediaDirection.PARENT_TO_CLINIC
                : SharedMediaDirection.CLINIC_TO_PARENT;

        SharedMedia media = new SharedMedia();
        media.setOrgId(patient.getOrgId());
        media.setPatientId(patient.getId());
        media.setUploadedBy(principal.getId());
        media.setDirection(direction);
        media.setNote(hasNote ? note : null);
        media.setReplyToId(replyTo);

        if (hasFile) {
            String url = storageService.store(file, "shared-media/" + patientId);
            media.setFileName(file.getOriginalFilename() != null ? file.getOriginalFilename() : "file");
            media.setFileUrl(url);
            media.setContentType(file.getContentType());
            media.setFileSizeBytes(file.getSize());
        }

        SharedMedia saved = sharedMediaRepository.save(media);
        notifyRecipients(saved, patient, actor);
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success(
                mapper.toResponses(List.of(saved), Map.of()).get(0)));
    }

    @Operation(summary = "Mark a shared post as read — only counts when the caller is its intended recipient (the parent for a clinic post, an assigned therapist for a family post); anyone else just gets the post back unchanged")
    @PostMapping("/{id}/read")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PARENT')")
    public ResponseEntity<ApiResponse<SharedMediaResponse>> markRead(
            @PathVariable UUID patientId,
            @PathVariable UUID id,
            @AuthenticationPrincipal UserPrincipal principal) {

        requireAccessible(patientId, principal);

        SharedMedia media = sharedMediaRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Shared media not found"));
        if (!media.getPatientId().equals(patientId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Access denied");
        }

        Role active = principal.getActiveRole();
        boolean isRecipient =
                (media.getDirection() == SharedMediaDirection.CLINIC_TO_PARENT && active == Role.PARENT)
             || (media.getDirection() == SharedMediaDirection.PARENT_TO_CLINIC && active == Role.THERAPIST);
        if (isRecipient && media.getReadAt() == null && !media.getUploadedBy().equals(principal.getId())) {
            media.setReadAt(Instant.now());
            media.setReadBy(principal.getId());
            media = sharedMediaRepository.save(media);
        }

        return ResponseEntity.ok(ApiResponse.success(mapper.toResponses(List.of(media), Map.of()).get(0)));
    }

    @Operation(summary = "Delete a shared file/note — the uploader, or BUSINESS_OWNER/CLINIC_HEAD")
    @DeleteMapping("/{id}")
    @PreAuthorize("hasAnyRole('BUSINESS_OWNER', 'CLINIC_HEAD', 'THERAPIST', 'PARENT')")
    public ResponseEntity<ApiResponse<Void>> delete(
            @PathVariable UUID patientId,
            @PathVariable UUID id,
            @AuthenticationPrincipal UserPrincipal principal) {

        requireAccessible(patientId, principal);

        SharedMedia media = sharedMediaRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Shared media not found"));
        if (!media.getPatientId().equals(patientId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Access denied");
        }

        User actor = principal.getUser();
        boolean isOwner = media.getUploadedBy().equals(principal.getId());
        boolean isAdmin = actor.hasRole(Role.BUSINESS_OWNER) || actor.hasRole(Role.CLINIC_HEAD);
        if (!isOwner && !isAdmin) {
            throw new ApiException(HttpStatus.FORBIDDEN, "You can only delete your own posts");
        }

        if (media.getFileUrl() != null) {
            storageService.delete(media.getFileUrl());
        }
        sharedMediaRepository.delete(media);

        return ResponseEntity.noContent().build();
    }

    /** Emails the other side: the child's parents for a clinic post, the assigned therapists for a family post. */
    private void notifyRecipients(SharedMedia media, Patient patient, User author) {
        try {
            List<UUID> recipientIds;
            if (media.getDirection() == SharedMediaDirection.CLINIC_TO_PARENT) {
                recipientIds = patientParentRepository.findById_PatientId(patient.getId()).stream()
                        .map(pp -> pp.getId().getParentId()).toList();
            } else {
                recipientIds = therapistPatientRepository.findByPatientIdAndIsActive(patient.getId(), true).stream()
                        .map(tp -> tp.getTherapistId()).toList();
            }
            List<String> to = userRepository.findAllById(recipientIds).stream()
                    .filter(User::isActive)
                    .filter(u -> !u.getId().equals(author.getId()))
                    .map(User::getEmail)
                    .filter(StringUtils::hasText)
                    .toList();
            if (to.isEmpty()) return;
            String orgName = organisationRepository.findById(patient.getOrgId()).map(o -> o.getName()).orElse("Simple Hearing");
            emailService.sendSharedMediaNotification(to, author.getFirstName() + " " + author.getLastName(),
                    patient.getFirstName(), media.getNote(), media.getFileUrl() != null, patient.getId().toString(), media.getId().toString(), orgName,
                    media.getReplyToId() != null);
        } catch (RuntimeException e) {
            // A failed email must never fail the share itself.
            org.slf4j.LoggerFactory.getLogger(SharedMediaController.class).warn("Shared-media notification failed", e);
        }
    }

    // ── Content type allowlist ────────────────────────────────────────────────────

    private static final java.util.Set<String> SUPPORTED_DOCUMENT_TYPES = java.util.Set.of(
            "application/pdf",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "text/plain", "text/csv"
    );

    private boolean isSupportedContentType(String contentType) {
        if (contentType == null) return false;
        return contentType.startsWith("video/")
                || contentType.startsWith("image/")
                || SUPPORTED_DOCUMENT_TYPES.contains(contentType);
    }

    // ── Access control ──────────────────────────────────────────────────────────

    private Patient requireAccessible(UUID patientId, UserPrincipal principal) {
        Patient patient = patientRepository.findByIdAndOrgId(patientId, principal.getOrgId())
                .orElseThrow(() -> new ResourceNotFoundException("Patient", patientId));

        User actor = principal.getUser();
        if (actor.hasRole(Role.PARENT)) {
            boolean linked = patientParentRepository.findById_PatientId(patientId).stream()
                    .anyMatch(pp -> pp.getId().getParentId().equals(principal.getId()));
            if (!linked) {
                throw new ApiException(HttpStatus.FORBIDDEN, "You are not linked to this patient");
            }
        } else if (actor.hasRole(Role.THERAPIST)) {
            boolean assigned = therapistPatientRepository.findByPatientIdAndTherapistId(patientId, principal.getId())
                    .map(tp -> tp.isActive())
                    .orElse(false);
            if (!assigned) {
                throw new ApiException(HttpStatus.FORBIDDEN, "You are not assigned to this patient");
            }
        }
        // BUSINESS_OWNER / CLINIC_HEAD — org-wide access, no extra check.

        return patient;
    }
}
