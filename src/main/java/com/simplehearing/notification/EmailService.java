package com.simplehearing.notification;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.simplehearing.user.enums.Role;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

@Service
public class EmailService {

    private static final Logger log = LoggerFactory.getLogger(EmailService.class);
    private static final String BREVO_SMTP_URL = "https://api.brevo.com/v3/smtp/email";

    private final RestClient restClient;
    private final EmailProperties props;

    public EmailService(EmailProperties props) {
        this.props = props;
        this.restClient = RestClient.create();
    }

    @Async
    public void sendInvitationEmail(String to, String acceptPath, Role role, String orgName, String clinicName) {
        String clinicSection = (clinicName != null && !clinicName.isBlank())
                ? "<p style=\"margin:0 0 16px;font-size:15px;color:#374151;line-height:1.6;\">You'll be based at <strong style=\"color:#111827;\">" + clinicName + "</strong>.</p>"
                : "";
        String clinicSubtitle = (clinicName != null && !clinicName.isBlank()) ? " &middot; " + clinicName : "";
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("ROLE", formatRole(role));
        vars.put("ACCEPT_LINK", props.getBaseUrl() + acceptPath);
        vars.put("EXPIRY_HOURS", "72");
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("CLINIC_SECTION", clinicSection);
        vars.put("CLINIC_SUBTITLE", clinicSubtitle);
        String html = fillStubs(loadTemplate("invitation"), vars);
        send(to, "You're invited to join " + orgName, html);
    }

    @Async
    public void sendNewInquiryNotification(List<String> recipients, String name, String phone,
                                            String email, String reason, String preferredTime,
                                            String orgName) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("NAME", name);
        vars.put("PHONE", phone);
        vars.put("EMAIL", email != null && !email.isBlank() ? email : "Not provided");
        vars.put("REASON", reason != null && !reason.isBlank() ? reason : "Not provided");
        vars.put("PREFERRED_TIME", preferredTime != null ? preferredTime.charAt(0) + preferredTime.substring(1).toLowerCase() : "No preference");
        vars.put("DASHBOARD_URL", props.getBaseUrl() + "/inquiries");
        String html = fillStubs(loadTemplate("new-inquiry"), vars);
        String subject = "New consultation request from " + name;
        for (String to : recipients) {
            send(to, subject, html);
        }
    }

    @Async
    public void sendNewConcernNotification(List<String> recipients, String patientName, String programName,
                                            String description, String orgName) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("PATIENT_NAME", patientName);
        vars.put("PROGRAM_NAME", programName);
        vars.put("DESCRIPTION", description);
        vars.put("DASHBOARD_URL", props.getBaseUrl() + "/patients");
        String html = fillStubs(loadTemplate("new-concern"), vars);
        String subject = "A parent raised a concern about " + patientName;
        for (String to : recipients) {
            send(to, subject, html);
        }
    }

    @Async
    public void sendWelcomeEmail(String to, String firstName, String orgName) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("FIRST_NAME", firstName);
        vars.put("ORG_NAME", orgName);
        vars.put("LOGIN_URL", props.getBaseUrl() + "/login");
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        String html = fillStubs(loadTemplate("welcome"), vars);
        send(to, "Welcome to " + orgName, html);
    }

    @Async
    public void sendPasswordResetEmail(String to, String resetPath, String firstName,
                                       String orgName, long expiryMinutes) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("FIRST_NAME", firstName);
        vars.put("RESET_LINK", props.getBaseUrl() + resetPath);
        vars.put("EXPIRY_MINUTES", String.valueOf(expiryMinutes));
        String html = fillStubs(loadTemplate("password-reset"), vars);
        send(to, "Reset your " + orgName + " password", html);
    }

    /**
     * Sends a review-meeting invitation with an .ics attachment so it lands in the
     * recipient's real calendar. Used for the first invite and for reschedules alike —
     * the ics carries a bumped SEQUENCE, so clients update rather than duplicate.
     *
     * @param ics      calendar payload from {@link CalendarInviteService}
     * @param rescheduled changes the wording from "invited" to "moved"
     */
    @Async
    public void sendReviewMeetingInvite(String to, String recipientName, String patientName,
                                        String therapistName, String dateLabel, String timeLabel,
                                        String orgName, String meetingUrl, String ics,
                                        boolean rescheduled) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("RECIPIENT_NAME", recipientName);
        vars.put("PATIENT_NAME", patientName);
        vars.put("THERAPIST_NAME", therapistName);
        vars.put("MEETING_DATE", dateLabel);
        vars.put("MEETING_TIME", timeLabel);
        vars.put("MEETING_URL", props.getBaseUrl() + meetingUrl);
        vars.put("INTRO", rescheduled
                ? "This review meeting has been moved. Your calendar will update automatically."
                : "A review meeting has been scheduled to discuss progress so far.");
        String html = fillStubs(loadTemplate("review-meeting-invite"), vars);
        String subject = (rescheduled ? "Updated: review meeting — " : "Review meeting — ")
                + patientName + " on " + dateLabel;
        send(to, subject, html, icsAttachment(ics, "review-meeting.ics"));
    }

    /** Tells the family and the therapist that a session has moved. */
    @Async
    public void sendSessionRescheduledEmail(String to, String recipientName, String patientName,
                                            String therapistName, String oldWhen, String newWhen,
                                            String orgName, String sessionUrl, String intro) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("RECIPIENT_NAME", recipientName);
        vars.put("PATIENT_NAME", patientName);
        vars.put("THERAPIST_NAME", therapistName);
        vars.put("OLD_WHEN", oldWhen);
        vars.put("NEW_WHEN", newWhen);
        vars.put("MEETING_URL", props.getBaseUrl() + sessionUrl);
        vars.put("INTRO", intro);
        String html = fillStubs(loadTemplate("session-rescheduled"), vars);
        send(to, "Session moved — " + patientName + " is now " + newWhen, html);
    }

    /** Invite for a general meeting — carries the participant list rather than a patient. */
    @Async
    public void sendMeetingInvite(String to, String recipientName, String title,
                                  String organiserName, String participants, String location,
                                  String dateLabel, String timeLabel, String orgName,
                                  String meetingUrl, String ics, boolean rescheduled) {
        sendMeetingInvite(to, recipientName, title, organiserName, participants, location,
                dateLabel, timeLabel, orgName, meetingUrl, ics, rescheduled, null);
    }

    /** @param recurrenceLabel when non-null, a one-line description of the recurring schedule
     *                         (e.g. "Repeats every Mon, Wed, Fri through 30 Oct 2026") — this
     *                         single email announces the whole series, not one per occurrence. */
    @Async
    public void sendMeetingInvite(String to, String recipientName, String title,
                                  String organiserName, String participants, String location,
                                  String dateLabel, String timeLabel, String orgName,
                                  String meetingUrl, String ics, boolean rescheduled,
                                  String recurrenceLabel) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("RECIPIENT_NAME", recipientName);
        vars.put("MEETING_TITLE", title);
        vars.put("ORGANISER_NAME", organiserName);
        vars.put("PARTICIPANTS", participants);
        vars.put("LOCATION_LINE", location != null && !location.isBlank()
                ? "Location: " + location : "");
        vars.put("MEETING_DATE", dateLabel);
        vars.put("MEETING_TIME", timeLabel);
        vars.put("MEETING_URL", props.getBaseUrl() + meetingUrl);
        vars.put("RECURRENCE_LINE", recurrenceLabel != null && !recurrenceLabel.isBlank()
                ? recurrenceLabel : "");
        vars.put("INTRO", rescheduled
                ? "This meeting has been moved. Your calendar will update automatically."
                : recurrenceLabel != null
                    ? "You have been invited to a recurring meeting."
                    : "You have been invited to a meeting.");
        String html = fillStubs(loadTemplate("meeting-invite"), vars);
        String subject = (rescheduled ? "Updated: " : "") + title + " on " + dateLabel;
        send(to, subject, html, icsAttachment(ics, "meeting.ics"));
    }

    @Async
    public void sendMeetingCancelled(String to, String recipientName, String title,
                                     String dateLabel, String orgName, String reason, String ics) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("RECIPIENT_NAME", recipientName);
        vars.put("MEETING_TITLE", title);
        vars.put("MEETING_DATE", dateLabel);
        vars.put("REASON", reason != null && !reason.isBlank() ? reason : "No reason given");
        String html = fillStubs(loadTemplate("meeting-cancelled"), vars);
        send(to, "Cancelled: " + title + " on " + dateLabel, html, icsAttachment(ics, "meeting.ics"));
    }

    /** Sends a cancellation, with a CANCEL-method ics so the entry disappears from the calendar. */
    @Async
    public void sendReviewMeetingCancelled(String to, String recipientName, String patientName,
                                           String dateLabel, String orgName, String reason, String ics) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("RECIPIENT_NAME", recipientName);
        vars.put("PATIENT_NAME", patientName);
        vars.put("MEETING_DATE", dateLabel);
        vars.put("REASON", reason != null && !reason.isBlank() ? reason : "No reason given");
        String html = fillStubs(loadTemplate("review-meeting-cancelled"), vars);
        send(to, "Cancelled: review meeting — " + patientName + " on " + dateLabel,
             html, icsAttachment(ics, "review-meeting.ics"));
    }

    /** Tells the therapist a parent has left feedback, without repeating the content in the mail. */
    @Async
    public void sendReviewFeedbackNotification(String to, String recipientName, String patientName,
                                               String dateLabel, String orgName, String meetingUrl) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("RECIPIENT_NAME", recipientName);
        vars.put("PATIENT_NAME", patientName);
        vars.put("MEETING_DATE", dateLabel);
        vars.put("MEETING_URL", props.getBaseUrl() + meetingUrl);
        String html = fillStubs(loadTemplate("review-feedback-submitted"), vars);
        send(to, "New review feedback — " + patientName, html);
    }

    @Async
    public void sendPasswordChangedEmail(String to, String firstName, String orgName) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("FIRST_NAME", firstName);
        vars.put("LOGIN_URL", props.getBaseUrl() + "/login");
        String html = fillStubs(loadTemplate("password-changed"), vars);
        send(to, "Your " + orgName + " password was changed", html);
    }

    @Async
    public void sendAppointmentReminderEmail(List<String> recipients, String patientName, String therapistName,
                                              String date, String time, String clinicName,
                                              String orgName) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("PATIENT_NAME", patientName);
        vars.put("THERAPIST_NAME", therapistName);
        vars.put("DATE", date);
        vars.put("TIME", time);
        vars.put("CLINIC_NAME", clinicName);
        String html = fillStubs(loadTemplate("appointment-reminder"), vars);
        String subject = "Appointment confirmed — " + date;
        for (String to : recipients) {
            send(to, subject, html);
        }
    }

    @Async
    public void sendPaymentReminderEmail(String to, String parentFirstName, String childName,
                                         String programName, java.math.BigDecimal amountDue,
                                         String orgName, String patientId) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("PARENT_NAME", parentFirstName);
        vars.put("CHILD_NAME", childName);
        vars.put("PROGRAM_NAME", programName);
        vars.put("AMOUNT_DUE", "₹" + amountDue.toPlainString());
        vars.put("PAY_URL", props.getBaseUrl() + "/patients/" + patientId);
        String html = fillStubs(loadTemplate("payment-reminder"), vars);
        send(to, "Payment pending — " + childName + "'s " + programName, html);
    }

    @Async
    public void sendRenewalReminderEmail(String to, String parentFirstName, String childName,
                                         String programName, String endDate, String duePhrase,
                                         String orgName, String patientId) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("PARENT_NAME", parentFirstName);
        vars.put("CHILD_NAME", childName);
        vars.put("PROGRAM_NAME", programName);
        vars.put("END_DATE", endDate);
        vars.put("DUE_PHRASE", duePhrase);
        vars.put("VIEW_URL", props.getBaseUrl() + "/my-children");
        String html = fillStubs(loadTemplate("renewal-reminder"), vars);
        send(to, "Renewal due — " + childName + "'s " + programName, html);
    }

    @Async
    public void sendTaskAssignmentEmail(String to, String assigneeName, String assignerName,
                                        String taskTitle, String description, String dueDate,
                                        String priority, String orgName) {
        String descriptionRow = (description != null && !description.isBlank())
                ? "<tr style=\"border-top:1px solid #e5e7eb;\"><td style=\"padding:10px 16px;font-size:12px;font-weight:600;color:#6b7280;text-transform:uppercase;letter-spacing:0.05em;\">Description</td><td style=\"padding:10px 16px;font-size:14px;color:#111827;\">" + description + "</td></tr>"
                : "";
        String dueDateRow = (dueDate != null && !dueDate.isBlank())
                ? "<tr style=\"border-top:1px solid #e5e7eb;\"><td style=\"padding:10px 16px;font-size:12px;font-weight:600;color:#6b7280;text-transform:uppercase;letter-spacing:0.05em;\">Due Date</td><td style=\"padding:10px 16px;font-size:14px;color:#111827;font-weight:600;\">" + dueDate + "</td></tr>"
                : "";
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("ASSIGNEE_NAME", assigneeName);
        vars.put("ASSIGNER_NAME", assignerName);
        vars.put("TASK_TITLE", taskTitle);
        vars.put("DESCRIPTION_ROW", descriptionRow);
        vars.put("DUE_DATE_ROW", dueDateRow);
        vars.put("PRIORITY", priority);
        vars.put("DASHBOARD_URL", props.getBaseUrl() + "/dashboard");
        String html = fillStubs(loadTemplate("task-assignment"), vars);
        send(to, "New task assigned: " + taskTitle, html);
    }

    /** Absolute URL to a path in the web app, for links built into email bodies. */
    public String link(String path) {
        return props.getBaseUrl() + path;
    }

    /**
     * Daily reminder digest (open inquiries for office admins, open tasks for assignees). {@code rowsHtml} is
     * pre-escaped table rows built by the caller; {@code introHtml} may contain markup and must be escaped by the caller.
     */
    @Async
    public void sendReminderDigest(String to, String recipientName, String subject, String badge, String heading,
                                   String introHtml, String rowsHtml, String ctaLabel, String ctaPath, String orgName) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("BADGE", badge);
        vars.put("HEADING", heading);
        vars.put("RECIPIENT_NAME", recipientName);
        vars.put("INTRO", introHtml);
        vars.put("ROWS", rowsHtml);
        vars.put("CTA_LABEL", ctaLabel);
        vars.put("CTA_URL", props.getBaseUrl() + ctaPath);
        send(to, subject, fillStubs(loadTemplate("reminder-digest"), vars));
    }

    /**
     * The same digest as {@link #sendReminderDigest}, sent as a single email to {@code to} with {@code cc} copied in,
     * so a group sees one shared message rather than a separate copy each. Addresses are visible to all recipients.
     */
    @Async
    public void sendReminderDigestWithCopies(String to, List<String> cc, List<String> bcc, String recipientName, String subject,
                                             String badge, String heading, String introHtml, String rowsHtml, String ctaLabel,
                                             String ctaPath, String orgName) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("BADGE", badge);
        vars.put("HEADING", heading);
        vars.put("RECIPIENT_NAME", recipientName);
        vars.put("INTRO", introHtml);
        vars.put("ROWS", rowsHtml);
        vars.put("CTA_LABEL", ctaLabel);
        vars.put("CTA_URL", props.getBaseUrl() + ctaPath);
        send(List.of(to), cc, bcc, subject, fillStubs(loadTemplate("reminder-digest"), vars), null);
    }

    @Async
    public void sendReminderDigestToGroup(List<String> to, List<String> cc, String greetingName, String subject, String badge,
                                          String heading, String introHtml, String rowsHtml, String ctaLabel, String ctaPath,
                                          String orgName) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("BADGE", badge);
        vars.put("HEADING", heading);
        vars.put("RECIPIENT_NAME", greetingName);
        vars.put("INTRO", introHtml);
        vars.put("ROWS", rowsHtml);
        vars.put("CTA_LABEL", ctaLabel);
        vars.put("CTA_URL", props.getBaseUrl() + ctaPath);
        send(to, cc, subject, fillStubs(loadTemplate("reminder-digest"), vars), null);
    }

    @Async
    public void sendUnverifiedCheckInEmail(List<String> recipients, String employeeName, String employeeEmail,
                                            String checkInTime, String clinicName, String attendanceDate,
                                            String orgName, String attendanceId, String failureReason, String faceImageDataUrl) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("FAILURE_REASON", failureReason == null || failureReason.isBlank()
                ? "Not recorded."
                : failureReason.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"));
        BrevoAttachment photo = null;
        String prefix = "data:image/jpeg;base64,";
        if (faceImageDataUrl != null && faceImageDataUrl.startsWith(prefix)) {
            photo = new BrevoAttachment(faceImageDataUrl.substring(prefix.length()), "face-captured-at-check-in.jpg");
        }
        vars.put("PHOTO_NOTE", photo != null
                ? "The face captured at check-in is attached to this email (face-captured-at-check-in.jpg)."
                : "No photo was captured for this check-in.");
        vars.put("EMPLOYEE_NAME", employeeName);
        vars.put("EMPLOYEE_EMAIL", employeeEmail);
        vars.put("CHECK_IN_TIME", checkInTime);
        vars.put("CLINIC_NAME", clinicName);
        vars.put("ATTENDANCE_DATE", attendanceDate);
        vars.put("DASHBOARD_URL", props.getBaseUrl() + "/attendance/review/" + attendanceId);
        String html = fillStubs(loadTemplate("unverified-checkin"), vars);
        String subject = "Unverified check-in — " + employeeName;
        for (String to : recipients) {
            send(to, subject, html, photo);
        }
    }

    @Async
    public void sendLeaveStatusEmail(String to, String therapistName, String leaveDate,
                                      String leaveType, String status, String reviewerName,
                                      String orgName) {
        boolean approved = "APPROVED".equalsIgnoreCase(status);
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("THERAPIST_NAME", therapistName);
        vars.put("LEAVE_DATE", leaveDate);
        vars.put("LEAVE_TYPE", formatLeaveType(leaveType));
        vars.put("STATUS", status.toUpperCase());
        vars.put("STATUS_LABEL", approved ? "approved" : "rejected");
        vars.put("STATUS_COLOR", approved ? "#166534" : "#991b1b");
        vars.put("STATUS_BG", approved ? "#dcfce7" : "#fee2e2");
        vars.put("STATUS_BORDER", approved ? "#bbf7d0" : "#fecaca");
        vars.put("REVIEWER_NAME", reviewerName);
        String html = fillStubs(loadTemplate("leave-status"), vars);
        send(to, "Leave request " + status.toLowerCase() + " — " + leaveDate, html);
    }

    /** A Feed post shared org-wide (no specific recipients picked) — everyone in the org gets
     *  notified. A targeted post never triggers this; only "everyone" does. */
    @Async
    public void sendFeedPostNotification(List<String> recipients, String authorName, String title,
                                          String snippet, String orgName) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("AUTHOR_NAME", authorName);
        vars.put("TITLE", title);
        vars.put("SNIPPET_ROW", snippet != null && !snippet.isBlank()
                ? "<p style=\"margin:0 0 24px;font-size:14px;color:#6b7280;line-height:1.6;\">" + snippet + "</p>"
                : "");
        vars.put("FEED_URL", props.getBaseUrl() + "/feed");
        String html = fillStubs(loadTemplate("feed-post-published"), vars);
        String subject = "New update — " + title;
        for (String to : recipients) {
            send(to, subject, html);
        }
    }

    /** A file or note was shared on a child's Media & Notes board — the other side (parents for a clinic post,
     *  assigned therapists for a family post) is told. {@code snippet} is plain text and is escaped here. */
    @Async
    public void sendSharedMediaNotification(List<String> recipients, String authorName, String patientName,
                                            String snippet, boolean hasFile, String patientId, String mediaId, String orgName, boolean isReply) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("AUTHOR_NAME", authorName);
        vars.put("PATIENT_NAME", patientName);
        vars.put("HEADING", isReply ? "New reply about " + patientName : "New " + (hasFile ? "file or note" : "note") + " for " + patientName);
        String text = snippet == null ? "" : snippet.trim();
        boolean truncated = text.length() > 160;
        if (truncated) text = text.substring(0, 160).stripTrailing() + "…";
        String escaped = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>");
        String noteUrl = props.getBaseUrl() + "/patients/" + patientId + "?tab=media-notes&media=" + mediaId;
        // The note is ellipsised; "View more" (shown when it was cut, or there is a file) opens the note on the website.
        String more = (truncated || hasFile)
                ? " <a href=\"" + noteUrl + "\" style=\"color:#1d4ed8;text-decoration:none;font-weight:600;white-space:nowrap;\">" + (truncated ? "View more" : "View file") + "</a>"
                : "";
        vars.put("SNIPPET_ROW", !text.isEmpty() || hasFile
                ? "<p style=\"margin:0 0 24px;font-size:14px;color:#6b7280;line-height:1.6;\">" + escaped + more + "</p>"
                : "");
        vars.put("PATIENT_URL", noteUrl);
        String html = fillStubs(loadTemplate("shared-media-posted"), vars);
        String subject = (isReply ? "New reply about " : "New note about ") + patientName + " — " + authorName;
        for (String to : recipients) {
            send(to, subject, html);
        }
    }

    /** Minutes of a meeting were recorded — every staff member in the org gets notified,
     *  whether or not they attended. */
    @Async
    public void sendMomNotification(List<String> recipients, String authorName, String title, String body, String orgName) {
        Map<String, String> vars = new java.util.HashMap<>();
        vars.put("ORG_NAME", orgName);
        vars.put("LOGO_URL", props.getBaseUrl() + "/logo.png");
        vars.put("AUTHOR_NAME", authorName);
        vars.put("TITLE", title);
        vars.put("BODY_HTML", momBodyToHtml(body));
        vars.put("FEED_URL", props.getBaseUrl() + "/feed?tab=mom");
        String html = fillStubs(loadTemplate("mom-published"), vars);
        String subject = "Minutes of Meeting — " + title;
        for (String to : recipients) {
            send(to, subject, html);
        }
    }

    /** Turns a MoM body (plain text or rich-text HTML) into escaped HTML that keeps line breaks. */
    private static String momBodyToHtml(String body) {
        if (body == null || body.isBlank()) return "";
        String text = body.replaceAll("(?i)<br\\s*/?>|</p>|</li>|</div>|</h[1-6]>", "\n")
                .replaceAll("(?i)<li[^>]*>", "• ")
                .replaceAll("<[^>]*>", "")
                .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replaceAll("\n{3,}", "\n\n")
                .trim();
        return org.springframework.web.util.HtmlUtils.htmlEscape(text).replace("\n", "<br>");
    }

    /** Sends an already-built HTML report (daily session reports) — one mail per recipient so addresses aren't shared. */
    @Async
    public void sendHtmlReport(List<String> recipients, String subject, String html) {
        for (String to : recipients) {
            send(to, subject, html);
        }
    }

    private String loadTemplate(String name) {
        try {
            ClassPathResource resource = new ClassPathResource("templates/email/" + name + ".html");
            try (InputStream is = resource.getInputStream()) {
                return new String(is.readAllBytes(), StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Email template not found: " + name, e);
        }
    }

    private String fillStubs(String template, Map<String, String> vars) {
        for (Map.Entry<String, String> entry : vars.entrySet()) {
            template = template.replace("{{" + entry.getKey() + "}}", entry.getValue());
        }
        return template;
    }

    private void send(String to, String subject, String htmlBody) {
        send(to, subject, htmlBody, null);
    }

    /**
     * @param attachment optional file to attach — used for .ics calendar invites. Null for plain mail.
     */
    private void send(String to, String subject, String htmlBody, BrevoAttachment attachment) {
        send(List.of(to), List.of(), subject, htmlBody, attachment);
    }

    /**
     * @param attachment optional file to attach — used for .ics calendar invites. Null for plain mail.
     * @param cc         addresses copied on the one message; empty or null for none
     */
    private void send(List<String> to, List<String> cc, String subject, String htmlBody, BrevoAttachment attachment) {
        send(to, cc, List.of(), subject, htmlBody, attachment);
    }

    /** @param bcc blind-copied addresses — invisible to the other recipients; empty or null for none */
    private void send(List<String> to, List<String> cc, List<String> bcc, String subject, String htmlBody, BrevoAttachment attachment) {
        if (props.getApiKey() == null || props.getApiKey().isBlank()) {
            log.warn("Email skipped (BREVO_API_KEY not set) — to={} cc={} subject={}", to, cc, subject);
            return;
        }
        try {
            var request = new BrevoEmailRequest(
                new BrevoSender(props.getFromName(), props.getFromAddress()),
                to.stream().map(BrevoRecipient::new).toList(),
                cc == null || cc.isEmpty() ? null : cc.stream().map(BrevoRecipient::new).toList(),
                bcc == null || bcc.isEmpty() ? null : bcc.stream().map(BrevoRecipient::new).toList(),
                subject,
                htmlBody,
                attachment != null ? List.of(attachment) : null
            );
            restClient.post()
                .uri(BREVO_SMTP_URL)
                .header("api-key", props.getApiKey())
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .toBodilessEntity();
            log.info("Email sent to {}{} — {}", to, cc == null || cc.isEmpty() ? "" : " (cc " + cc + ")", subject);
        } catch (Exception e) {
            log.error("Failed to send email to {}: {}", to, e.getMessage());
        }
    }

    /** Wraps an .ics payload as a Brevo attachment. */
    private static BrevoAttachment icsAttachment(String ics, String fileName) {
        String base64 = Base64.getEncoder().encodeToString(ics.getBytes(StandardCharsets.UTF_8));
        return new BrevoAttachment(base64, fileName);
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record BrevoEmailRequest(
        BrevoSender sender,
        List<BrevoRecipient> to,
        List<BrevoRecipient> cc,
        List<BrevoRecipient> bcc,
        String subject,
        @JsonProperty("htmlContent") String htmlContent,
        @JsonProperty("attachment") List<BrevoAttachment> attachment
    ) {}

    private record BrevoAttachment(String content, String name) {}

    private record BrevoSender(String name, String email) {}

    private record BrevoRecipient(String email) {}

    private String formatRole(Role role) {
        return switch (role) {
            case THERAPIST -> "Therapist";
            case PARENT -> "Parent";
            case PATIENT -> "Patient";
            case CLINIC_HEAD -> "Clinic Head";
            case BUSINESS_OWNER -> "Business Owner";
            case OFFICE_ADMIN -> "Office Admin";
        };
    }

    private String formatLeaveType(String leaveType) {
        return switch (leaveType) {
            case "FULL_DAY" -> "Full Day";
            case "HALF_DAY" -> "Half Day";
            default -> leaveType;
        };
    }
}
