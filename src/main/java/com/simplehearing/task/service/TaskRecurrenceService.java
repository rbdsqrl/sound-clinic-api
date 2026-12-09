package com.simplehearing.task.service;

import com.simplehearing.common.exception.ApiException;
import com.simplehearing.notification.EmailService;
import com.simplehearing.organisation.entity.Organisation;
import com.simplehearing.organisation.repository.OrganisationRepository;
import com.simplehearing.task.dto.RecurrenceRequest;
import com.simplehearing.task.entity.Task;
import com.simplehearing.task.entity.TaskAssignee;
import com.simplehearing.task.entity.TaskRecurrence;
import com.simplehearing.task.enums.RecurrenceFrequency;
import com.simplehearing.task.enums.TaskStatus;
import com.simplehearing.task.repository.TaskAssigneeRepository;
import com.simplehearing.task.repository.TaskRecurrenceRepository;
import com.simplehearing.task.repository.TaskRepository;
import com.simplehearing.user.entity.User;
import com.simplehearing.user.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

/**
 * Repeating tasks. The creator's own task is the first occurrence; {@link #generateDue()} (run hourly) creates each later
 * one as an ordinary OPEN task on its day, in the organisation's own timezone, until the series is stopped or ends.
 * A missed day (server down across midnight) is skipped rather than back-filled, so people never get a pile of old tasks.
 */
@Service
public class TaskRecurrenceService {

    private static final Logger log = LoggerFactory.getLogger(TaskRecurrenceService.class);
    private static final Set<Integer> VALID_POSITIONS = Set.of(1, 2, 3, 4, -1);

    private final TaskRecurrenceRepository recurrenceRepository;
    private final TaskRepository taskRepository;
    private final TaskAssigneeRepository assigneeRepository;
    private final UserRepository userRepository;
    private final OrganisationRepository organisationRepository;
    private final EmailService emailService;

    public TaskRecurrenceService(TaskRecurrenceRepository recurrenceRepository, TaskRepository taskRepository,
                                 TaskAssigneeRepository assigneeRepository, UserRepository userRepository,
                                 OrganisationRepository organisationRepository, EmailService emailService) {
        this.recurrenceRepository = recurrenceRepository;
        this.taskRepository = taskRepository;
        this.assigneeRepository = assigneeRepository;
        this.userRepository = userRepository;
        this.organisationRepository = organisationRepository;
        this.emailService = emailService;
    }

    // ── The rule ────────────────────────────────────────────────────────────────

    /** Whether the series produces an occurrence on {@code date} (ignoring start/end dates). */
    public static boolean occursOn(TaskRecurrence r, LocalDate date) {
        switch (r.getFrequency()) {
            case DAILY:
                return true;
            case WEEKLY:
                return r.weekdaySet().contains(date.getDayOfWeek());
            case MONTHLY_DATE: {
                int last = date.lengthOfMonth();
                for (int d : r.monthDaySet()) {
                    if (Math.min(d, last) == date.getDayOfMonth()) return true;   // the 31st lands on a short month's last day
                }
                return false;
            }
            case MONTHLY_WEEKDAY: {
                if (!r.weekdaySet().contains(date.getDayOfWeek())) return false;
                Set<Integer> positions = r.weekPositionSet();
                int nth = (date.getDayOfMonth() - 1) / 7 + 1;
                boolean isLast = date.plusDays(7).getMonth() != date.getMonth();
                return positions.contains(nth) || (isLast && positions.contains(-1));
            }
            default:
                return false;
        }
    }

    // ── Creating a series ───────────────────────────────────────────────────────

    /** Validates the request and saves the series for a task being created; returns it so the task can point at it. */
    @Transactional
    public TaskRecurrence createSeries(RecurrenceRequest req, Task first, List<UUID> assigneeIds) {
        if (first.getDueDate() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "A repeating task needs a due date — it's the first occurrence");
        }
        RecurrenceFrequency f = req.frequency();
        Set<DayOfWeek> weekdays = req.weekdays() == null ? Set.of() : new HashSet<>(req.weekdays());
        Set<Integer> monthDays = req.monthDays() == null ? new TreeSet<>() : new TreeSet<>(req.monthDays());
        Set<Integer> positions = req.weekPositions() == null ? new TreeSet<>() : new TreeSet<>(req.weekPositions());

        switch (f) {
            case WEEKLY:
                if (weekdays.isEmpty()) throw new ApiException(HttpStatus.BAD_REQUEST, "Choose at least one day of the week");
                break;
            case MONTHLY_DATE:
                if (monthDays.isEmpty()) monthDays.add(first.getDueDate().getDayOfMonth());
                if (monthDays.stream().anyMatch(d -> d < 1 || d > 31)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "Dates of the month must be between 1 and 31");
                }
                break;
            case MONTHLY_WEEKDAY:
                if (weekdays.isEmpty()) throw new ApiException(HttpStatus.BAD_REQUEST, "Choose at least one day of the week");
                if (positions.isEmpty()) throw new ApiException(HttpStatus.BAD_REQUEST, "Choose which of those days in the month (1st, 2nd, 3rd, 4th or last)");
                if (!VALID_POSITIONS.containsAll(positions)) {
                    throw new ApiException(HttpStatus.BAD_REQUEST, "Positions must be 1st, 2nd, 3rd, 4th or last");
                }
                break;
            default:
                break;
        }
        if (req.endDate() != null && req.endDate().isBefore(first.getDueDate())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "The end date can't be before the first due date");
        }

        TaskRecurrence r = new TaskRecurrence();
        r.setOrgId(first.getOrgId());
        r.setCreatedBy(first.getAssignedBy());
        r.setTitle(first.getTitle());
        r.setDescription(first.getDescription());
        r.setPriority(first.getPriority());
        r.setAssigneeIdList(assigneeIds);
        r.setFrequency(f);
        r.setWeekdaySet(f == RecurrenceFrequency.WEEKLY || f == RecurrenceFrequency.MONTHLY_WEEKDAY ? weekdays : Set.of());
        r.setMonthDaySet(f == RecurrenceFrequency.MONTHLY_DATE ? monthDays : Set.of());
        r.setWeekPositionSet(f == RecurrenceFrequency.MONTHLY_WEEKDAY ? positions : Set.of());
        r.setStartDate(first.getDueDate());
        r.setEndDate(req.endDate());
        r.setLastGeneratedDate(first.getDueDate());   // the creator's own task is the first occurrence
        return recurrenceRepository.save(r);
    }

    /** Stops a series: no further occurrences are created; tasks already created are untouched. */
    @Transactional
    public void stop(UUID recurrenceId) {
        recurrenceRepository.findById(recurrenceId).ifPresent(r -> {
            r.setActive(false);
            recurrenceRepository.save(r);
        });
    }

    // ── Generating occurrences ──────────────────────────────────────────────────

    /** Creates today's occurrence for every active series whose rule matches today (each organisation's own today). */
    @Transactional
    public void generateDue() {
        Map<UUID, ZoneId> zones = new HashMap<>();
        int created = 0;
        for (TaskRecurrence r : recurrenceRepository.findByActiveTrue()) {
            try {
                ZoneId zone = zones.computeIfAbsent(r.getOrgId(), this::zoneOf);
                LocalDate today = LocalDate.now(zone);

                if (r.getEndDate() != null && today.isAfter(r.getEndDate())) {
                    r.setActive(false);
                    recurrenceRepository.save(r);
                    continue;
                }
                if (!today.isAfter(r.getStartDate())) continue;                                          // first occurrence is the creator's own task
                if (r.getLastGeneratedDate() != null && !today.isAfter(r.getLastGeneratedDate())) continue; // already made today
                if (!occursOn(r, today)) continue;

                if (createOccurrence(r, today)) created++;
                r.setLastGeneratedDate(today);
                recurrenceRepository.save(r);
            } catch (Exception e) {
                log.error("Could not create the next occurrence of repeating task {}: {}", r.getId(), e.getMessage(), e);
            }
        }
        if (created > 0) log.info("Created {} repeating task occurrence(s)", created);
    }

    private boolean createOccurrence(TaskRecurrence r, LocalDate date) {
        List<User> assignees = userRepository.findAllById(r.assigneeIdList()).stream().filter(User::isActive).toList();
        if (assignees.isEmpty()) {
            log.warn("Repeating task {} has no active assignee left — skipped for {}", r.getId(), date);
            return false;
        }
        Task t = new Task();
        t.setOrgId(r.getOrgId());
        t.setTitle(r.getTitle());
        t.setDescription(r.getDescription());
        t.setAssignedBy(r.getCreatedBy());
        t.setDueDate(date);
        t.setPriority(r.getPriority());
        t.setStatus(TaskStatus.OPEN);
        t.setRecurrenceId(r.getId());
        Task saved = taskRepository.save(t);
        assigneeRepository.saveAll(assignees.stream().map(u -> new TaskAssignee(saved.getId(), u.getId())).toList());

        User creator = userRepository.findById(r.getCreatedBy()).orElse(null);
        String creatorName = creator == null ? "Someone" : creator.getFirstName() + " " + creator.getLastName();
        String orgName = organisationRepository.findById(r.getOrgId()).map(Organisation::getName).orElse("SimpleHearing");
        for (User u : assignees) {
            emailService.sendTaskAssignmentEmail(u.getEmail(), u.getFirstName() + " " + u.getLastName(), creatorName,
                    saved.getTitle(), saved.getDescription(), date.toString(),
                    saved.getPriority() != null ? saved.getPriority().name() : "NORMAL", orgName);
        }
        return true;
    }

    private ZoneId zoneOf(UUID orgId) {
        try {
            return organisationRepository.findById(orgId).map(o -> ZoneId.of(o.getTimezone())).orElse(ZoneId.of("UTC"));
        } catch (DateTimeException | NullPointerException e) {
            return ZoneId.of("UTC");
        }
    }
}
