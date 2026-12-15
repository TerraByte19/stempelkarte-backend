package com.example.stemplekarte.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Name und Nachricht zum Geschenk. Haelt fest: was Menschen wirklich tippen
 * (Emojis, Arabisch, Persisch, indische Schriften), kommt Zeichen fuer Zeichen
 * an; Unsichtbares, Zeichentuerme und Leerzeilen-Wuesten nicht; und niemand
 * heisst "Stampit".
 */
class GeschenkTextTest {

    private static String n(String s) { return GeschenkText.nachricht(s); }

    @ParameterizedTest
    @ValueSource(strings = {
            "Alles Gute zum Geburtstag, Mama!\n\nDeine Sarah",
            "👨‍👩‍👧‍👦 👩🏽‍🚀 🏳️‍🌈 🏴‍☠️ ❤️‍🔥 🐦‍⬛ 🧑🏿‍🤝‍🧑🏻 🏃🏽‍♀️‍➡️", "❤️ ☎︎ 1️⃣ #️⃣ 🇩🇪🇹🇷 👍🏾 ©️",
            "می‌خواهم خانه‌ها را ببینم", "نامه‌ای برای تو", "ه‍ ١٤٤٥", "کوردستان‌مان",
            "كُلُّ عَامٍ وَأَنْتُمْ بِخَيْرٍ", "ٱللَّٰهُ نُورُ ٱلسَّمَٰوَٰتِ ۝", "بِسْمِ ٱللَّٰهِ ٱلرَّحْمَٰنِ ٱلرَّحِيمِ",
            "क्‍ष क्‌ष र्‍य", "ශ්‍රී ලංකා", "ന്‍ അവന്‍", "สวัสดีปีใหม่ที่รัก", "Chúc mừng sinh nhật", "e\u0301 a\u0308",
            "שָׁלוֹם", "お誕生日おめでとう", "İyi ki doğdun, çiçeğim!", "a  b", "<b>&amp;</b> \"'`"})
    void echteTexte_bleibenZeichenFuerZeichen(String s) {
        assertThat(n(s)).isEqualTo(s);
    }

    @Test
    void unsichtbaresFliegtRaus() {
        assertThat(n("a\u200Bb\u2060c\uFEFFd\u00ADe\u200Ef\u200Fg\u061Ch")).isEqualTo("abcdefgh");
        assertThat(n("a\u202Eb\u202Cc\u2066d\u2069e\u206Af")).isEqualTo("abcdef");
        assertThat(n("a\u0000b\u0007c\u007Fd\u0080e\u009Ff\u001B[0m")).isEqualTo("abcdef[0m");
        // Tag-Zeichen: darin laesst sich ein ganzer Satz verstecken.
        assertThat(n("a" + new String(Character.toChars(0xE0048)) + new String(Character.toChars(0xE0069)) + "b")).isEqualTo("ab");
        assertThat(n("a\uF8FFb\uFFFCc\uFFFEd\uFDD0e\u034Ff\uFE00g\u180Eh")).isEqualTo("abcdefgh");
        assertThat(n("a\u3164b\u2800c\u00A0d\te")).isEqualTo("a b c d e");
        assertThat(n("\u200B\u2060\u3164 \n")).isNull();
        assertThat(GeschenkText.name("\u200B \u202E")).isNull();
        assertThat(GeschenkText.name(null)).isNull();
    }

    @Test
    void verbinder_nurWoSieEtwasBewirken() {
        assertThat(n("a\u200Db\u200Cc")).isEqualTo("abc");
        assertThat(n("👩\u200D")).isEqualTo("👩");
        assertThat(n("👩\u200Da")).isEqualTo("👩a");
        assertThat(n("می\u200C\u200C\u200D\u200Cخواهم")).isEqualTo("می\u200Cخواهم");
        assertThat(n("a\uFE0Fb")).isEqualTo("ab");
        assertThat(n("❤\uFE0F\uFE0F\uFE0F")).isEqualTo("❤\uFE0F");
    }

    @Test
    void hoechstensEineLeerzeile() {
        assertThat(n("a\n\n\n\n\nb")).isEqualTo("a\n\nb");
        assertThat(n("a\r\n\r\n\r\nb\rc")).isEqualTo("a\n\nb\nc");
        assertThat(n("a\n \n\t\n\u200B\n\u3164\nb")).isEqualTo("a\n\nb");
        assertThat(n("a\u2028\u2029\u0085\u000B\fb")).isEqualTo("a\n\nb");
        assertThat(n("\n\n a  \n b \n\n")).isEqualTo("a\n b");
        assertThat(GeschenkText.name("Oma\nund\u2028 \t Opa")).isEqualTo("Oma und Opa");
    }

    @Test
    void zeichentuerme_werdenGestutzt() {
        assertThat(n("a" + "\u0335".repeat(50) + "b" + "\u0301".repeat(50))).isEqualTo("a" + "\u0335".repeat(4) + "b" + "\u0301".repeat(4));
        assertThat(n("a" + "\u20DD".repeat(9))).hasSize(5);
        // Dazwischen gestreute Unsichtbare setzen die Zaehlung nicht zurueck.
        assertThat(n("ا" + "\u064E\u200D".repeat(20)).chars().filter(c -> c == 0x64E).count()).isEqualTo(4);
        assertThat(n("a" + "\u0301\u200B".repeat(20))).hasSize(5);
    }

    @Test
    void einsameSurrogate_abgelehnt() {
        for (String s : new String[]{"a\uD83D", "\uDE00a", "\uD83D\uD83D\uDE00", "\uDE00\uD83D"}) {
            assertThatThrownBy(() -> n(s)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> GeschenkText.name(s)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"Oma", "Tim & Jana", "سارة", "Жанна", "美咲", "7", "Müller ❤️", "Stefan", "Stampfer", "Pitt Stamm",
            "Tamina", "Samira und Pit", "O’Neil-Straße", "Stempel Pit", "Anna S. Tamm"})
    void echteNamen(String s) { assertThat(GeschenkText.name(s)).isEqualTo(s); }

    @ParameterizedTest
    @ValueSource(strings = {"!!!", "❤️", "...", "👨‍👩‍👧", "\u0301", "—", "✔", "®"})
    void nameOhneBuchstabeOderZiffer_abgelehnt(String s) {
        assertThatThrownBy(() -> GeschenkText.name(s)).isInstanceOf(GutscheinService.NameUngueltig.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Stampit", "STAMPIT", "stampit Support", "Dein Stampit-Team", "S t a m p i t", "S.t.a.m.p.i.t",
            "Stamp it", "Stamp-It", "S\u200Bt\u200Bampit", "Sta\u00ADmpit", "Ｓｔａｍｐｉｔ", "𝓢𝓽𝓪𝓶𝓹𝓲𝓽", "Ⓢⓣⓐⓜⓟⓘⓣ", "🆂🆃🅰🅼🅿🅸🆃 x",
            "🇸🇹🇦🇲🇵🇮🇹 x", "Stаmрit", "Ѕтамріт", "ꜱᴛᴀᴍᴘɪᴛ", "Stampıt", "STAMPİT", "Stamplt", "St@mp1t", "$tamp!t", "S!t!a!m!p!i!t",
            "S\u0301t\u0301a\u0301m\u0301p\u0301i\u0301t", "Staampitt", "Frag_Stampit_"})
    void stampitImNamen_abgelehnt(String s) {
        assertThatThrownBy(() -> GeschenkText.name(s)).isInstanceOf(GutscheinService.NameUngueltig.class);
    }

    @Test
    void laenge_zaehltNachDemAufraeumen() {
        assertThat(GeschenkText.name("\u200B".repeat(100) + "x".repeat(40))).hasSize(40);
        assertThatThrownBy(() -> GeschenkText.name("x".repeat(41))).hasMessageContaining("40");
        assertThat(n("x".repeat(300))).hasSize(300);
        assertThatThrownBy(() -> n("x".repeat(301))).hasMessageContaining("300");
    }

    /** Die Anfrage ist offen: ein riesiger Text darf den Server nicht beschaeftigen. */
    @Test
    @Timeout(10)
    void riesigeTexte_sindSchnellErledigt() {
        assertThat(n(" ".repeat(3_000_000))).isNull();
        assertThat(n("\n \n".repeat(1_000_000))).isNull();
        assertThatThrownBy(() -> n("a \n".repeat(1_000_000))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> n("a" + "\u0301\u200D ".repeat(1_000_000))).isInstanceOf(IllegalArgumentException.class);
    }
}
