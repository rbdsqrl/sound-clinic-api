package com.simplehearing.task.job;

import com.simplehearing.task.service.TaskRecurrenceService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Hourly (at :05), so each organisation's new day is picked up just after its own midnight; idempotent per day. */
@Component
public class TaskRecurrenceJob {

    private final TaskRecurrenceService service;

    public TaskRecurrenceJob(TaskRecurrenceService service) {
        this.service = service;
    }

    @Scheduled(cron = "0 5 * * * *")
    public void generate() {
        service.generateDue();
    }
}
