package com.krikbuzz.live.push;

import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.match.MatchNotFoundException;
import com.krikbuzz.live.match.MatchRepository;
import com.krikbuzz.live.push.PushDtos.PublicKeyResponse;
import com.krikbuzz.live.push.PushDtos.SubscribeRequest;
import com.krikbuzz.live.push.PushDtos.SubscriptionStatusResponse;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages Web Push subscriptions and sends wicket notifications asynchronously
 * off the ball-broadcast path with:
 * - Strict push service endpoint allowlist (SSRF protection)
 * - Atomic DB-backed 1-minute per-device cooldown (no unbounded heap maps)
 * - Dead subscription cleanup (HTTP 404 / 410)
 * - Paged DB reads and bounded concurrent sends (512 MB safe)
 */
@Service
public class PushNotificationService {

    private static final Logger log = LoggerFactory.getLogger(PushNotificationService.class);
    private static final int MAX_COMMENTARY_SNIPPET = 120;

    private final PushSubscriptionRepository subscriptionRepository;
    private final MatchRepository matchRepository;
    private final PushSenderClient senderClient;
    private final AppPushProperties properties;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final ExecutorService pushExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore sendConcurrency;

    public PushNotificationService(
            PushSubscriptionRepository subscriptionRepository,
            MatchRepository matchRepository,
            PushSenderClient senderClient,
            AppPushProperties properties,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper
    ) {
        this.subscriptionRepository = subscriptionRepository;
        this.matchRepository = matchRepository;
        this.senderClient = senderClient;
        this.properties = properties;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.sendConcurrency = new Semaphore(properties.maxConcurrentSends());
    }

    public PublicKeyResponse getPublicKey() {
        if (!senderClient.isConfigured()) {
            return new PublicKeyResponse(false, null);
        }
        return new PublicKeyResponse(true, senderClient.publicKeyBase64Url());
    }

    public SubscriptionStatusResponse subscribe(String matchId, SubscribeRequest request) {
        if (!senderClient.isConfigured()) {
            throw new PushDisabledException("Web Push notifications are not configured on this server");
        }
        if (!matchRepository.existsById(matchId)) {
            throw new MatchNotFoundException(matchId);
        }

        URI validatedEndpoint = PushEndpointValidator.validateEndpoint(request.endpoint());
        PushEndpointValidator.validateP256dh(request.keys().p256dh());
        PushEndpointValidator.validateAuth(request.keys().auth());
        String normalizedEndpoint = validatedEndpoint.toString();
        String p256dh = request.keys().p256dh().trim();
        String auth = request.keys().auth().trim();

        transactionTemplate.executeWithoutResult(status -> {
            Optional<PushSubscription> existingOpt = subscriptionRepository.findByEndpoint(normalizedEndpoint);
            if (existingOpt.isPresent()) {
                PushSubscription existing = existingOpt.get();
                existing.setMatchId(matchId);
                existing.setP256dh(p256dh);
                existing.setAuth(auth);
                existing.setUpdatedAt(Instant.now());
                subscriptionRepository.save(existing);
                return;
            }
            if (subscriptionRepository.count() >= properties.maxSubscriptions()) {
                throw new PushCapacityException("Notification subscription limit reached");
            }
            subscriptionRepository.save(new PushSubscription(matchId, normalizedEndpoint, p256dh, auth));
        });

        return new SubscriptionStatusResponse(true, matchId);
    }

    public SubscriptionStatusResponse unsubscribe(String matchId, String rawEndpoint) {
        URI validatedEndpoint = PushEndpointValidator.validateEndpoint(rawEndpoint);
        String normalizedEndpoint = validatedEndpoint.toString();

        transactionTemplate.executeWithoutResult(status ->
                subscriptionRepository.deleteByMatchIdAndEndpoint(matchId, normalizedEndpoint)
        );
        return new SubscriptionStatusResponse(false, matchId);
    }

    /**
     * Schedules async wicket notifications on a virtual thread so the ball WebSocket
     * broadcast returns immediately and is never slowed or disrupted.
     */
    public CompletableFuture<DispatchStats> notifyWicketAsync(String matchId, BallResponse ball) {
        if (!ball.isWicket() || !senderClient.isConfigured()) {
            return CompletableFuture.completedFuture(DispatchStats.ZERO);
        }
        return CompletableFuture.supplyAsync(() -> {
            try {
                return notifyWicket(matchId, ball);
            } catch (Exception ex) {
                log.warn("Failed to dispatch wicket push notifications for match='{}' seq={}: {}",
                        matchId, ball.seq(), ex.getMessage());
                return DispatchStats.ZERO;
            }
        }, pushExecutor);
    }

    public DispatchStats notifyWicket(String matchId, BallResponse ball) {
        if (!ball.isWicket() || !senderClient.isConfigured()) {
            return DispatchStats.ZERO;
        }

        byte[] payloadBytes = buildWicketPayload(matchId, ball);
        Instant now = Instant.now();
        Instant cutoff = now.minusSeconds(properties.minIntervalSeconds());

        AtomicInteger sent = new AtomicInteger();
        AtomicInteger skippedCooldown = new AtomicInteger();
        AtomicInteger removedDead = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();

        long afterId = 0L;
        int pageSize = properties.pageSize();

        while (true) {
            long cursor = afterId;
            List<PushSubscription> page = subscriptionRepository.findBatchByMatchIdAfterId(
                    matchId, cursor, PageRequest.of(0, pageSize));
            if (page.isEmpty()) {
                break;
            }

            List<CompletableFuture<Void>> futures = new ArrayList<>(page.size());
            for (PushSubscription sub : page) {
                afterId = Math.max(afterId, sub.getId());
                URI endpoint;
                try {
                    endpoint = PushEndpointValidator.validateEndpoint(sub.getEndpoint());
                } catch (IllegalArgumentException ex) {
                    deleteSubscriptionQuietly(sub.getId());
                    removedDead.incrementAndGet();
                    continue;
                }

                Integer claimed = transactionTemplate.execute(status ->
                        subscriptionRepository.claimNotificationSlot(sub.getId(), now, cutoff)
                );
                if (claimed == null || claimed == 0) {
                    skippedCooldown.incrementAndGet();
                    continue;
                }

                CompletableFuture<Void> future = CompletableFuture.runAsync(() -> {
                    boolean acquired = false;
                    try {
                        sendConcurrency.acquire();
                        acquired = true;
                        int statusCode = senderClient.send(endpoint, sub.getP256dh(), sub.getAuth(), payloadBytes);
                        if (statusCode >= 200 && statusCode < 300) {
                            sent.incrementAndGet();
                        } else if (statusCode == 404 || statusCode == 410) {
                            deleteSubscriptionQuietly(sub.getId());
                            removedDead.incrementAndGet();
                        } else {
                            failed.incrementAndGet();
                            log.debug("Web Push delivery returned HTTP {} for subId={} host={}",
                                    statusCode, sub.getId(), endpoint.getHost());
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        failed.incrementAndGet();
                    } catch (Exception ex) {
                        failed.incrementAndGet();
                        log.debug("Web Push delivery error for subId={} host={}: {}",
                                sub.getId(), endpoint.getHost(), ex.getClass().getSimpleName());
                    } finally {
                        if (acquired) {
                            sendConcurrency.release();
                        }
                    }
                }, pushExecutor);
                futures.add(future);
            }

            if (!futures.isEmpty()) {
                CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).join();
            }

            if (page.size() < pageSize) {
                break;
            }
        }

        DispatchStats stats = new DispatchStats(sent.get(), skippedCooldown.get(), removedDead.get(), failed.get());
        if (stats.totalAttempted() > 0) {
            log.info("Wicket push dispatch match='{}' seq={}: sent={} skippedCooldown={} removedDead={} failed={}",
                    matchId, ball.seq(), stats.sent(), stats.skippedCooldown(), stats.removedDead(), stats.failed());
        }
        return stats;
    }

    private void deleteSubscriptionQuietly(Long id) {
        try {
            transactionTemplate.executeWithoutResult(status ->
                    subscriptionRepository.deleteBySubscriptionId(id)
            );
        } catch (Exception ex) {
            log.debug("Failed to delete dead push subscription id={}: {}", id, ex.getClass().getSimpleName());
        }
    }

    private byte[] buildWicketPayload(String matchId, BallResponse ball) {
        String dismissed = ball.dismissedPlayer() != null && !ball.dismissedPlayer().isBlank()
                ? ball.dismissedPlayer()
                : ball.batter();
        String title = "WICKET! " + dismissed;
        String detail = ball.overDisplay() + " · " + ball.bowler()
                + (ball.wicketType() != null && !ball.wicketType().isBlank()
                ? " (" + ball.wicketType().replace('_', ' ') + ")"
                : "");
        String snippet = ball.commentary() == null ? "" : ball.commentary().trim();
        if (snippet.length() > MAX_COMMENTARY_SNIPPET) {
            snippet = snippet.substring(0, MAX_COMMENTARY_SNIPPET - 1) + "…";
        }
        String body = snippet.isEmpty() ? detail : detail + " — " + snippet;

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", title);
        payload.put("body", body);
        payload.put("matchId", matchId);
        payload.put("seq", ball.seq());
        payload.put("url", "/");
        return objectMapper.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
    }

    @PreDestroy
    public void shutdown() {
        pushExecutor.shutdown();
        try {
            if (!pushExecutor.awaitTermination(2, TimeUnit.SECONDS)) {
                pushExecutor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            pushExecutor.shutdownNow();
        }
    }

    public record DispatchStats(int sent, int skippedCooldown, int removedDead, int failed) {
        public static final DispatchStats ZERO = new DispatchStats(0, 0, 0, 0);

        public int totalAttempted() {
            return sent + skippedCooldown + removedDead + failed;
        }
    }
}
