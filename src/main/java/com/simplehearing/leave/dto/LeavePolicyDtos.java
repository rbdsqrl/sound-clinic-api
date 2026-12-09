package com.simplehearing.leave.dto;

import com.simplehearing.user.enums.Role;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Request/response shapes for leave categories, allocations and balances. */
public final class LeavePolicyDtos {
    private LeavePolicyDtos() {}

    /**
     * @param role        a staff role
     * @param enabled     false = people in this role can't use the category
     * @param annualDays  this role's own working days per year; null = the category's default
     */
    public record RoleRule(@NotNull Role role, boolean enabled, @Min(0) @Max(366) Integer annualDays) {}

    /** {@code roleRules} lists every staff role (enabled with a null allowance when never customised) — empty for a non-admin caller. */
    public record CategoryResponse(UUID id, String name, Integer annualDays, boolean active, List<RoleRule> roleRules) {}

    public record UpdateRoleRulesRequest(@NotNull @Valid List<RoleRule> rules) {}

    public record CreateCategoryRequest(
            @NotBlank @Size(max = 80) String name,
            /** Days per leave year each person gets by default; omit for no limit. */
            @Min(0) @Max(366) Integer annualDays) {}

    public record UpdateCategoryRequest(
            @Size(max = 80) String name,
            @Min(0) @Max(366) Integer annualDays,
            /** True removes the yearly limit (annualDays is then ignored). */
            Boolean clearAnnualDays,
            Boolean active) {}

    public record SettingsDto(@Min(1) @Max(12) int yearStartMonth) {}

    public record UpsertAllocationRequest(
            @NotNull UUID userId,
            @NotNull UUID categoryId,
            /** The calendar year the leave year starts in. */
            @NotNull Integer year,
            /** Null removes this person's override, restoring the category default. */
            @Min(0) @Max(366) Integer days) {}

    /**
     * One category's position for one person in one leave year.
     *
     * @param allocated  days available this year; null = no limit
     * @param used       working days of approved leave
     * @param pending    working days awaiting approval
     * @param remaining  allocated - used - pending; null when there's no limit
     * @param custom     true when this person's allocation overrides the category default
     */
    public record Balance(UUID categoryId, String categoryName, Integer allocated, int used, int pending,
                          Integer remaining, boolean custom) {}

    public record PersonBalances(UUID userId, String name, String role, String customRole, List<Balance> balances,
                                 int pendingRequests, int approvedRequests, int rejectedRequests) {}

    public record BalancesResponse(int year, LocalDate yearStart, LocalDate yearEnd, List<PersonBalances> people) {}

    public record MyBalancesResponse(int year, LocalDate yearStart, LocalDate yearEnd, List<Balance> balances) {}
}
