package com.simplehearing.task.repository;

import com.simplehearing.task.entity.TaskLog;
import org.springframework.data.jpa.repository.JpaRepository;

import org.springframework.data.jpa.repository.Query;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface TaskLogRepository extends JpaRepository<TaskLog, UUID> {
    List<TaskLog> findByTaskIdOrderByCreatedAtAsc(UUID taskId);

    /** Latest activity-log entry per task — part of "last action" for the reminder idle check. */
    @Query("SELECT l.taskId AS itemId, MAX(l.createdAt) AS lastAt FROM TaskLog l WHERE l.taskId IN :taskIds GROUP BY l.taskId")
    List<LastAt> lastActivityByTaskIdIn(List<UUID> taskIds);

    interface LastAt {
        UUID getItemId();
        Instant getLastAt();
    }
}
