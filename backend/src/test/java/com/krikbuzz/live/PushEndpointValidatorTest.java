package com.krikbuzz.live;

import com.krikbuzz.live.push.PushEndpointValidator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;

import static com.krikbuzz.live.push.WebPushCrypto.encodeUncompressedPublicKey;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PushEndpointValidatorTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "https://fcm.googleapis.com/fcm/send/abc123",
            "https://android.googleapis.com/gcm/send/xyz",
            "https://updates.push.services.mozilla.com/wpush/v2/token",
            "https://updates-autopush.push.services.mozilla.com/wpush/v2/token",
            "https://wns2-par02p.notify.windows.com/w/?token=abc",
            "https://web.push.apple.com/QAbCdEf"
    })
    void allowsRealPushServiceEndpoints(String endpoint) {
        assertThat(PushEndpointValidator.validateEndpoint(endpoint).getScheme()).isEqualTo("https");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://fcm.googleapis.com/fcm/send/abc",
            "https://localhost/push",
            "https://127.0.0.1/push",
            "https://169.254.169.254/latest/meta-data/",
            "https://[::1]/push",
            "https://evil.example.com/fcm/send/abc",
            "https://evilfcm.googleapis.com/fcm/send/abc",
            "https://fcm.googleapis.com.evil.com/fcm/send/abc",
            "https://storage.googleapis.com/bucket/object",
            "https://fcm.googleapis.com:8443/fcm/send/abc",
            "https://user:pass@fcm.googleapis.com/fcm/send/abc",
            "https://fcm.googleapis.com/fcm/send/abc#frag",
            "https://fcm.googleapis.com/",
            "https://fcm.googleapis.com",
            "https://notify.windows.com/w/?token=abc",
            "https://fcm.googleapis.com./fcm/send/abc",
            "not-a-url"
    })
    void rejectsNonPushAndSsrfEndpoints(String endpoint) {
        assertThatThrownBy(() -> PushEndpointValidator.validateEndpoint(endpoint))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void validatesP256dhAndAuthKeys() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = kpg.generateKeyPair();
        byte[] pub = encodeUncompressedPublicKey((ECPublicKey) kp.getPublic());
        String p256dh = Base64.getUrlEncoder().withoutPadding().encodeToString(pub);
        String auth = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]);

        assertThat(PushEndpointValidator.validateP256dh(p256dh)).hasSize(65);
        assertThat(PushEndpointValidator.validateAuth(auth)).hasSize(16);

        // Wrong lengths / invalid curve point
        assertThatThrownBy(() -> PushEndpointValidator.validateP256dh(Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32])))
                .isInstanceOf(IllegalArgumentException.class);

        byte[] offCurve = pub.clone();
        offCurve[64] ^= 0x01;
        assertThatThrownBy(() -> PushEndpointValidator.validateP256dh(Base64.getUrlEncoder().withoutPadding().encodeToString(offCurve)))
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> PushEndpointValidator.validateAuth(Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[15])))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
