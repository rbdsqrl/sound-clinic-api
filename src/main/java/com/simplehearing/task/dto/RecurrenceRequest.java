package com.simplehearing.task.dto;

import com.simplehearing.task.enums.RecurrenceFrequency;
import jakarta.validation.constraints.NotNull;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;

/**
 * How a new task repeats. The task's own due date is the first occurrence; each later occurrence is created on its day.
 *
 * @param weekdays      WEEKLY and MONTHLY_WEEKDAY: the days of the week
 * @param monthDays     MONTHLY_DATE: dates of the month, 1–31 (omit to repeat on the first due date's day of the month)
 * @param weekPositions MONTHLY_WEEKDAY: which of those weekdays in the month — 1, 2, 3, 4, or -1 for the last
 * @param endDate       optional last day a new occurrence may be created; omit to repeat until stopped
 */
public record RecurrenceRequest(
        @NotNull RecurrenceFrequency frequency,
        List<DayOfWeek> weekdays,
        List<Integer> monthDays,
        List<Integer> weekPositions,
        LocalDate endDate
) {}
