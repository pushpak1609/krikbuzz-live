package com.krikbuzz.live.push;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Base64;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Strictly validates Web Push subscription endpoints and encryption keys
 * to prevent SSRF and reject fake or malformed push endpoints.
 */
public final class PushEndpointValidator {

    private static final int MAX_ENDPOINT_LENGTH = 2048;
    private static final Pattern HOST_LABEL_PATTERN = Pattern.compile("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$");
    private static final Pattern IPV4_PATTERN = Pattern.compile("^\\d{1,3}(?:\\.\\d{1,3}){3}$");
    private static final Pattern BASE64URL_PATTERN = Pattern.compile("^[A-Za-z0-9_-]+={0,2}$");

    private static final Set<String> EXACT_ALLOWED_HOSTS = Set.of(
            "fcm.googleapis.com",
            "android.googleapis.com",
            "updates.push.services.mozilla.com",
            "web.push.apple.com"
    );

    private static final Set<String> ALLOWED_SUFFIX_DOMAINS = Set.of(
            ".push.services.mozilla.com",
            ".notify.windows.com",
            ".push.apple.com"
    );

    private PushEndpointValidator() {
    }

    public static URI validateEndpoint(String rawEndpoint) {
        if (rawEndpoint == null || rawEndpoint.isBlank()) {
            throw new IllegalArgumentException("Push endpoint is required");
        }
        String trimmed = rawEndpoint.trim();
        if (trimmed.length() > MAX_ENDPOINT_LENGTH) {
            throw new IllegalArgumentException("Push endpoint is too long");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c <= 0x20 || c == 0x7F) {
                throw new IllegalArgumentException("Push endpoint contains invalid characters");
            }
        }

        URI uri;
        try {
            uri = new URI(trimmed);
        } catch (URISyntaxException ex) {
            throw new IllegalArgumentException("Invalid push endpoint URL");
        }

        String scheme = uri.getScheme();
        if (scheme == null || !"https".equalsIgnoreCase(scheme)) {
            throw new IllegalArgumentException("Push endpoint must use HTTPS");
        }
        if (uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("Push endpoint must not include credentials");
        }
        if (uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Push endpoint must not include a fragment");
        }
        int port = uri.getPort();
        if (port != -1 && port != 443) {
            throw new IllegalArgumentException("Push endpoint must use standard HTTPS port");
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Push endpoint host is missing");
        }
        String normalizedHost = host.toLowerCase(Locale.ROOT);
        if (!isValidHostname(normalizedHost) || !isAllowedPushHost(normalizedHost)) {
            throw new IllegalArgumentException("Unsupported push service endpoint");
        }

        String rawPath = uri.getRawPath();
        if (rawPath == null || rawPath.isEmpty() || "/".equals(rawPath)) {
            throw new IllegalArgumentException("Push endpoint path is missing");
        }

        return uri;
    }

    public static boolean isAllowedPushHost(String lowercaseHost) {
        if (EXACT_ALLOWED_HOSTS.contains(lowercaseHost)) {
            return true;
        }
        for (String suffix : ALLOWED_SUFFIX_DOMAINS) {
            if (lowercaseHost.endsWith(suffix) && lowercaseHost.length() > suffix.length()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isValidHostname(String host) {
        if (host.length() > 253 || host.startsWith(".") || host.endsWith(".") || host.contains("..")) {
            return false;
        }
        if (host.contains(":") || IPV4_PATTERN.matcher(host).matches() || "localhost".equals(host)) {
            return false;
        }
        String[] labels = host.split("\\.");
        if (labels.length < 3) {
            return false;
        }
        for (String label : labels) {
            if (!HOST_LABEL_PATTERN.matcher(label).matches()) {
                return false;
            }
        }
        return true;
    }

    public static byte[] validateP256dh(String raw) {
        byte[] decoded = decodeBase64UrlStrict(raw, "p256dh");
        if (decoded.length != 65 || decoded[0] != 0x04) {
            throw new IllegalArgumentException("Invalid p256dh key format");
        }
        // Verify point actually lies on the P-256 curve.
        WebPushCrypto.decodeUncompressedPublicKey(decoded);
        return decoded;
    }

    public static byte[] validateAuth(String raw) {
        byte[] decoded = decodeBase64UrlStrict(raw, "auth");
        if (decoded.length != 16) {
            throw new IllegalArgumentException("Invalid auth key format");
        }
        return decoded;
    }

    public static byte[] decodeBase64UrlStrict(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(fieldName + " key is required");
        }
        String trimmed = raw.trim();
        if (!BASE64URL_PATTERN.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Invalid " + fieldName + " key encoding");
        }
        try {
            return Base64.getUrlDecoder().decode(trimmed);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid " + fieldName + " key encoding");
        }
    }
}
