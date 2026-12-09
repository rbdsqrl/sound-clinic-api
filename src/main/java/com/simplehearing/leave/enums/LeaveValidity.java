package com.simplehearing.leave.enums;

/** What happens to a leave type's unused days. */
public enum LeaveValidity {
    /** Expire when the leave year ends — the allowance renews each leave year. */
    CYCLE_END,
    /** Unused days roll over into the next leave year, adding to its allowance. */
    CARRY_OVER,
    /** The allowance renews every {@code cycleMonths} months on its own cycle instead of yearly. */
    CUSTOM_CYCLE
}
