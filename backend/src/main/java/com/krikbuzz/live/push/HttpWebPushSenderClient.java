package com.krikbuzz.live.push;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;

/**
 * Sends Web Push messages over HTTPS using pure-JDK RFC 8291 encryption
 * and RFC 8292 VAPID authorization. Redirects are disabled to prevent SSRF.
 */
@Component
public class HttpWebPushSenderClient implements PushSenderClient {

    private static final Logger log = LoggerFactory.getLogger(HttpWebPushSenderClient.class);

    private final AppPushProperties properties;
    private final WebPushCrypto.VapidKeyPair vapidKeys;
    private final HttpClient httpClient;

    public HttpWebPushSenderClient(AppPushProperties properties) {
        this.properties = properties;
        this.vapidKeys = properties.isConfigured()
                ? WebPushCrypto.parseVapidKeys(properties.vapidPublicKey(), properties.vapidPrivateKey())
                : null;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.httpTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    public boolean isConfigured() {
        return vapidKeys != null;
    }

    @Override
    public String publicKeyBase64Url() {
        return vapidKeys == null ? null : vapidKeys.publicKeyBase64Url();
    }

    @Override
    public int send(URI endpoint, String p256dh, String auth, byte[] jsonPayload) {
        if (vapidKeys == null) {
            return -1;
        }

        byte[] uaPublic = PushEndpointValidator.validateP256dh(p256dh);
        byte[] authSecret = PushEndpointValidator.validateAuth(auth);
        byte[] encrypted = WebPushCrypto.encryptPayload(jsonPayload, uaPublic, authSecret);
        String authorization = WebPushCrypto.createVapidAuthorizationHeader(
                endpoint,
                vapidKeys,
                properties.vapidSubject(),
                Instant.now()
        );

        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(Duration.ofMillis(properties.httpTimeoutMs()))
                .header("Content-Type", "application/octet-stream")
                .header("Content-Encoding", "aes128gcm")
                .header("TTL", "60")
                .header("Urgency", "high")
                .header("Authorization", authorization)
                .POST(HttpRequest.BodyPublishers.ofByteArray(encrypted))
                .build();

        try {
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            return response.statusCode();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.debug("Web Push request interrupted for host={}", endpoint.getHost());
            return -1;
        } catch (Exception ex) {
            log.debug("Web Push send failed for host={}: {}", endpoint.getHost(), ex.getClass().getSimpleName());
            return -1;
        }
    }
}
