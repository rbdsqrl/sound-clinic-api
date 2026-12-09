package com.simplehearing.leave.service;

import com.simplehearing.leave.entity.LeaveCategory;
import com.simplehearing.leave.enums.LeaveValidity;
import com.simplehearing.leave.service.LeavePolicyService.Period;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LeavePeriodTest {

    private static LeaveCategory cat(LeaveValidity v, Integer months) {
        LeaveCategory c = new LeaveCategory();
        c.setValidity(v);
        c.setCycleMonths(months);
        return c;
    }

    @Test
    void yearlyTypeUsesTheLeaveYear() {
        // April-March leave year
        Period p = LeavePolicyService.periodOf(4, cat(LeaveValidity.CYCLE_END, null), LocalDate.of(2027, 2, 1));
        assertEquals(LocalDate.of(2026, 4, 1), p.start());
        assertEquals(LocalDate.of(2027, 3, 31), p.end());
        assertEquals(2026, p.leaveYear());
    }

    @Test
    void carryOverTypeAlsoMeasuresPerLeaveYear() {
        Period p = LeavePolicyService.periodOf(1, cat(LeaveValidity.CARRY_OVER, null), LocalDate.of(2026, 12, 9));
        assertEquals(LocalDate.of(2026, 1, 1), p.start());
        assertEquals(LocalDate.of(2026, 12, 31), p.end());
    }

    @Test
    void threeMonthCycleFollowsTheLeaveYearStart() {
        LeaveCategory c = cat(LeaveValidity.CUSTOM_CYCLE, 3);
        Period a = LeavePolicyService.periodOf(4, c, LocalDate.of(2026, 5, 10));
        assertEquals(LocalDate.of(2026, 4, 1), a.start());
        assertEquals(LocalDate.of(2026, 6, 30), a.end());
        Period b = LeavePolicyService.periodOf(4, c, LocalDate.of(2027, 2, 1));
        assertEquals(LocalDate.of(2027, 1, 1), b.start());
        assertEquals(LocalDate.of(2027, 3, 31), b.end());
        assertEquals(2026, b.leaveYear());   // Jan-Mar 2027 is still leave year 2026-27
    }

    @Test
    void cycleBoundaryDaysBelongToTheRightCycle() {
        LeaveCategory c = cat(LeaveValidity.CUSTOM_CYCLE, 6);
        assertEquals(LocalDate.of(2026, 6, 30), LeavePolicyService.periodOf(1, c, LocalDate.of(2026, 6, 30)).end());
        assertEquals(LocalDate.of(2026, 7, 1), LeavePolicyService.periodOf(1, c, LocalDate.of(2026, 7, 1)).start());
    }

    @Test
    void cycleNotDividingTwelveStaysChained() {
        LeaveCategory c = cat(LeaveValidity.CUSTOM_CYCLE, 5);
        Period p = LeavePolicyService.periodOf(4, c, LocalDate.of(2026, 4, 1));
        assertEquals(LocalDate.of(2026, 2, 1), p.start());   // 310 months after the April 2000 anchor
        assertEquals(LocalDate.of(2026, 6, 30), p.end());
        Period next = LeavePolicyService.periodOf(4, c, p.end().plusDays(1));
        assertEquals(LocalDate.of(2026, 7, 1), next.start());
        assertEquals(LocalDate.of(2026, 11, 30), next.end());
    }
}
