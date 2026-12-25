package com.krikbuzz.live.chat;

import org.springframework.stereotype.Component;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Fast local fallback blocklist covering English, Hindi (Devanagari), and Hinglish
 * profanity, slurs, harassment, and threats. Used when Gemini is unconfigured,
 * times out, hits quota, or returns an unexpected response.
 */
@Component
public class LocalChatBlocklist {

    private static final Pattern ZERO_WIDTH = Pattern.compile("[\\u200B-\\u200D\\uFEFF\\u00AD]");
    private static final Pattern REPEATED_CHARS = Pattern.compile("(.)\\1{2,}");
    private static final Pattern NON_ALNUM_SPACE = Pattern.compile("[^\\p{L}\\p{M}\\p{N}\\s]");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s+");
    private static final Pattern LATIN_WORD_SPLIT = Pattern.compile("\\s+");

    // Exact token matches (after normalization & leetspeak folding) for Latin/Hinglish words
    private static final Set<String> BLOCKED_TOKENS = Set.of(
            // English profanity & slurs
            "fuck", "fucker", "fucking", "fucked", "fack", "fck", "fuk", "fuq", "fvck",
            "motherfucker", "mf", "mofo",
            "shit", "bullshit", "bitch", "bitches", "asshole", "bastard", "dick",
            "dickhead", "pussy", "cunt", "whore", "slut", "retard", "retarded",
            "faggot", "fag", "nigger", "nigga", "kike", "chink", "rape", "rapist",
            "kys",
            // Hinglish profanity & slurs
            "bc", "mc", "bkl", "mkc", "bhenchod", "behenchod", "bhosdike", "bhosdi",
            "bhosda", "madarchod", "maderchod", "chutiya", "chutiye", "chutiyapa",
            "chut", "lund", "lauda", "lawda", "loda", "gandu", "gaandu", "gand",
            "gaand", "harami", "haramkhor", "kamina", "kamine", "kaminey", "kutta",
            "kutti", "kutte", "randi", "randwa", "bhadwa", "bhadwe", "jhatu",
            "jhaatu", "suar", "suwar", "hijra", "chakka", "tatti", "ullu", "saala"
    );

    // Multi-word phrases (matched with word boundaries in normalized Latin text)
    private static final List<String> BLOCKED_PHRASES = List.of(
            "kill yourself",
            "go die",
            "fuck you",
            "fuck off",
            "son of a bitch",
            "piece of shit",
            "teri maa",
            "teri ma ki",
            "teri behen",
            "teri bhen",
            "maa ki chut",
            "ma ki chut",
            "behen ke lode",
            "bhen ke lode",
            "mar ja",
            "tujhe maar dunga",
            "free crypto",
            "click here to win"
    );

    // Devanagari Hindi profanity & abusive phrases (substring check)
    private static final List<String> BLOCKED_HINDI = List.of(
            "मादरचोद",
            "भेनचोद",
            "बहनचोद",
            "चूतिया",
            "चूतिये",
            "भोसड़ी",
            "भोसडी",
            "भोसड़ा",
            "गांडू",
            "गांड",
            "लंड",
            "लौड़ा",
            "लौडा",
            "रंडी",
            "हरामी",
            "हरामखोर",
            "कमीना",
            "कमीने",
            "कुत्ता",
            "कुत्ते",
            "कुत्ती",
            "भड़वा",
            "भड़वे",
            "सूअर",
            "मर जा",
            "मार दूंगा",
            "तेरी माँ"
    );

    public boolean isBlocked(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }

        String cleaned = ZERO_WIDTH.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC))
                .replaceAll("")
                .toLowerCase(Locale.ROOT);

        // 1. Check Devanagari Hindi terms on raw normalized text (before stripping marks).
        for (String term : BLOCKED_HINDI) {
            if (cleaned.contains(term)) {
                return true;
            }
        }

        // 2. Fold common leetspeak symbols for Latin/Hinglish matching.
        String folded = foldLeetspeak(cleaned);
        String collapsed = REPEATED_CHARS.matcher(folded).replaceAll("$1");
        String collapsedDouble = REPEATED_CHARS.matcher(folded).replaceAll("$1$1");

        String normalizedSingle = normalizeSpacing(collapsed);
        String normalizedDouble = normalizeSpacing(collapsedDouble);
        String normalizedRaw = normalizeSpacing(folded);

        if (matchesTokenOrPhrase(normalizedRaw)
                || matchesTokenOrPhrase(normalizedSingle)
                || matchesTokenOrPhrase(normalizedDouble)) {
            return true;
        }

        return false;
    }

    private boolean matchesTokenOrPhrase(String normalized) {
        if (normalized.isEmpty()) {
            return false;
        }

        String[] tokens = LATIN_WORD_SPLIT.split(normalized);
        for (String token : tokens) {
            if (BLOCKED_TOKENS.contains(token)) {
                // "chakka" is ambiguous in cricket ("six" in Hindi/Hinglish!) — only block outside obvious cricket praise?
                // Wait: avoid false positives on "kya chakka mara"! Handle carefully below.
                if (token.equals("chakka") && isCricketSixContext(normalized)) {
                    continue;
                }
                return true;
            }
        }

        String padded = " " + normalized + " ";
        for (String phrase : BLOCKED_PHRASES) {
            if (padded.contains(" " + phrase + " ")) {
                return true;
            }
        }

        return false;
    }

    private static boolean isCricketSixContext(String normalized) {
        return normalized.contains("mara")
                || normalized.contains("maara")
                || normalized.contains("laga")
                || normalized.contains("lagaya")
                || normalized.contains("what a")
                || normalized.contains("kya")
                || normalized.contains("six");
    }

    private static String normalizeSpacing(String input) {
        String spaced = NON_ALNUM_SPACE.matcher(input).replaceAll(" ");
        return MULTI_SPACE.matcher(spaced).replaceAll(" ").trim();
    }

    private static String foldLeetspeak(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            sb.append(switch (c) {
                case '0' -> 'o';
                case '1', '!' -> 'i';
                case '3' -> 'e';
                case '4', '@' -> 'a';
                case '5', '$' -> 's';
                case '7' -> 't';
                default -> c;
            });
        }
        return sb.toString();
    }
}
