package com.krikbuzz.live.push;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class PushDtos {

    private PushDtos() {
    }

    public record PublicKeyResponse(boolean enabled, String publicKey) {
    }

    public record PushKeys(
            @NotBlank(message = "p256dh key is required")
            @Size(max = 256, message = "p256dh key is too long")
            String p256dh,
            @NotBlank(message = "auth key is required")
            @Size(max = 128, message = "auth key is too long")
            String auth
    ) {
    }

    public record SubscribeRequest(
            @NotBlank(message = "endpoint is required")
            @Size(max = 2048, message = "endpoint is too long")
            String endpoint,
            @NotNull(message = "keys are required")
            @Valid
            PushKeys keys
    ) {
    }

    public record UnsubscribeRequest(
            @NotBlank(message = "endpoint is required")
            @Size(max = 2048, message = "endpoint is too long")
            String endpoint
    ) {
    }

    public record SubscriptionStatusResponse(boolean subscribed, String matchId) {
    }
}
