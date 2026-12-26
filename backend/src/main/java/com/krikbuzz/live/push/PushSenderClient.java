package com.krikbuzz.live.push;

import java.net.URI;

public interface PushSenderClient {

    boolean isConfigured();

    String publicKeyBase64Url();

    /**
     * Sends an encrypted Web Push message and returns the HTTP status code,
     * or -1 if the network request failed before receiving a response.
     */
    int send(URI endpoint, String p256dh, String auth, byte[] jsonPayload);
}
