package com.krikbuzz.live.ai;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Strict numeric grounding guard for AI-generated cricket text.
 * Extracts every numeric token (integers, decimals, comma-grouped numbers, slash scores,
 * numbers glued to units/ordinals, and Unicode digits) and verifies that each one matches
 * a value computed from the database facts.
 */
public final class NumberGrounder {

    // Matches comma-grouped integers/decimals or plain integers/decimals (e.g., 142, 10.11, 1,234.5).
    private static final Pattern NUMBER_PATTERN = Pattern.compile("\\d+(?:,\\d{3})*(?:\\.\\d+)?");

    private NumberGrounder() {
    }

    /**
     * Returns true iff every number appearing in {@code text} is present in {@code allowedNumbers}.
     * Blank text is rejected.
     */
    public static boolean isGrounded(String text, Set<BigDecimal> allowedNumbers) {
        if (text == null || text.isBlank()) {
            return false;
        }
        Set<BigDecimal> found = extractNumbers(text);
        if (found.isEmpty()) {
            return true;
        }
        if (allowedNumbers == null || allowedNumbers.isEmpty()) {
            return false;
        }
        for (BigDecimal value : found) {
            if (!allowedNumbers.contains(value)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns the set of normalized numeric values extracted from {@code text}.
     * Unicode digits (e.g., Devanagari, fullwidth) are converted to ASCII first so
     * invented numbers cannot bypass grounding checks.
     */
    public static Set<BigDecimal> extractNumbers(String text) {
        Set<BigDecimal> result = new LinkedHashSet<>();
        if (text == null || text.isEmpty()) {
            return result;
        }
        String normalized = normalizeDigits(text);
        Matcher matcher = NUMBER_PATTERN.matcher(normalized);
        while (matcher.find()) {
            String raw = matcher.group().replace(",", "");
            result.add(normalize(new BigDecimal(raw)));
        }
        return result;
    }

    /**
     * Recursively collects every numeric value (and any numbers embedded in string fields like
     * "overDisplay": "6.2" or "overs": "19.5") from a computed facts structure.
     */
    public static Set<BigDecimal> collectAllowedNumbers(Object value) {
        Set<BigDecimal> allowed = new LinkedHashSet<>();
        collectRecursive(value, allowed);
        return allowed;
    }

    private static void collectRecursive(Object value, Set<BigDecimal> allowed) {
        if (value == null) {
            return;
        }
        if (value instanceof BigDecimal bd) {
            allowed.add(normalize(bd));
        } else if (value instanceof Integer i) {
            allowed.add(normalize(BigDecimal.valueOf(i)));
        } else if (value instanceof Long l) {
            allowed.add(normalize(BigDecimal.valueOf(l)));
        } else if (value instanceof Double d) {
            if (Double.isFinite(d)) {
                allowed.add(normalize(BigDecimal.valueOf(d)));
            }
        } else if (value instanceof Float f) {
            if (Float.isFinite(f)) {
                allowed.add(normalize(BigDecimal.valueOf(f)));
            }
        } else if (value instanceof Number n) {
            allowed.add(normalize(new BigDecimal(n.toString())));
        } else if (value instanceof String s) {
            // Strings such as "6.2" or "142/6" may hold exact DB-computed display values.
            allowed.addAll(extractNumbers(s));
        } else if (value instanceof Map<?, ?> map) {
            for (Object entryValue : map.values()) {
                collectRecursive(entryValue, allowed);
            }
        } else if (value instanceof Collection<?> collection) {
            for (Object item : collection) {
                collectRecursive(item, allowed);
            }
        }
    }

    public static BigDecimal normalize(BigDecimal value) {
        BigDecimal stripped = value.stripTrailingZeros();
        if (stripped.compareTo(BigDecimal.ZERO) == 0) {
            return BigDecimal.ZERO;
        }
        // Normalize negative scale (e.g., 100 -> 1E+2) back to plain scale 0 for consistent equality/hashing.
        if (stripped.scale() < 0) {
            stripped = stripped.setScale(0);
        }
        return stripped;
    }

    static String normalizeDigits(String input) {
        StringBuilder sb = null;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (ch >= '0' && ch <= '9') {
                if (sb != null) {
                    sb.append(ch);
                }
            } else if (Character.isDigit(ch)) {
                int numeric = Character.digit(ch, 10);
                if (numeric >= 0 && numeric <= 9) {
                    if (sb == null) {
                        sb = new StringBuilder(input.length());
                        sb.append(input, 0, i);
                    }
                    sb.append((char) ('0' + numeric));
                } else if (sb != null) {
                    sb.append(ch);
                }
            } else if (sb != null) {
                sb.append(ch);
            }
        }
        return sb == null ? input : sb.toString();
    }
}
