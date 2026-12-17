package com.simplehearing.reminder.service;

import com.simplehearing.inquiry.entity.Inquiry;
import com.simplehearing.inquiry.enums.InquiryStatus;
import com.simplehearing.inquiry.repository.InquiryRepository;
import com.simplehearing.leave.entity.Leave;
import com.simplehearing.leave.enums.LeaveStatus;
import com.simplehearing.leave.repository.LeaveRepository;
import com.simplehearing.notification.EmailService;
import com.simplehearing.organisation.entity.Organisation;
import com.simplehearing.organisation.repository.OrganisationRepository;
import com.simplehearing.push.PushService;
import com.simplehearing.task.entity.Task;
import com.simplehearing.task.entity.TaskAssignee;
import com.simplehearing.task.enums.TaskStatus;
import com.simplehearing.task.repository.TaskAssigneeRepository;
import com.simplehearing.task.repository.TaskRepository;
import com.simplehearing.user.entity.User;
import com.simplehearing.user.enums.Role;
import com.simplehearing.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Daily reminders, each sent as an email plus a browser/mobile push to the same people:
 * <ul>
 *   <li><b>Open inquiries</b> (12:00) — inquiries not yet converted to a case, discontinued or dropped, sent as one digest per assignee
 *       (to the assignee, business owners copied); unassigned ones go to the office admins, business owners copied.
 *       Stops for an inquiry the moment it leaves the open statuses.</li>
 *   <li><b>Unapproved leaves</b> (13:00) — every Business Owner gets one email digest of leave requests still PENDING.
 *       Stops for a leave once it is approved or rejected.</li>
 *   <li><b>Open tasks</b> (12:15) — every assignee gets one digest of their tasks that are not completed or cancelled,
 *       with due dates, asking them to update the task. Stops for a task once it is closed.</li>
 * </ul>
 * Triggered by {@code DailyReminderJob}. "Today" (for due dates) is each organisation's own local date.
 */
@Service
public class DailyReminderService {

    private static final Logger log = LoggerFactory.getLogger(DailyReminderService.class);

    /** Who an inquiry can be assigned to (matches the assignee check in InquiryController). */
    private static final Set<Role> INQUIRY_ASSIGNEE_ROLES = EnumSet.of(Role.OFFICE_ADMIN, Role.BUSINESS_OWNER, Role.CLINIC_HEAD);
    /** Who the inquiry email is addressed to; the other recipient roles are copied (CC) on that same single email. */
    private static final Role INQUIRY_PRIMARY_ROLE = Role.OFFICE_ADMIN;
    static final Set<InquiryStatus> OPEN_INQUIRY_STATUSES = EnumSet.of(
            InquiryStatus.NEW, InquiryStatus.ATTEMPTED_CONTACT, InquiryStatus.CONTACTED,
            InquiryStatus.CONSULTATION_SCHEDULED, InquiryStatus.VISITED);
    /** No reminder email for an inquiry until it is at least this old. */
    static final Duration INQUIRY_REMINDER_GRACE = Duration.ofHours(24);
    /** No reminder email for a task until it is at least this old. */
    static final Duration TASK_REMINDER_GRACE = Duration.ofHours(48);
    static final Set<TaskStatus> OPEN_TASK_STATUSES = EnumSet.of(TaskStatus.OPEN, TaskStatus.IN_PROGRESS);

    private static final int MAX_EMAIL_ROWS = 25;
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("dd MMM yyyy");

    private final OrganisationRepository organisationRepository;
    private final UserRepository userRepository;
    private final InquiryRepository inquiryRepository;
    private final TaskRepository taskRepository;
    private final LeaveRepository leaveRepository;
    private final TaskAssigneeRepository taskAssigneeRepository;
    private final EmailService emailService;
    private final PushService pushService;

    public DailyReminderService(OrganisationRepository organisationRepository, UserRepository userRepository,
                                InquiryRepository inquiryRepository, TaskRepository taskRepository, LeaveRepository leaveRepository,
                                TaskAssigneeRepository taskAssigneeRepository, EmailService emailService,
                                PushService pushService) {
        this.organisationRepository = organisationRepository;
        this.userRepository = userRepository;
        this.inquiryRepository = inquiryRepository;
        this.taskRepository = taskRepository;
        this.leaveRepository = leaveRepository;
        this.taskAssigneeRepository = taskAssigneeRepository;
        this.emailService = emailService;
        this.pushService = pushService;
    }

    // ── Inquiries ───────────────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public void sendInquiryReminders() {
        for (Organisation org : organisationRepository.findAll()) {
            try {
                remindOpenInquiries(org);
            } catch (Exception e) {
                log.error("Inquiry reminder failed for org {}: {}", org.getId(), e.getMessage(), e);
            }
        }
    }

    private void remindOpenInquiries(Organisation org) {
        // A brand-new inquiry gets a grace period before its first reminder
        Instant inquiryCutoff = Instant.now().minus(INQUIRY_REMINDER_GRACE);
        List<Inquiry> open = inquiryRepository.findByOrgIdAndStatusInOrderByCreatedAtAsc(org.getId(), OPEN_INQUIRY_STATUSES)
                .stream().filter(q -> q.getCreatedAt() == null || !q.getCreatedAt().isAfter(inquiryCutoff)).toList();
        if (open.isEmpty()) return;
        List<User> activeUsers = userRepository.findByOrgId(org.getId()).stream().filter(User::isActive).toList();
        List<User> owners = activeUsers.stream().filter(u -> u.getAllRoles().contains(Role.BUSINESS_OWNER)).toList();
        List<User> officeAdmins = activeUsers.stream().filter(u -> u.getAllRoles().contains(INQUIRY_PRIMARY_ROLE)).toList();
        Map<UUID, User> assignable = new HashMap<>();
        for (User u : activeUsers) {
            if (u.getAllRoles().stream().anyMatch(INQUIRY_ASSIGNEE_ROLES::contains)) assignable.put(u.getId(), u);
        }

        // An inquiry goes to whoever it is assigned to (plus the business owners). One that is unassigned, or whose
        // assignee has since left, falls back to the office admins as before.
        Map<UUID, List<Inquiry>> byAssignee = new LinkedHashMap<>();
        List<Inquiry> unassigned = new ArrayList<>();
        for (Inquiry q : open) {
            if (q.getAssignedTo() != null && assignable.containsKey(q.getAssignedTo())) {
                byAssignee.computeIfAbsent(q.getAssignedTo(), k -> new ArrayList<>()).add(q);
            } else {
                unassigned.add(q);
            }
        }

        ZoneId zone = zoneOf(org);
        LocalDate today = LocalDate.now(zone);
        int emails = 0;

        for (Map.Entry<UUID, List<Inquiry>> e : byAssignee.entrySet()) {
            User assignee = assignable.get(e.getKey());
            List<String> to = new ArrayList<>();
            List<String> cc = new ArrayList<>();
            if (assignee.getEmail() != null && !assignee.getEmail().isBlank()) to.add(assignee.getEmail());
            for (User o : owners) {
                if (o.getId().equals(assignee.getId()) || o.getEmail() == null || o.getEmail().isBlank()) continue;
                (to.isEmpty() ? to : cc).add(o.getEmail());
            }
            List<User> pushTo = new ArrayList<>(List.of(assignee));
            owners.stream().filter(o -> !o.getId().equals(assignee.getId())).forEach(pushTo::add);
            sendInquiryDigest(org, e.getValue(), to, cc, assignee.getFirstName(), pushTo, zone, today, true);
            emails++;
        }

        if (!unassigned.isEmpty()) {
            // One shared email: office admins are the primary (To) recipients, business owners are copied. Someone who is
            // both stays in To. With no office admin to address, the business owners become the To list instead.
            List<User> recipients = new ArrayList<>(officeAdmins);
            owners.stream().filter(o -> officeAdmins.stream().noneMatch(a -> a.getId().equals(o.getId()))).forEach(recipients::add);
            List<String> to = new ArrayList<>();
            List<String> cc = new ArrayList<>();
            for (User u : recipients) {
                if (u.getEmail() == null || u.getEmail().isBlank()) continue;
                (u.getAllRoles().contains(INQUIRY_PRIMARY_ROLE) ? to : cc).add(u.getEmail());
            }
            if (to.isEmpty()) { to.addAll(cc); cc.clear(); }
            sendInquiryDigest(org, unassigned, to, cc, "team", recipients, zone, today, false);
            emails++;
        }
        log.info("Queued {} inquiry reminder email(s) for org {}: {} open inquiries", emails, org.getId(), open.size());
    }

    private void sendInquiryDigest(Organisation org, List<Inquiry> inquiries, List<String> to, List<String> cc,
                                   String greetingName, List<User> pushRecipients, ZoneId zone, LocalDate today,
                                   boolean assigned) {
        StringBuilder rows = new StringBuilder();
        int i = 0;
        for (Inquiry q : inquiries) {
            if (i >= MAX_EMAIL_ROWS) break;
            long waiting = ChronoUnit.DAYS.between(q.getCreatedAt().atZone(zone).toLocalDate(), today);
            String followUp = "";
            if (q.getFollowUpDate() != null) {
                long late = ChronoUnit.DAYS.between(q.getFollowUpDate(), today);
                if (late > 0) followUp = "<br/><span style=\"font-size:12px;color:#b91c1c;font-weight:600;\">follow-up overdue by "
                        + late + (late == 1 ? " day" : " days") + "</span>";
                else if (late == 0) followUp = "<br/><span style=\"font-size:12px;color:#b45309;font-weight:600;\">follow-up due today</span>";
                else followUp = "<br/><span style=\"font-size:12px;color:#6b7280;\">follow-up on " + q.getFollowUpDate().format(DATE_FMT) + "</span>";
            }
            String href = emailService.link("/inquiry/" + q.getId());
            rows.append(row(i++, esc(q.getName()) + "<br/><span style=\"font-size:12px;color:#6b7280;font-weight:400;\">"
                    + esc(q.getPhone()) + "</span>",
                    esc(humanise(q.getStatus().name())) + "<br/><span style=\"font-size:12px;color:#6b7280;\">"
                            + (waiting <= 0 ? "received today" : waiting + (waiting == 1 ? " day" : " days") + " waiting") + "</span>"
                            + followUp,
                    href));
        }
        appendOverflow(rows, inquiries.size());

        int n = inquiries.size();
        String noun = n == 1 ? "1 open inquiry" : n + " open inquiries";
        String intro = "there " + (n == 1 ? "is " : "are ") + "<strong>" + noun + "</strong>"
                + (assigned ? " assigned to you" : "") + " that "
                + (n == 1 ? "hasn't" : "haven't") + " been converted to a case or closed yet. Please follow up and update "
                + (n == 1 ? "its" : "their") + " status.";
        if (!to.isEmpty()) {
            emailService.sendReminderDigestToGroup(to, cc, greetingName, "Reminder: " + noun + " awaiting follow-up",
                    "Inquiry reminder", noun + " to follow up", intro, rows.toString(), "Open Inquiries", "/inquiries", org.getName());
        }
        // Tapping the notification opens the inquiry itself when there is only one, the list otherwise.
        String path = n == 1 ? "/inquiry/" + inquiries.get(0).getId() : "/inquiries";
        pushService.sendToUsers(pushRecipients.stream().map(User::getId).toList(), "Inquiries need follow-up",
                noun + " not yet converted or closed.", path, "inquiry-reminder");
    }

    // ── Tasks ───────────────────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public void sendTaskReminders() {
        try {
            remindOpenTasks();
        } catch (Exception e) {
            log.error("Task reminder failed: {}", e.getMessage(), e);
        }
    }

    private void remindOpenTasks() {
        // A brand-new task gets a grace period before its first reminder
        Instant taskCutoff = Instant.now().minus(TASK_REMINDER_GRACE);
        List<Task> open = taskRepository.findByStatusIn(OPEN_TASK_STATUSES).stream()
                .filter(t -> t.getCreatedAt() == null || !t.getCreatedAt().isAfter(taskCutoff)).toList();
        if (open.isEmpty()) return;
        Map<UUID, Task> tasksById = open.stream().collect(Collectors.toMap(Task::getId, t -> t));
        Map<UUID, List<Task>> byAssignee = new LinkedHashMap<>();
        for (TaskAssignee a : taskAssigneeRepository.findByTaskIdIn(new ArrayList<>(tasksById.keySet()))) {
            Task t = tasksById.get(a.getTaskId());
            if (t != null) byAssignee.computeIfAbsent(a.getUserId(), k -> new ArrayList<>()).add(t);
        }
        if (byAssignee.isEmpty()) return;

        Map<UUID, Organisation> orgs = organisationRepository.findAll().stream()
                .collect(Collectors.toMap(Organisation::getId, o -> o));
        Map<UUID, User> users = userRepository.findAllById(byAssignee.keySet()).stream()
                .collect(Collectors.toMap(User::getId, u -> u));

        int sent = 0;
        for (Map.Entry<UUID, List<Task>> e : byAssignee.entrySet()) {
            User u = users.get(e.getKey());
            if (u == null || !u.isActive()) continue;
            try {
                remindAssignee(u, e.getValue(), orgs.get(u.getOrgId()));
                sent++;
            } catch (Exception ex) {
                log.error("Task reminder failed for user {}: {}", u.getId(), ex.getMessage(), ex);
            }
        }
        log.info("Queued task reminders for {} assignee(s)", sent);
    }

    private void remindAssignee(User u, List<Task> tasks, Organisation org) {
        ZoneId zone = org == null ? ZoneId.of("UTC") : zoneOf(org);
        LocalDate today = LocalDate.now(zone);
        // Overdue first, then soonest due; tasks with no due date last.
        tasks = tasks.stream()
                .sorted(Comparator.comparing(Task::getDueDate, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();

        StringBuilder rows = new StringBuilder();
        int i = 0;
        long overdue = 0;
        for (Task t : tasks) {
            if (t.getDueDate() != null && t.getDueDate().isBefore(today)) overdue++;
            if (i >= MAX_EMAIL_ROWS) continue;
            rows.append(row(i++, esc(t.getTitle()) + "<br/><span style=\"font-size:12px;color:#6b7280;font-weight:400;\">"
                    + esc(humanise(t.getStatus().name())) + "</span>", duePhrase(t.getDueDate(), today)));
        }
        appendOverflow(rows, tasks.size());

        int n = tasks.size();
        String noun = n == 1 ? "1 open task" : n + " open tasks";
        String intro = "you have <strong>" + noun + "</strong> assigned to you"
                + (overdue > 0 ? " (<strong style=\"color:#dc2626;\">" + overdue + " overdue</strong>)" : "")
                + ". Please open " + (n == 1 ? "it" : "each one") + " and update the details — status, progress notes or the due date — "
                + "and mark it completed once it's done. You'll keep getting this reminder until then.";
        if (u.getEmail() != null && !u.getEmail().isBlank()) {
            emailService.sendReminderDigest(u.getEmail(), u.getFirstName(), "Reminder: " + noun + " — please update",
                    "Task reminder", "Please update your tasks", intro, rows.toString(), "Open Tasks", "/tasks",
                    org == null ? "Simple Hearing" : org.getName());
        }
        pushService.sendToUser(u.getId(), "Please update your tasks",
                noun + (overdue > 0 ? " (" + overdue + " overdue)" : "") + " — update details or mark completed.",
                "/tasks", "task-reminder");
    }

    // ── Leaves ──────────────────────────────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public void sendLeaveApprovalReminders() {
        for (Organisation org : organisationRepository.findAll()) {
            try {
                remindPendingLeaves(org);
            } catch (Exception e) {
                log.error("Leave approval reminder failed for org {}: {}", org.getId(), e.getMessage(), e);
            }
        }
    }

    private void remindPendingLeaves(Organisation org) {
        List<Leave> pending = leaveRepository.findByOrgIdAndStatusOrderByLeaveDateDesc(org.getId(), LeaveStatus.PENDING);
        if (pending.isEmpty()) return;
        List<User> owners = userRepository.findByOrgId(org.getId()).stream()
                .filter(User::isActive)
                .filter(u -> u.getEmail() != null && !u.getEmail().isBlank())
                .filter(u -> u.getAllRoles().contains(Role.BUSINESS_OWNER))
                .toList();
        if (owners.isEmpty()) return;

        // Soonest leave first — the most urgent to decide.
        pending = pending.stream().sorted(Comparator.comparing(Leave::getLeaveDate)).toList();
        Map<UUID, User> people = userRepository.findAllById(
                pending.stream().map(Leave::getTherapistId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(User::getId, u -> u));

        StringBuilder rows = new StringBuilder();
        int i = 0;
        for (Leave l : pending) {
            if (i >= MAX_EMAIL_ROWS) break;
            User p = people.get(l.getTherapistId());
            String name = p == null ? "Staff member" : p.getFirstName() + " " + p.getLastName();
            String span = l.getEndDate().equals(l.getLeaveDate())
                    ? l.getLeaveDate().format(DATE_FMT)
                    : l.getLeaveDate().format(DATE_FMT) + " – " + l.getEndDate().format(DATE_FMT);
            String reason = l.getReason() == null || l.getReason().isBlank() ? "" :
                    "<br/><span style=\"font-size:12px;color:#6b7280;font-weight:400;\">" + esc(l.getReason()) + "</span>";
            rows.append(row(i++, esc(name) + reason, span));
        }
        appendOverflow(rows, pending.size());

        int n = pending.size();
        String noun = n == 1 ? "1 leave request" : n + " leave requests";
        String intro = "<strong>" + noun + "</strong> " + (n == 1 ? "is" : "are")
                + " still waiting for your approval. Please approve or reject " + (n == 1 ? "it" : "them")
                + " so the team can plan.";
        for (User u : owners) {
            emailService.sendReminderDigest(u.getEmail(), u.getFirstName(), "Reminder: " + noun + " awaiting approval",
                    "Leave reminder", noun + " to review", intro, rows.toString(), "Review Leave Requests",
                    "/workforce?tab=leave-requests", org.getName());
        }
        log.info("Queued leave approval reminder for org {}: {} pending, {} recipient(s)", org.getId(), n, owners.size());
    }

    // ── helpers ─────────────────────────────────────────────────────────────────────────────────────────

    private static String duePhrase(LocalDate due, LocalDate today) {
        if (due == null) return "<span style=\"color:#6b7280;\">No due date</span>";
        long days = ChronoUnit.DAYS.between(today, due);
        String date = due.format(DATE_FMT);
        if (days < 0) return "<strong style=\"color:#dc2626;\">Overdue by " + (-days) + (days == -1 ? " day" : " days") + "</strong><br/><span style=\"font-size:12px;color:#6b7280;\">" + date + "</span>";
        if (days == 0) return "<strong style=\"color:#b45309;\">Due today</strong>";
        if (days == 1) return "<strong>Due tomorrow</strong><br/><span style=\"font-size:12px;color:#6b7280;\">" + date + "</span>";
        return "Due " + date;
    }

    /** A row whose whole width is a link to {@code href} (cells can't be anchors, so each cell's content is). */
    private static String row(int index, String left, String right, String href) {
        String bg = index % 2 == 0 ? "background:#f9fafb;" : "";
        String border = index == 0 ? "" : "border-top:1px solid #e5e7eb;";
        String a = "<a href=\"" + href + "\" style=\"display:block;padding:10px 16px;text-decoration:none;color:#111827;\">";
        return "<tr style=\"" + border + bg + "\"><td style=\"padding:0;font-size:14px;color:#111827;font-weight:600;\">" + a + left
                + "</a></td><td style=\"padding:0;font-size:13px;color:#111827;text-align:right;\">" + a + right + "</a></td></tr>";
    }

    private static String row(int index, String left, String right) {
        String bg = index % 2 == 0 ? "background:#f9fafb;" : "";
        String border = index == 0 ? "" : "border-top:1px solid #e5e7eb;";
        return "<tr style=\"" + border + bg + "\"><td style=\"padding:10px 16px;font-size:14px;color:#111827;font-weight:600;\">" + left
                + "</td><td style=\"padding:10px 16px;font-size:13px;color:#111827;text-align:right;\">" + right + "</td></tr>";
    }

    private static void appendOverflow(StringBuilder rows, int total) {
        if (total > MAX_EMAIL_ROWS) {
            rows.append("<tr style=\"border-top:1px solid #e5e7eb;\"><td colspan=\"2\" style=\"padding:10px 16px;font-size:13px;color:#6b7280;\">and "
                    + (total - MAX_EMAIL_ROWS) + " more…</td></tr>");
        }
    }

    private static String esc(String s) {
        return s == null ? "" : HtmlUtils.htmlEscape(s);
    }

    private static String humanise(String enumName) {
        String s = enumName.toLowerCase().replace('_', ' ');
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static ZoneId zoneOf(Organisation org) {
        try {
            return ZoneId.of(org.getTimezone());
        } catch (DateTimeException | NullPointerException ex) {
            return ZoneId.of("UTC");
        }
    }
}
