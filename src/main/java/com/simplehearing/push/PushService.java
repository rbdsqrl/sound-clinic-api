package com.simplehearing.push;

import com.fasterxml.jackson.databind.ObjectMapper;
import nl.martijndwars.webpush.Notification;
import nl.martijndwars.webpush.Subscription;
import org.apache.http.HttpResponse;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.security.Security;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Sends Web Push notifications (desktop browsers, and phones' browsers / installed web app) to the devices users have
 * allowed. A no-op when no VAPID keys are configured. Subscriptions the browser reports as gone (404/410) are deleted.
 */
@Service
public class PushService {

    private static final Logger log = LoggerFactory.getLogger(PushService.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final PushProperties props;
    private final PushSubscriptionRepository repository;
    private nl.martijndwars.webpush.PushService client;

    public PushService(PushProperties props, PushSubscriptionRepository repository) {
        this.props = props;
        this.repository = repository;
    }

    public boolean isEnabled() { return props.isConfigured(); }

    public String publicKey() { return props.getVapidPublicKey(); }

    // The web-push library looks up the "BC" provider by name — including when it builds a Notification, which
    // happens before the client below exists — so it has to be registered as soon as this class loads.
    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    private synchronized nl.martijndwars.webpush.PushService client() throws Exception {
        if (client == null) {
            client = new nl.martijndwars.webpush.PushService(
                    props.getVapidPublicKey(), props.getVapidPrivateKey(), props.getSubject());
        }
        return client;
    }

    /** Registers (or re-points to the current user) a device. */
    public void subscribe(UUID userId, String endpoint, String p256dh, String auth, String userAgent) {
        PushSubscription sub = repository.findByEndpoint(endpoint).orElseGet(PushSubscription::new);
        sub.setUserId(userId);
        sub.setEndpoint(endpoint);
        sub.setP256dh(p256dh);
        sub.setAuth(auth);
        sub.setUserAgent(userAgent != null && userAgent.length() > 255 ? userAgent.substring(0, 255) : userAgent);
        repository.save(sub);
    }

    public void unsubscribe(UUID userId, String endpoint) {
        repository.findByEndpoint(endpoint)
                .filter(s -> s.getUserId().equals(userId))
                .ifPresent(repository::delete);
    }

    /** Pushes the same message to every device of each given user. Never throws. */
    public void sendToUsers(Collection<UUID> userIds, String title, String body, String url, String tag) {
        if (!isEnabled() || userIds.isEmpty()) return;
        List<PushSubscription> subs = repository.findByUserIdIn(userIds);
        for (PushSubscription s : subs) send(s, title, body, url, tag);
    }

    public void sendToUser(UUID userId, String title, String body, String url, String tag) {
        sendToUsers(List.of(userId), title, body, url, tag);
    }

    private void send(PushSubscription s, String title, String body, String url, String tag) {
        try {
            String payload = MAPPER.writeValueAsString(Map.of("title", title, "body", body, "url", url, "tag", tag));
            Notification n = new Notification(
                    new Subscription(s.getEndpoint(), new Subscription.Keys(s.getP256dh(), s.getAuth())), payload);
            HttpResponse res = client().send(n);
            int status = res.getStatusLine().getStatusCode();
            if (status == 404 || status == 410) {
                repository.deleteByEndpoint(s.getEndpoint());
            } else if (status >= 300) {
                log.warn("Push to subscription {} returned HTTP {}", s.getId(), status);
            }
        } catch (Exception e) {
            log.warn("Push to subscription {} failed: {}", s.getId(), e.getMessage());
        }
    }
}
