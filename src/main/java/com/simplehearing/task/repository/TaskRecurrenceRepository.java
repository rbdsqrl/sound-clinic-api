package com.simplehearing.task.repository;

import com.simplehearing.task.entity.TaskRecurrence;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface TaskRecurrenceRepository extends JpaRepository<TaskRecurrence, UUID> {
    List<TaskRecurrence> findByActiveTrue();
}
