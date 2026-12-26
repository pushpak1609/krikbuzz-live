package com.krikbuzz.live.push;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPrivateKeySpec;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.EllipticCurve;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;

/**
 * Pure-JDK implementation of RFC 8291 (Web Push aes128gcm content encryption)
 * and RFC 8292 (VAPID ES256 JWT signing).
 *
 * Uses zero external cryptographic dependencies to keep image size and heap
 * usage low inside 512 MB containers.
 */
public final class WebPushCrypto {

    private static final String CURVE_NAME = "secp256r1";
    private static final int RECORD_SIZE = 4096;
    private static final int GCM_TAG_BITS = 128;
    private static final int UNCOMPRESSED_POINT_LENGTH = 65;
    private static final int RAW_PRIVATE_KEY_LENGTH = 32;
    private static final int SALT_LENGTH = 16;
    private static final int AUTH_LENGTH = 16;
    private static final byte[] INFO_WEBPUSH = "WebPush: info\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] INFO_CEK = "Content-Encoding: aes128gcm\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] INFO_NONCE = "Content-Encoding: nonce\0".getBytes(StandardCharsets.US_ASCII);
    private static final String JWT_HEADER_B64 = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("{\"typ\":\"JWT\",\"alg\":\"ES256\"}".getBytes(StandardCharsets.UTF_8));
    private static final long VAPID_TTL_SECONDS = 12 * 3600L;

    private static final ECParameterSpec P256_SPEC = initP256Spec();
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Base64.Encoder B64_URL = Base64.getUrlEncoder().withoutPadding();

    private WebPushCrypto() {
    }

    private static ECParameterSpec initP256Spec() {
        try {
            AlgorithmParameters params = AlgorithmParameters.getInstance("EC");
            params.init(new ECGenParameterSpec(CURVE_NAME));
            return params.getParameterSpec(ECParameterSpec.class);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("P-256 curve not supported by JDK", ex);
        }
    }

    public record VapidKeyPair(ECPublicKey publicKey, ECPrivateKey privateKey, String publicKeyBase64Url) {
    }

    public static VapidKeyPair parseVapidKeys(String publicKeyB64, String privateKeyB64) {
        byte[] pubBytes = PushEndpointValidator.decodeBase64UrlStrict(publicKeyB64, "VAPID public");
        byte[] privBytes = PushEndpointValidator.decodeBase64UrlStrict(privateKeyB64, "VAPID private");
        if (pubBytes.length != UNCOMPRESSED_POINT_LENGTH || pubBytes[0] != 0x04) {
            throw new IllegalStateException("VAPID_PUBLIC_KEY must be a 65-byte uncompressed P-256 point (base64url)");
        }
        if (privBytes.length != RAW_PRIVATE_KEY_LENGTH) {
            throw new IllegalStateException("VAPID_PRIVATE_KEY must be a 32-byte raw P-256 scalar (base64url)");
        }
        ECPublicKey pubKey = decodeUncompressedPublicKey(pubBytes);
        ECPrivateKey privKey = decodePrivateKey(privBytes);
        return new VapidKeyPair(pubKey, privKey, B64_URL.encodeToString(pubBytes));
    }

    public static ECPublicKey decodeUncompressedPublicKey(byte[] uncompressed) {
        if (uncompressed == null || uncompressed.length != UNCOMPRESSED_POINT_LENGTH || uncompressed[0] != 0x04) {
            throw new IllegalArgumentException("Expected 65-byte uncompressed P-256 public key");
        }
        BigInteger x = new BigInteger(1, Arrays.copyOfRange(uncompressed, 1, 33));
        BigInteger y = new BigInteger(1, Arrays.copyOfRange(uncompressed, 33, 65));
        if (!isPointOnP256Curve(x, y)) {
            throw new IllegalArgumentException("Public key point is not on curve P-256");
        }
        try {
            KeyFactory kf = KeyFactory.getInstance("EC");
            return (ECPublicKey) kf.generatePublic(new ECPublicKeySpec(new ECPoint(x, y), P256_SPEC));
        } catch (GeneralSecurityException ex) {
            throw new IllegalArgumentException("Invalid P-256 public key", ex);
        }
    }

    public static ECPrivateKey decodePrivateKey(byte[] rawScalar) {
        if (rawScalar == null || rawScalar.length != RAW_PRIVATE_KEY_LENGTH) {
            throw new IllegalArgumentException("Expected 32-byte P-256 private key");
        }
        BigInteger s = new BigInteger(1, rawScalar);
        if (s.signum() <= 0 || s.compareTo(P256_SPEC.getOrder()) >= 0) {
            throw new IllegalArgumentException("Private key scalar out of P-256 range");
        }
        try {
            KeyFactory kf = KeyFactory.getInstance("EC");
            return (ECPrivateKey) kf.generatePrivate(new ECPrivateKeySpec(s, P256_SPEC));
        } catch (GeneralSecurityException ex) {
            throw new IllegalArgumentException("Invalid P-256 private key", ex);
        }
    }

    public static byte[] encodeUncompressedPublicKey(ECPublicKey key) {
        ECPoint w = key.getW();
        byte[] out = new byte[UNCOMPRESSED_POINT_LENGTH];
        out[0] = 0x04;
        writeFixedLength(w.getAffineX(), out, 1, 32);
        writeFixedLength(w.getAffineY(), out, 33, 32);
        return out;
    }

    /**
     * Encrypts a UTF-8 Web Push payload using RFC 8291 (aes128gcm content encoding).
     */
    public static byte[] encryptPayload(byte[] plaintext, byte[] uaPublicBytes, byte[] authSecret) {
        if (uaPublicBytes.length != UNCOMPRESSED_POINT_LENGTH || uaPublicBytes[0] != 0x04) {
            throw new IllegalArgumentException("Invalid subscriber p256dh key");
        }
        if (authSecret.length != AUTH_LENGTH) {
            throw new IllegalArgumentException("Invalid subscriber auth secret");
        }
        byte[] salt = new byte[SALT_LENGTH];
        SECURE_RANDOM.nextBytes(salt);
        KeyPair asKeyPair = generateP256KeyPair();
        return encryptPayloadWithKeys(plaintext, uaPublicBytes, authSecret, salt, asKeyPair);
    }

    static byte[] encryptPayloadWithKeys(
            byte[] plaintext,
            byte[] uaPublicBytes,
            byte[] authSecret,
            byte[] salt,
            KeyPair asKeyPair
    ) {
        try {
            ECPublicKey uaPublic = decodeUncompressedPublicKey(uaPublicBytes);
            byte[] asPublicBytes = encodeUncompressedPublicKey((ECPublicKey) asKeyPair.getPublic());

            KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
            agreement.init(asKeyPair.getPrivate());
            agreement.doPhase(uaPublic, true);
            byte[] ecdhSecret = agreement.generateSecret();

            // RFC 8291 Section 3.4 key derivation
            byte[] prkKey = hkdfExtract(authSecret, ecdhSecret);
            byte[] keyInfo = concat(INFO_WEBPUSH, uaPublicBytes, asPublicBytes);
            byte[] ikm = hkdfExpand(prkKey, keyInfo, 32);

            byte[] prk = hkdfExtract(salt, ikm);
            byte[] cek = hkdfExpand(prk, INFO_CEK, 16);
            byte[] nonce = hkdfExpand(prk, INFO_NONCE, 12);

            // RFC 8188 Section 2: single last record terminated with 0x02 delimiter
            byte[] padded = new byte[plaintext.length + 1];
            System.arraycopy(plaintext, 0, padded, 0, plaintext.length);
            padded[plaintext.length] = 0x02;

            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(GCM_TAG_BITS, nonce));
            byte[] ciphertext = cipher.doFinal(padded);

            // Header: salt (16) || rs (4) || idlen (1) || keyid (65) || ciphertext
            ByteBuffer buffer = ByteBuffer.allocate(SALT_LENGTH + 4 + 1 + asPublicBytes.length + ciphertext.length);
            buffer.put(salt);
            buffer.putInt(RECORD_SIZE);
            buffer.put((byte) asPublicBytes.length);
            buffer.put(asPublicBytes);
            buffer.put(ciphertext);
            return buffer.array();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to encrypt Web Push payload", ex);
        }
    }

    /**
     * Generates the RFC 8292 Authorization header value: "vapid t=<jwt>, k=<pub>".
     */
    public static String createVapidAuthorizationHeader(
            URI endpoint,
            VapidKeyPair vapidKeys,
            String subject,
            Instant now
    ) {
        String audience = endpoint.getScheme().toLowerCase() + "://" + endpoint.getHost().toLowerCase();
        if (endpoint.getPort() != -1 && endpoint.getPort() != 443) {
            audience += ":" + endpoint.getPort();
        }
        long exp = now.getEpochSecond() + VAPID_TTL_SECONDS;
        String claimsJson = "{\"aud\":\"" + escapeJson(audience) + "\",\"exp\":" + exp
                + ",\"sub\":\"" + escapeJson(subject) + "\"}";
        String signingInput = JWT_HEADER_B64 + "." + B64_URL.encodeToString(claimsJson.getBytes(StandardCharsets.UTF_8));

        try {
            Signature signer = Signature.getInstance("SHA256withECDSAinP1363Format");
            signer.initSign(vapidKeys.privateKey());
            signer.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            byte[] sig = signer.sign();
            String jwt = signingInput + "." + B64_URL.encodeToString(sig);
            return "vapid t=" + jwt + ", k=" + vapidKeys.publicKeyBase64Url();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to sign VAPID JWT", ex);
        }
    }

    static KeyPair generateP256KeyPair() {
        try {
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
            kpg.initialize(new ECGenParameterSpec(CURVE_NAME), SECURE_RANDOM);
            return kpg.generateKeyPair();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Failed to generate ephemeral P-256 keypair", ex);
        }
    }

    static byte[] hkdfExtract(byte[] salt, byte[] ikm) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(salt, "HmacSHA256"));
        return mac.doFinal(ikm);
    }

    static byte[] hkdfExpand(byte[] prk, byte[] info, int length) throws GeneralSecurityException {
        if (length > 32) {
            throw new IllegalArgumentException("HKDF expand length > 32 not supported");
        }
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(info);
        mac.update((byte) 0x01);
        byte[] okm = mac.doFinal();
        return Arrays.copyOf(okm, length);
    }

    private static boolean isPointOnP256Curve(BigInteger x, BigInteger y) {
        EllipticCurve curve = P256_SPEC.getCurve();
        BigInteger p = ((java.security.spec.ECFieldFp) curve.getField()).getP();
        if (x.signum() < 0 || x.compareTo(p) >= 0 || y.signum() < 0 || y.compareTo(p) >= 0) {
            return false;
        }
        BigInteger lhs = y.multiply(y).mod(p);
        BigInteger rhs = x.multiply(x).multiply(x)
                .add(curve.getA().multiply(x))
                .add(curve.getB())
                .mod(p);
        return lhs.equals(rhs);
    }

    private static void writeFixedLength(BigInteger value, byte[] dest, int offset, int len) {
        byte[] raw = value.toByteArray();
        int copyLen = Math.min(raw.length, len);
        int srcPos = raw.length > len ? raw.length - len : 0;
        int destPos = offset + (len - copyLen);
        System.arraycopy(raw, srcPos, dest, destPos, copyLen);
    }

    private static byte[] concat(byte[] a, byte[] b, byte[] c) {
        byte[] out = new byte[a.length + b.length + c.length];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, b.length);
        System.arraycopy(c, 0, out, a.length + b.length, c.length);
        return out;
    }

    private static String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
