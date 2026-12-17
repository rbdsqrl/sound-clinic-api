package com.simplehearing.inquiry.repository;

import com.simplehearing.inquiry.entity.InquiryLog;
import org.springframework.data.jpa.repository.JpaRepository;

import org.springframework.data.jpa.repository.Query;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface InquiryLogRepository extends JpaRepository<InquiryLog, UUID> {
    List<InquiryLog> findByInquiryIdOrderByCreatedAtAsc(UUID inquiryId);

    List<InquiryLog> findByInquiryIdInOrderByCreatedAtAsc(List<UUID> inquiryIds);

    /** Latest log entry per inquiry — part of "last action" for the reminder idle check. */
    @Query("SELECT l.inquiryId AS itemId, MAX(l.createdAt) AS lastAt FROM InquiryLog l WHERE l.inquiryId IN :inquiryIds GROUP BY l.inquiryId")
    List<LastAt> lastLogByInquiryIdIn(List<UUID> inquiryIds);

    interface LastAt {
        UUID getItemId();
        Instant getLastAt();
    }
}
