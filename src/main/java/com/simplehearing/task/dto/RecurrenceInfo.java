package com.simplehearing.task.dto;

import com.simplehearing.task.entity.TaskRecurrence;
import com.simplehearing.task.enums.RecurrenceFrequency;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;

/** A task's repeat rule as shown on the task. */
public record RecurrenceInfo(
        RecurrenceFrequency frequency,
        List<DayOfWeek> weekdays,
        List<Integer> monthDays,
        List<Integer> weekPositions,
        LocalDate endDate,
        /** False once the series has been stopped or has reached its end date. */
        boolean active
) {
    public static RecurrenceInfo from(TaskRecurrence r) {
        return new RecurrenceInfo(r.getFrequency(),
                r.weekdaySet().stream().sorted().toList(),
                r.monthDaySet().stream().sorted().toList(),
                r.weekPositionSet().stream().sorted().toList(),
                r.getEndDate(), r.isActive());
    }
}
