package com.simplehearing.leave.repository;

import com.simplehearing.leave.entity.LeaveCategoryRole;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface LeaveCategoryRoleRepository extends JpaRepository<LeaveCategoryRole, UUID> {
    List<LeaveCategoryRole> findByOrgId(UUID orgId);
    Optional<LeaveCategoryRole> findByCategoryIdAndRole(UUID categoryId, com.simplehearing.user.enums.Role role);
}
