# Laden-App „Stampit Business" (iOS + Android) – Design

Stand: 2026-12-01. Entschieden mit Adham im Chat, Grundlage sind zwei Recherche-Berichte
(Code-Analyse, Store-Regeln/Technik). Gebaut wird von Opus-Agenten, geprüft von der Hauptsitzung.

## Ziel

Eine App im App Store und bei Google Play, **nur für Läden und ihr Personal**. Kunden bekommen keine
App (Verkaufsargument „keine App nötig"). Die App bringt mehr Vertrauen beim Verkauf („gibt es im App
Store"), einen stabileren Scanner und ein festes Icon auf dem Handy.

## Entscheidungen (Adham, 2026-12-01)

| Frage | Entscheidung |
|---|---|
| Technik | Capacitor-Hülle um den bestehenden React/Vite-Build, Dateien **in der App gebündelt** (Weg A) |
| Stores | iOS und Android **gleichzeitig** |
| Umfang V1 | Login, alle Laden-Seiten ohne Preise/Zahlung, **nativer Scanner**, **Vibration** beim Stempeln |
| Nicht in V1 | Push-Nachrichten, NFC-Tags beschreiben, Face ID |
| Team in der App | **Ja**, Inhaber kann Mitarbeiter-Geräte anlegen und entfernen |
| Konto löschen | **Nur der Inhaber**, Bestätigung durch Eintippen von „Ja, ich will löschen" **und das Passwort des Kontos** (Entscheid 2026-12-08). Abo wird sofort gekündigt, Laden sofort gesperrt, **Daten nach 30 Tagen** endgültig gelöscht |
| Apple besteht auf Apple-Abo | Erst Widerspruch mit Erklärung (nur Betriebe), dann neu entscheiden |
| App-Name | **Stampit Business** |
| Öffentliche Adresse (Store) | c/o-Adresse Fellbach (Nachweis: Vertrag/Rechnung anschrift.net) |
| Öffentliche Telefonnummer | neue Geschäftsnummer (besorgt Adham) |
| Testgerät iOS | Adhams eigenes iPhone über TestFlight |
| Android-Tester | Adham bekommt 12 Tester zusammen |

**Offen, wird noch besprochen:**
1. **Updates:** Mit gebündeltem Build kommt jede Änderung erst mit einem Store-Update. Möglicher Weg:
   „Live-Updates" (Capgo oder Capawesome) laden neue Web-Dateien ohne Store nach. Apple erlaubt das
   grundsätzlich, solange sich der Zweck der App nicht ändert (nicht geprüft für unseren Fall). Bis zur
   Entscheidung baut V1 ohne Live-Updates.
2. ~~**Google-Konto:** privat (12 Tester × 14 Tage) oder Firmenkonto mit D-U-N-S-Nummer.~~
   **Entschieden 2026-12-08:** privates Entwicklerkonto, geschlossener Test mit 12 Testern
   (14 Tage), danach Antrag auf Produktion.

## Apple-Regeln, die das Design bestimmen

- **3.1.1 Bezahlung:** In der App **nirgends** Preise, Abo-Status, Rechnungen, Stripe, „Zahlung
  einrichten", Links zur Preisseite oder Website-Werbeseite. Auch kein Satz „auf der Website zahlen".
  Das gilt auch für den Store-Text.
- **4.2 „nur Website":** Kein Website-Menü und keine Werbeseite. Start direkt im Login bzw. im
  Dashboard, nativer Scanner, Vibration, eigene Offline-Anzeige.
- **5.1.1(v) Konto löschen:** Weil man in der App Mitarbeiter-Geräte anlegen kann, muss „Konto löschen"
  in der App sein. Google verlangt zusätzlich eine Web-Seite dafür.
- **2.1 Demo-Konto:** Ein Test-Laden für die Prüfer mit „Standort befreit" (`geo_befreit`) und
  Test-QR-Codes als Bilder in der Prüfer-Notiz. Render läuft im Tarif Starter und schläft nicht ein.

## Aufbau

### 1. Ein Build, zwei Modi

Die App nutzt denselben Frontend-Code wie die Website. Eine zentrale Funktion `istApp()`
(`src/lib/plattform.js`, liest `Capacitor.isNativePlatform()`) schaltet den App-Modus. Kein zweites
Repo, kein Fork.

Im App-Modus:
- **Start:** Ausgeloggt immer `/login`, nie die Werbeseite (`App.jsx`, `rootElement()`).
- **Ausgeblendet:** `PreisSection` im Profil, die Zahlungs-Kästen im Dashboard (Preis-Text,
  „Zahlung einrichten", „Zur Zahlung", Meldung nach Stripe-Rückkehr), das Installations-Banner,
  Landing-Routen (`/demo`, `/branchen`, Werbeseite), `/admin`, `/scanner-test`.
- **Statt Zahlungs-Kasten:** Ist der Laden wegen Zahlung gesperrt, zeigt die App nur „Dein Konto ist
  gesperrt. Bitte wende dich an Stampit." mit der Support-Mail. Kein Link zur Zahlung, kein Preis.
  (Annahme von Claude, Adham hat dazu nichts gesagt. Ob Apple die Support-Mail hier akzeptiert:
  nicht geprüft.)
- **Bleibt:** Dashboard (ohne Preis-Teile), Karten-Editor, Kunden, Nachrichten, Statistik, Team,
  Profil (ohne Preise), Scanner inklusive Kiosk-Modus, Filial-Bereich (Unterkonten).
- **Impressum und Datenschutz** bleiben in der App erreichbar (im Profil verlinkt, öffnen im
  System-Browser). Pflicht bei Apple.

Auf der Website ändert sich durch den App-Modus nichts.

### 2. Native Teile (Capacitor-Plugins)

| Zweck | Plugin | Ersetzt |
|---|---|---|
| Scanner | `@capacitor-mlkit/barcode-scanning` (kostenlos) | html5-qrcode / ZXing / qr-scanner im App-Modus an allen 4 Scan-Stellen (Scanner, Kiosk, Login-QR, Filial-Korrektur). Das versteckte Feld für Hand-Scanner bleibt |
| Vibration | `@capacitor/haptics` | – (neu: kurzes Vibrieren bei Stempel/Treffer) |
| Standort | `@capacitor/geolocation` | `navigator.geolocation` im App-Modus (verhindert doppelte Abfrage „localhost möchte…") |
| Token speichern | `@capacitor/preferences` | `localStorage` für `token` und `staffToken` im App-Modus |
| Teilen/Speichern | `@capacitor/share` + `@capacitor/filesystem` | QR-PNG-Download, Aufkleber-Bogen, `window.print()` |
| Zwischenablage | `@capacitor/clipboard` | `navigator.clipboard` an 5 Stellen |
| Links nach außen | `@capacitor/browser` / App-URL-Öffnen | `mailto:`, `tel:`, `target="_blank"` |

Auf der Website laufen weiter die heutigen Browser-Wege. Jede Stelle bekommt eine kleine Weiche, die
in einer Hilfsdatei pro Zweck liegt (z. B. `src/lib/scanner/` mit Web- und App-Variante), damit die
Seiten selbst nicht doppelt Code enthalten.

Der Service Worker wird im App-Modus nicht angemeldet (`main.jsx`).

### 3. Feste Website-Adresse für Links

Einrichtungs-Links und QR-Codes für Mitarbeiter-Geräte werden heute aus `window.location.origin`
gebaut (`ScannerSetupSection.jsx:7,25`, `TeamSection.jsx:93`, `FilialeGeraete.jsx:76`, Standort-
Anleitung `Scanner.jsx:1080`). In der App wäre das `capacitor://localhost`. Neu: eine Konstante
`WEBSITE_URL` (`https://www.stampit-app.de`, aus `VITE_WEBSITE_URL`, Rückfall `window.location.origin`).

**Fehler von heute mit beheben:** Die Route `/scanner-setup` fehlt seit Commit `cc7de85`. Wer einen
Einrichtungs-Link direkt im Browser öffnet, sieht eine weiße Seite. Die Route wird wieder eingehängt
(`ScannerSetup.jsx` gibt es noch) oder der Link zeigt auf `/login?token=…`, das `Login.jsx` schon
versteht. Der Bauplan wählt den einfacheren Weg nach Prüfung von `ScannerSetup.jsx`.

### 4. Backend

1. **CORS:** `SecurityConfig.java` lässt zusätzlich `capacitor://localhost` (iOS) und
   `https://localhost` (Android) zu. Sonst nichts an der Anmeldung (Token im Kopf, kein Cookie).
2. **Konto löschen:**
   - Neuer Endpunkt `POST /api/shop/konto/loeschen`, nur mit **Inhaber**-Token (nicht mit
     Mitarbeiter-Schlüssel, nicht als Filial-Unterkonto). Body `{"bestaetigung": "LOESCHEN",
     "passwort": "..."}`; das Frontend schickt das erst, wenn der Satz „Ja, ich will löschen" (in der
     gewählten Sprache) eingetippt und das Passwort eingegeben ist. Falsches oder fehlendes Passwort:
     400 „Das Passwort stimmt nicht.", nichts passiert. Nach 10 Fehlversuchen je Laden 10 Minuten 429
     (wie beim Login, `LoginAttemptService`). Ausnahme zur Rückwärts-Regel: `passwort` ist Pflicht,
     weil es noch keinen Client ohne das Feld gibt (Entscheid 2026-12-08).
   - Wirkung sofort: Feld `Shop.loeschungBeantragtAm` setzen, laufendes Stripe-Abo **sofort**
     kündigen (über den vorhandenen Stripe-Dienst), Laden sperren (eigener Sperrgrund `LOESCHUNG`
     neben `AUSFALL`/`ENDE`), Mail an den Laden („Konto wird am … gelöscht, bis dahin über Stampit
     rückgängig machbar") und an Adham.
   - Nach 30 Tagen: geplante Aufgabe (täglich) löscht Läden mit `loeschungBeantragtAm` älter als 30
     Tage über die vorhandene Admin-Löschung (`AdminController` `DELETE /api/admin/shops/{id}`, Logik
     in den Dienst ziehen, falls sie im Controller steckt).
   - Admin: Knopf „Löschung zurücknehmen" (Feld leeren, Sperre aufheben). Das Abo bleibt gekündigt;
     der Laden muss die Zahlung auf der Website neu einrichten.
   - Folge für Kunden des Ladens: Ihre Wallet-Karten funktionieren ab der Sperre nicht mehr. Der
     Bestätigungs-Dialog sagt das deutlich.
   - Die **Website** bekommt denselben Knopf im Profil plus eine öffentliche Seite
     `/konto-loeschen`, die erklärt, wie man löscht (für Google Play).
3. Mitarbeiter-Geräte: Entfernen gibt es schon (`DELETE /api/shop/team/{token}`). Bleibt so.
4. **Rückwärts-Verträglichkeit:** Die App kann älter sein als das Backend. Neue Pflichtfelder in
   bestehenden Endpunkten sind ab jetzt verboten; neue Felder immer optional mit Standardwert. Steht
   als Regel ins Backend-`CLAUDE.md`.

### 5. App-Projekt

- Capacitor 8 im Frontend-Repo (`ios/`, `android/`, `capacitor.config.ts`). App-ID
  `de.stampitapp.business` (von Adham bestätigt am 2026-12-08, später nicht änderbar).
- App-Name „Stampit Business", Icon 1024 px aus dem Stampit-Logo, Startbildschirm in `#3C3489`.
- Erlaubnis-Texte (Kamera, Standort, Fotos) in Deutsch, Englisch, Arabisch, Türkisch.
- Sprachen der App folgen der bestehenden i18n. **App-Modus (Entscheid 2026-12-08):** ohne von Hand
  gewählte Sprache gilt die Sprache des Handys, wenn sie de/en/ar/tr ist, sonst Deutsch. Eine von
  Hand gewählte Sprache gewinnt. Die Website bleibt wie sie ist. Die festen deutschen Texte im Scanner
  (`Scanner.jsx:680,684`) werden übersetzt.
- Eigene Offline-Anzeige („Keine Verbindung", erneut versuchen) statt Browser-Fehler.
- Anmeldung bleibt wie heute (Inhaber-Token 7 Tage, Mitarbeiter-Schlüssel ohne Ablauf).

### 6. Bauen und Hochladen

- **iOS:** Codemagic (500 Gratis-Minuten/Monat auf macOS), Signieren automatisch über einen App-Store-
  Connect-API-Schlüssel (.p8, legt Adham an, Claude sieht ihn nicht), Upload zu TestFlight.
- **Android:** lokal mit Android Studio/Gradle unter Windows, Upload als App-Bundle (.aab).
- Store-Einträge: Texte in 4 Sprachen ohne Preise, Screenshots, Datenschutz-Angaben (Kamera,
  Standort, E-Mail/Name fürs Konto, kein Tracking), Link zur Datenschutzerklärung (muss die App
  erwähnen: Kamera, Standort), Prüfer-Notiz (nur Betriebe, Personal-Werkzeug, Kauf nicht in der App).

## Fehlerfälle

- Kamera-Erlaubnis verweigert: Hinweis mit Knopf „Einstellungen öffnen"; Hand-Scanner-Feld bleibt.
- Standort verweigert: App-eigene Anleitung (statt Browser-Schritte); Stempeln ist für Läden mit
  Standort-Pflicht dann gesperrt (wie heute).
- Server nicht erreichbar: Offline-Anzeige, erneut versuchen.
- Token abgelaufen: zurück zum Login (wie heute).
- Löschen ohne korrekten Satz oder ohne Passwort: Knopf bleibt grau; Backend lehnt ohne
  `bestaetigung` oder mit falschem Passwort mit 400 ab (zu viele Fehlversuche: 429);
  Mitarbeiter/Filiale bekommen 403.

## Tests

- Backend: Löschen (Inhaber ok, Mitarbeiter 403, Filiale 403, ohne Bestätigung 400), Abo-Kündigung
  wird aufgerufen, Sperre `LOESCHUNG`, Aufräum-Aufgabe löscht nach 30 Tagen und nicht vorher,
  Zurücknehmen. CORS-Test für die zwei App-Adressen.
- Frontend (Vitest): `istApp()`-Weichen – im App-Modus keine Preis-/Zahlungs-Elemente, Start auf
  `/login`, Links mit `WEBSITE_URL`. Web-Modus unverändert. Löschen-Dialog: Knopf erst bei richtigem
  Satz aktiv.
- Von Hand am Gerät (Adham): Scanner auf iPhone und Android, Vibration, Standort, Teilen/Speichern,
  Kopieren, Arabisch (RTL), Kiosk, Mitarbeiter-Gerät, Filial-Konto.

## Reihenfolge

1. Backend: CORS, Konto löschen, Aufräum-Aufgabe, Admin-Knopf, Regel in `CLAUDE.md`.
2. Frontend Web-Teil: `/scanner-setup` reparieren, `WEBSITE_URL`, Konto-löschen-Knopf und Seite
   `/konto-loeschen`.
3. Frontend App-Modus: `istApp()`, Ausblenden, Weichen für Scanner/Haptik/Standort/Speichern/Teilen.
4. Capacitor-Projekt, Icons, Erlaubnis-Texte, Android-Build lokal.
5. Codemagic für iOS, TestFlight.
6. Test am Gerät, dann Store-Einträge und Einreichen.

Push und Deploy jeweils erst auf Adhams Ansage, Backend vor Frontend.

## Aufgaben für Adham (außerhalb des Codes)

- Geschäftsnummer besorgen.
- Bei Apple nachsehen: developer.apple.com → Account → Membership → „Entity type" (vermutlich
  Individual; dann steht dein Name als Verkäufer im Store).
- App-Store-Connect-API-Schlüssel für Codemagic anlegen (Anleitung kommt beim Schritt).
- Google-Konto: privates Entwicklerkonto anlegen (25 USD einmalig, entschieden 2026-12-08).
- 12 Android-Tester sammeln, geschlossenen Test 14 Tage laufen lassen, dann Produktion beantragen.
- Nachweis für die c/o-Adresse (Vertrag oder Rechnung anschrift.net) bereitlegen.

## Nicht in diesem Projekt

Push-Nachrichten, NFC-Schreiben, Face ID, Selbst-Anmeldung (Baustein 2), Apple-Abo (Plan B),
Live-Updates (erst nach Besprechung).
