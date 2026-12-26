package com.krikbuzz.live;

import com.krikbuzz.live.push.WebPushCrypto;
import com.krikbuzz.live.push.WebPushCrypto.VapidKeyPair;
import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;

class WebPushCryptoTest {

    @Test
    void encryptsPayloadDecryptableByBrowserUserAgentPerRfc8291() throws Exception {
        KeyPair uaKp = generateP256();
        byte[] uaPubBytes = WebPushCrypto.encodeUncompressedPublicKey((ECPublicKey) uaKp.getPublic());
        byte[] authSecret = new byte[]{
                1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16
        };
        byte[] plaintext = "{\"title\":\"WICKET!\",\"body\":\"Bowled him!\"}".getBytes(StandardCharsets.UTF_8);

        byte[] encrypted = WebPushCrypto.encryptPayload(plaintext, uaPubBytes, authSecret);

        // Parse RFC 8188 header
        ByteBuffer buf = ByteBuffer.wrap(encrypted);
        byte[] salt = new byte[16];
        buf.get(salt);
        int rs = buf.getInt();
        int idLen = buf.get() & 0xFF;
        byte[] asPubBytes = new byte[idLen];
        buf.get(asPubBytes);
        byte[] ciphertext = new byte[buf.remaining()];
        buf.get(ciphertext);

        assertThat(rs).isEqualTo(4096);
        assertThat(idLen).isEqualTo(65);
        assertThat(asPubBytes[0]).isEqualTo((byte) 0x04);

        // Act as user agent to decrypt
        ECPublicKey asPub = WebPushCrypto.decodeUncompressedPublicKey(asPubBytes);
        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(uaKp.getPrivate());
        ka.doPhase(asPub, true);
        byte[] ecdhSecret = ka.generateSecret();

        byte[] prkKey = hmacSha256(authSecret, ecdhSecret);
        byte[] keyInfo = concat("WebPush: info\0".getBytes(StandardCharsets.US_ASCII), uaPubBytes, asPubBytes);
        byte[] ikm = hkdfExpand(prkKey, keyInfo, 32);

        byte[] prk = hmacSha256(salt, ikm);
        byte[] cek = hkdfExpand(prk, "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII), 16);
        byte[] nonce = hkdfExpand(prk, "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII), 12);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
        byte[] padded = cipher.doFinal(ciphertext);

        assertThat(padded[padded.length - 1]).isEqualTo((byte) 0x02);
        byte[] decrypted = Arrays.copyOf(padded, padded.length - 1);
        assertThat(decrypted).isEqualTo(plaintext);
    }

    @Test
    void signsValidVapidEs256JwtVerifiableWithPublicKey() throws Exception {
        KeyPair kp = generateP256();
        byte[] pubBytes = WebPushCrypto.encodeUncompressedPublicKey((ECPublicKey) kp.getPublic());
        byte[] privRaw = toFixed32(((ECPrivateKey) kp.getPrivate()).getS().toByteArray());
        String pubB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(pubBytes);
        String privB64 = Base64.getUrlEncoder().withoutPadding().encodeToString(privRaw);

        VapidKeyPair parsed = WebPushCrypto.parseVapidKeys(pubB64, privB64);
        String authHeader = WebPushCrypto.createVapidAuthorizationHeader(
                URI.create("https://fcm.googleapis.com/fcm/send/abc123"),
                parsed,
                "mailto:admin@krikbuzz.live",
                Instant.ofEpochSecond(1_700_000_000L)
        );

        assertThat(authHeader).startsWith("vapid t=").contains(", k=" + pubB64);
        String jwt = authHeader.substring("vapid t=".length(), authHeader.indexOf(", k="));
        String[] parts = jwt.split("\\.");
        assertThat(parts).hasSize(3);

        String claims = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
        assertThat(claims)
                .contains("\"aud\":\"https://fcm.googleapis.com\"")
                .contains("\"sub\":\"mailto:admin@krikbuzz.live\"")
                .contains("\"exp\":1700043200");

        byte[] sig = Base64.getUrlDecoder().decode(parts[2]);
        assertThat(sig).hasSize(64);

        Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(parsed.publicKey());
        verifier.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
        assertThat(verifier.verify(sig)).isTrue();
    }

    private static KeyPair generateP256() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
        kpg.initialize(new ECGenParameterSpec("secp256r1"));
        return kpg.generateKeyPair();
    }

    private static byte[] hmacSha256(byte[] key, byte[] data) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(data);
    }

    private static byte[] hkdfExpand(byte[] prk, byte[] info, int len) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(info);
        mac.update((byte) 0x01);
        return Arrays.copyOf(mac.doFinal(), len);
    }

    private static byte[] concat(byte[] a, byte[] b, byte[] c) {
        byte[] out = new byte[a.length + b.length + c.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        System.arraycopy(c, 0, out, a.length + b.length, c.length);
        return out;
    }

    private static byte[] toFixed32(byte[] raw) {
        byte[] out = new byte[32];
        int copyLen = Math.min(raw.length, 32);
        int srcPos = raw.length > 32 ? raw.length - 32 : 0;
        System.arraycopy(raw, srcPos, out, 32 - copyLen, copyLen);
        return out;
    }
}
