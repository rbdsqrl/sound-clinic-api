package com.simplehearing.task.service;

import com.simplehearing.task.entity.TaskRecurrence;
import com.simplehearing.task.enums.RecurrenceFrequency;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TaskRecurrenceRuleTest {

    private static TaskRecurrence rule(RecurrenceFrequency f, List<DayOfWeek> days, List<Integer> monthDays, List<Integer> positions) {
        TaskRecurrence r = new TaskRecurrence();
        r.setFrequency(f);
        r.setWeekdaySet(days);
        r.setMonthDaySet(monthDays);
        r.setWeekPositionSet(positions);
        return r;
    }

    @Test
    void dailyMatchesEveryDay() {
        TaskRecurrence r = rule(RecurrenceFrequency.DAILY, List.of(), List.of(), List.of());
        assertTrue(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 9)));
        assertTrue(TaskRecurrenceService.occursOn(r, LocalDate.of(2027, 2, 28)));
    }

    @Test
    void weeklyMatchesChosenDaysOnly() {
        TaskRecurrence r = rule(RecurrenceFrequency.WEEKLY, List.of(DayOfWeek.MONDAY, DayOfWeek.THURSDAY), List.of(), List.of());
        assertTrue(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 7)));    // Mon
        assertTrue(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 10)));   // Thu
        assertFalse(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 9)));   // Wed
    }

    @Test
    void monthlyDatesMatchAndShortMonthsFallBackToLastDay() {
        TaskRecurrence r = rule(RecurrenceFrequency.MONTHLY_DATE, List.of(), List.of(1, 31), List.of());
        assertTrue(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 1)));
        assertTrue(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 31)));
        assertTrue(TaskRecurrenceService.occursOn(r, LocalDate.of(2027, 2, 28)));    // no 31st in Feb -> last day
        assertFalse(TaskRecurrenceService.occursOn(r, LocalDate.of(2027, 2, 27)));
        assertFalse(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 15)));
    }

    @Test
    void firstAndThirdWednesdayOfEachMonth() {
        TaskRecurrence r = rule(RecurrenceFrequency.MONTHLY_WEEKDAY, List.of(DayOfWeek.WEDNESDAY), List.of(), List.of(1, 3));
        // December 2026 Wednesdays: 2, 9, 16, 23, 30
        assertTrue(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 2)));
        assertFalse(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 9)));
        assertTrue(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 16)));
        assertFalse(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 23)));
        assertFalse(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 30)));
        assertFalse(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 3)));   // Thursday
    }

    @Test
    void lastFridayOfTheMonth() {
        TaskRecurrence r = rule(RecurrenceFrequency.MONTHLY_WEEKDAY, List.of(DayOfWeek.FRIDAY), List.of(), List.of(-1));
        assertTrue(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 25)));   // last Friday of Dec 2026
        assertFalse(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 18)));
        assertTrue(TaskRecurrenceService.occursOn(r, LocalDate.of(2027, 1, 29)));    // last Friday of Jan 2027
    }

    @Test
    void fifthWeekdayIsOnlyReachableAsLast() {
        TaskRecurrence r = rule(RecurrenceFrequency.MONTHLY_WEEKDAY, List.of(DayOfWeek.WEDNESDAY), List.of(), List.of(4, -1));
        assertTrue(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 23)));   // 4th Wednesday
        assertTrue(TaskRecurrenceService.occursOn(r, LocalDate.of(2026, 12, 30)));   // 5th, but also the last
    }
}
