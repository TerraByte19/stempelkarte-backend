# Selbst-Scan Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: superpowers:subagent-driven-development. Ein Opus-Agent je Task, die Hauptsitzung prüft.

**Goal:** Kunde scannt einen wechselnden QR-Code im Laden und bekommt den Stempel.

**Architecture:** Neue Zugangsrolle `ANZEIGE` holt signierte Code-URLs vom Server. `GET /s/{code}` prüft Code und Kunden-Cookie und stempelt über das vorhandene `KioskService.stempeln`. Keine neue Tabelle, keine neue Umgebungsvariable.

**Tech Stack:** Spring Boot (Java), React + Vite, `qrcode.react` (schon da).

Spec: `docs/specs/2026-12-17-selbst-scan-design.md`

## Global Constraints

- Zeitfenster 60 Sekunden, gültig aktuelles und voriges Fenster.
- Schlüssel aus `NFC_COOKIE_SECRET` abgeleitet; ohne ihn oder bei NFC aus ist der Selbst-Scan aus.
- Sperrzeit `Shop.kioskSperreStunden` (Standard 2 h), nur Stempelkarten.
- `ANZEIGE` darf nur `/api/anzeige/**` und `GET /api/scan/einstellungen`.
- Kundentexte in de, en, ar, tr (`i18n/Texts.java`). Protokoll: `Scan-Display: <Name>`.
- Backend zuerst. Kein Push nach `main` ohne Prüfung.
- Backend: `C:\Project SK\wt-be-selbstscan`, Zweig `selbst-scan`. Pfade unten relativ zu `src/main/java/com/example/stemplekarte`.

---

### Task 1: Rolle ANZEIGE, zentral gesperrt

**Files:** Modify `model/StaffToken.java`, `security/StaffTokenFilter.java`, `security/SecurityConfig.java`. Test: `src/test/java/com/example/stemplekarte/security/AnzeigeRolleTest.java`

**Produces:** `StaffToken.ROLLE_ANZEIGE`, `boolean istAnzeige()`, Authority `ROLE_ANZEIGE` mit `StaffPrincipal`.

- [ ] Test (Mock-`StaffTokenRepository.findWithShopByToken` liefert `StaffToken.create(shop, "Display", "ANZEIGE")`; `MockHttpServletRequest(methode, pfad)` mit Header `X-Staff-Token`, Filter laufen lassen, `SecurityContextHolder` prüfen):

```java
@ParameterizedTest
@CsvSource({"GET,/api/anzeige/code", "GET,/api/anzeige/karten", "GET,/api/scan/einstellungen"})
void erlaubt(String methode, String pfad) throws Exception {
    assertThat(anmelden(methode, pfad).getAuthorities())
            .extracting(GrantedAuthority::getAuthority).containsExactly("ROLE_ANZEIGE");
}

@ParameterizedTest
@CsvSource({"POST,/api/scan", "POST,/api/scan/state", "POST,/api/scan/redeem", "POST,/api/scan/einstellungen",
        "POST,/api/points/earn", "GET,/api/guthaben/irgendwas", "POST,/api/scan/messung",
        "GET,/api/anzeige/../scan", "GET,/api/anzeigeX"})
void gesperrt(String methode, String pfad) throws Exception {
    assertThat(anmelden(methode, pfad)).isNull();
}
```

- [ ] Test läuft, schlägt fehl (`Unbekannte Rolle: ANZEIGE`).
- [ ] `StaffToken`: Konstante `ROLLE_ANZEIGE = "ANZEIGE"`, in `rolleSauber` zulassen, `istAnzeige()`, `darfEinloesen()` um `&& !istAnzeige()` ergänzen.
- [ ] `StaffTokenFilter`, im `ifPresent` statt der festen Authority:

```java
boolean anzeige = staff.istAnzeige();
if (anzeige && !anzeigeDarf(req)) return;   // ohne Anmeldung weiter: jeder Controller lehnt ab
var auth = new UsernamePasswordAuthenticationToken(new StaffPrincipal(staff), null,
        List.of(new SimpleGrantedAuthority(anzeige ? "ROLE_ANZEIGE" : "ROLE_STAFF")));
```

```java
/** Erlaubnisliste fuer das offen stehende Scan-Display. Rohe URI: alles Ungewoehnliche faellt durch. */
private static boolean anzeigeDarf(HttpServletRequest req) {
    if (!"GET".equalsIgnoreCase(req.getMethod())) return false;
    String p = req.getRequestURI().substring(req.getContextPath().length());
    return p.equals("/api/anzeige/code") || p.equals("/api/anzeige/karten")
            || p.equals("/api/scan/einstellungen");
}
```

- [ ] `SecurityConfig`: `.requestMatchers("/api/anzeige/**").hasRole("ANZEIGE")` und `.requestMatchers("/s/**").permitAll()`. Vorher prüfen, dass keine Route `/s/` existiert.
- [ ] Prüfen, ob `ROLE_STAFF` irgendwo verlangt wird und ob ein Controller den Token selbst nachschlägt (`grep -rn "findByToken\|findWithShopByToken\|X-Staff-Token"`).
- [ ] `./mvnw test` grün. Commit `feat(selbstscan): Rolle ANZEIGE mit Erlaubnisliste`.

### Task 2: Code erzeugen und prüfen

**Files:** Create `service/SelbstScanCode.java`. Test: `src/test/java/com/example/stemplekarte/service/SelbstScanCodeTest.java`

**Produces:**
```java
public record Inhalt(String shopId, String kennung, String cardId) {}
static String erzeugen(Inhalt i, String geheim, Instant jetzt)
static Optional<Inhalt> pruefen(String code, String geheim, Instant jetzt)
static long restSekunden(Instant jetzt)
```

- [ ] Test:

```java
private static final String G = "geheim-mindestens-32-zeichen-lang-0123456789";
private static final Instant T = Instant.parse("2026-12-17T10:00:00Z"); // Fensteranfang
private final Inhalt i = new Inhalt("SHOP-1", "abcdef0123456789", "CARD-1");

@Test void gueltigBisEndeDesFolgefensters() {
    String c = SelbstScanCode.erzeugen(i, G, T);
    assertThat(SelbstScanCode.pruefen(c, G, T.plusSeconds(119))).contains(i);
    assertThat(SelbstScanCode.pruefen(c, G, T.plusSeconds(120))).isEmpty();
    assertThat(SelbstScanCode.pruefen(c, G, T.minusSeconds(1))).isEmpty();
}
@Test void gefaelschtOderKaputt() {
    String c = SelbstScanCode.erzeugen(i, G, T);
    assertThat(SelbstScanCode.pruefen(c, G + "x", T)).isEmpty();
    assertThat(SelbstScanCode.pruefen("A" + c, G, T)).isEmpty();
    for (String s : new String[]{null, "", ".", "a.b", "%%%.%%%"}) {
        assertThat(SelbstScanCode.pruefen(s, G, T)).isEmpty();
    }
}
@Test void rest() { assertThat(SelbstScanCode.restSekunden(T.plusSeconds(45))).isEqualTo(15); }
```

- [ ] Schlägt fehl (Klasse fehlt). Dann:

```java
final class SelbstScanCode {
    static final long FENSTER = 60;
    private static final Base64.Encoder AUS = Base64.getUrlEncoder().withoutPadding();

    static String erzeugen(Inhalt i, String geheim, Instant jetzt) {
        String roh = String.join("|", i.shopId(), i.kennung(), i.cardId(),
                Long.toString(jetzt.getEpochSecond() / FENSTER));
        byte[] b = roh.getBytes(StandardCharsets.UTF_8);
        return AUS.encodeToString(b) + "." + AUS.encodeToString(hmac(b, geheim));
    }

    static Optional<Inhalt> pruefen(String code, String geheim, Instant jetzt) {
        if (code == null || code.length() > 400) return Optional.empty();
        String[] t = code.split("\\.", -1);
        if (t.length != 2) return Optional.empty();
        try {
            byte[] b = Base64.getUrlDecoder().decode(t[0]);
            if (!MessageDigest.isEqual(hmac(b, geheim), Base64.getUrlDecoder().decode(t[1]))) return Optional.empty();
            String[] f = new String(b, StandardCharsets.UTF_8).split("\\|", -1);
            if (f.length != 4) return Optional.empty();
            long alter = jetzt.getEpochSecond() / FENSTER - Long.parseLong(f[3]);
            if (alter < 0 || alter > 1) return Optional.empty();
            return Optional.of(new Inhalt(f[0], f[1], f[2]));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    static long restSekunden(Instant jetzt) { return FENSTER - jetzt.getEpochSecond() % FENSTER; }

    private static byte[] hmac(byte[] daten, String geheim) {
        try {
            Mac m = Mac.getInstance("HmacSHA256");
            m.init(new SecretKeySpec(("selbstscan:" + geheim).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return m.doFinal(daten);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
```

Klasse, Record und Methoden `public`, da der Controller in einem anderen Paket liegt.

- [ ] Grün, Commit `feat(selbstscan): signierter Zeit-Code`.

### Task 3: Anzeige-Endpunkte

**Files:** Create `controller/AnzeigeController.java`; Modify `config/KundenLink.java`. Test: `controller/AnzeigeControllerTest.java`

**Consumes:** `SelbstScanCode`, `StaffPrincipal`, `StaffToken.getKennung()`.

**Produces:**
- `GET /api/anzeige/karten` → `[{"id","name"}]`, nur aktive Stempelkarten des Ladens, bei Ketten nur `card.giltIn(ortId)`.
- `GET /api/anzeige/code?cardId=` → `{"url","restSekunden"}`.
- `KundenLink.selbstScan(baseUrl, code)` = `basis(baseUrl) + "/s/" + code`.

- [ ] Tests: URL beginnt mit Kundenadresse + `/s/` und der Code prüft gültig auf `(shopId, kennung, cardId)`; fremde Karte → 404; Punktekarte → 400; NFC aus oder ohne Geheimwert → 400; Kartenliste enthält nur aktive Stempelkarten.
- [ ] Implementieren. Rolle zusätzlich im Controller prüfen (`staff.istAnzeige()`, sonst 401). Antwort mit `Cache-Control: no-store`. NFC-Schalter wie `NfcController.tippen` (`props.nfc().enabled()`, `cookieSecret()` nicht leer). Kartenabfrage über das vorhandene `CardRepository`.
- [ ] Grün, Commit `feat(selbstscan): Endpunkte fuer das Scan-Display`.

### Task 4: Gemeinsame Sperren für NFC und Selbst-Scan

**Files:** Create `controller/StempelSperren.java`; Modify `controller/NfcController.java`.

**Produces:** `record Grund(String titelKey, String textKey)` und `Optional<Grund> pruefe(Shop shop, Card card, String ortId, Instant jetzt)`.

- [ ] Die Blöcke aus `NfcController.tippen` unverändert dorthin verschieben: Laden/Karte inaktiv, Testphase vorbei, Standort-Pflicht, Kette (`giltIn`, Filiale eingeschaltet), inklusive der Log-Zeilen. Kartentyp-Prüfung und `tag.isGesperrt()` bleiben im `NfcController`; Reihenfolge wie bisher (gesperrter Tag vor den Ketten-Prüfungen).
- [ ] `NfcStempelTest` bleibt unverändert grün. Commit `refactor(nfc): Sperr-Pruefungen ausgelagert`.

### Task 5: `GET /s/{code}` stempelt

**Files:** Create `controller/SelbstScanController.java`; Modify `i18n/Texts.java`. Test: `controller/SelbstScanControllerTest.java` (Aufbau wie `NfcStempelTest`)

**Consumes:** `SelbstScanCode.pruefen`, `StempelSperren.pruefe`, `KundenCookie.lesen/loeschen`, `KioskService.stempeln(shop, qrPayload, jetzt, staffLabel, ortId)`, `HinweisSeite.html`, `WalletNotifier`.

Ablauf, in dieser Reihenfolge:
1. NFC aus / kein Geheimwert → Seite `selbst.off_*`.
2. `pruefen` leer, Laden unbekannt, kein Zugang des Ladens mit `getKennung().equals(kennung) && istAnzeige()`, Karte nicht vom Laden → Seite `selbst.expired_*` ("Bitte nochmal scannen"). Alle vier Fälle dieselbe Seite.
3. `StempelSperren.pruefe(shop, card, zugang.getOrtId(), jetzt)`.
4. Kein Cookie → wie `NfcController.nichtErkannt`, mit `selbst.unknown_customer_text` bzw. `selbst.no_card_text`.
5. Stempeln:

```java
String qr = new ObjectMapper().writeValueAsString(Map.of("cid", kunde, "cardId", card.getId()));
try {
    ScanResult r = kioskService.stempeln(shop, qr, jetzt, "Scan-Display: " + zugang.getLabel(), zugang.getOrtId());
    notifier.nachStempelAenderung(r.customerCard());
    if (r.rewardsEarnedThisScan() > 0) notifier.googleKarteVoll(r.customerCard().getId(), card.getRewardText());
    // Titel/Text wie NfcController: nfc.stamped_*, nfc.full_*
} catch (KioskService.Ablehnung a) {
    // a.getCode() == KIOSK_FREMD: Cookie zeigt ins Leere -> loeschen, Seite wie in Schritt 4
    // sonst: Titel selbst.denied_title, Text a.getMessage() (schon in Kundensprache)
}
```

Sprache wie `NfcController.sprache`. Antwort-Header wie `NfcController.seite` (`no-store`). HEAD stempelt nicht (nur 200 ohne Inhalt).

- [ ] Tests: Erfolg (Protokoll-Name, Filiale); abgelaufen; gefälscht; Zugang gelöscht; Rolle geändert; Karte eines anderen Ladens; kein Cookie mit und ohne Anmeldung; gelöschter Kunde (Cookie weg); Sperrzeit; Karte voll; Willkommen offen; Punktekarte; Testphase vorbei; Filiale aus; NFC aus; HEAD stempelt nicht. In jedem Ablehnungsfall `never()` auf `stempeln`/`processScan`.
- [ ] Neue Texte `selbst.off_title, off_text, expired_title, expired_text, denied_title, unknown_customer_text, no_card_text` in de/en/ar/tr. `unknown_customer_text` de: "Öffne deine Karte in der Wallet und zeig den QR-Code an der Kasse. Im privaten Tab funktioniert Selbst-Scan nicht – nutze einen normalen Tab." `no_card_text` de: "Leg kurz deine Treuekarte an (im normalen Tab, nicht privat) und scanne dann nochmal."
- [ ] `./mvnw test` komplett grün. Commit `feat(selbstscan): Stempel ueber wechselnden Code`.

### Task 6: Hinweis auf der Anmeldeseite

**Files:** Modify `controller/LandingController.java`, `i18n/Texts.java`.

- [ ] Auf der Anmeldeseite (`/karte-neu/...`) unter dem Formular eine Zeile `signup.normal_tab`, nur wenn NFC eingeschaltet ist. de: "Bitte in einem normalen Tab anmelden, nicht privat – sonst wirst du beim nächsten Besuch nicht erkannt." Dazu en/ar/tr. Test: Zeile vorhanden bei NFC an, fehlt bei NFC aus.
- [ ] Commit `feat(selbstscan): Hinweis normaler Tab bei der Anmeldung`.

---

## Frontend (erst wenn Backend geprüft ist)

Eigener Worktree `C:\Project SK\wt-fe-selbstscan` von `origin/main`, Zweig `selbst-scan`.

### Task 7: Scan-Display und Team-Rolle

**Files:** Create `src/pages/Anzeige.jsx`, `src/lib/anzeige.js` + `anzeige.test.js`; Modify `src/pages/Scanner.jsx`, `src/components/TeamSection.jsx`, `src/pages/AnmeldungBestaetigen.jsx`, `src/pages/Login.jsx`, `src/lib/guthaben.js`, i18n-Dateien.

**Consumes:** `einstellungen.rolle === 'ANZEIGE'`, die zwei Anzeige-Endpunkte.

- [ ] `lib/anzeige.js`, mit Test:

```js
/** Was der Bildschirm zeigt: nie einen Code, dessen Fenster ohne Nachfolger abgelaufen ist. */
export function anzeigeStand(code, jetzt) {
  if (!code || jetzt >= code.gueltigBis) return { art: 'offline' }
  return { art: 'code', url: code.url }
}
export function merkeCode({ url, restSekunden }, jetzt) {
  return { url, neuAb: jetzt + restSekunden * 1000, gueltigBis: jetzt + restSekunden * 1000 }
}
```

- [ ] `Anzeige.jsx`: Kartenwahl (eine Karte → direkt), Wahl in `localStorage.anzeigeKarte`; `QRCodeSVG` groß, darunter "Mit der Handy-Kamera scannen"; neuer Abruf bei `neuAb`, bei Fehler alle 5 s; `visibilitychange` lädt sofort neu; Bildschirm wachhalten über `navigator.wakeLock` wenn vorhanden. Abmelden wie `KioskBeenden` (lange drücken).
- [ ] `Scanner.jsx`: bei Rolle `ANZEIGE` `<Anzeige/>` rendern, an derselben Stelle wie der Kiosk-Modus; Merker für Neuladen ohne Netz wie `merkeKiosk`.
- [ ] Überall, wo `KIOSK` ausgeschlossen wird (Login, `AnmeldungBestaetigen` nimmt `z.data[0]`, `guthaben.js`), auch `ANZEIGE` ausschließen.
- [ ] `TeamSection`: Option `ANZEIGE` ("Scan-Display") und Erklärtext, i18n in allen Sprachen.
- [ ] `npm test` und `npm run build` grün. Commit `feat(selbstscan): Scan-Display`.

### Task 8: Test am Gerät (Adham, gesammelt)

- [ ] iPhone und Android: Kamera-App, normaler und privater Tab, abgelaufener Code, langsames Netz, "Karte anlegen", Sperrzeit, Wallet aktualisiert, Display 10 Minuten offen.
