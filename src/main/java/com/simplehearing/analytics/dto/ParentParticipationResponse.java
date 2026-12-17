package com.simplehearing.analytics.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Business Owner "Parent Participation" view — one row per active case showing how much the
 * linked parents took part in the [from, to] window.
 */
public record ParentParticipationResponse(Totals totals, List<Row> rows) {

    public record Totals(
            int activeCases,
            /** Cases where a parent did at least one thing (log, share, feedback) in the window. */
            int casesWithParentActivity,
            int activitiesAssigned,
            int activitiesCompleted,
            int parentActivityLogs,
            int mediaShared,
            int sessionFeedback,
            int concernsRaised,
            int reviewMeetingFeedback
    ) {}

    public record Row(
            UUID patientId,
            String patientName,
            List<String> parentNames,
            /** Home-plan activities assigned in the window (excluding discontinued). */
            int activitiesAssigned,
            /** Home-plan activities marked completed in the window. */
            int activitiesCompleted,
            /** Practice attempts logged by a linked parent in the window. */
            int parentActivityLogs,
            /** Videos/photos/notes a parent sent to the clinic in the window. */
            int mediaShared,
            /** Session feedback messages a parent wrote in the window. */
            int sessionFeedback,
            /** Concerns a parent raised in the window. */
            int concernsRaised,
            /** Review meetings where a parent submitted feedback in the window. */
            int reviewMeetingFeedback,
            /** Most recent parent action of the three kinds above in the window; null if none. */
            Instant lastParentActivityAt
    ) {}
}
