package com.krikbuzz.live;

import com.krikbuzz.live.chat.LocalChatBlocklist;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LocalChatBlocklistTest {

    private final LocalChatBlocklist blocklist = new LocalChatBlocklist();

    @Test
    void blocksEnglishHindiAndHinglishAbuseIncludingObfuscation() {
        // English
        assertThat(blocklist.isBlocked("What a fucking joke")).isTrue();
        assertThat(blocklist.isBlocked("f4ck you loser")).isTrue();
        assertThat(blocklist.isBlocked("fuuuuuck off")).isTrue();
        assertThat(blocklist.isBlocked("go kill yourself")).isTrue();

        // Hinglish
        assertThat(blocklist.isBlocked("Abe chutiya hai kya")).isTrue();
        assertThat(blocklist.isBlocked("bhench0d bowler")).isTrue();
        assertThat(blocklist.isBlocked("tu bccc hai")).isTrue();
        assertThat(blocklist.isBlocked("teri maa ki")).isTrue();

        // Hindi (Devanagari)
        assertThat(blocklist.isBlocked("ये अंपायर चूतिया है")).isTrue();
        assertThat(blocklist.isBlocked("बहुत बड़ा हरामी है")).isTrue();
        assertThat(blocklist.isBlocked("तेरी माँ की")).isTrue();
    }

    @Test
    void allowsNormalCricketChatWithoutFalsePositives() {
        assertThat(blocklist.isBlocked("What a class cover drive!")).isFalse();
        assertThat(blocklist.isBlocked("Pass the ball quickly to the keeper")).isFalse();
        assertThat(blocklist.isBlocked("Awesome six by Rohan")).isFalse();
        assertThat(blocklist.isBlocked("Kya chakka mara hai bhai!")).isFalse();
        assertThat(blocklist.isBlocked("शानदार छक्का! कमाल कर दिया!")).isFalse();
        assertThat(blocklist.isBlocked("Bad over, need a wicket now")).isFalse();
    }
}
