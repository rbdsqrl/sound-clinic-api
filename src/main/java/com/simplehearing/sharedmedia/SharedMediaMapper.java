package com.simplehearing.sharedmedia;

import com.simplehearing.sharedmedia.dto.SharedMediaResponse;
import com.simplehearing.sharedmedia.entity.SharedMedia;
import com.simplehearing.sharedmedia.repository.SharedMediaRepository;
import com.simplehearing.storage.StorageService;
import com.simplehearing.user.entity.User;
import com.simplehearing.user.repository.UserRepository;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Turns posts into responses — resolves uploader/reader names and presigns file links in one batch. */
@Component
public class SharedMediaMapper {

    private final UserRepository userRepository;
    private final StorageService storageService;
    private final SharedMediaRepository sharedMediaRepository;

    public SharedMediaMapper(UserRepository userRepository, StorageService storageService, SharedMediaRepository sharedMediaRepository) {
        this.userRepository = userRepository;
        this.storageService = storageService;
        this.sharedMediaRepository = sharedMediaRepository;
    }

    /** {@code patientNames} (patient id → name) is optional; pass an empty map when the list is for one child. */
    public List<SharedMediaResponse> toResponses(List<SharedMedia> items, Map<UUID, String> patientNames) {
        Set<UUID> userIds = new HashSet<>();
        for (SharedMedia m : items) {
            userIds.add(m.getUploadedBy());
            if (m.getReadBy() != null) userIds.add(m.getReadBy());
        }
        // Originals of any replies, so each reply can quote what it answers.
        Set<UUID> originalIds = items.stream().map(SharedMedia::getReplyToId).filter(java.util.Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, SharedMedia> originals = originalIds.isEmpty() ? Map.of()
                : sharedMediaRepository.findAllById(originalIds).stream().collect(Collectors.toMap(SharedMedia::getId, Function.identity()));
        originals.values().forEach(o -> userIds.add(o.getUploadedBy()));
        Map<UUID, User> users = userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        return items.stream().map(m -> toResponse(m, users, patientNames, originals)).toList();
    }

    private SharedMediaResponse toResponse(SharedMedia m, Map<UUID, User> users, Map<UUID, String> patientNames, Map<UUID, SharedMedia> originals) {
        User uploader = users.get(m.getUploadedBy());
        String uploaderName = uploader != null ? uploader.getFirstName() + " " + uploader.getLastName() : "Unknown";
        User reader = m.getReadBy() != null ? users.get(m.getReadBy()) : null;
        String readerName = reader != null ? reader.getFirstName() + " " + reader.getLastName() : null;
        String url = m.getFileUrl() != null ? storageService.presign(m.getFileUrl(), Duration.ofHours(1)) : null;
        SharedMedia original = m.getReplyToId() != null ? originals.get(m.getReplyToId()) : null;
        User originalAuthor = original != null ? users.get(original.getUploadedBy()) : null;
        String originalSnippet = null;
        if (original != null) {
            String n = original.getNote() != null ? original.getNote().trim() : "";
            originalSnippet = !n.isEmpty() ? (n.length() > 140 ? n.substring(0, 140).stripTrailing() + "…" : n)
                    : original.getFileName() != null ? original.getFileName() : "";
        }
        return SharedMediaResponse.from(m, uploaderName,
                uploader != null ? uploader.getRole() : null,
                uploader != null ? uploader.customRoleOrNull() : null,
                url, readerName, patientNames.get(m.getPatientId()),
                originalAuthor != null ? originalAuthor.getFirstName() + " " + originalAuthor.getLastName() : null,
                originalSnippet, m.getReplyToId() != null && original == null);
    }
}
