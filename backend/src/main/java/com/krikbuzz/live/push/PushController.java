package com.krikbuzz.live.push;

import com.krikbuzz.live.push.PushDtos.PublicKeyResponse;
import com.krikbuzz.live.push.PushDtos.SubscribeRequest;
import com.krikbuzz.live.push.PushDtos.SubscriptionStatusResponse;
import com.krikbuzz.live.push.PushDtos.UnsubscribeRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PushController {

    private final PushNotificationService pushService;

    public PushController(PushNotificationService pushService) {
        this.pushService = pushService;
    }

    @GetMapping("/api/push/public-key")
    public PublicKeyResponse publicKey() {
        return pushService.getPublicKey();
    }

    @PostMapping("/api/matches/{matchId}/push-subscriptions")
    public ResponseEntity<SubscriptionStatusResponse> subscribe(
            @PathVariable String matchId,
            @Valid @RequestBody SubscribeRequest request
    ) {
        SubscriptionStatusResponse response = pushService.subscribe(matchId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @DeleteMapping("/api/matches/{matchId}/push-subscriptions")
    public ResponseEntity<SubscriptionStatusResponse> unsubscribe(
            @PathVariable String matchId,
            @Valid @RequestBody UnsubscribeRequest request
    ) {
        SubscriptionStatusResponse response = pushService.unsubscribe(matchId, request.endpoint());
        return ResponseEntity.ok(response);
    }
}
