package com.simplehearing.task.entity;

import com.simplehearing.task.enums.RecurrenceFrequency;
import com.simplehearing.task.enums.TaskPriority;
import jakarta.persistence.*;
import org.hibernate.annotations.CreationTimestamp;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;
import java.util.stream.Collectors;

/** The rule behind a repeating task, plus what each new occurrence copies. */
@Entity
@Table(name = "task_recurrences")
public class TaskRecurrence {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "created_by", nullable = false)
    private UUID createdBy;

    @Column(nullable = false, length = 255)
    private String title;

    @Column(columnDefinition = "TEXT")
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TaskPriority priority = TaskPriority.MEDIUM;

    @Column(name = "assignee_ids", nullable = false, columnDefinition = "TEXT")
    private String assigneeIds;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private RecurrenceFrequency frequency;

    @Column(length = 40)
    private String weekdays;

    @Column(name = "month_days", length = 120)
    private String monthDays;

    @Column(name = "week_positions", length = 40)
    private String weekPositions;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date")
    private LocalDate endDate;

    @Column(name = "last_generated_date")
    private LocalDate lastGeneratedDate;

    @Column(nullable = false)
    private boolean active = true;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    // ── list <-> comma-separated helpers ────────────────────────────────────────

    private static String join(Collection<?> items) {
        return items == null || items.isEmpty() ? null : items.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    private static List<String> split(String csv) {
        return csv == null || csv.isBlank() ? List.of() : Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    public List<UUID> assigneeIdList()       { return split(assigneeIds).stream().map(UUID::fromString).toList(); }
    public void setAssigneeIdList(List<UUID> v) { this.assigneeIds = join(v); }
    public Set<DayOfWeek> weekdaySet()       { return split(weekdays).stream().map(DayOfWeek::valueOf).collect(Collectors.toCollection(() -> EnumSet.noneOf(DayOfWeek.class))); }
    public void setWeekdaySet(Collection<DayOfWeek> v) { this.weekdays = join(v == null ? null : v.stream().sorted().toList()); }
    public Set<Integer> monthDaySet()        { return split(monthDays).stream().map(Integer::valueOf).collect(Collectors.toCollection(TreeSet::new)); }
    public void setMonthDaySet(Collection<Integer> v) { this.monthDays = join(v == null ? null : v.stream().sorted().toList()); }
    public Set<Integer> weekPositionSet()    { return split(weekPositions).stream().map(Integer::valueOf).collect(Collectors.toCollection(TreeSet::new)); }
    public void setWeekPositionSet(Collection<Integer> v) { this.weekPositions = join(v == null ? null : v.stream().sorted().toList()); }

    public UUID getId() { return id; }
    public UUID getOrgId() { return orgId; }
    public void setOrgId(UUID v) { this.orgId = v; }
    public UUID getCreatedBy() { return createdBy; }
    public void setCreatedBy(UUID v) { this.createdBy = v; }
    public String getTitle() { return title; }
    public void setTitle(String v) { this.title = v; }
    public String getDescription() { return description; }
    public void setDescription(String v) { this.description = v; }
    public TaskPriority getPriority() { return priority; }
    public void setPriority(TaskPriority v) { this.priority = v; }
    public RecurrenceFrequency getFrequency() { return frequency; }
    public void setFrequency(RecurrenceFrequency v) { this.frequency = v; }
    public LocalDate getStartDate() { return startDate; }
    public void setStartDate(LocalDate v) { this.startDate = v; }
    public LocalDate getEndDate() { return endDate; }
    public void setEndDate(LocalDate v) { this.endDate = v; }
    public LocalDate getLastGeneratedDate() { return lastGeneratedDate; }
    public void setLastGeneratedDate(LocalDate v) { this.lastGeneratedDate = v; }
    public boolean isActive() { return active; }
    public void setActive(boolean v) { this.active = v; }
    public Instant getCreatedAt() { return createdAt; }
}
