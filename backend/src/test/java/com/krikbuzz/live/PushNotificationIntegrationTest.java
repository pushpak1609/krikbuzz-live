package com.krikbuzz.live;

import com.krikbuzz.live.match.Match;
import com.krikbuzz.live.match.MatchDtos.BallResponse;
import com.krikbuzz.live.match.MatchRepository;
import com.krikbuzz.live.push.PushNotificationService;
import com.krikbuzz.live.push.PushNotificationService.DispatchStats;
import com.krikbuzz.live.push.PushSenderClient;
import com.krikbuzz.live.push.PushSubscription;
import com.krikbuzz.live.push.PushSubscriptionRepository;
import com.krikbuzz.live.push.WebPushCrypto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.net.URI;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PushNotificationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MatchRepository matchRepository;

    @Autowired
    private PushSubscriptionRepository subscriptionRepository;

    @Autowired
    private PushNotificationService pushNotificationService;

    @MockitoBean
    private PushSenderClient pushSenderClient;

    private String sampleP256dh;
    private String sampleAuth;
    private String sampleVapidPub;

    @BeforeEach
    void setUp() throws Exception {
        reset(pushSenderClient);
        subscriptionRepository.deleteAll();
        if (!matchRepository.existsById("demo")) {
            matchRepository.save(new Match("demo", 1, "Mumbai Strikers", "Bangalore Royals", 20));
        }

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();
        byte[] pubBytes = WebPushCrypto.encodeUncompressedPublicKey((ECPublicKey) kp.getPublic());
        sampleP256dh = Base64.getUrlEncoder().withoutPadding().encodeToString(pubBytes);
        sampleAuth = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]);
        sampleVapidPub = sampleP256dh;

        when(pushSenderClient.isConfigured()).thenReturn(true);
        when(pushSenderClient.publicKeyBase64Url()).thenReturn(sampleVapidPub);
        when(pushSenderClient.send(any(URI.class), anyString(), anyString(), any(byte[].class))).thenReturn(201);
    }

    @Test
    void returnsDisabledStateAndRejectsSubscribeWhenUnconfigured() throws Exception {
        when(pushSenderClient.isConfigured()).thenReturn(false);

        mockMvc.perform(get("/api/push/public-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.publicKey").doesNotExist());

        mockMvc.perform(post("/api/matches/demo/push-subscriptions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(subscribeJson("https://fcm.googleapis.com/fcm/send/dev-disabled")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("push_disabled"));
    }

    @Test
    void subscribesUpdatesUnsubscribesAndRejectsFakeEndpoints() throws Exception {
        mockMvc.perform(get("/api/push/public-key"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.publicKey").value(sampleVapidPub));

        // Fake / SSRF endpoint rejected
        mockMvc.perform(post("/api/matches/demo/push-subscriptions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(subscribeJson("https://evil.example.com/hook")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("bad_request"));

        String endpoint = "https://fcm.googleapis.com/fcm/send/device-1";

        // Subscribe
        mockMvc.perform(post("/api/matches/demo/push-subscriptions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(subscribeJson(endpoint)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.subscribed").value(true))
                .andExpect(jsonPath("$.matchId").value("demo"));

        // Re-subscribe updates existing row (no duplicate)
        mockMvc.perform(post("/api/matches/demo/push-subscriptions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(subscribeJson(endpoint)))
                .andExpect(status().isCreated());

        assertThat(subscriptionRepository.count()).isEqualTo(1);

        // Unsubscribe
        mockMvc.perform(delete("/api/matches/demo/push-subscriptions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"endpoint\":\"" + endpoint + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.subscribed").value(false));

        assertThat(subscriptionRepository.count()).isZero();
    }

    @Test
    void sendsOnlyOnWicketsEnforcesOnePerMinuteAndRemovesDeadSubscriptions() throws Exception {
        String liveEndpoint = "https://fcm.googleapis.com/fcm/send/live-device";
        String goneEndpoint = "https://updates.push.services.mozilla.com/wpush/v2/dead-410";
        String notFoundEndpoint = "https://wns2-par02p.notify.windows.com/w/?token=dead-404";
        String flakyEndpoint = "https://web.push.apple.com/flaky-500";

        subscriptionRepository.save(new PushSubscription("demo", liveEndpoint, sampleP256dh, sampleAuth));
        subscriptionRepository.save(new PushSubscription("demo", goneEndpoint, sampleP256dh, sampleAuth));
        subscriptionRepository.save(new PushSubscription("demo", notFoundEndpoint, sampleP256dh, sampleAuth));
        subscriptionRepository.save(new PushSubscription("demo", flakyEndpoint, sampleP256dh, sampleAuth));

        when(pushSenderClient.send(eq(URI.create(liveEndpoint)), anyString(), anyString(), any())).thenReturn(201);
        when(pushSenderClient.send(eq(URI.create(goneEndpoint)), anyString(), anyString(), any())).thenReturn(410);
        when(pushSenderClient.send(eq(URI.create(notFoundEndpoint)), anyString(), anyString(), any())).thenReturn(404);
        when(pushSenderClient.send(eq(URI.create(flakyEndpoint)), anyString(), anyString(), any())).thenReturn(500);

        // Non-wicket ball never sends
        DispatchStats nonWicket = pushNotificationService.notifyWicketAsync("demo", ball(1, false)).get(3, TimeUnit.SECONDS);
        assertThat(nonWicket).isEqualTo(DispatchStats.ZERO);
        verify(pushSenderClient, never()).send(any(), anyString(), anyString(), any());

        // First wicket sends to all 4; removes 410 and 404; keeps 201 and 500
        DispatchStats firstWicket = pushNotificationService.notifyWicketAsync("demo", ball(2, true)).get(5, TimeUnit.SECONDS);
        assertThat(firstWicket.sent()).isEqualTo(1);
        assertThat(firstWicket.removedDead()).isEqualTo(2);
        assertThat(firstWicket.failed()).isEqualTo(1);
        assertThat(firstWicket.skippedCooldown()).isZero();
        assertThat(subscriptionRepository.findByEndpoint(goneEndpoint)).isEmpty();
        assertThat(subscriptionRepository.findByEndpoint(notFoundEndpoint)).isEmpty();
        assertThat(subscriptionRepository.findByEndpoint(liveEndpoint)).isPresent();
        assertThat(subscriptionRepository.findByEndpoint(flakyEndpoint)).isPresent();

        // Immediate second wicket skips both remaining devices due to 1-min cooldown
        DispatchStats secondWicket = pushNotificationService.notifyWicketAsync("demo", ball(3, true)).get(5, TimeUnit.SECONDS);
        assertThat(secondWicket.sent()).isZero();
        assertThat(secondWicket.skippedCooldown()).isEqualTo(2);
        verify(pushSenderClient, times(1)).send(eq(URI.create(liveEndpoint)), anyString(), anyString(), any());

        // A brand-new device subscribed right now still gets the wicket alert
        String freshEndpoint = "https://fcm.googleapis.com/fcm/send/fresh-device";
        subscriptionRepository.save(new PushSubscription("demo", freshEndpoint, sampleP256dh, sampleAuth));
        when(pushSenderClient.send(eq(URI.create(freshEndpoint)), anyString(), anyString(), any())).thenReturn(201);

        DispatchStats thirdWicket = pushNotificationService.notifyWicketAsync("demo", ball(4, true)).get(5, TimeUnit.SECONDS);
        assertThat(thirdWicket.sent()).isEqualTo(1);
        assertThat(thirdWicket.skippedCooldown()).isEqualTo(2);
    }

    private String subscribeJson(String endpoint) {
        return "{\"endpoint\":\"" + endpoint + "\",\"keys\":{\"p256dh\":\"" + sampleP256dh + "\",\"auth\":\"" + sampleAuth + "\"}}";
    }

    private static BallResponse ball(int seq, boolean isWicket) {
        return new BallResponse(
                seq,
                1,
                1,
                0,
                seq,
                "0." + seq,
                "Rohan Sharma",
                "Aarav Mehta",
                "Varun Iyer",
                isWicket ? 0 : 4,
                0,
                null,
                true,
                isWicket,
                isWicket ? "BOWLED" : null,
                isWicket ? "Rohan Sharma" : null,
                isWicket ? "BOWLED! Stumps shattered." : "FOUR!",
                Instant.now()
        );
    }
}
