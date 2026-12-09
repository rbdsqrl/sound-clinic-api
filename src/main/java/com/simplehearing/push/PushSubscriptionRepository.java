package com.simplehearing.push;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PushSubscriptionRepository extends JpaRepository<PushSubscription, UUID> {
    Optional<PushSubscription> findByEndpoint(String endpoint);
    List<PushSubscription> findByUserId(UUID userId);
    List<PushSubscription> findByUserIdIn(Collection<UUID> userIds);

    @Transactional
    void deleteByEndpoint(String endpoint);
}
