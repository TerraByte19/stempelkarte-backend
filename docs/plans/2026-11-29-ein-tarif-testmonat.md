# Ein Tarif und Testmonat – Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Basic/Pro-Sperren entfernen, den Monatspreis aus Kundenkarten und Filialen selbst rechnen, Testphase auf 30 Tage mit 7 Tagen Schonfrist umstellen.

**Architecture:** Eine reine Rechenklasse `service.Preis` liefert Betrag und Art. `Shop` bekommt zwei Spalten (`fester_preis_cent`, `preis_hoeher_ab`). `Tarif.erlaubt` gibt immer `true` zurück, `TarifPruefung.testVorbei` zählt die Schonfrist mit. Ein täglicher Läufer `PreisStufenService` setzt das Datum für den höheren Preis. Das Frontend entfernt `AbPro` und zeigt den Preis in Profil, Dashboard und Admin.

**Tech Stack:** Spring Boot 3.5, Java 21, JPA (`ddl-auto update`), JUnit 5 + AssertJ + Mockito; React + Vite, `node --test`.

**Spec:** `docs/specs/2026-11-28-ein-tarif-testmonat-design.md`

## Global Constraints

- Repos: Backend `C:\Project SK\Stemplekarte`, Frontend `C:\Project SK\stempelkarte-frontend`.
- Zweig `ein-tarif` in beiden Repos, abgezweigt von `abo-verlaengerung`.
- **Nicht pushen.** Push nur auf Ansage des Users, Backend vor Frontend.
- Neue DB-Spalten immer nullable (`ddl-auto update`). Nichts löschen, keine Spalte entfernen.
- Sperren antworten mit HTTP 402, nie 403 (das Frontend loggt bei 403 aus).
- Mails an den Laden nur auf Deutsch, nur 9 bis 20 Uhr Berlin.
- `Tarif.KETTE` bleibt ein echter Schalter (Filial-Unterkonten in `FilialZugangService`, `OrteService.kette`, `JwtAuthFilter`). Nicht anfassen.
- Beträge: `KLEIN_CENT = 2900`, `GROSS_CENT = 4900`, `FILIALE_CENT = 2900`, `KARTEN_GRENZE = 200`, `ANFRAGE_AB_FILIALEN = 3`, `TEST_TAGE = 30`, `SCHONFRIST_TAGE = 7`.
- Backend-Tests: `./mvnw -o -q test` (einzeln: `./mvnw -o -q test -Dtest=Klassenname`). Frontend: `npm run build`, `node --test src/i18n.test.js`.
- Frontend: Die uncommitteten Dateien des Users (`src/App.jsx`, Landing-Dateien außer den in Task 10 genannten, `design/`) nicht committen. Immer einzelne Dateien mit `git add <pfad>` hinzufügen, nie `git add -A`.
- Texte in der App in de/en/ar/tr in `src/i18n.ausbau.js`. Lint hat Altfehler, nur geänderte Dateien vergleichen.
- Commit-Nachrichten enden mit `Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>`.

## Dateien

**Backend neu**
- `src/main/java/com/example/stemplekarte/service/Preis.java` – Preisrechnung, ohne Datenbank
- `src/main/java/com/example/stemplekarte/service/PreisStufenService.java` – täglicher Läufer für den Sprung über 200 Karten
- `src/test/java/com/example/stemplekarte/service/PreisTest.java`
- `src/test/java/com/example/stemplekarte/service/PreisStufenServiceTest.java`
- `src/test/java/com/example/stemplekarte/model/FesterPreisTest.java`

**Backend geändert**
- `model/Shop.java` – zwei Spalten, `TEST_TAGE`, `SCHONFRIST_TAGE`, `schonfristBis`
- `model/Tarif.java` – `erlaubt` immer true, `kundenGrenze` immer null
- `service/TarifPruefung.java` – Schonfrist, erweiterter `Stand`
- `service/TestphaseErinnerungService.java`, `service/EmailService.java` – vier Mails, Preis-Mail
- `controller/ShopController.java`, `controller/AdminController.java` – neue Felder, Preis-Endpunkt
- Tests: `TarifTest`, `AutomationTest`, `AutoNachrichtenServiceTest`, `TestphaseTest`, `NeuerLadenTestphaseTest`, `TestphaseErinnerungTest`
- `docs/verkauf/verkaufsblatt.html` (+ PDF)

**Frontend neu**
- `src/lib/preis.js`, `src/lib/preis.test.js` – Anzeige-Logik
- `src/components/PreisSection.jsx` – Block „Dein Preis“ im Profil

**Frontend geändert**
- `src/pages/Nachrichten.jsx`, `Profil.jsx`, `Team.jsx`, `Dashboard.jsx`, `Admin.jsx`
- `src/i18n.ausbau.js`, `src/i18n.js`, `src/pages/Landing/branchen.json`
- `src/pages/Landing/sections/Pricing.jsx`
- gelöscht: `src/components/AbPro.jsx`

---

### Task 0: Vorarbeit – Abo-Verlängerung committen, Zweig anlegen

**Files:** keine neuen. Committet wird der lose Stand von `abo-verlaengerung`.

- [ ] **Step 1: Backend-Tests auf dem losen Stand laufen lassen**

Run: `cd "C:\Project SK\Stemplekarte" && ./mvnw -o -q test`
Expected: BUILD SUCCESS, keine Fehler. Bei Fehlern stoppen und dem User melden.

- [ ] **Step 2: Backend committen**

```bash
cd "/c/Project SK/Stemplekarte"
git add src/main/java/com/example/stemplekarte/controller/AdminController.java \
  src/main/java/com/example/stemplekarte/controller/GlobalExceptionHandler.java \
  src/main/java/com/example/stemplekarte/model/Shop.java \
  src/main/java/com/example/stemplekarte/repository/ShopRepository.java \
  src/main/java/com/example/stemplekarte/security/SecurityConfig.java \
  src/main/resources/application.yml \
  src/main/java/com/example/stemplekarte/controller/AboController.java \
  src/main/java/com/example/stemplekarte/model/ShopPayment.java \
  src/main/java/com/example/stemplekarte/repository/ShopPaymentRepository.java \
  src/main/java/com/example/stemplekarte/security/AdminApiKeyFilter.java \
  src/main/java/com/example/stemplekarte/service/AboService.java \
  src/test/java/com/example/stemplekarte/security/AboVerlaengerungTest.java \
  src/test/java/com/example/stemplekarte/security/AdminApiKeyFilterTest.java
git commit -m "feat(abo): bezahlt bis, Verlaengern per Admin und API-Schluessel

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>"
git status -sb
```
Expected: Arbeitsordner sauber.

- [ ] **Step 3: Frontend – nur die Abo-Dateien committen**

Zuerst prüfen, dass `Admin.jsx` nur Abo-Änderungen enthält:

Run: `cd "/c/Project SK/stempelkarte-frontend" && git diff --stat src/pages/Admin.jsx && git diff src/pages/Admin.jsx | grep "^[+-]" | grep -vi "abo\|paid\|bezahlt\|verlaenger\|verlänger" | head -40`
Expected: nur Zeilen rund um Schild „bezahlt bis“ und Knopf „+1 Monat verlängern“. Steht dort etwas anderes (Preisseite, Impressum), stoppen und den User fragen.

```bash
git add src/pages/Admin.jsx src/lib/adminAbo.js src/lib/adminAbo.test.js
git commit -m "feat(abo): Schild bezahlt bis und Knopf Verlaengern im Admin

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>"
```
Die übrigen geänderten Dateien (`App.jsx`, i18n, Landing) bleiben uncommitted.

- [ ] **Step 4: Zweige anlegen**

```bash
cd "/c/Project SK/Stemplekarte" && git checkout -b ein-tarif
cd "/c/Project SK/stempelkarte-frontend" && git checkout -b ein-tarif
```
Expected: beide Repos auf `ein-tarif`, die uncommitteten Frontend-Dateien wandern mit.

---

### Task 1: `Preis` – die Rechnung

**Files:**
- Create: `src/main/java/com/example/stemplekarte/service/Preis.java`
- Test: `src/test/java/com/example/stemplekarte/service/PreisTest.java`

**Interfaces:**
- Produces: `Preis.Art` (`FEST, ANFRAGE, FILIALEN, GROSS, KLEIN`), `Preis.Ergebnis(Art art, Integer cent)`, `Preis.monatsPreis(Integer festerPreisCent, boolean kette, int weitereFilialen, LocalDate hoeherAb, LocalDate heute)`, `Preis.ersterDesFolgemonats(LocalDate)`, `Preis.euro(int cent)`, Konstanten `KLEIN_CENT, GROSS_CENT, FILIALE_CENT, KARTEN_GRENZE, ANFRAGE_AB_FILIALEN`.

- [ ] **Step 1: Test schreiben**

```java
package com.example.stemplekarte.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** Ein Tarif: Preis aus Kartenstufe und Filialen, fester Preis geht vor. */
class PreisTest {

    private static final LocalDate HEUTE = LocalDate.of(2026, 11, 29);

    @Test
    void einStandort_ohneDatum_klein() {
        Preis.Ergebnis e = Preis.monatsPreis(null, false, 0, null, HEUTE);
        assertThat(e.art()).isEqualTo(Preis.Art.KLEIN);
        assertThat(e.cent()).isEqualTo(2900);
    }

    @Test
    void einStandort_datumInDerZukunft_nochKlein_abDemTagGross() {
        LocalDate ab = LocalDate.of(2026, 12, 1);
        assertThat(Preis.monatsPreis(null, false, 0, ab, HEUTE).art()).isEqualTo(Preis.Art.KLEIN);
        assertThat(Preis.monatsPreis(null, false, 0, ab, ab.minusDays(1)).cent()).isEqualTo(2900);
        Preis.Ergebnis amTag = Preis.monatsPreis(null, false, 0, ab, ab);
        assertThat(amTag.art()).isEqualTo(Preis.Art.GROSS);
        assertThat(amTag.cent()).isEqualTo(4900);
        assertThat(Preis.monatsPreis(null, false, 0, ab, ab.plusDays(40)).cent()).isEqualTo(4900);
    }

    @Test
    void eineWeitereFiliale_49plus29_egalWieVieleKarten() {
        Preis.Ergebnis e = Preis.monatsPreis(null, false, 1, null, HEUTE);
        assertThat(e.art()).isEqualTo(Preis.Art.FILIALEN);
        assertThat(e.cent()).isEqualTo(7800);
        assertThat(Preis.monatsPreis(null, false, 1, HEUTE.minusDays(5), HEUTE).cent()).isEqualTo(7800);
    }

    @Test
    void abDreiFilialen_aufAnfrage_ohneBetrag() {
        Preis.Ergebnis e = Preis.monatsPreis(null, false, 2, null, HEUTE);
        assertThat(e.art()).isEqualTo(Preis.Art.ANFRAGE);
        assertThat(e.cent()).isNull();
        assertThat(Preis.monatsPreis(null, false, 9, null, HEUTE).art()).isEqualTo(Preis.Art.ANFRAGE);
    }

    @Test
    void kette_immerAufAnfrage() {
        assertThat(Preis.monatsPreis(null, true, 0, null, HEUTE).art()).isEqualTo(Preis.Art.ANFRAGE);
    }

    @Test
    void festerPreis_gehtVorAllem_auchNull() {
        Preis.Ergebnis e = Preis.monatsPreis(3900, true, 5, HEUTE.minusDays(1), HEUTE);
        assertThat(e.art()).isEqualTo(Preis.Art.FEST);
        assertThat(e.cent()).isEqualTo(3900);
        assertThat(Preis.monatsPreis(0, false, 0, null, HEUTE).cent()).isZero();
    }

    @Test
    void negativeFilialen_zaehlenAlsKeine() {
        assertThat(Preis.monatsPreis(null, false, -3, null, HEUTE).art()).isEqualTo(Preis.Art.KLEIN);
    }

    @Test
    void ersterDesFolgemonats_auchUeberDenJahreswechsel() {
        assertThat(Preis.ersterDesFolgemonats(LocalDate.of(2026, 11, 29))).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(Preis.ersterDesFolgemonats(LocalDate.of(2026, 12, 1))).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(Preis.ersterDesFolgemonats(LocalDate.of(2026, 12, 31))).isEqualTo(LocalDate.of(2027, 1, 1));
    }

    @Test
    void euro_glattOhneKomma_sonstZweiStellen() {
        assertThat(Preis.euro(2900)).isEqualTo("29 €");
        assertThat(Preis.euro(3950)).isEqualTo("39,50 €");
        assertThat(Preis.euro(0)).isEqualTo("0 €");
    }
}
```

- [ ] **Step 2: Test laufen lassen, muss scheitern**

Run: `./mvnw -o -q test -Dtest=PreisTest`
Expected: Kompilierfehler „cannot find symbol Preis“.

- [ ] **Step 3: Klasse schreiben**

```java
package com.example.stemplekarte.service;

import java.time.LocalDate;

/**
 * Monatspreis im einen Tarif (netto, in Cent). Reine Rechnung, keine
 * Datenbank. Reihenfolge: fester Preis des Admins, dann Kette und ab
 * 3 Filialen "auf Anfrage", dann Filialen, dann die Kartenstufe.
 *
 * weitereFilialen = Shop.getMaxOrte(): was der Admin freigeschaltet hat,
 * nicht was der Laden angelegt hat. hoeherAb setzt der PreisStufenService,
 * sobald ein Laden mehr als KARTEN_GRENZE Kundenkarten hat.
 */
public final class Preis {

    private Preis() {}

    public static final int KLEIN_CENT = 2900;
    public static final int GROSS_CENT = 4900;
    public static final int FILIALE_CENT = 2900;
    public static final int KARTEN_GRENZE = 200;
    /** Ab so vielen Filialen (Hauptstandort mitgezaehlt) gibt es keinen Listenpreis. */
    public static final int ANFRAGE_AB_FILIALEN = 3;

    public enum Art { FEST, ANFRAGE, FILIALEN, GROSS, KLEIN }

    /** cent ist nur bei ANFRAGE null. */
    public record Ergebnis(Art art, Integer cent) {}

    public static Ergebnis monatsPreis(Integer festerPreisCent, boolean kette, int weitereFilialen,
                                       LocalDate hoeherAb, LocalDate heute) {
        if (festerPreisCent != null) return new Ergebnis(Art.FEST, festerPreisCent);
        int weitere = Math.max(0, weitereFilialen);
        if (kette || weitere + 1 >= ANFRAGE_AB_FILIALEN) return new Ergebnis(Art.ANFRAGE, null);
        if (weitere > 0) return new Ergebnis(Art.FILIALEN, GROSS_CENT + weitere * FILIALE_CENT);
        if (hoeherAb != null && !heute.isBefore(hoeherAb)) return new Ergebnis(Art.GROSS, GROSS_CENT);
        return new Ergebnis(Art.KLEIN, KLEIN_CENT);
    }

    public static LocalDate ersterDesFolgemonats(LocalDate heute) {
        return heute.withDayOfMonth(1).plusMonths(1);
    }

    /** "29 €" oder "39,50 €" fuer Mails. */
    public static String euro(int cent) {
        if (cent % 100 == 0) return (cent / 100) + " €";
        return (cent / 100) + "," + String.format("%02d", cent % 100) + " €";
    }
}
```

- [ ] **Step 4: Test laufen lassen**

Run: `./mvnw -o -q test -Dtest=PreisTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/stemplekarte/service/Preis.java src/test/java/com/example/stemplekarte/service/PreisTest.java
git commit -m "feat(preis): Monatspreis aus Kartenstufe und Filialen

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>"
```

---

### Task 2: `Shop` – fester Preis, Datum, Testmonat, Schonfrist

**Files:**
- Modify: `src/main/java/com/example/stemplekarte/model/Shop.java` (Felder bei Zeile ~280 nach `paidUntil`; Methoden im Abschnitt „Testphase“ bei Zeile ~692 und nach „Abo“)
- Modify: `src/main/java/com/example/stemplekarte/service/Preis.java` (Bequemlichkeits-Methode `fuer`)
- Modify: `src/main/java/com/example/stemplekarte/service/ShopService.java:42` (nur Kommentar)
- Test: `src/test/java/com/example/stemplekarte/model/FesterPreisTest.java`, `model/TestphaseTest.java`, `service/NeuerLadenTestphaseTest.java`

**Interfaces:**
- Consumes: `Preis.monatsPreis(...)` aus Task 1.
- Produces: `Shop.getFesterPreisCent(): Integer`, `Shop.setFesterPreisCent(Integer)` (wirft `IllegalArgumentException` außerhalb 0..100000), `Shop.getPreisHoeherAb(): LocalDate`, `Shop.setPreisHoeherAb(LocalDate)`, `Shop.TEST_TAGE = 30`, `Shop.SCHONFRIST_TAGE = 7`, `Shop.schonfristBis(): Instant` (null ohne Testphase), `Shop.schonfristTageUebrig(Instant): Integer`, `Preis.fuer(Shop, LocalDate): Preis.Ergebnis`.

- [ ] **Step 1: Neuen Test schreiben**

```java
package com.example.stemplekarte.model;

import com.example.stemplekarte.service.Preis;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Fester Preis vom Admin, Datum fuer den hoeheren Preis, Schonfrist nach dem Test. */
class FesterPreisTest {

    private Shop laden() {
        return Shop.create("a@b.de", "hash", "Laden", 3);
    }

    @Test
    void festerPreis_setzenLeerenUndGrenzen() {
        Shop s = laden();
        assertThat(s.getFesterPreisCent()).isNull();
        s.setFesterPreisCent(3900);
        assertThat(s.getFesterPreisCent()).isEqualTo(3900);
        s.setFesterPreisCent(0);
        assertThat(s.getFesterPreisCent()).isZero();
        s.setFesterPreisCent(null);
        assertThat(s.getFesterPreisCent()).isNull();
        assertThatThrownBy(() -> s.setFesterPreisCent(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> s.setFesterPreisCent(100001)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void preisFuerLaden_nimmtFestenPreisFilialenKetteUndDatum() {
        LocalDate heute = LocalDate.of(2026, 11, 29);
        Shop s = laden();
        assertThat(Preis.fuer(s, heute).cent()).isEqualTo(2900);
        s.setPreisHoeherAb(LocalDate.of(2026, 11, 1));
        assertThat(Preis.fuer(s, heute).cent()).isEqualTo(4900);
        s.setMaxOrte(1);
        assertThat(Preis.fuer(s, heute).cent()).isEqualTo(7800);
        s.setTarif(Tarif.KETTE);
        assertThat(Preis.fuer(s, heute).art()).isEqualTo(Preis.Art.ANFRAGE);
        s.setFesterPreisCent(12000);
        assertThat(Preis.fuer(s, heute).cent()).isEqualTo(12000);
    }

    @Test
    void schonfrist_siebenTageNachTestende() {
        Shop s = laden();
        assertThat(s.schonfristBis()).isNull();
        assertThat(s.schonfristTageUebrig(Instant.now())).isNull();
        Instant ende = Instant.parse("2026-11-29T12:00:00Z");
        s.setTestBis(ende);
        assertThat(s.schonfristBis()).isEqualTo(ende.plus(Duration.ofDays(7)));
        assertThat(s.schonfristTageUebrig(ende)).isEqualTo(7);
        assertThat(s.schonfristTageUebrig(ende.plus(Duration.ofDays(6)).plusSeconds(1))).isEqualTo(1);
        assertThat(s.schonfristTageUebrig(ende.plus(Duration.ofDays(7)))).isZero();
    }
}
```

- [ ] **Step 2: Bestehende Tests auf 30 Tage umstellen**

In `src/test/java/com/example/stemplekarte/model/TestphaseTest.java` die Zeilen 25–30 ersetzen durch:

```java
        s.setTestBis(jetzt.plus(Duration.ofDays(Shop.TEST_TAGE)));
        assertThat(s.testTageUebrig(jetzt)).isEqualTo(30);
        assertThat(s.testTageUebrig(jetzt.plusSeconds(1))).isEqualTo(30);
        assertThat(s.testTageUebrig(jetzt.plus(Duration.ofDays(29)).plusSeconds(1))).isEqualTo(1);
        assertThat(s.testTageUebrig(jetzt.plus(Duration.ofDays(30)))).isZero();
        assertThat(s.testTageUebrig(jetzt.plus(Duration.ofDays(60)))).isZero();
```

In `src/test/java/com/example/stemplekarte/service/NeuerLadenTestphaseTest.java`: Zeile 18 Kommentar auf „30 Tagen gratis“, Zeilen 31–32 ersetzen durch:

```java
        assertThat(s.getTestBis()).isBetween(vorher.plus(Duration.ofDays(30)), Instant.now().plus(Duration.ofDays(30)));
        assertThat(s.testTageUebrig(Instant.now())).isEqualTo(30);
```

- [ ] **Step 3: Tests laufen lassen, müssen scheitern**

Run: `./mvnw -o -q test -Dtest="FesterPreisTest,TestphaseTest,NeuerLadenTestphaseTest"`
Expected: Kompilierfehler (`setFesterPreisCent` fehlt).

- [ ] **Step 4: `Shop.java` erweitern**

Felder direkt nach dem Feld `paidUntil` einfügen:

```java
    // Ein Tarif (service.Preis): vom Admin fest eingetragener Monatspreis in
    // Cent, netto. Null = die Rechnung gilt. Fuer Bestandslaeden, deren
    // Preis bleibt.
    @Column(name = "fester_preis_cent")
    private Integer festerPreisCent;

    // Ab diesem Tag gilt der hoehere Preis (mehr als 200 Kundenkarten).
    // Setzt der PreisStufenService, faellt nie von selbst zurueck. Null =
    // kleiner Preis.
    @Column(name = "preis_hoeher_ab")
    private java.time.LocalDate preisHoeherAb;
```

Im Abschnitt „Testphase“ die Konstante ersetzen und ergänzen:

```java
    public static final int TEST_TAGE = 30;

    /** So lange laeuft nach dem Testende noch alles, bevor gesperrt wird. */
    public static final int SCHONFRIST_TAGE = 7;
```

Nach `testTageUebrig` einfügen:

```java
    /** Ab hier sind Scanner und Nachrichten gesperrt. Null = keine Testphase. */
    public Instant schonfristBis() {
        return testBis == null ? null : testBis.plus(java.time.Duration.ofDays(SCHONFRIST_TAGE));
    }

    /** Angefangene Tage bis zur Sperre: 0 = gesperrt, null = keine Testphase. */
    public Integer schonfristTageUebrig(Instant jetzt) {
        Instant bis = schonfristBis();
        if (bis == null) return null;
        long sek = java.time.Duration.between(jetzt, bis).getSeconds();
        if (sek <= 0) return 0;
        return (int) Math.min(Integer.MAX_VALUE, (sek + 86_399) / 86_400);
    }
```

Nach dem Abschnitt „Abo“ einfügen:

```java
    // ── Preis ───────────────────────────────────────────────────────────

    public static final int FESTER_PREIS_MAX_CENT = 100_000;

    public Integer getFesterPreisCent() { return festerPreisCent; }

    /** Vom Admin. Null = Rechnung gilt wieder. */
    public void setFesterPreisCent(Integer cent) {
        if (cent != null && (cent < 0 || cent > FESTER_PREIS_MAX_CENT)) {
            throw new IllegalArgumentException("Erlaubt sind 0 bis 1000 Euro");
        }
        this.festerPreisCent = cent;
        this.updatedAt = Instant.now();
    }

    public java.time.LocalDate getPreisHoeherAb() { return preisHoeherAb; }

    public void setPreisHoeherAb(java.time.LocalDate ab) {
        this.preisHoeherAb = ab;
        this.updatedAt = Instant.now();
    }
```

In `Preis.java` vor `ersterDesFolgemonats` einfügen:

```java
    public static Ergebnis fuer(com.example.stemplekarte.model.Shop shop, LocalDate heute) {
        return monatsPreis(shop.getFesterPreisCent(),
                shop.getTarif() == com.example.stemplekarte.model.Tarif.KETTE,
                shop.getMaxOrte(), shop.getPreisHoeherAb(), heute);
    }
```

In `ShopService.java:42` den Kommentar auf „Jeder neue Laden startet mit 30 Tagen gratis“ ändern.

- [ ] **Step 5: Tests laufen lassen**

Run: `./mvnw -o -q test -Dtest="FesterPreisTest,TestphaseTest,NeuerLadenTestphaseTest,PreisTest"`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/com/example/stemplekarte/model/Shop.java src/main/java/com/example/stemplekarte/service/Preis.java src/main/java/com/example/stemplekarte/service/ShopService.java src/test/java/com/example/stemplekarte/model/FesterPreisTest.java src/test/java/com/example/stemplekarte/model/TestphaseTest.java src/test/java/com/example/stemplekarte/service/NeuerLadenTestphaseTest.java
git commit -m "feat(preis): fester Preis, Datum fuer hoeheren Preis, Testmonat und Schonfrist am Laden

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>"
```

---

### Task 3: Tarif-Sperren weg, Schonfrist in `TarifPruefung`

**Files:**
- Modify: `src/main/java/com/example/stemplekarte/model/Tarif.java`
- Modify: `src/main/java/com/example/stemplekarte/service/TarifPruefung.java`
- Modify: `src/main/java/com/example/stemplekarte/controller/ShopController.java:228-259`
- Modify: `src/main/java/com/example/stemplekarte/controller/AdminController.java:591-604` (Hinweis „Basic“ raus)
- Test: `src/test/java/com/example/stemplekarte/service/TarifTest.java`, `AutomationTest.java:260-272`, `AutoNachrichtenServiceTest.java:155-161`

**Interfaces:**
- Consumes: `Shop.schonfristBis()`, `Preis.fuer(Shop, LocalDate)`, `Preis.KARTEN_GRENZE`.
- Produces: `TarifPruefung.testVorbei(shop, jetzt)` = Schonfrist vorbei; `TarifPruefung.inSchonfrist(shop, jetzt): boolean`; `TarifPruefung.stand(Shop shop, long kunden, long karten): Stand`; `Stand` mit den zusätzlichen Feldern `long karten, int kartenGrenze, Integer preisCent, String preisArt, String preisHoeherAb, int weitereFilialen, boolean inSchonfrist, String schonfristBis`.

- [ ] **Step 1: `TarifTest` umschreiben**

Diese Testmethoden ersetzen (die übrigen bleiben):

```java
    @Test
    void einTarif_jederDarfAlles_auchFruehererBasicLaden() {
        Shop s = laden();
        s.setTarif(Tarif.BASIC);
        for (Tarif.Funktion f : Tarif.Funktion.values()) {
            assertThat(Tarif.BASIC.erlaubt(f)).as(f.name()).isTrue();
            assertThat(Tarif.PRO.erlaubt(f)).as(f.name()).isTrue();
            assertThat(Tarif.KETTE.erlaubt(f)).as(f.name()).isTrue();
            assertThat(TarifPruefung.darf(s, f)).as(f.name()).isTrue();
        }
        TarifPruefung.pruefe(s, Tarif.Funktion.KAMPAGNEN);   // wirft nicht mehr
    }

    @Test
    void testphase_schonfristSiebenTage_dannSperre_verlaengernHebtAuf() {
        Shop s = laden();
        java.time.Instant jetzt = java.time.Instant.now();
        s.setTestBis(jetzt.plusSeconds(3600));
        assertThat(TarifPruefung.testVorbei(s, jetzt)).isFalse();
        assertThat(TarifPruefung.inSchonfrist(s, jetzt)).isFalse();

        // Tag 0 und Tag 6 nach dem Ende: Schonfrist, nichts gesperrt.
        s.setTestBis(jetzt.minusSeconds(1));
        assertThat(TarifPruefung.testVorbei(s, jetzt)).isFalse();
        assertThat(TarifPruefung.inSchonfrist(s, jetzt)).isTrue();
        TarifPruefung.pruefeTestphase(s);
        s.setTestBis(jetzt.minus(java.time.Duration.ofDays(6)));
        assertThat(TarifPruefung.inSchonfrist(s, jetzt)).isTrue();
        assertThat(TarifPruefung.darf(s, Tarif.Funktion.AUTO_NACHRICHTEN)).isTrue();

        // Tag 7: gesperrt.
        s.setTestBis(jetzt.minus(java.time.Duration.ofDays(7)));
        assertThat(TarifPruefung.testVorbei(s, jetzt)).isTrue();
        assertThat(TarifPruefung.inSchonfrist(s, jetzt)).isFalse();
        assertThatThrownBy(() -> TarifPruefung.pruefeTestphase(s)).isInstanceOf(TarifPruefung.TestVorbei.class);
        assertThatThrownBy(() -> TarifPruefung.pruefe(s, Tarif.Funktion.KAMPAGNEN))
                .isInstanceOf(TarifPruefung.TestVorbei.class);
        assertThat(TarifPruefung.darf(s, Tarif.Funktion.AUTO_NACHRICHTEN)).isFalse();
        assertThat(TarifPruefung.stand(s, 3, 3).testVorbei()).isTrue();

        var antwort = new com.example.stemplekarte.controller.GlobalExceptionHandler()
                .handleTestVorbei(new TarifPruefung.TestVorbei());
        assertThat(antwort.getStatusCode().value()).isEqualTo(402);
        assertThat(antwort.getBody()).containsEntry("code", "TEST_VORBEI");

        s.setTestBis(null);   // bezahlt
        assertThat(TarifPruefung.testVorbei(s, jetzt)).isFalse();
        assertThat(TarifPruefung.inSchonfrist(s, jetzt)).isFalse();
        TarifPruefung.pruefe(s, Tarif.Funktion.KAMPAGNEN);
    }

    @Test
    void stand_zeigtKartenPreisUndAlteFelderFuerDasAlteFrontend() {
        Shop s = laden();
        s.setTarif(Tarif.BASIC);
        TarifPruefung.Stand st = TarifPruefung.stand(s, 150, 180);
        assertThat(st.kundenGrenze()).isNull();
        assertThat(st.grenzeErreicht()).isFalse();
        assertThat(st.funktionen()).containsEntry("kampagnen", true).containsEntry("filialen", true)
                .containsEntry("api", true).containsEntry("mails", true);
        assertThat(st.kunden()).isEqualTo(150);
        assertThat(st.karten()).isEqualTo(180);
        assertThat(st.kartenGrenze()).isEqualTo(200);
        assertThat(st.preisCent()).isEqualTo(2900);
        assertThat(st.preisArt()).isEqualTo("KLEIN");
        assertThat(st.preisHoeherAb()).isNull();
        assertThat(st.weitereFilialen()).isZero();
        assertThat(st.inSchonfrist()).isFalse();
        assertThat(st.schonfristBis()).isNull();

        s.setPreisHoeherAb(java.time.LocalDate.of(2099, 1, 1));
        assertThat(TarifPruefung.stand(s, 150, 250).preisHoeherAb()).isEqualTo("2099-01-01");
        s.setMaxOrte(2);
        TarifPruefung.Stand anfrage = TarifPruefung.stand(s, 150, 250);
        assertThat(anfrage.preisArt()).isEqualTo("ANFRAGE");
        assertThat(anfrage.preisCent()).isNull();
        assertThat(anfrage.weitereFilialen()).isEqualTo(2);
    }

    @Test
    void schnittstelle_haengtNurNochAnDerFreischaltung() {
        Shop s = laden();
        assertThat(s.isApiAktiv()).isFalse();
        s.setApiFreigeschaltet(true);
        s.setTarif(Tarif.BASIC);
        assertThat(s.isApiAktiv()).isTrue();
    }

    @Test
    void filialen_haengenNurNochAmAdminLimit() {
        Shop s = laden();
        s.setMaxOrte(3);
        s.setTarif(Tarif.BASIC);
        assertThat(OrteService.erlaubt(s)).isEqualTo(3);
        s.setMaxOrte(0);
        assertThat(OrteService.erlaubt(s)).isZero();
    }
```

Dabei entfallen ersatzlos: `basic_sperrtAllePro_funktionen_proUndKetteNicht`, `testphaseVorbei_sperrtAlles_auchPro_verlaengernHebtAuf`, `kundengrenze_nurBasic_ab200Hinweis`, `schnittstelle_basicAus_auchWennFreigeschaltet`, `filialen_basicKeineWeiterenOrte_einstellungBleibt`. Es bleiben: `ohneEintrag_istPro_bestandslaedenVerlierenNichts`, `sperre_ist402_nicht403_sonstLoggtDasFrontendAus`, `von_nimmtKleinschreibung_unbekanntKnallt`. Nicht mehr gebrauchte Importe (`ShopOrtRepository`, `ShopRepository`, `Optional`, `mock`, `when`) entfernen.

- [ ] **Step 2: Sperr-Erwartungen in zwei weiteren Tests umdrehen**

`AutomationTest.java` Zeilen 260–272 und `AutoNachrichtenServiceTest.java` Zeilen 155–161 öffnen. Jede Stelle der Form

```java
assertThatThrownBy(() -> <aufruf>).isInstanceOf(TarifPruefung.Gesperrt.class);
```

ersetzen durch den nackten Aufruf mit Kommentar:

```java
<aufruf>;   // ein Tarif: auch ein frueherer Basic-Laden darf das
```

Die Methodennamen dieser Tests auf `..._einTarif_basicDarfAuch` ändern. Prüft ein Test danach nichts mehr, eine Zusicherung auf das Ergebnis ergänzen (z. B. dass die Automation bzw. Auto-Nachricht gespeichert und `aktiv` ist – die Mocks der Datei zeigen, welches Repository `save` bekommt: `verify(repo).save(any())`).

- [ ] **Step 3: Tests laufen lassen, müssen scheitern**

Run: `./mvnw -o -q test -Dtest="TarifTest,AutomationTest,AutoNachrichtenServiceTest"`
Expected: Kompilierfehler (`inSchonfrist`, `stand` mit drei Parametern fehlen).

- [ ] **Step 4: `Tarif.java` anpassen**

Klassenkommentar ersetzen durch:

```java
/**
 * Frueher Basic/Pro/Kette. Seit 2026-11 gibt es einen Tarif: jeder Laden hat
 * alle Funktionen, der Preis kommt aus service.Preis. Geblieben ist nur der
 * Schalter KETTE (Filial-Unterkonten, vom Admin gesetzt). BASIC und PRO
 * stehen noch in alten Zeilen der Spalte shops.tarif und verhalten sich gleich.
 */
```

`BASIC_KUNDEN` und `OHNE_BASIC` löschen. Die zwei Methoden ersetzen:

```java
    /** Ein Tarif: jede Funktion fuer jeden. Bleibt, weil viele Stellen fragen. */
    public boolean erlaubt(Funktion f) {
        return true;
    }

    /** Keine Kundengrenze mehr; die Kartenstufe steht in service.Preis. */
    public Integer kundenGrenze() {
        return null;
    }
```

Importe `EnumSet` und `Set` entfernen. Kommentar am Enum `Funktion` auf „Frühere Pro-Funktionen. Nur noch als Name für Stand und Meldungen.“ ändern.

- [ ] **Step 5: `TarifPruefung.java` anpassen**

Klassenkommentar ersetzen durch:

```java
/**
 * Sperre nach der Gratis-Testphase. Tarif-Sperren gibt es nicht mehr (ein
 * Tarif); pruefe(shop, f) prueft deshalb nur noch die Testphase. Die
 * Ausnahme Gesperrt bleibt fuer den Handler, wird aber nicht mehr geworfen.
 */
```

`testVorbei` ersetzen und `inSchonfrist` ergänzen:

```java
    /**
     * Null-sicher: ohne Testphase (bezahlt, Bestandsladen) nie vorbei.
     * Gesperrt wird erst nach der Schonfrist (Shop.SCHONFRIST_TAGE).
     */
    public static boolean testVorbei(Shop shop, Instant jetzt) {
        Instant bis = shop.schonfristBis();
        return bis != null && !jetzt.isBefore(bis);
    }

    /** Testphase zu Ende, aber noch nichts gesperrt: roter Hinweis in der App. */
    public static boolean inSchonfrist(Shop shop, Instant jetzt) {
        Instant ende = shop.getTestBis();
        return ende != null && !jetzt.isBefore(ende) && !testVorbei(shop, jetzt);
    }
```

`darf` und `pruefe` ersetzen:

```java
    /** Nach der Schonfrist ist nichts erlaubt (die Laeufer ueberspringen den Laden). */
    public static boolean darf(Shop shop, Tarif.Funktion f) {
        return !testVorbei(shop, Instant.now());
    }

    public static void pruefe(Shop shop, Tarif.Funktion f) {
        pruefeTestphase(shop);
    }
```

`Stand` und `stand` ersetzen:

```java
    /**
     * Fuer Dashboard und Profil. Die ersten sechs Felder sind fuer das alte
     * Frontend geblieben (kundenGrenze immer null, grenzeErreicht immer
     * false, funktionen alle true ausser dem Admin-Schalter mails).
     * preisCent ist bei preisArt ANFRAGE null. testVorbei = gesperrt.
     */
    public record Stand(String tarif, Integer kundenGrenze, long kunden, boolean grenzeErreicht,
                        Map<String, Boolean> funktionen, boolean testVorbei,
                        long karten, int kartenGrenze, Integer preisCent, String preisArt,
                        String preisHoeherAb, int weitereFilialen,
                        boolean inSchonfrist, String schonfristBis) {}

    private static final java.time.ZoneId BERLIN = java.time.ZoneId.of("Europe/Berlin");

    public static Stand stand(Shop shop, long kunden, long karten) {
        Instant jetzt = Instant.now();
        Tarif t = shop.getTarif() != null ? shop.getTarif() : Tarif.STANDARD;
        Map<String, Boolean> funktionen = new LinkedHashMap<>();
        for (Tarif.Funktion f : Tarif.Funktion.values()) {
            funktionen.put(f.name().toLowerCase(Locale.ROOT), true);
        }
        // Kein Tarif-Punkt, sondern der Schalter des Admins: false = alles
        // rund um E-Mail im Dashboard ausblenden (Newsletter, Mail-Hinweise).
        funktionen.put("mails", !shop.isMailsAus());
        Preis.Ergebnis preis = Preis.fuer(shop, java.time.LocalDate.now(BERLIN));
        Instant schon = shop.schonfristBis();
        return new Stand(t.name(), null, kunden, false, funktionen, testVorbei(shop, jetzt),
                karten, Preis.KARTEN_GRENZE, preis.cent(), preis.art().name(),
                shop.getPreisHoeherAb() != null ? shop.getPreisHoeherAb().toString() : null,
                shop.getMaxOrte(), inSchonfrist(shop, jetzt),
                schon != null ? schon.toString() : null);
    }
```

Die Konstante `TEST_VORBEI_TEXT` bleibt wie sie ist.

- [ ] **Step 6: Aufrufer anpassen**

`ShopController.java`, Methode `tarif` (bei Zeile 252–259) ersetzen durch:

```java
    @Operation(summary = "Preis, Kartenzahl und Testphase des Ladens",
            description = "Ein Tarif mit allem. preisArt: KLEIN, GROSS, FILIALEN, FEST oder ANFRAGE "
                    + "(dann preisCent = null). funktionen ist nur noch fuer alte App-Staende da.")
    @GetMapping("/tarif")
    public com.example.stemplekarte.service.TarifPruefung.Stand tarif(Authentication auth) {
        Shop shop = currentShop(auth);
        return com.example.stemplekarte.service.TarifPruefung.stand(shop,
                customerCardRepo.countDistinctCustomersByShop(shop),
                customerCardRepo.countByCard_Shop(shop));
    }
```

In derselben Datei bei Zeile 235–238 (Antwort von `/me`) nach `testVorbei` ergänzen:

```java
        // Schonfrist: Test vorbei, aber noch nichts gesperrt (7 Tage).
        map.put("inSchonfrist", com.example.stemplekarte.service.TarifPruefung.inSchonfrist(shop, java.time.Instant.now()));
        map.put("schonfristTage", shop.schonfristTageUebrig(java.time.Instant.now()));
```

und den Kommentar davor ersetzen durch `// Testphase: testTage null = keine, 0 = zu Ende. Gesperrt ist erst testVorbei (nach der Schonfrist).`

`AdminController.java`, Methode `setTarif`: den Block `if (tarif == ...BASIC && shop.getMaxOrte() > 0) { out.put("hinweis", ...); }` löschen und den Javadoc-Kommentar ersetzen durch:

```java
    /**
     * Schalter Kette: KETTE schaltet die Filial-Unterkonten frei, PRO schaltet
     * sie ab. BASIC wird noch angenommen, verhaelt sich aber wie PRO (ein Tarif).
     */
```

- [ ] **Step 7: Tests laufen lassen**

Run: `./mvnw -o -q test -Dtest="TarifTest,AutomationTest,AutoNachrichtenServiceTest,FesterPreisTest"`
Expected: PASS.

- [ ] **Step 8: Alle Backend-Tests**

Run: `./mvnw -o -q test`
Expected: BUILD SUCCESS. Scheitert ein Test, der noch 402 `TARIF` oder die sofortige Sperre am Testende erwartet: Erwartung nach der Spec umdrehen (Basic darf alles; gesperrt erst 7 Tage nach `testBis`) und die Datei in den Commit aufnehmen.

- [ ] **Step 9: Commit**

```bash
git add -u src/main/java src/test/java
git commit -m "feat(tarif): ein Tarif ohne Sperren, Sperre erst nach 7 Tagen Schonfrist

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>"
```

---

### Task 4: Vier Test-Mails mit Preis

**Files:**
- Modify: `src/main/java/com/example/stemplekarte/service/EmailService.java:264-291`
- Modify: `src/main/java/com/example/stemplekarte/service/TestphaseErinnerungService.java`
- Modify: `src/main/java/com/example/stemplekarte/model/Shop.java` (Kommentar am Feld `testMailStufe`)
- Test: `src/test/java/com/example/stemplekarte/service/TestphaseErinnerungTest.java`

**Interfaces:**
- Consumes: `Preis.fuer`, `Preis.euro`, `Shop.schonfristBis()`.
- Produces: `EmailService.TestMail` (`WOCHE, MORGEN, VORBEI, GESPERRT`), `EmailService.sendTestphaseMail(Shop shop, Instant bis, EmailService.TestMail art, String preisText, String dashboardUrl): boolean`, `TestphaseErinnerungService.preisText(Shop, LocalDate): String`.

- [ ] **Step 1: Test neu schreiben**

Den Inhalt der Klasse `TestphaseErinnerungTest` ab `@BeforeEach` ersetzen (Kopf, Felder und `MITTAG` bleiben; Import `anyBoolean` entfernen, `import com.example.stemplekarte.service.EmailService.TestMail;` ergänzen):

```java
    @BeforeEach
    void aufbau() {
        repo = mock(ShopRepository.class);
        mail = mock(EmailService.class);
        dienst = new TestphaseErinnerungService(repo, mail, "https://app.example.de/, https://zwei.example.de");
        shop = Shop.create("laden@example.de", "hash", "Laden", 3);
        when(repo.findByTestBisNotNull()).thenReturn(List.of(shop));
        when(mail.sendTestphaseMail(any(), any(), any(), anyString(), anyString())).thenReturn(true);
    }

    @Test
    void frueh_nochKeineMail() {
        shop.setTestBis(MITTAG.plus(Duration.ofDays(9)));
        assertThat(dienst.lauf(MITTAG)).isZero();
        verify(mail, never()).sendTestphaseMail(any(), any(), any(), anyString(), anyString());
    }

    @Test
    void vierMails_inDerRichtigenReihenfolge_jeEinmal() {
        Instant bis = MITTAG.plus(Duration.ofDays(7));
        shop.setTestBis(bis);
        String url = "https://app.example.de/dashboard";

        assertThat(dienst.lauf(MITTAG)).isEqualTo(1);
        verify(mail).sendTestphaseMail(shop, bis, TestMail.WOCHE, "29 € im Monat", url);
        assertThat(dienst.lauf(MITTAG.plus(Duration.ofHours(1)))).isZero();

        assertThat(dienst.lauf(MITTAG.plus(Duration.ofDays(6)))).isEqualTo(1);
        verify(mail).sendTestphaseMail(shop, bis, TestMail.MORGEN, "29 € im Monat", url);

        assertThat(dienst.lauf(bis.plus(Duration.ofHours(1)))).isEqualTo(1);
        verify(mail).sendTestphaseMail(shop, bis, TestMail.VORBEI, "29 € im Monat", url);
        assertThat(dienst.lauf(bis.plus(Duration.ofDays(3)))).isZero();

        assertThat(dienst.lauf(bis.plus(Duration.ofDays(7)).plus(Duration.ofHours(1)))).isEqualTo(1);
        verify(mail).sendTestphaseMail(shop, bis, TestMail.GESPERRT, "29 € im Monat", url);
        assertThat(dienst.lauf(bis.plus(Duration.ofDays(9)))).isZero();
        verify(mail, times(4)).sendTestphaseMail(any(), any(), any(), anyString(), anyString());
    }

    @Test
    void verpassteMails_werdenNichtNachgeholt_nurDieAktuelle() {
        shop.setTestBis(MITTAG.minus(Duration.ofDays(1)));
        assertThat(dienst.lauf(MITTAG)).isEqualTo(1);
        verify(mail).sendTestphaseMail(eq(shop), any(), eq(TestMail.VORBEI), anyString(), anyString());
        verify(mail, times(1)).sendTestphaseMail(any(), any(), any(), anyString(), anyString());
    }

    @Test
    void alteStufen_ausLaufendenTests_keineMailDoppelt() {
        // Alte Stufe 1 ("endet bald", 3 Tage vorher): keine Wochen-Mail mehr.
        shop.setTestBis(MITTAG.plus(Duration.ofDays(3)));
        shop.setTestMailStufe(1);
        assertThat(dienst.lauf(MITTAG)).isZero();
        // Alte Stufe 2 ("vorbei"): nur noch die Sperr-Mail.
        shop.setTestBis(MITTAG.minus(Duration.ofDays(2)));
        shop.setTestMailStufe(2);
        assertThat(dienst.lauf(MITTAG)).isZero();
        assertThat(dienst.lauf(MITTAG.plus(Duration.ofDays(6)))).isEqualTo(1);
        verify(mail).sendTestphaseMail(eq(shop), any(), eq(TestMail.GESPERRT), anyString(), anyString());
    }

    @Test
    void preisText_nachArt() {
        java.time.LocalDate heute = java.time.LocalDate.of(2026, 11, 29);
        assertThat(TestphaseErinnerungService.preisText(shop, heute)).isEqualTo("29 € im Monat");
        shop.setMaxOrte(1);
        assertThat(TestphaseErinnerungService.preisText(shop, heute)).isEqualTo("78 € im Monat");
        shop.setMaxOrte(2);
        assertThat(TestphaseErinnerungService.preisText(shop, heute)).isEqualTo("");
    }

    @Test
    void nachts_keineMail() {
        shop.setTestBis(MITTAG.plus(Duration.ofDays(1)));
        assertThat(dienst.lauf(Instant.parse("2026-11-04T22:00:00Z"))).isZero(); // 23 Uhr Berlin
        assertThat(dienst.lauf(Instant.parse("2026-11-04T06:30:00Z"))).isZero(); // 7:30 Uhr Berlin
    }
```

Stehen weiter unten in der Datei noch Tests (ab Zeile 80), die `sendTestphaseMail(any(), any(), anyBoolean(), anyString())` benutzen: die Aufrufe auf fünf Parameter umstellen (`any(), any(), any(), anyString(), anyString()`), `eq(true)` wird `eq(TestMail.VORBEI)`, `eq(false)` wird `eq(TestMail.WOCHE)`, und „3 Tage vorher“ wird „7 Tage vorher“.

- [ ] **Step 2: Test laufen lassen, muss scheitern**

Run: `./mvnw -o -q test -Dtest=TestphaseErinnerungTest`
Expected: Kompilierfehler (`TestMail` fehlt).

- [ ] **Step 3: `EmailService.sendTestphaseMail` ersetzen**

Die Methode (Zeilen 264–291) komplett ersetzen durch:

```java
    /** Die vier Mails rund um das Ende der Gratis-Testphase. */
    public enum TestMail { WOCHE, MORGEN, VORBEI, GESPERRT }

    /**
     * preisText: z. B. "29 € im Monat"; leer = kein Listenpreis (auf Anfrage).
     * bis = Ende der Testphase. Gesperrt wird Shop.SCHONFRIST_TAGE spaeter.
     */
    public boolean sendTestphaseMail(Shop shop, java.time.Instant bis, TestMail art, String preisText,
                                     String dashboardUrl) {
        java.time.format.DateTimeFormatter f = java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy")
                .withZone(java.time.ZoneId.of("Europe/Berlin"));
        String datum = f.format(bis);
        String sperrDatum = f.format(bis.plus(java.time.Duration.ofDays(Shop.SCHONFRIST_TAGE)));
        String hallo = "Hallo " + esc(shop.getName()) + ",<br><br>";
        String preis = preisText == null || preisText.isBlank()
                ? "Wir melden uns mit einem Angebot für deinen Laden."
                : "Danach kostet Stampit <b>" + esc(preisText) + "</b> zzgl. MwSt., alle Funktionen inklusive.";
        String bleibt = "<b>Deine Kunden, Karten und Stempel bleiben vollständig erhalten.</b> ";
        String melden = "Melde dich bei uns, dann läuft alles ohne Pause weiter.";
        String betreff;
        String ueberschrift;
        String text;
        switch (art) {
            case WOCHE -> {
                betreff = "Dein Gratis-Monat endet am " + datum + " – Stampit";
                ueberschrift = "Noch eine Woche gratis";
                text = hallo + "dein Gratis-Monat endet am <b>" + datum + "</b>. " + preis + "<br><br>" + melden;
            }
            case MORGEN -> {
                betreff = "Dein Gratis-Monat endet morgen – Stampit";
                ueberschrift = "Morgen endet dein Gratis-Monat";
                text = hallo + "dein Gratis-Monat endet am <b>" + datum + "</b>. " + preis + "<br><br>" + melden;
            }
            case VORBEI -> {
                betreff = "Dein Gratis-Monat ist vorbei – Stampit";
                ueberschrift = "Dein Gratis-Monat ist vorbei";
                text = hallo + "dein Gratis-Monat ist seit dem " + datum + " vorbei. "
                        + "Bis zum <b>" + sperrDatum + "</b> läuft noch alles weiter. "
                        + "Danach sind Scanner und Nachrichten gesperrt.<br><br>"
                        + preis + "<br><br>" + bleibt + melden;
            }
            default -> {
                betreff = "Scanner und Nachrichten sind gesperrt – Stampit";
                ueberschrift = "Scanner und Nachrichten sind gesperrt";
                text = hallo + "dein Gratis-Monat ist seit dem " + datum + " vorbei. "
                        + "Scanner und Nachrichten sind jetzt gesperrt.<br><br>"
                        + bleibt + "Melde dich bei uns, dann geht es sofort weiter.";
            }
        }
        // Mail an den Laden, bisher nur Deutsch.
        String html = seite(Texts.STANDARD, null, ueberschrift,
                textBlock(ueberschrift, text) + knopfBlock("Zum Dashboard", dashboardUrl, STAMPIT_FARBE),
                null);
        return send(shop.getEmail(), "Stampit", null, betreff, html);
    }
```

- [ ] **Step 4: `TestphaseErinnerungService` umbauen**

Klassenkommentar ersetzen durch:

```java
/**
 * Erinnert den Laden per Mail an das Ende der Gratis-Testphase: 7 Tage
 * vorher, 1 Tag vorher, am Ende (Schonfrist laeuft) und wenn gesperrt ist.
 *
 * Shop.testMailStufe merkt sich die letzte Mail. Die Zahlen 1 und 2 stammen
 * aus der Zeit mit zwei Mails und bleiben gueltig, deshalb vergleicht rang()
 * und nicht die Zahl selbst. Verpasste Mails werden nicht nachgeholt. Nur
 * eine Mail, die der Mailserver angenommen hat, zaehlt. Verlaengert der
 * Admin, setzt Shop.setTestBis die Stufe zurueck. Verschickt wird nur
 * tagsueber (9 bis 20 Uhr Berlin).
 */
```

Die Konstanten `BALD_TAGE`, `STUFE_BALD`, `STUFE_VORBEI` ersetzen durch:

```java
    static final int WOCHE_TAGE = 7;
    static final int STUFE_WOCHE = 1;      // frueher "endet bald"
    static final int STUFE_VORBEI = 2;     // frueher "vorbei"
    static final int STUFE_GESPERRT = 3;
    static final int STUFE_MORGEN = 4;     // neu, zeitlich zwischen 1 und 2

    /** Zeitliche Reihenfolge der Stufen. */
    static int rang(int stufe) {
        return switch (stufe) {
            case STUFE_WOCHE -> 1;
            case STUFE_MORGEN -> 2;
            case STUFE_VORBEI -> 3;
            case STUFE_GESPERRT -> 4;
            default -> 0;
        };
    }

    /** "29 € im Monat"; leer, wenn es keinen Listenpreis gibt (auf Anfrage). */
    static String preisText(Shop shop, java.time.LocalDate heute) {
        Preis.Ergebnis p = Preis.fuer(shop, heute);
        return p.cent() == null ? "" : Preis.euro(p.cent()) + " im Monat";
    }
```

Die Methode `lauf(Instant jetzt)` ersetzen durch:

```java
    /** Gibt die Zahl der verschickten Mails zurueck. */
    public int lauf(Instant jetzt) {
        int stunde = jetzt.atZone(BERLIN).getHour();
        if (stunde < 9 || stunde >= 20) return 0;
        java.time.LocalDate heute = jetzt.atZone(BERLIN).toLocalDate();
        int gesendet = 0;
        for (Shop shop : shopRepo.findByTestBisNotNull()) {
            if (!shop.isActive() || shop.getEmail() == null || shop.getEmail().isBlank()) continue;
            Integer tage = shop.testTageUebrig(jetzt);
            if (tage == null) continue;
            int ziel;
            EmailService.TestMail art;
            if (tage == 0) {
                boolean gesperrt = TarifPruefung.testVorbei(shop, jetzt);
                ziel = gesperrt ? STUFE_GESPERRT : STUFE_VORBEI;
                art = gesperrt ? EmailService.TestMail.GESPERRT : EmailService.TestMail.VORBEI;
            } else if (tage <= 1) {
                ziel = STUFE_MORGEN;
                art = EmailService.TestMail.MORGEN;
            } else if (tage <= WOCHE_TAGE) {
                ziel = STUFE_WOCHE;
                art = EmailService.TestMail.WOCHE;
            } else {
                continue;
            }
            if (rang(shop.getTestMailStufe()) >= rang(ziel)) continue;
            if (emailService.sendTestphaseMail(shop, shop.getTestBis(), art, preisText(shop, heute), dashboardUrl)) {
                shop.setTestMailStufe(ziel);
                shopRepo.save(shop);
                gesendet++;
                log.info("[TEST] Erinnerung '{}' an Laden {}", art, shop.getId());
            }
        }
        return gesendet;
    }
```

In `Shop.java` den Kommentar am Feld `testMailStufe` ersetzen durch:

```java
    // Welche Erinnerungs-Mail zur Testphase zuletzt raus ist
    // (TestphaseErinnerungService): null = keine, 1 = eine Woche vorher,
    // 4 = einen Tag vorher, 2 = Test vorbei, 3 = gesperrt.
```

- [ ] **Step 5: Tests laufen lassen**

Run: `./mvnw -o -q test -Dtest=TestphaseErinnerungTest`
Expected: PASS. Hinweis zum Test `alteStufen…`: mit alter Stufe 1 und noch 3 Tagen ist das Ziel `STUFE_WOCHE` (Rang 1) und die gespeicherte Stufe 1 hat Rang 1, also keine Mail.

- [ ] **Step 6: Commit**

```bash
git add -u src/main/java src/test/java
git commit -m "feat(test): vier Mails zum Gratis-Monat mit Preis und Schonfrist

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>"
```

---

### Task 5: `PreisStufenService` – Sprung über 200 Karten

**Files:**
- Create: `src/main/java/com/example/stemplekarte/service/PreisStufenService.java`
- Modify: `src/main/java/com/example/stemplekarte/service/EmailService.java` (neue Methode direkt nach `sendTestphaseMail`)
- Test: `src/test/java/com/example/stemplekarte/service/PreisStufenServiceTest.java`

**Interfaces:**
- Consumes: `Preis.KARTEN_GRENZE`, `Preis.GROSS_CENT`, `Preis.euro`, `Preis.ersterDesFolgemonats`, `Shop.getPreisHoeherAb/setPreisHoeherAb`, `Shop.getFesterPreisCent`, `CustomerCardRepository.countByCard_Shop(Shop): int`, `ShopRepository.findAll()`.
- Produces: `PreisStufenService.lauf(Instant jetzt): int` (Zahl der Läden, die ein Datum bekommen haben), `EmailService.sendPreisStufeMail(Shop shop, LocalDate ab, long karten, String dashboardUrl): boolean`.

- [ ] **Step 1: Test schreiben**

```java
package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Mehr als 200 Kundenkarten: Datum fuer den hoeheren Preis und eine Mail, genau einmal. */
class PreisStufenServiceTest {

    // 12:00 Uhr Berlin am 29.11.2026
    private static final Instant MITTAG = Instant.parse("2026-11-29T11:00:00Z");
    private static final LocalDate ERSTER = LocalDate.of(2026, 12, 1);

    private ShopRepository repo;
    private CustomerCardRepository karten;
    private EmailService mail;
    private PreisStufenService dienst;
    private Shop shop;

    @BeforeEach
    void aufbau() {
        repo = mock(ShopRepository.class);
        karten = mock(CustomerCardRepository.class);
        mail = mock(EmailService.class);
        dienst = new PreisStufenService(repo, karten, mail, "https://app.example.de/, https://zwei.example.de");
        shop = Shop.create("laden@example.de", "hash", "Laden", 3);
        shop.setTestBis(null);   // zahlender Laden
        when(repo.findAll()).thenReturn(List.of(shop));
        when(karten.countByCard_Shop(shop)).thenReturn(201);
        when(mail.sendPreisStufeMail(any(), any(), anyLong(), anyString())).thenReturn(true);
    }

    @Test
    void ueber200_datumAmErstenDesFolgemonats_undEineMail() {
        assertThat(dienst.lauf(MITTAG)).isEqualTo(1);
        assertThat(shop.getPreisHoeherAb()).isEqualTo(ERSTER);
        verify(mail).sendPreisStufeMail(shop, ERSTER, 201L, "https://app.example.de/profil");
        verify(repo).save(shop);
        // Zweiter Lauf: nichts mehr.
        assertThat(dienst.lauf(MITTAG.plus(Duration.ofDays(1)))).isZero();
        verify(mail, times(1)).sendPreisStufeMail(any(), any(), anyLong(), anyString());
    }

    @Test
    void genau200_nichts() {
        when(karten.countByCard_Shop(shop)).thenReturn(200);
        assertThat(dienst.lauf(MITTAG)).isZero();
        assertThat(shop.getPreisHoeherAb()).isNull();
        verify(mail, never()).sendPreisStufeMail(any(), any(), anyLong(), anyString());
    }

    @Test
    void festerPreis_filiale_kette_demo_gesperrt_nichts() {
        shop.setFesterPreisCent(2900);
        assertThat(dienst.lauf(MITTAG)).isZero();
        shop.setFesterPreisCent(null);

        shop.setMaxOrte(1);
        assertThat(dienst.lauf(MITTAG)).isZero();
        shop.setMaxOrte(0);

        shop.setTarif(Tarif.KETTE);
        assertThat(dienst.lauf(MITTAG)).isZero();
        shop.setTarif(Tarif.PRO);

        shop.setDemo(true);
        assertThat(dienst.lauf(MITTAG)).isZero();
        shop.setDemo(false);

        shop.setActive(false);
        assertThat(dienst.lauf(MITTAG)).isZero();

        assertThat(shop.getPreisHoeherAb()).isNull();
        verify(mail, never()).sendPreisStufeMail(any(), any(), anyLong(), anyString());
    }

    @Test
    void nachts_nichts() {
        assertThat(dienst.lauf(Instant.parse("2026-11-29T22:00:00Z"))).isZero();   // 23 Uhr Berlin
        assertThat(shop.getPreisHoeherAb()).isNull();
    }

    @Test
    void mailAbgelehnt_keinDatum_naechsterLaufVersuchtWieder() {
        when(mail.sendPreisStufeMail(any(), any(), anyLong(), anyString())).thenReturn(false);
        assertThat(dienst.lauf(MITTAG)).isZero();
        assertThat(shop.getPreisHoeherAb()).isNull();
        when(mail.sendPreisStufeMail(any(), any(), anyLong(), anyString())).thenReturn(true);
        assertThat(dienst.lauf(MITTAG.plus(Duration.ofHours(6)))).isEqualTo(1);
        assertThat(shop.getPreisHoeherAb()).isEqualTo(ERSTER);
    }

    @Test
    void inDerTestphase_datumOhneMail() {
        shop.setTestBis(MITTAG.plus(Duration.ofDays(10)));
        assertThat(dienst.lauf(MITTAG)).isEqualTo(1);
        assertThat(shop.getPreisHoeherAb()).isEqualTo(ERSTER);
        verify(mail, never()).sendPreisStufeMail(any(), any(), anyLong(), anyString());
    }

    @Test
    void ohneMailAdresse_keinDatum() {
        Shop ohne = Shop.create("", "hash", "Ohne", 3);
        ohne.setTestBis(null);
        when(repo.findAll()).thenReturn(List.of(ohne));
        when(karten.countByCard_Shop(ohne)).thenReturn(500);
        assertThat(dienst.lauf(MITTAG)).isZero();
        assertThat(ohne.getPreisHoeherAb()).isNull();
    }
}
```

Vor dem Schreiben prüfen, wie die Setter in `Shop.java` wirklich heißen: `grep -n "void setDemo\|void setActive\|void setMaxOrte\|static Shop create" src/main/java/com/example/stemplekarte/model/Shop.java`. Weicht ein Name ab (z. B. `setActive`), im Test den echten Namen benutzen. Lehnt `Shop.create` eine leere E-Mail ab, im letzten Test stattdessen `Shop.create("x@y.de", ...)` nehmen und die Adresse danach über den vorhandenen Setter leeren; gibt es keinen, den Test `ohneMailAdresse_keinDatum` streichen.

- [ ] **Step 2: Test laufen lassen, muss scheitern**

Run: `./mvnw -o -q test -Dtest=PreisStufenServiceTest`
Expected: Kompilierfehler (`PreisStufenService` fehlt).

- [ ] **Step 3: Mail-Methode in `EmailService` ergänzen**

Direkt nach `sendTestphaseMail` einfügen:

```java
    /**
     * Mehr als Preis.KARTEN_GRENZE Kundenkarten: ab dem Datum gilt der
     * hoehere Preis. Geht nur an zahlende Laeden (PreisStufenService).
     */
    public boolean sendPreisStufeMail(Shop shop, java.time.LocalDate ab, long karten, String profilUrl) {
        String datum = ab.format(java.time.format.DateTimeFormatter.ofPattern("dd.MM.yyyy"));
        String gross = com.example.stemplekarte.service.Preis.euro(com.example.stemplekarte.service.Preis.GROSS_CENT);
        String ueberschrift = "Glückwunsch: über "
                + com.example.stemplekarte.service.Preis.KARTEN_GRENZE + " Kundenkarten";
        String text = "Hallo " + esc(shop.getName()) + ",<br><br>"
                + "dein Laden hat jetzt <b>" + karten + " Kundenkarten</b>. "
                + "Ab dem <b>" + datum + "</b> kostet Stampit deshalb <b>" + gross + " im Monat</b> zzgl. MwSt.<br><br>"
                + "Es ändert sich sonst nichts: alle Funktionen bleiben, neue Kunden melden sich weiter an. "
                + "Wenn du Fragen hast, antworte einfach auf diese Mail oder schreib uns.";
        String html = seite(Texts.STANDARD, null, ueberschrift,
                textBlock(ueberschrift, text) + knopfBlock("Deinen Preis ansehen", profilUrl, STAMPIT_FARBE),
                null);
        return send(shop.getEmail(), "Stampit", null,
                "Ab " + datum + ": " + gross + " im Monat – Stampit", html);
    }
```

- [ ] **Step 4: Dienst schreiben**

```java
package com.example.stemplekarte.service;

import com.example.stemplekarte.model.Shop;
import com.example.stemplekarte.model.Tarif;
import com.example.stemplekarte.repository.CustomerCardRepository;
import com.example.stemplekarte.repository.ShopRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Hat ein Laden mehr als Preis.KARTEN_GRENZE Kundenkarten, gilt ab dem
 * Ersten des Folgemonats der hoehere Preis (Shop.preisHoeherAb). Der Laden
 * bekommt dazu einmal eine Mail; das Datum wird nur gesetzt, wenn der
 * Mailserver sie angenommen hat. Laeden in der Testphase bekommen das Datum
 * ohne Mail (der Preis steht in ihren Test-Mails).
 *
 * Kein Zurueck von selbst: sinkt die Kartenzahl wieder, bleibt das Datum.
 * Ausgenommen: fester Preis, Filialen, Kette, Demo-Laden, gesperrte Laeden.
 * Verschickt wird nur tagsueber (9 bis 20 Uhr Berlin).
 */
@Service
public class PreisStufenService {

    private static final Logger log = LoggerFactory.getLogger(PreisStufenService.class);
    private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");

    private final ShopRepository shopRepo;
    private final CustomerCardRepository kartenRepo;
    private final EmailService emailService;
    private final String profilUrl;

    public PreisStufenService(ShopRepository shopRepo, CustomerCardRepository kartenRepo, EmailService emailService,
                              @Value("${FRONTEND_URL:https://stempelkarte-frontend.vercel.app}") String frontendUrl) {
        this.shopRepo = shopRepo;
        this.kartenRepo = kartenRepo;
        this.emailService = emailService;
        // FRONTEND_URL kann eine Liste sein (CORS); die erste ist die App.
        String erste = frontendUrl.split(",")[0].trim();
        this.profilUrl = (erste.endsWith("/") ? erste.substring(0, erste.length() - 1) : erste) + "/profil";
    }

    @Scheduled(fixedDelay = 6 * 60 * 60_000, initialDelay = 9 * 60_000)
    public void lauf() {
        try {
            lauf(Instant.now());
        } catch (Exception e) {
            log.warn("[PREIS] Lauf abgebrochen: {}", e.getMessage());
        }
    }

    /** Gibt zurueck, wie viele Laeden ein Datum bekommen haben. */
    public int lauf(Instant jetzt) {
        int stunde = jetzt.atZone(BERLIN).getHour();
        if (stunde < 9 || stunde >= 20) return 0;
        LocalDate ab = Preis.ersterDesFolgemonats(jetzt.atZone(BERLIN).toLocalDate());
        int gesetzt = 0;
        for (Shop shop : shopRepo.findAll()) {
            if (!shop.isActive() || shop.isDemo()) continue;
            if (shop.getPreisHoeherAb() != null || shop.getFesterPreisCent() != null) continue;
            if (shop.getMaxOrte() > 0 || shop.getTarif() == Tarif.KETTE) continue;
            long karten = kartenRepo.countByCard_Shop(shop);
            if (karten <= Preis.KARTEN_GRENZE) continue;
            boolean imTest = shop.getTestBis() != null;
            if (!imTest) {
                if (shop.getEmail() == null || shop.getEmail().isBlank()) continue;
                if (!emailService.sendPreisStufeMail(shop, ab, karten, profilUrl)) continue;
            }
            shop.setPreisHoeherAb(ab);
            shopRepo.save(shop);
            gesetzt++;
            log.info("[PREIS] Laden {} hat {} Karten, hoeherer Preis ab {}{}", shop.getId(), karten, ab,
                    imTest ? " (Testphase, ohne Mail)" : "");
        }
        return gesetzt;
    }
}
```

- [ ] **Step 5: Tests laufen lassen**

Run: `./mvnw -o -q test -Dtest=PreisStufenServiceTest`
Expected: PASS.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/com/example/stemplekarte/service/PreisStufenService.java src/main/java/com/example/stemplekarte/service/EmailService.java src/test/java/com/example/stemplekarte/service/PreisStufenServiceTest.java
git commit -m "feat(preis): ueber 200 Karten gilt ab dem naechsten Monat der hoehere Preis, mit Mail

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>"
```

---

### Task 6: Admin – Preis je Laden und fester Preis

**Files:**
- Modify: `src/main/java/com/example/stemplekarte/controller/AdminController.java` (Liste bei Zeile ~210, neuer Endpunkt nach `setTest`)

**Interfaces:**
- Consumes: `Shop.setFesterPreisCent(Integer)`, `Shop.setPreisHoeherAb(LocalDate)`, `Preis.fuer`, `CustomerCardRepository.countByCard_Shop`.
- Produces: `GET /api/admin/shops` je Laden zusätzlich `karten`, `preisCent`, `preisArt`, `festerPreisCent`, `preisHoeherAb`; `POST /api/admin/shops/{shopId}/preis` mit Body `{"cent": 3900 | null, "hoeherAbLeeren": true | false}`, Antwort `{id, festerPreisCent, preisHoeherAb, preisCent, preisArt}`.

Die Grenzen des festen Preises sind in Task 2 am Modell getestet (`FesterPreisTest`), wie beim Ordner (`model/AdminOrdnerTest`). Der Endpunkt reicht nur durch.

- [ ] **Step 1: Prüfen, wie der Controller an die Kartenzahl kommt**

Run: `grep -n "CustomerCardRepository\|customerCardRepo\|cardCount\|customerCount" src/main/java/com/example/stemplekarte/controller/AdminController.java | head -20`
Expected: Es gibt ein Feld für das `CustomerCardRepository` (Name merken, unten als `customerCardRepo` geschrieben). Fehlt es, als Konstruktor-Parameter und `private final`-Feld ergänzen, genau wie die vorhandenen Repositories.

- [ ] **Step 2: Felder in der Laden-Liste ergänzen**

In `AdminController.java` direkt nach der Zeile `map.put("kundenGrenze", shop.getTarif().kundenGrenze());` einfügen:

```java
            // Ein Tarif: Preis aus Kartenzahl und Filialen (service.Preis).
            com.example.stemplekarte.service.Preis.Ergebnis preis = com.example.stemplekarte.service.Preis.fuer(
                    shop, java.time.LocalDate.now(java.time.ZoneId.of("Europe/Berlin")));
            map.put("karten", customerCardRepo.countByCard_Shop(shop));
            map.put("preisCent", preis.cent());
            map.put("preisArt", preis.art().name());
            map.put("festerPreisCent", shop.getFesterPreisCent());
            map.put("preisHoeherAb", shop.getPreisHoeherAb() != null ? shop.getPreisHoeherAb().toString() : null);
```

- [ ] **Step 3: Endpunkt ergänzen**

Direkt nach der Methode `setTest` einfügen:

```java
    public record PreisRequest(Integer cent, Boolean hoeherAbLeeren) {}

    /**
     * Fester Monatspreis in Cent (netto) fuer diesen Laden; cent = null heisst:
     * die Rechnung gilt wieder (29/49 Euro, Filialen). hoeherAbLeeren = true
     * nimmt das Datum fuer den hoeheren Preis zurueck (z. B. nach einem
     * Irrtum); der PreisStufenService setzt es wieder, solange der Laden
     * ueber 200 Karten hat.
     */
    @PostMapping("/shops/{shopId}/preis")
    public ResponseEntity<Map<String, Object>> setPreis(@PathVariable String shopId, @RequestBody PreisRequest req) {
        Shop shop = shopRepo.findById(shopId).orElse(null);
        if (shop == null) {
            return ResponseEntity.status(404).body(Map.of("error", "Shop nicht gefunden: " + shopId));
        }
        try {
            shop.setFesterPreisCent(req.cent());
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
        if (Boolean.TRUE.equals(req.hoeherAbLeeren())) shop.setPreisHoeherAb(null);
        shopRepo.save(shop);
        log.info("[ADMIN] Preis laden={} festCent={} hoeherAbLeeren={}", shop.getId(), req.cent(), req.hoeherAbLeeren());
        com.example.stemplekarte.service.Preis.Ergebnis preis = com.example.stemplekarte.service.Preis.fuer(
                shop, java.time.LocalDate.now(java.time.ZoneId.of("Europe/Berlin")));
        Map<String, Object> out = new HashMap<>();
        out.put("id", shop.getId());
        out.put("festerPreisCent", shop.getFesterPreisCent());
        out.put("preisHoeherAb", shop.getPreisHoeherAb() != null ? shop.getPreisHoeherAb().toString() : null);
        out.put("preisCent", preis.cent());
        out.put("preisArt", preis.art().name());
        return ResponseEntity.ok(out);
    }
```

- [ ] **Step 4: Prüfen, dass der Abo-Schlüssel den Endpunkt nicht erreicht**

Run: `grep -n "ROLE_ABO\|hasRole\|hasAnyRole\|/api/admin" src/main/java/com/example/stemplekarte/security/SecurityConfig.java`
Expected: `/api/admin/**` verlangt die Admin-Rolle; die Rolle ABO ist nur für `/shops/{id}/extend` und `/shops/subscriptions` zugelassen. Damit ist `/preis` für den API-Schlüssel gesperrt. Steht dort eine Regel, die ABO auf ganz `/api/admin/**` lässt: stoppen und melden.

- [ ] **Step 5: Alle Backend-Tests**

Run: `./mvnw -o -q test`
Expected: BUILD SUCCESS.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/com/example/stemplekarte/controller/AdminController.java
git commit -m "feat(admin): Monatspreis und Kartenzahl je Laden, fester Preis setzbar

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>"
```

---

### Task 7: Frontend – Schlösser weg, Preis-Logik

**Files:**
- Create: `src/lib/preis.js`, `src/lib/preis.test.js`
- Delete: `src/components/AbPro.jsx`
- Modify: `src/pages/Nachrichten.jsx:7,25-29`, `src/pages/Profil.jsx:8,69,74`, `src/pages/Team.jsx:8,25,30`, `src/tarif.js` (nur Kommentar)

**Interfaces:**
- Produces: `euro(cent): string` („29 €“, „39,50 €“), `preisZeile(stand): {art, betrag, karten, grenze, anteil, hoeherAb, weitere}` – `stand` ist die Antwort von `GET /api/shop/tarif`; `betrag` ist `null` bei `ANFRAGE`; `anteil` 0..1 für den Balken; `hoeherAb` nur gesetzt, wenn das Datum in der Zukunft liegt.

- [ ] **Step 1: Test schreiben** (`src/lib/preis.test.js`)

```js
import test from 'node:test'
import assert from 'node:assert/strict'
import { euro, preisZeile } from './preis.js'

const HEUTE = new Date('2026-11-29T12:00:00Z')

test('euro: glatt ohne Komma, sonst zwei Stellen', () => {
  assert.equal(euro(2900), '29 €')
  assert.equal(euro(3950), '39,50 €')
  assert.equal(euro(0), '0 €')
})

test('kleiner Preis mit Balken', () => {
  const z = preisZeile({ preisArt: 'KLEIN', preisCent: 2900, karten: 143, kartenGrenze: 200, weitereFilialen: 0 }, HEUTE)
  assert.equal(z.art, 'KLEIN')
  assert.equal(z.betrag, '29 €')
  assert.equal(z.karten, 143)
  assert.equal(z.grenze, 200)
  assert.equal(z.anteil, 0.715)
  assert.equal(z.hoeherAb, null)
})

test('Datum in der Zukunft wird gezeigt, vergangenes nicht', () => {
  const basis = { preisArt: 'KLEIN', preisCent: 2900, karten: 230, kartenGrenze: 200, weitereFilialen: 0 }
  assert.equal(preisZeile({ ...basis, preisHoeherAb: '2026-12-01' }, HEUTE).hoeherAb, '2026-12-01')
  assert.equal(preisZeile({ ...basis, preisArt: 'GROSS', preisCent: 4900, preisHoeherAb: '2026-11-01' }, HEUTE).hoeherAb, null)
  assert.equal(preisZeile({ ...basis, preisHoeherAb: '2026-12-01' }, HEUTE).anteil, 1)
})

test('Anfrage hat keinen Betrag', () => {
  const z = preisZeile({ preisArt: 'ANFRAGE', preisCent: null, karten: 50, kartenGrenze: 200, weitereFilialen: 2 }, HEUTE)
  assert.equal(z.betrag, null)
  assert.equal(z.weitere, 2)
})

test('ohne Stand oder altes Backend: null', () => {
  assert.equal(preisZeile(null, HEUTE), null)
  assert.equal(preisZeile({ tarif: 'PRO' }, HEUTE), null)
})
```

- [ ] **Step 2: Test laufen lassen, muss scheitern**

Run: `cd "/c/Project SK/stempelkarte-frontend" && node --test src/lib/preis.test.js`
Expected: FAIL, „Cannot find module ./preis.js“.

- [ ] **Step 3: `src/lib/preis.js` schreiben**

```js
// Anzeige des Monatspreises (GET /api/shop/tarif). Gerechnet wird im
// Backend (service.Preis); hier wird nur aufbereitet.

export function euro(cent) {
  if (cent % 100 === 0) return `${cent / 100} €`
  return `${Math.floor(cent / 100)},${String(cent % 100).padStart(2, '0')} €`
}

/**
 * null, solange der Stand fehlt oder das Backend den Preis noch nicht
 * liefert. hoeherAb nur, wenn das Datum noch in der Zukunft liegt.
 */
export function preisZeile(stand, jetzt = new Date()) {
  if (!stand || !stand.preisArt) return null
  const grenze = stand.kartenGrenze ?? 200
  const karten = stand.karten ?? 0
  const heute = jetzt.toISOString().slice(0, 10)
  const hoeherAb = stand.preisHoeherAb && stand.preisHoeherAb > heute ? stand.preisHoeherAb : null
  return {
    art: stand.preisArt,
    betrag: stand.preisCent == null ? null : euro(stand.preisCent),
    karten,
    grenze,
    anteil: Math.min(1, Math.round((karten / grenze) * 1000) / 1000),
    hoeherAb,
    weitere: stand.weitereFilialen ?? 0,
  }
}
```

- [ ] **Step 4: Test laufen lassen**

Run: `node --test src/lib/preis.test.js`
Expected: 5 Tests PASS.

- [ ] **Step 5: `AbPro` entfernen**

`src/pages/Nachrichten.jsx`: Import `AbPro` (Zeile 7) löschen, Zeilen 25–29 ersetzen durch:

```jsx
        <TagesangebotSection />
        <KampagnenSection />
        <AutoNachrichtenSection />
        <AutomationenSection />
        {!mailsAus && <NewsletterSection />}
```

`src/pages/Profil.jsx`: Import (Zeile 8) löschen; Zeile 69 wird `<Geburtstagsgruss t={t} shop={shop} />`, Zeile 74 wird `<SchnittstellenSection />`.

`src/pages/Team.jsx`: Import (Zeile 8) löschen; Zeile 25 wird `<FilialenSection />`, Zeile 30 wird `<StandorteSection key={stand} />`.

Datei löschen: `git rm src/components/AbPro.jsx`

In `src/tarif.js` den Kommentar über `let laden` ersetzen durch:

```js
// Stand des Ladens (GET /api/shop/tarif): Preis (preisCent, preisArt,
// preisHoeherAb), Kartenzahl (karten, kartenGrenze), Testphase (testVorbei,
// inSchonfrist, schonfristBis), tarif (nur noch KETTE wichtig) und
// funktionen.mails (Schalter des Admins). Einmal je Seitenaufruf geladen.
```

- [ ] **Step 6: Prüfen, dass nichts mehr auf `AbPro` zeigt, und bauen**

Run: `grep -rn "AbPro" src; npm run build`
Expected: grep ohne Treffer, Build ohne Fehler.

- [ ] **Step 7: Commit**

```bash
git add src/lib/preis.js src/lib/preis.test.js src/pages/Nachrichten.jsx src/pages/Profil.jsx src/pages/Team.jsx src/tarif.js
git commit -m "feat(tarif): Schloesser weg, Preis-Anzeige-Logik

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>"
```
(`git rm` hat die Löschung von `AbPro.jsx` schon vorgemerkt.)

---

### Task 8: Frontend – „Dein Preis“ im Profil, Streifen im Dashboard, Texte

**Files:**
- Create: `src/components/PreisSection.jsx`
- Modify: `src/pages/Profil.jsx` (Block ganz oben in der Liste der Sektionen einhängen), `src/pages/Dashboard.jsx:153-172`
- Modify: `src/i18n.ausbau.js` (je Sprache: Zeilen `tarif_ab_pro`, `tarif_lock_body`, `tarif_grenze_title`, `tarif_grenze_text` löschen, `test_*` ersetzen, `preis_*` neu)

**Interfaces:**
- Consumes: `useTarif()` aus `src/tarif.js`, `preisZeile` aus `src/lib/preis.js`, Felder `testTage`, `inSchonfrist`, `schonfristTage`, `testVorbei` aus `GET /api/shop/me` (im Dashboard als `standort`).

- [ ] **Step 1: Texte eintragen**

**Achtung:** `src/i18n.ausbau.js` enthält uncommittete Preisseiten-Zeilen des Users. Nur die hier genannten Schlüssel anfassen. Beim Commit (Step 5) geht die ganze Datei mit; das ist für diese Datei gewollt, weil die Preisseite in Task 10 ohnehin mitkommt. Vorher `git diff src/i18n.ausbau.js | grep "^[+-]" | grep -v "lp_\|abo_\|^+++\|^---"` laufen lassen: Zeigt das fremde Zeilen außerhalb `lp_*`, stoppen und den User fragen.

In jedem der vier Sprachblöcke die Zeilen `tarif_ab_pro`, `tarif_lock_body`, `tarif_grenze_title`, `tarif_grenze_text` löschen, die Zeilen `test_tage_title`, `test_letzter_title`, `test_tage_text`, `test_vorbei_title`, `test_vorbei_text` durch den Block der Sprache ersetzen.

Deutsch:

```js
    test_tage_title: 'Noch {tage} Tage gratis testen',
    test_letzter_title: 'Heute ist dein letzter Gratis-Tag',
    test_tage_text: 'Du kannst alles ausprobieren. Danach kostet Stampit {preis} im Monat zzgl. MwSt. Schreib uns, dann läuft alles ohne Pause weiter.',
    test_tage_text_anfrage: 'Du kannst alles ausprobieren. Für deinen Laden machen wir dir ein Angebot, schreib uns.',
    test_schon_title: 'Dein Gratis-Monat ist vorbei',
    test_schon_text: 'Noch {tage} Tage läuft alles weiter, dann sind Scanner und Nachrichten gesperrt. Deine Kunden und ihre Karten bleiben erhalten. Schreib uns, dann geht es ohne Pause weiter.',
    test_schon_text_1: 'Heute läuft noch alles, ab morgen sind Scanner und Nachrichten gesperrt. Deine Kunden und ihre Karten bleiben erhalten. Schreib uns, dann geht es ohne Pause weiter.',
    test_vorbei_title: 'Scanner und Nachrichten sind gesperrt',
    test_vorbei_text: 'Dein Gratis-Monat ist vorbei. Deine Kunden und ihre Karten bleiben erhalten. Schreib uns, dann geht es sofort weiter.',
    preis_title: 'Dein Preis',
    preis_monat: '{betrag} im Monat',
    preis_mwst: 'zzgl. MwSt., alle Funktionen inklusive',
    preis_karten: '{karten} von {grenze} Kundenkarten',
    preis_karten_ueber: '{karten} Kundenkarten',
    preis_stufen: 'Bis {grenze} Kundenkarten 29 €, darüber 49 € im Monat.',
    preis_hoeher_ab: 'Ab dem {datum} sind es 49 € im Monat, weil du mehr als {grenze} Kundenkarten hast.',
    preis_filialen: '49 € für den ersten Standort, 29 € je weitere Filiale ({weitere}).',
    preis_fest: 'Mit dir vereinbarter Preis.',
    preis_anfrage: 'Für Läden ab 3 Filialen machen wir ein eigenes Angebot.',
    preis_anfrage_knopf: 'Schreib uns',
```

Englisch:

```js
    test_tage_title: '{tage} days of free trial left',
    test_letzter_title: 'Today is your last free day',
    test_tage_text: 'You can try everything. After that Stampit costs {preis} per month plus VAT. Write to us and everything keeps running without a break.',
    test_tage_text_anfrage: 'You can try everything. We will make you an offer for your shop, just write to us.',
    test_schon_title: 'Your free month is over',
    test_schon_text: 'Everything keeps running for {tage} more days, then the scanner and messages are locked. Your customers and their cards are kept. Write to us and it continues without a break.',
    test_schon_text_1: 'Everything still works today. From tomorrow the scanner and messages are locked. Your customers and their cards are kept. Write to us and it continues without a break.',
    test_vorbei_title: 'Scanner and messages are locked',
    test_vorbei_text: 'Your free month is over. Your customers and their cards are kept. Write to us and it continues right away.',
    preis_title: 'Your price',
    preis_monat: '{betrag} per month',
    preis_mwst: 'plus VAT, all features included',
    preis_karten: '{karten} of {grenze} customer cards',
    preis_karten_ueber: '{karten} customer cards',
    preis_stufen: 'Up to {grenze} customer cards €29, above that €49 per month.',
    preis_hoeher_ab: 'From {datum} it is €49 per month because you have more than {grenze} customer cards.',
    preis_filialen: '€49 for the first location, €29 for each further branch ({weitere}).',
    preis_fest: 'The price agreed with you.',
    preis_anfrage: 'For shops with 3 or more branches we make an individual offer.',
    preis_anfrage_knopf: 'Write to us',
```

Arabisch:

```js
    test_tage_title: 'بقي {tage} يومًا من التجربة المجانية',
    test_letzter_title: 'اليوم هو آخر يوم مجاني لك',
    test_tage_text: 'يمكنك تجربة كل شيء. بعد ذلك يكلّف Stampit {preis} شهريًا دون ضريبة القيمة المضافة. راسلنا ليستمر كل شيء دون انقطاع.',
    test_tage_text_anfrage: 'يمكنك تجربة كل شيء. سنقدّم لك عرضًا خاصًا بمتجرك، راسلنا.',
    test_schon_title: 'انتهى شهرك المجاني',
    test_schon_text: 'يستمر كل شيء لمدة {tage} أيام أخرى، ثم يُقفل الماسح والرسائل. عملاؤك وبطاقاتهم محفوظة. راسلنا ليستمر العمل دون انقطاع.',
    test_schon_text_1: 'كل شيء يعمل اليوم. ابتداءً من الغد يُقفل الماسح والرسائل. عملاؤك وبطاقاتهم محفوظة. راسلنا ليستمر العمل دون انقطاع.',
    test_vorbei_title: 'الماسح والرسائل مقفلة',
    test_vorbei_text: 'انتهى شهرك المجاني. عملاؤك وبطاقاتهم محفوظة. راسلنا ليعود كل شيء فورًا.',
    preis_title: 'سعرك',
    preis_monat: '{betrag} شهريًا',
    preis_mwst: 'دون ضريبة القيمة المضافة، جميع الميزات مشمولة',
    preis_karten: '{karten} من {grenze} بطاقة عميل',
    preis_karten_ueber: '{karten} بطاقة عميل',
    preis_stufen: 'حتى {grenze} بطاقة عميل 29 €، وأكثر من ذلك 49 € شهريًا.',
    preis_hoeher_ab: 'ابتداءً من {datum} يصبح السعر 49 € شهريًا لأن لديك أكثر من {grenze} بطاقة عميل.',
    preis_filialen: '49 € للموقع الأول و29 € لكل فرع إضافي ({weitere}).',
    preis_fest: 'السعر المتفق عليه معك.',
    preis_anfrage: 'للمتاجر التي لديها 3 فروع أو أكثر نقدّم عرضًا خاصًا.',
    preis_anfrage_knopf: 'راسلنا',
```

Türkisch (Glossar: Laden = işletme, Scanner = tarayıcı):

```js
    test_tage_title: 'Ücretsiz denemede {tage} gün kaldı',
    test_letzter_title: 'Bugün son ücretsiz günün',
    test_tage_text: 'Her şeyi deneyebilirsin. Sonrasında Stampit aylık {preis} + KDV. Bize yaz, her şey kesintisiz devam etsin.',
    test_tage_text_anfrage: 'Her şeyi deneyebilirsin. İşletmen için sana özel bir teklif hazırlarız, bize yaz.',
    test_schon_title: 'Ücretsiz ayın bitti',
    test_schon_text: 'Her şey {tage} gün daha çalışır, sonra tarayıcı ve mesajlar kilitlenir. Müşterilerin ve kartları korunur. Bize yaz, kesintisiz devam etsin.',
    test_schon_text_1: 'Bugün her şey çalışıyor. Yarından itibaren tarayıcı ve mesajlar kilitlenir. Müşterilerin ve kartları korunur. Bize yaz, kesintisiz devam etsin.',
    test_vorbei_title: 'Tarayıcı ve mesajlar kilitli',
    test_vorbei_text: 'Ücretsiz ayın bitti. Müşterilerin ve kartları korunur. Bize yaz, hemen devam etsin.',
    preis_title: 'Fiyatın',
    preis_monat: 'Aylık {betrag}',
    preis_mwst: '+ KDV, tüm özellikler dahil',
    preis_karten: '{grenze} müşteri kartından {karten}',
    preis_karten_ueber: '{karten} müşteri kartı',
    preis_stufen: '{grenze} müşteri kartına kadar 29 €, üzeri aylık 49 €.',
    preis_hoeher_ab: '{datum} tarihinden itibaren aylık 49 €, çünkü {grenze} müşteri kartını geçtin.',
    preis_filialen: 'İlk konum 49 €, her ek şube 29 € ({weitere}).',
    preis_fest: 'Seninle kararlaştırılan fiyat.',
    preis_anfrage: '3 ve üzeri şubesi olan işletmelere özel teklif hazırlıyoruz.',
    preis_anfrage_knopf: 'Bize yaz',
```

- [ ] **Step 2: `src/components/PreisSection.jsx` schreiben**

```jsx
import { useLang } from '../LangContext'
import { useTarif } from '../tarif'
import { preisZeile } from '../lib/preis'

/**
 * Profil: was der Laden im Monat zahlt und warum. Gerechnet wird im
 * Backend; solange der Stand fehlt, steht hier nichts.
 */
export default function PreisSection() {
  const { t, lang } = useLang()
  const zeile = preisZeile(useTarif())
  if (!zeile) return null
  const datum = zeile.hoeherAb
      ? new Date(zeile.hoeherAb + 'T12:00:00').toLocaleDateString(lang === 'de' ? 'de-DE' : lang)
      : null
  const stufe = zeile.art === 'KLEIN' || zeile.art === 'GROSS'
  return (
      <div style={s.card}>
        <h2 style={s.title}>{t('preis_title')}</h2>
        {zeile.betrag ? (
            <>
              <div style={s.betrag}>{t('preis_monat', { betrag: zeile.betrag })}</div>
              <div style={s.klein}>{t('preis_mwst')}</div>
            </>
        ) : (
            <>
              <p style={s.text}>{t('preis_anfrage')}</p>
              <a href="mailto:info@stampit-app.de" style={s.knopf}>{t('preis_anfrage_knopf')}</a>
            </>
        )}
        {zeile.art === 'FEST' && <p style={s.text}>{t('preis_fest')}</p>}
        {zeile.art === 'FILIALEN' && <p style={s.text}>{t('preis_filialen', { weitere: zeile.weitere })}</p>}
        {stufe && (
            <>
              <div style={s.balkenAussen} role="img"
                   aria-label={t('preis_karten', { karten: zeile.karten, grenze: zeile.grenze })}>
                <div style={{ ...s.balkenInnen, width: `${zeile.anteil * 100}%` }} />
              </div>
              <div style={s.klein}>
                {zeile.karten <= zeile.grenze
                    ? t('preis_karten', { karten: zeile.karten, grenze: zeile.grenze })
                    : t('preis_karten_ueber', { karten: zeile.karten })}
              </div>
              <p style={s.text}>
                {datum ? t('preis_hoeher_ab', { datum, grenze: zeile.grenze }) : t('preis_stufen', { grenze: zeile.grenze })}
              </p>
            </>
        )}
      </div>
  )
}

const s = {
  card: { background: 'white', borderRadius: 12, padding: 20, marginBottom: 16, boxShadow: '0 2px 8px rgba(0,0,0,0.06)' },
  title: { fontSize: 16, fontWeight: 600, margin: '0 0 8px', color: '#1a1a1a' },
  betrag: { fontSize: 24, fontWeight: 700, color: '#1a1a1a' },
  klein: { fontSize: 13, color: '#666', marginTop: 2 },
  text: { fontSize: 14, color: '#666', margin: '10px 0 0', lineHeight: 1.5 },
  balkenAussen: { height: 8, borderRadius: 999, background: '#eef2ff', margin: '14px 0 6px', overflow: 'hidden' },
  balkenInnen: { height: '100%', borderRadius: 999, background: '#3C3489' },
  knopf: { display: 'inline-block', marginTop: 10, padding: '8px 16px', borderRadius: 8, background: '#3C3489', color: 'white', fontSize: 14, fontWeight: 600, textDecoration: 'none' },
}
```

Vor dem Schreiben prüfen: `grep -n "export" src/LangContext.jsx | head`. Liefert `useLang` die Sprache unter einem anderen Namen als `lang` (z. B. `language`), diesen Namen benutzen.

In `src/pages/Profil.jsx` importieren (`import PreisSection from '../components/PreisSection'`) und `<PreisSection />` als erste Sektion vor der ersten vorhandenen Sektion einhängen.

- [ ] **Step 3: Dashboard-Streifen**

In `src/pages/Dashboard.jsx` oben importieren: `import { preisZeile } from '../lib/preis'`. Den Block von Zeile 153 (`{/* Gratis-Testphase: …`) bis einschließlich des Blocks `{tarif?.grenzeErreicht && ( … )}` (Zeile ~172) ersetzen durch:

```jsx
        {/* Gratis-Monat: Resttage mit Preis; danach 7 Tage Schonfrist (rot), dann gesperrt. */}
        {typeof standort?.testTage === 'number' && (() => {
          const preis = preisZeile(tarif)
          const gesperrt = standort.testVorbei === true
          const schon = !gesperrt && standort.testTage === 0
          const titel = gesperrt ? t('test_vorbei_title')
              : schon ? t('test_schon_title')
              : standort.testTage > 1 ? t('test_tage_title', { tage: standort.testTage })
              : t('test_letzter_title')
          const text = gesperrt ? t('test_vorbei_text')
              : schon ? (standort.schonfristTage > 1
                  ? t('test_schon_text', { tage: standort.schonfristTage })
                  : t('test_schon_text_1'))
              : preis?.betrag ? t('test_tage_text', { preis: preis.betrag })
              : t('test_tage_text_anfrage')
          return (
              <div style={standort.testTage > 0 ? styles.testInfo : styles.warnHart}>
                <div style={styles.warnTitel}>{titel}</div>
                <div style={{ ...styles.warnText, marginBottom: 0 }}>{text}</div>
              </div>
          )
        })()}
```

Bleibt `tarif` danach in der Datei sonst unbenutzt, die Variable trotzdem behalten (sie wird hier gebraucht).

- [ ] **Step 4: Bauen und Tests**

Run: `npm run build && node --test src/i18n.test.js && node --test src/lib/preis.test.js`
Expected: Build grün, i18n-Test grün (alle Schlüssel in allen vier Sprachen), Preis-Test grün. Meldet der i18n-Test einen fehlenden Schlüssel, in der genannten Sprache nachtragen.

- [ ] **Step 5: Commit**

```bash
git add src/components/PreisSection.jsx src/pages/Profil.jsx src/pages/Dashboard.jsx src/i18n.ausbau.js
git commit -m "feat(preis): Dein Preis im Profil, Gratis-Monat und Schonfrist im Dashboard

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>"
```

---

### Task 9: Frontend – Admin-Panel

**Files:**
- Modify: `src/pages/Admin.jsx` (`setTarif` bei Zeile ~396, Schilder bei ~976, Auswahl bei ~1000, Kundenzelle bei ~1202)

**Interfaces:**
- Consumes: `GET /api/admin/shops` mit `karten`, `preisCent`, `preisArt`, `festerPreisCent`, `preisHoeherAb`; `POST /api/admin/shops/{id}/tarif`; `POST /api/admin/shops/{id}/preis` (`{cent, hoeherAbLeeren}`); `euro` aus `src/lib/preis.js`.

- [ ] **Step 1: Die Stellen lesen**

Run: `sed -n 390,415p src/pages/Admin.jsx; sed -n 970,1020p src/pages/Admin.jsx; sed -n 1195,1210p src/pages/Admin.jsx`
Merken: wie `setTarif` den Token-Header setzt und die Liste neu lädt (Name der Nachlade-Funktion), wie die Schilder-Liste `liste` aufgebaut ist, wie das `<select>` für die Testphase aussieht (Stil `feld`).

- [ ] **Step 2: `setTarif` wird zum Ketten-Schalter**

Die erste Zeile im Rumpf von `setTarif` (das `confirm` für BASIC) löschen. Der Rest der Funktion bleibt.

Das `<select value={shop.tarif ?? 'PRO'} …>` (Zeile ~1000) samt seinen `<option>`-Zeilen ersetzen durch:

```jsx
                <select value={shop.tarif === 'KETTE' ? 'KETTE' : 'PRO'} onChange={e => setTarif(shop, e.target.value)} style={feld}>
                  <option value="PRO">Einzelner Laden</option>
                  <option value="KETTE">Kette (Filial-Zugänge)</option>
                </select>
```

- [ ] **Step 3: Preis setzen**

Import oben ergänzen: `import { euro } from '../lib/preis'`.

Direkt nach der Funktion `setTarif` einfügen (Header und Nachladen genau wie in `setTarif`; unten steht `ladeShops()` für die dortige Nachlade-Funktion und `headers` für deren Header-Objekt):

```jsx
  // Fester Monatspreis fuer Bestandslaeden. Leer = die Rechnung gilt wieder.
  async function setPreis(shop) {
    const vorgabe = shop.festerPreisCent != null ? String(shop.festerPreisCent / 100).replace('.', ',') : ''
    const eingabe = prompt(
        `Fester Monatspreis für "${shop.name}" in Euro (netto).\n\nLeer lassen = Preis nach Regel (29/49 €, Filialen).`,
        vorgabe)
    if (eingabe === null) return
    const roh = eingabe.trim().replace(',', '.')
    const cent = roh === '' ? null : Math.round(Number(roh) * 100)
    if (cent !== null && (!Number.isFinite(cent) || cent < 0)) {
      alert('Bitte einen Betrag wie 39 oder 39,50 eingeben.')
      return
    }
    const res = await fetch(`${BASE_URL}/api/admin/shops/${shop.id}/preis`, {
      method: 'POST',
      headers,
      body: JSON.stringify({ cent, hoeherAbLeeren: false })
    })
    if (!res.ok) {
      const fehler = await res.json().catch(() => ({}))
      alert(fehler.error || 'Preis konnte nicht gespeichert werden.')
      return
    }
    ladeShops()
  }
```

Benutzt die Datei für Rückfragen an anderer Stelle schon `prompt`/`alert` (z. B. beim Ordner „Neuer Ordner…“ oder bei „Mail“), ist das der vorhandene Stil. Gibt es dort stattdessen ein eigenes Eingabefeld-Muster, dieses übernehmen.

Unter „Verwalten“, direkt nach dem Ketten-`<select>`, einen Knopf ergänzen:

```jsx
                <button type="button" onClick={() => setPreis(shop)} style={feld}>
                  {shop.festerPreisCent != null ? `Fester Preis: ${euro(shop.festerPreisCent)}` : 'Festen Preis setzen'}
                </button>
```

- [ ] **Step 4: Schilder und Kartenzahl**

Die Zeilen ~976–978 (`const tarif = …` und die erste `liste`-Zeile mit Basic/Kette/Pro) ersetzen durch:

```jsx
    const liste = []
    if (shop.tarif === 'KETTE') liste.push(['Kette', 'orange'])
    liste.push([
      shop.preisCent == null ? 'Preis: Anfrage' : `${euro(shop.preisCent)}${shop.preisArt === 'FEST' ? ' fest' : ''}`,
      shop.preisArt === 'FEST' ? 'grau' : 'blau'])
    const heute = new Date().toISOString().slice(0, 10)
    if (shop.preisHoeherAb && shop.preisHoeherAb > heute) liste.push([`über 200, 49 € ab ${shop.preisHoeherAb.slice(8, 10)}.${shop.preisHoeherAb.slice(5, 7)}.`, 'rot'])
```

Steht in den folgenden Zeilen noch eine Verwendung der gelöschten Variable `tarif`, sie durch `shop.tarif` ersetzen.

Die Kundenzelle (Zeilen ~1202–1205) ersetzen durch:

```jsx
                        style={styles.cell}
                        title={`${shop.karten ?? 0} Kundenkarten, ${shop.customerCount} Kunden`}
                    >
                      {shop.karten ?? shop.customerCount}
```

Die umgebenden Zeilen (öffnendes Tag davor, schließendes danach) bleiben wie sie sind.

- [ ] **Step 5: Bauen**

Run: `npm run build && node --test src/lib/adminAbo.test.js src/lib/adminOrdner.test.js`
Expected: grün.

- [ ] **Step 6: Commit**

```bash
git add src/pages/Admin.jsx
git commit -m "feat(admin): Monatspreis je Laden, fester Preis, Kette als Schalter

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>"
```

---

### Task 10: Preisseite und „1 Monat gratis“

**Files:**
- Modify: `src/pages/Landing/sections/Pricing.jsx` (uncommitteter Entwurf des Users, 207 Zeilen)
- Modify: `src/i18n.js` (Schlüssel `lp_price_*`, je Sprache), `src/i18n.ausbau.js` (`lp_termin_punkt_3`), `src/pages/Landing/branchen.json` („14 Tage“ in `note` und `metaDesc`)
- Modify (Backend): `docs/verkauf/verkaufsblatt.html:111` und das PDF daneben

Diese Aufgabe verändert den Entwurf des Users. Sie wird nur lokal committet. Live geht die Preisseite erst auf seine Ansage.

- [ ] **Step 1: Entwurf lesen**

Run: `cat src/pages/Landing/sections/Pricing.jsx; grep -n "lp_price_" src/i18n.js | sed -n 1,140p`
Merken: Aufbau (drei Karten aus einer Liste, Umschalter monatlich/jährlich, Vergleichstabelle zum Aufklappen, 4 FAQ, Knopf füllt das Kontaktformular über `TARIF_EVENT`, Streifen „Laden wirbt Laden“).

- [ ] **Step 2: `Pricing.jsx` auf einen Tarif umbauen**

Regeln für den Umbau (Struktur, Klassen und Stil des Entwurfs beibehalten):

1. Statt drei Karten **eine** Karte „Stampit“ über die volle Breite der bisherigen mittleren Karte.
2. Preiszeile: „29 €“ groß, darunter `lp_price_ein_stufe`. Der Umschalter monatlich/jährlich bleibt; jährlich zeigt 11/12 des Betrags als Monatsbetrag, gerundet auf ganze Euro nach unten wie im Entwurf.
3. Unter dem Preis drei Zeilen: `lp_price_ein_gross`, `lp_price_ein_filiale`, `lp_price_ein_anfrage`.
4. Die Vergleichstabelle Basic/Pro/Kette entfällt. An ihre Stelle tritt die aufklappbare Liste **aller** Funktionen (die bisherigen Zeilen der Tabelle, jede einmal, ohne Spalten, mit Haken).
5. Alle Zeilen mit `lp_price_c_empfehlung` und `lp_price_f_empfehlung` („Kunde wirbt Kunde“) löschen.
6. Der Knopf löst `TARIF_EVENT` mit dem festen Wert `'Stampit'` aus (bisher der Name der gewählten Karte).
7. Jahresrabatt-Hinweis und Streifen „Laden wirbt Laden“ bleiben unverändert.
8. Vertrauenszeile und Knopf nennen „1 Monat gratis“ (Texte in Step 3).

- [ ] **Step 3: Texte**

In `src/i18n.js` je Sprache diese Schlüssel neu eintragen bzw. ersetzen (`lp_price_trust_1`, `lp_price_cta`, `lp_price_msg`, `lp_price_faq_1_q` gibt es schon):

Deutsch:

```js
    lp_price_trust_1: "1 Monat gratis",
    lp_price_cta: "1 Monat kostenlos testen",
    lp_price_msg: "Hallo, ich möchte Stampit 1 Monat kostenlos testen (Zahlweise: {zahlweise}).",
    lp_price_faq_1_q: "Was passiert nach dem Gratis-Monat?",
    lp_price_ein_name: "Stampit",
    lp_price_ein_sub: "Ein Tarif, alles drin.",
    lp_price_ein_stufe: "im Monat, bis 200 Kundenkarten",
    lp_price_ein_gross: "Ab 201 Kundenkarten: 49 € im Monat",
    lp_price_ein_filiale: "Mit Filialen: 49 € für den ersten Standort, 29 € je weitere Filiale",
    lp_price_ein_anfrage: "Ab 3 Filialen: schreib uns, wir machen dir ein Angebot",
    lp_price_ein_alle: "Alle Funktionen ansehen",
```

Englisch:

```js
    lp_price_trust_1: "1 month free",
    lp_price_cta: "Try free for 1 month",
    lp_price_msg: "Hi, I would like to try Stampit free for 1 month (billing: {zahlweise}).",
    lp_price_faq_1_q: "What happens after the free month?",
    lp_price_ein_name: "Stampit",
    lp_price_ein_sub: "One plan, everything included.",
    lp_price_ein_stufe: "per month, up to 200 customer cards",
    lp_price_ein_gross: "From 201 customer cards: €49 per month",
    lp_price_ein_filiale: "With branches: €49 for the first location, €29 for each further branch",
    lp_price_ein_anfrage: "3 or more branches: write to us for an offer",
    lp_price_ein_alle: "See all features",
```

Arabisch:

```js
    lp_price_trust_1: "شهر مجاني",
    lp_price_cta: "جرّب مجانًا لمدة شهر",
    lp_price_msg: "مرحبًا، أود تجربة Stampit مجانًا لمدة شهر (طريقة الدفع: {zahlweise}).",
    lp_price_faq_1_q: "ماذا يحدث بعد الشهر المجاني؟",
    lp_price_ein_name: "Stampit",
    lp_price_ein_sub: "باقة واحدة، كل شيء مشمول.",
    lp_price_ein_stufe: "شهريًا، حتى 200 بطاقة عميل",
    lp_price_ein_gross: "من 201 بطاقة عميل: 49 € شهريًا",
    lp_price_ein_filiale: "مع الفروع: 49 € للموقع الأول و29 € لكل فرع إضافي",
    lp_price_ein_anfrage: "3 فروع أو أكثر: راسلنا لنقدّم لك عرضًا",
    lp_price_ein_alle: "عرض جميع الميزات",
```

Türkisch:

```js
    lp_price_trust_1: '1 ay ücretsiz',
    lp_price_cta: '1 ay ücretsiz dene',
    lp_price_msg: 'Merhaba, Stampit’i 1 ay ücretsiz denemek istiyorum (ödeme şekli: {zahlweise}).',
    lp_price_faq_1_q: 'Ücretsiz aydan sonra ne olur?',
    lp_price_ein_name: 'Stampit',
    lp_price_ein_sub: 'Tek paket, her şey dahil.',
    lp_price_ein_stufe: 'aylık, 200 müşteri kartına kadar',
    lp_price_ein_gross: '201 müşteri kartından itibaren: aylık 49 €',
    lp_price_ein_filiale: 'Şubelerle: ilk konum 49 €, her ek şube 29 €',
    lp_price_ein_anfrage: '3 ve üzeri şube: bize yaz, teklif hazırlayalım',
    lp_price_ein_alle: 'Tüm özellikleri gör',
```

Die Antwort zur FAQ 1 (`lp_price_faq_1_a`) in allen vier Sprachen sinngemäß ersetzen. Deutsch: „Du bekommst vorher zwei Mails. Nach dem Monat läuft noch 7 Tage alles weiter, dann sind Scanner und Nachrichten gesperrt, bis du dich meldest. Deine Kunden, Karten und Stempel bleiben erhalten.“ Englisch: “You get two emails beforehand. After the month everything keeps running for 7 more days, then the scanner and messages are locked until you get in touch. Your customers, cards and stamps are kept.” Arabisch: „تصلك رسالتان قبل ذلك. بعد الشهر يستمر كل شيء 7 أيام أخرى، ثم يُقفل الماسح والرسائل حتى تتواصل معنا. عملاؤك وبطاقاتهم وأختامهم محفوظة.“ Türkisch: „Öncesinde iki e-posta alırsın. Aydan sonra her şey 7 gün daha çalışır, sonra sen bize yazana kadar tarayıcı ve mesajlar kilitlenir. Müşterilerin, kartların ve damgaların korunur.“

Nicht mehr benutzte `lp_price_*`-Schlüssel (Namen und Texte der Karten Basic/Pro/Kette, Tabellenspalten, `*_empfehlung`) in allen vier Sprachen löschen: nach dem Umbau `grep -o "lp_price_[a-z0-9_]*" src/pages/Landing/sections/Pricing.jsx | sort -u` gegen `grep -o "lp_price_[a-z0-9_]*" src/i18n.js | sort -u` halten und löschen, was nur noch in `i18n.js` steht.

In `src/i18n.ausbau.js` `lp_termin_punkt_3` ändern: de „Danach kannst du 1 Monat gratis testen“, en “Afterwards you can try it free for 1 month”, ar „بعدها يمكنك التجربة مجانًا لمدة شهر“, tr „Sonrasında 1 ay ücretsiz deneyebilirsin“.

In `src/pages/Landing/branchen.json` in allen `note`- und `metaDesc`-Texten ersetzen: „14 Tage gratis testen“ → „1 Monat gratis testen“, „14 Tage gratis“ → „1 Monat gratis“, “14 days free” → “1 month free”, „14 gün ücretsiz dene“ → „1 ay ücretsiz dene“, „14 gün ücretsiz“ → „1 ay ücretsiz“; im arabischen Block die Entsprechung von „14 يومًا مجانًا“ → „شهر مجاني“ (Stelle mit `grep -n "١٤\|14" src/pages/Landing/branchen.json` finden).

- [ ] **Step 4: Prüfen, dass nirgends mehr „14 Tage gratis“ steht**

Run: `grep -rn "14 Tage gratis\|14 Tage kostenlos\|14 days free\|free for 14\|14 gün ücretsiz\|Basic\b" src --include=*.js --include=*.jsx --include=*.json | grep -v "i18n.test"`
Expected: keine Treffer zu „14 Tage/days/gün … gratis“. Treffer zu „Basic“ nur noch in Kommentaren oder gar nicht; verbleibende Texte mit „Basic“/„Pro“ als Tarifnamen anpassen.

- [ ] **Step 5: Bauen und Tests**

Run: `npm run build && node --test src/i18n.test.js && node --test src/pages/Landing/sections/anfrage.test.js`
Expected: grün. Prüft `anfrage.test.js` den Tarifnamen aus `TARIF_EVENT`, die Erwartung auf `'Stampit'` umstellen.

- [ ] **Step 6: Ansehen**

Run: `npm run dev` (im Hintergrund), Seite `http://localhost:5173/#pricing` in Deutsch und Arabisch (RTL) öffnen, Screenshot der Preis-Karte und der aufgeklappten Funktionsliste machen, Server beenden.
Expected: eine Karte, 29 €, drei Zeilen darunter, Liste klappt auf, kein „Basic“, kein „Kunde wirbt Kunde“.

- [ ] **Step 7: Commit Frontend (nur lokal)**

```bash
git add src/pages/Landing/sections/Pricing.jsx src/i18n.js src/i18n.ausbau.js src/pages/Landing/branchen.json src/pages/Landing/sections/anfrage.test.js
git commit -m "feat(preise): Preisseite mit einem Tarif, 1 Monat gratis

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>"
```
`Pricing.jsx` hängt an weiteren uncommitteten Landing-Dateien (`Landing.jsx`, `Landing.css`, `Contact.jsx`, `Header.jsx`, `anfrage.js`, gelöschte `Einrichten.jsx`/`Vorfuehrung.jsx`). Diese **nicht** mitcommitten; sie gehen mit der Preisseite live, wenn der User „live“ sagt. Baut der committete Stand allein nicht (`git stash -u && npm run build; git stash pop`), ist das für diesen Zweig in Ordnung und wird im Abschlussbericht genannt.

- [ ] **Step 8: Verkaufsblatt (Backend-Repo)**

In `docs/verkauf/verkaufsblatt.html` Zeile 111 „14 Tage gratis testen.“ durch „1 Monat gratis testen.“ ersetzen. PDF neu erzeugen wie beim ersten Mal (Edge headless):

```bash
cd "/c/Project SK/Stemplekarte/docs/verkauf"
ls
"/c/Program Files (x86)/Microsoft/Edge/Application/msedge.exe" --headless --disable-gpu --no-pdf-header-footer --print-to-pdf="$(pwd -W)/verkaufsblatt.pdf" "file:///$(pwd -W)/verkaufsblatt.html"
git add verkaufsblatt.html verkaufsblatt.pdf
git commit -m "docs(verkauf): 1 Monat gratis statt 14 Tage

Co-Authored-By: Claude Fable 5.2 <noreply@anthropic.com>"
```
Heißt das PDF im Ordner anders (siehe `ls`), den vorhandenen Namen benutzen.

---

### Task 11: Abschluss – alles zusammen prüfen

- [ ] **Step 1: Backend komplett**

Run: `cd "/c/Project SK/Stemplekarte" && ./mvnw -o -q test`
Expected: BUILD SUCCESS.

- [ ] **Step 2: Frontend komplett**

Run: `cd "/c/Project SK/stempelkarte-frontend" && npm run build && node --test src/i18n.test.js src/lib/*.test.js`
Expected: grün.

- [ ] **Step 3: Basic-Läden in der echten Datenbank zählen (nur lesen)**

Über das Render-MCP (`query_render_postgres`, nur SELECT):

```sql
select tarif, count(*) from shops group by tarif;
select id, name, test_bis from shops where test_bis is not null order by test_bis;
```
Expected: Zahl der Läden mit `tarif = 'BASIC'` (laut Spec vermutlich 0) und die Läden in der Testphase. Beides in den Abschlussbericht: Bei Basic-Läden laufen gespeicherte Automaten nach dem Deploy wieder an; Läden, deren Test weniger als 7 Tage vorbei ist, sind bis zum Ende der Schonfrist wieder offen.

- [ ] **Step 4: Lokal durchklicken**

Backend lokal starten (siehe `CLAUDE.md` im Backend-Repo), Frontend mit `npm run dev`. Mit einem lokalen Testladen prüfen:
1. Mehr › Nachrichten: keine Karte „Ab Pro“, alle Sektionen offen.
2. Profil: Block „Dein Preis“ zeigt 29 € und „x von 200 Kundenkarten“.
3. Admin: Schild mit Preis je Laden; „Festen Preis setzen“ mit 39 → Schild „39 € fest“; leer → wieder 29 €; Auswahl „Kette“ schaltet die Filial-Zugänge wie bisher.
4. Admin: Testphase eines Testladens auf ein Datum von gestern setzen ist nicht möglich (nur heute oder später) – deshalb in der lokalen H2-Konsole `update shops set test_bis = dateadd('DAY', -2, now()) where id = '<Testladen>'`, dann Dashboard: roter Streifen „Dein Gratis-Monat ist vorbei … noch 5 Tage“, Scanner stempelt noch. Mit `-8` Tagen: „Scanner und Nachrichten sind gesperrt“, Scan gibt 402.

Expected: alle vier Punkte wie beschrieben. Abweichungen beheben, Tests erneut, eigener Commit.

- [ ] **Step 5: Bericht an den User**

Kurz, auf Deutsch, ohne Fachwörter: was gebaut ist, Zahl der grünen Tests, Ergebnis aus Step 3, was er nach dem Deploy tun muss (feste Preise der Bestandsläden eintragen), und dass nichts gepusht ist. Push-Reihenfolge nennen: Backend `ein-tarif` → `main`, Render-Deploy starten, dann Frontend.
