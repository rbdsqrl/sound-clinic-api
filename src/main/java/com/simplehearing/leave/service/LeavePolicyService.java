package com.simplehearing.leave.service;

import com.simplehearing.common.exception.ApiException;
import com.simplehearing.holiday.entity.PublicHoliday;
import com.simplehearing.holiday.repository.PublicHolidayRepository;
import com.simplehearing.leave.dto.LeavePolicyDtos.Balance;
import com.simplehearing.leave.dto.LeaveResponse;
import com.simplehearing.leave.entity.Leave;
import com.simplehearing.leave.entity.LeaveAllocation;
import com.simplehearing.leave.entity.LeaveCategory;
import com.simplehearing.leave.entity.LeaveCategoryRole;
import com.simplehearing.leave.repository.LeaveCategoryRoleRepository;
import com.simplehearing.user.entity.User;
import com.simplehearing.user.enums.Role;
import com.simplehearing.user.repository.UserRepository;
import com.simplehearing.leave.enums.LeaveStatus;
import com.simplehearing.leave.enums.LeaveValidity;
import com.simplehearing.leave.repository.LeaveAllocationRepository;
import com.simplehearing.leave.repository.LeaveCategoryRepository;
import com.simplehearing.leave.repository.LeaveRepository;
import com.simplehearing.organisation.entity.Organisation;
import com.simplehearing.organisation.repository.OrganisationRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Leave quotas: categories with a yearly allowance (overridable per person), and balances computed from
 * approved and pending leave. Only working days count — weekly off days and public holidays inside a
 * leave range don't use up the allowance.
 */
@Service
public class LeavePolicyService {

    private final LeaveCategoryRepository categoryRepository;
    private final LeaveAllocationRepository allocationRepository;
    private final LeaveRepository leaveRepository;
    private final OrganisationRepository organisationRepository;
    private final PublicHolidayRepository holidayRepository;
    private final LeaveCategoryRoleRepository roleRuleRepository;
    private final UserRepository userRepository;

    public LeavePolicyService(LeaveCategoryRepository categoryRepository, LeaveAllocationRepository allocationRepository,
                              LeaveRepository leaveRepository, OrganisationRepository organisationRepository,
                              PublicHolidayRepository holidayRepository,
                              LeaveCategoryRoleRepository roleRuleRepository, UserRepository userRepository) {
        this.categoryRepository = categoryRepository;
        this.allocationRepository = allocationRepository;
        this.leaveRepository = leaveRepository;
        this.organisationRepository = organisationRepository;
        this.holidayRepository = holidayRepository;
        this.roleRuleRepository = roleRuleRepository;
        this.userRepository = userRepository;
    }

    // ── Leave year ───────────────────────────────────────────────────────────

    private Organisation org(UUID orgId) {
        return organisationRepository.findById(orgId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "Organisation not found"));
    }

    public int yearStartMonth(UUID orgId) { return org(orgId).getLeaveYearStartMonth(); }

    /** The calendar year a leave year starts in, for the leave year containing {@code date}. */
    public int leaveYearOf(UUID orgId, LocalDate date) {
        return date.getMonthValue() >= yearStartMonth(orgId) ? date.getYear() : date.getYear() - 1;
    }

    public LocalDate yearStart(UUID orgId, int year) { return LocalDate.of(year, yearStartMonth(orgId), 1); }

    public LocalDate yearEnd(UUID orgId, int year) { return yearStart(orgId, year).plusYears(1).minusDays(1); }

    // ── Working days ─────────────────────────────────────────────────────────

    private Set<LocalDate> holidayDates(UUID orgId, LocalDate from, LocalDate to) {
        return holidayRepository.findByOrgIdAndHolidayDateBetweenOrderByHolidayDateAsc(orgId, from, to).stream()
                .map(PublicHoliday::getHolidayDate).collect(Collectors.toSet());
    }

    private static int countWorking(Set<DayOfWeek> off, Set<LocalDate> holidays, LocalDate from, LocalDate to) {
        int n = 0;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (!off.contains(d.getDayOfWeek()) && !holidays.contains(d)) n++;
        }
        return n;
    }

    /** Working days in [from, to] inclusive. */
    public int workingDays(UUID orgId, LocalDate from, LocalDate to) {
        return countWorking(org(orgId).getWeeklyOffDays(), holidayDates(orgId, from, to), from, to);
    }

    // ── Categories ───────────────────────────────────────────────────────────

    public List<LeaveCategory> activeCategories(UUID orgId) {
        return categoryRepository.findByOrgIdAndIsActiveTrueOrderByNameAsc(orgId);
    }

    /** category -> role -> rule, for the whole organisation. A missing entry means enabled with the default allowance. */
    public Map<UUID, Map<Role, LeaveCategoryRole>> roleRules(UUID orgId) {
        Map<UUID, Map<Role, LeaveCategoryRole>> out = new HashMap<>();
        for (LeaveCategoryRole r : roleRuleRepository.findByOrgId(orgId)) {
            out.computeIfAbsent(r.getCategoryId(), k -> new EnumMap<>(Role.class)).put(r.getRole(), r);
        }
        return out;
    }

    private static boolean enabledFor(Map<UUID, Map<Role, LeaveCategoryRole>> rules, UUID categoryId, Role role) {
        LeaveCategoryRole r = rules.getOrDefault(categoryId, Map.of()).get(role);
        return r == null || r.isEnabled();
    }

    /** The active categories people in {@code role} may use — those not switched off for that role. */
    public List<LeaveCategory> activeCategoriesForRole(UUID orgId, Role role) {
        Map<UUID, Map<Role, LeaveCategoryRole>> rules = roleRules(orgId);
        return activeCategories(orgId).stream().filter(c -> enabledFor(rules, c.getId(), role)).toList();
    }

    // ── Periods ──────────────────────────────────────────────────────────────

    /** The stretch a balance is measured over: a leave year, or a custom cycle. {@code leaveYear} is the leave year containing its start. */
    public record Period(LocalDate start, LocalDate end, int leaveYear) {}

    private static int leaveYearOf(int startMonth, LocalDate date) {
        return date.getMonthValue() >= startMonth ? date.getYear() : date.getYear() - 1;
    }

    static Period periodOf(int startMonth, LeaveCategory c, LocalDate ref) {
        if (c.getValidity() == LeaveValidity.CUSTOM_CYCLE && c.getCycleMonths() != null && c.getCycleMonths() > 0) {
            // Cycles of N months chained from a fixed anchor on the leave-year start month, so they stay in step across years.
            int n = c.getCycleMonths();
            LocalDate anchor = LocalDate.of(2000, startMonth, 1);
            long months = java.time.temporal.ChronoUnit.MONTHS.between(anchor, ref.withDayOfMonth(1));
            LocalDate start = anchor.plusMonths(Math.floorDiv(months, (long) n) * n);
            return new Period(start, start.plusMonths(n).minusDays(1), leaveYearOf(startMonth, start));
        }
        int y = leaveYearOf(startMonth, ref);
        LocalDate ys = LocalDate.of(y, startMonth, 1);
        return new Period(ys, ys.plusYears(1).minusDays(1), y);
    }

    /** The leave year a carry-over type started accruing in — when it was created. */
    private static int createdLeaveYear(int startMonth, LeaveCategory c) {
        LocalDate created = c.getCreatedAt() == null ? LocalDate.now() : c.getCreatedAt().atZone(java.time.ZoneOffset.UTC).toLocalDate();
        return leaveYearOf(startMonth, created);
    }

    // ── Balance working data ─────────────────────────────────────────────────

    /** Everything a balance calculation reads, loaded once per request rather than once per person and category. */
    private static final class Ctx {
        UUID orgId; int startMonth;
        Set<DayOfWeek> off; Set<LocalDate> holidays;
        Map<UUID, List<Leave>> leavesByUser = new HashMap<>();
        Map<String, Integer> overrides = new HashMap<>();          // userId|categoryId|leaveYear -> days
        Map<UUID, Map<Role, LeaveCategoryRole>> rules;
        Map<UUID, Role> roleOf;
    }

    private Ctx loadCtx(UUID orgId, Collection<UUID> userIds, LocalDate from, LocalDate to) {
        Ctx c = new Ctx();
        c.orgId = orgId;
        Organisation o = org(orgId);
        c.startMonth = o.getLeaveYearStartMonth();
        c.off = o.getWeeklyOffDays();
        c.holidays = holidayDates(orgId, from, to);
        c.rules = roleRules(orgId);
        c.roleOf = userRepository.findAllById(userIds).stream().collect(Collectors.toMap(User::getId, User::getRole));
        for (LeaveAllocation a : allocationRepository.findByOrgIdAndLeaveYearBetweenAndUserIdIn(
                orgId, leaveYearOf(c.startMonth, from), leaveYearOf(c.startMonth, to), userIds)) {
            c.overrides.put(a.getUserId() + "|" + a.getCategoryId() + "|" + a.getLeaveYear(), a.getDays());
        }
        for (Leave l : leaveRepository.findOverlapping(orgId, userIds, List.of(LeaveStatus.APPROVED, LeaveStatus.PENDING), from, to)) {
            if (l.getCategoryId() != null) c.leavesByUser.computeIfAbsent(l.getTherapistId(), k -> new ArrayList<>()).add(l);
        }
        return c;
    }

    /** {approved, pending} working days of a person's leave of this category inside [from, to]. */
    private static int[] usedIn(Ctx c, UUID userId, UUID categoryId, LocalDate from, LocalDate to) {
        int[] u = new int[2];
        for (Leave l : c.leavesByUser.getOrDefault(userId, List.of())) {
            if (!categoryId.equals(l.getCategoryId())) continue;
            LocalDate s = l.getLeaveDate().isBefore(from) ? from : l.getLeaveDate();
            LocalDate e = l.getEndDate().isAfter(to) ? to : l.getEndDate();
            if (s.isAfter(e)) continue;
            u[l.getStatus() == LeaveStatus.APPROVED ? 0 : 1] += countWorking(c.off, c.holidays, s, e);
        }
        return u;
    }

    /** The days a person gets for a category in a leave year, before any carry-over: their own allocation, else their role's, else the default. */
    private static Integer baseDays(Ctx c, UUID userId, LeaveCategory cat, int leaveYear) {
        Integer own = c.overrides.get(userId + "|" + cat.getId() + "|" + leaveYear);
        if (own != null) return own;
        Role role = c.roleOf.get(userId);
        LeaveCategoryRole rule = role == null ? null : c.rules.getOrDefault(cat.getId(), Map.of()).get(role);
        return rule != null && rule.getAnnualDays() != null ? rule.getAnnualDays() : cat.getAnnualDays();
    }

    /** Unused days a CARRY_OVER type rolls into {@code leaveYear} from all earlier years since it was created. */
    private static int carriedInto(Ctx c, UUID userId, LeaveCategory cat, int leaveYear) {
        int carried = 0;
        for (int y = Math.max(createdLeaveYear(c.startMonth, cat), leaveYear - 10); y < leaveYear; y++) {
            Integer base = baseDays(c, userId, cat, y);
            if (base == null) { carried = 0; continue; }            // an unlimited year has nothing to carry
            LocalDate ys = LocalDate.of(y, c.startMonth, 1);
            int[] u = usedIn(c, userId, cat.getId(), ys, ys.plusYears(1).minusDays(1));
            carried = Math.max(0, base + carried - u[0] - u[1]);
        }
        return carried;
    }

    private static Balance balanceFor(Ctx c, UUID userId, LeaveCategory cat, Period p) {
        Integer base = baseDays(c, userId, cat, p.leaveYear());
        boolean custom = c.overrides.containsKey(userId + "|" + cat.getId() + "|" + p.leaveYear());
        int carried = cat.getValidity() == LeaveValidity.CARRY_OVER && base != null ? carriedInto(c, userId, cat, p.leaveYear()) : 0;
        Integer allocated = base == null ? null : base + carried;
        int[] u = usedIn(c, userId, cat.getId(), p.start(), p.end());
        return new Balance(cat.getId(), cat.getName(), allocated, u[0], u[1],
                allocated == null ? null : allocated - u[0] - u[1], custom, cat.getValidity(),
                p.start(), p.end(), cat.getValidity() == LeaveValidity.CARRY_OVER ? null : p.end(), carried);
    }

    // ── Balances ─────────────────────────────────────────────────────────────

    /** Each person's balance per category they may use, for a leave year (a custom-cycle type shows the cycle current in that year). */
    public Map<UUID, List<Balance>> balances(UUID orgId, Collection<UUID> userIds, int year) {
        Map<UUID, List<Balance>> out = new HashMap<>();
        if (userIds.isEmpty()) return out;

        List<LeaveCategory> categories = activeCategories(orgId);
        int sm = yearStartMonth(orgId);
        LocalDate today = LocalDate.now();
        LocalDate ref = leaveYearOf(sm, today) == year ? today : LocalDate.of(year, sm, 1);

        int earliest = year;
        for (LeaveCategory cat : categories) {
            if (cat.getValidity() == LeaveValidity.CARRY_OVER) earliest = Math.min(earliest, Math.max(createdLeaveYear(sm, cat), year - 10));
        }
        LocalDate from = LocalDate.of(earliest, sm, 1).minusYears(1);
        LocalDate to = LocalDate.of(year, sm, 1).plusYears(2);
        Ctx ctx = loadCtx(orgId, userIds, from, to);

        for (UUID userId : userIds) {
            Role role = ctx.roleOf.get(userId);
            List<Balance> list = new ArrayList<>();
            for (LeaveCategory cat : categories) {
                if (role != null && !enabledFor(ctx.rules, cat.getId(), role)) continue;   // switched off for this person's role
                list.add(balanceFor(ctx, userId, cat, periodOf(sm, cat, ref)));
            }
            out.put(userId, list);
        }
        return out;
    }

    /**
     * Rejects a leave request that would take a person past their allowance — checked per period (leave year, or custom
     * cycle) the request touches, so one spanning two periods draws on each one's balance for its own days.
     * No-op for a category with no limit.
     */
    public void assertWithinBalance(UUID orgId, UUID userId, LeaveCategory category, LocalDate from, LocalDate to) {
        int sm = yearStartMonth(orgId);
        int earliest = category.getValidity() == LeaveValidity.CARRY_OVER
                ? Math.min(leaveYearOf(sm, from), Math.max(createdLeaveYear(sm, category), leaveYearOf(sm, from) - 10)) : leaveYearOf(sm, from);
        Ctx ctx = loadCtx(orgId, List.of(userId), LocalDate.of(earliest, sm, 1).minusYears(1), to.plusYears(1));

        for (LocalDate ref = from; !ref.isAfter(to); ) {
            Period p = periodOf(sm, category, ref);
            int requested = countWorking(ctx.off, ctx.holidays, from.isAfter(p.start()) ? from : p.start(), to.isBefore(p.end()) ? to : p.end());
            if (requested > 0) {
                Balance b = balanceFor(ctx, userId, category, p);
                if (b.remaining() != null && requested > b.remaining()) {
                    throw new ApiException(HttpStatus.CONFLICT,
                            "That's " + requested + " working day" + (requested == 1 ? "" : "s") + " of " + category.getName()
                                    + " but only " + Math.max(0, b.remaining()) + " "
                                    + (b.remaining() == 1 ? "is" : "are") + " left for " + periodLabel(sm, category, p) + ".");
                }
            }
            ref = p.end().plusDays(1);
        }
    }

    private String periodLabel(int sm, LeaveCategory c, Period p) {
        if (c.getValidity() == LeaveValidity.CUSTOM_CYCLE) {
            java.time.format.DateTimeFormatter f = java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy");
            return "the cycle " + p.start().format(f) + " – " + p.end().format(f);
        }
        return sm == 1 ? String.valueOf(p.leaveYear()) : p.leaveYear() + "-" + String.valueOf(p.leaveYear() + 1).substring(2);
    }

    // ── Response enrichment ──────────────────────────────────────────────────

    /** Adds the category name and working-day count to leave responses. */
    public List<LeaveResponse> enrich(UUID orgId, List<LeaveResponse> leaves) {
        if (leaves.isEmpty()) return leaves;
        Map<UUID, String> names = categoryRepository.findByOrgIdOrderByNameAsc(orgId).stream()
                .collect(Collectors.toMap(LeaveCategory::getId, LeaveCategory::getName));
        LocalDate min = leaves.stream().map(LeaveResponse::leaveDate).min(Comparator.naturalOrder()).orElseThrow();
        LocalDate max = leaves.stream().map(LeaveResponse::endDate).max(Comparator.naturalOrder()).orElseThrow();
        Set<DayOfWeek> off = org(orgId).getWeeklyOffDays();
        Set<LocalDate> holidays = holidayDates(orgId, min, max);
        return leaves.stream()
                .map(l -> l.withCategory(l.categoryId() != null ? names.get(l.categoryId()) : null,
                        countWorking(off, holidays, l.leaveDate(), l.endDate())))
                .toList();
    }
}
