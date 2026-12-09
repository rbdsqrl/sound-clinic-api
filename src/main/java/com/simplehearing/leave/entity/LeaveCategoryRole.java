package com.simplehearing.leave.entity;

import com.simplehearing.user.enums.Role;
import jakarta.persistence.*;

import java.util.UUID;

/**
 * How a leave category applies to one role: whether people in that role can use it, and optionally their own yearly
 * allowance in place of the category default. A role with no row is enabled with the default.
 */
@Entity
@Table(name = "leave_category_roles")
public class LeaveCategoryRole {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "category_id", nullable = false)
    private UUID categoryId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private Role role;

    @Column(nullable = false)
    private boolean enabled = true;

    /** Working days per leave year for this role; null = the category's default. */
    @Column(name = "annual_days")
    private Integer annualDays;

    public UUID getId()                    { return id; }
    public UUID getOrgId()                 { return orgId; }
    public void setOrgId(UUID v)           { this.orgId = v; }
    public UUID getCategoryId()            { return categoryId; }
    public void setCategoryId(UUID v)      { this.categoryId = v; }
    public Role getRole()                  { return role; }
    public void setRole(Role v)            { this.role = v; }
    public boolean isEnabled()             { return enabled; }
    public void setEnabled(boolean v)      { this.enabled = v; }
    public Integer getAnnualDays()         { return annualDays; }
    public void setAnnualDays(Integer v)   { this.annualDays = v; }
}
