package com.simplehearing.task.enums;

public enum RecurrenceFrequency {
    /** Every day. */
    DAILY,
    /** On chosen days of the week. */
    WEEKLY,
    /** On chosen dates of the month (e.g. the 1st and 15th) — a date a short month lacks falls on its last day. */
    MONTHLY_DATE,
    /** On chosen weekday positions each month (e.g. the 1st and 3rd Wednesday, or the last Friday). */
    MONTHLY_WEEKDAY
}
