package com.simplehearing.reminder.job;

import com.simplehearing.reminder.service.DailyReminderService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Fires the daily reminders once each: open inquiries at 12:00 noon and tasks at 12:15 PM ({@code app.timezone}, default Asia/Kolkata). */
@Component
public class DailyReminderJob {

    private final DailyReminderService reminderService;

    public DailyReminderJob(DailyReminderService reminderService) {
        this.reminderService = reminderService;
    }

    @Scheduled(cron = "0 15 12 * * *", zone = "${app.timezone:Asia/Kolkata}")
    public void sendTaskReminders() {
        reminderService.sendTaskReminders();
    }

    @Scheduled(cron = "0 0 12 * * *", zone = "${app.timezone:Asia/Kolkata}")
    public void sendInquiryReminders() {
        reminderService.sendInquiryReminders();
    }
}
