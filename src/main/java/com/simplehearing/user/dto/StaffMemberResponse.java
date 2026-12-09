package com.simplehearing.user.dto;

import com.simplehearing.user.entity.User;
import com.simplehearing.user.enums.Gender;
import com.simplehearing.user.enums.Role;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

public record StaffMemberResponse(
        UUID id,
        UUID orgId,
        UUID clinicId,
        String email,
        String firstName,
        String lastName,
        String phone,
        LocalDate dateOfBirth,
        Gender gender,
        Role role,
        String customRole,
        Set<Role> additionalRoles,
        boolean isActive,
        boolean faceEnrolled,
        /** Which model the enrolled face was made with ("sface" / "dlib"); null when no face is enrolled. */
        String faceModel,
        int caseCount,
        Instant createdAt
) {
    public static StaffMemberResponse from(User user, int caseCount) {
        return new StaffMemberResponse(
                user.getId(),
                user.getOrgId(),
                user.getClinicId(),
                user.getEmail(),
                user.getFirstName(),
                user.getLastName(),
                user.getPhone(),
                user.getDateOfBirth(),
                user.getGender(),
                user.getRole(),
                user.customRoleOrNull(),
                user.getAdditionalRoles(),
                user.isActive(),
                user.getFaceDescriptor() != null,
                com.simplehearing.attendance.service.FaceTemplates.modelOf(user.getFaceDescriptor()),
                caseCount,
                user.getCreatedAt()
        );
    }
}
