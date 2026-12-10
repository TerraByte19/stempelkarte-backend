# Baustein 2: Selbst-Anmeldung mit Assistent (2026-12-07)

Ein Laden meldet sich auf der Website selbst an, bestaetigt seine E-Mail
und richtet danach mit einem Assistenten seine erste Karte ein. Keine
Freigabe von Hand. Alles hinter dem Schalter `SELBST_ANMELDUNG_AKTIV`
(Standard `false`).

## Festgelegt vom Inhaber

- Anmeldung nur mit Ladenname, E-Mail, Passwort. Schutz gegen Fake-Anmeldungen
  nur ueber die Bestaetigungs-Mail (kein Captcha, kein Telefon).
  **Abweichung (Sicherheits-Review 07.12.):** das Passwort wird nicht im
  Formular, sondern auf der Seite hinter dem Link festgelegt. Sonst: Fremder
  schickt die E-Mail des Inhabers mit eigenem Passwort hinterher, Inhaber
  klickt den neuesten Link, Konto laeuft mit dem Passwort des Fremden.
  Formular = Name + E-Mail, Link -> Passwort festlegen -> drin.
- Nach dem Klick auf den Link (und dem Passwort) ist der Laden sofort angemeldet.
- Assistent: 1 Adresse (Pflicht), 2 Branche (fertige Karte), 3 Logo,
  4 Praemie, 5 Farben. 2-5 ueberspringbar, spaeter im Editor aenderbar.
- Danach im Dashboard (nicht blockierend): Aushang drucken, Teststempel.
- Adham erfaehrt von neuen Laeden nur ueber die Admin-Liste (Schild
  "Selbst angemeldet" mit Datum), keine Mail an ihn.
- Gratis-Monat wie beim Anlegen durch den Admin (ShopService.anlegen):
  einmal je E-Mail (Gratis-Monat-Merker). Keine Zahlung in der Anmeldung.
- Nur einzelne Laeden. Kette (KETTE) gibt es weiter nur ueber den Admin.

## Daten

### Neue Tabelle `selbst_anmeldung` (Entity `SelbstAnmeldung`)

Offene Anmeldungen. Erst mit der Bestaetigung entsteht ein `Shop`. So
belegen unbestaetigte Anmeldungen weder die E-Mail im Laden-Bestand noch
den Gratis-Monat, und sie tauchen nicht in der Admin-Liste auf.

| Spalte | Inhalt |
|---|---|
| id | UUID |
| email | klein geschrieben, getrimmt, eindeutig |
| name | Ladenname, hoechstens 60 Zeichen |
| language | de/en/ar/tr - Sprache der Mail, spaeter Shop.language |
| token_hash | SHA-256 des Links, eindeutig. Der Link selbst wird nie gespeichert |
| gueltig_bis | 48 Stunden nach der letzten Mail |
| mails | wie viele Bestaetigungs-Mails rausgingen (Deckel 5) |
| erstellt_am, letzte_mail_am | |
| bestaetigt_am, shop_id | gesetzt nach dem Klick (zweiter Klick: "schon bestaetigt") |

Aufraeumen: taeglich 3:40 Uhr (Berlin) alles loeschen, was aelter als
7 Tage ist - bestaetigt oder nicht.

### Neue Spalten in `shops` (alle nullable, ddl-auto: update)

| Spalte | Inhalt |
|---|---|
| selbst_angemeldet_am | gesetzt nur bei Selbst-Anmeldung, Schild im Admin |
| adresse | "Strasse Nr, PLZ Ort", hoechstens 200 Zeichen |
| branche | CAFE, FRISEUR, DOENER, EISCAFE, SONSTIGES |
| einrichtung_fertig_am | Assistent abgeschlossen oder uebersprungen |

Bestehende Laeden: alles null, also kein Assistent, kein Schild.

## Endpunkte

### Oeffentlich (`/api/public/**`, ohne Login)

- `GET /api/public/anmeldung` -> `{ aktiv }`. Immer 200. Die Website zeigt
  den Weg zur Anmeldung nur bei `aktiv: true`. Ein aelteres Backend liefert
  hier einen Fehler -> Website zeigt nichts (rueckwaertskompatibel).
- `POST /api/public/anmeldung` `{ name, email, language, website }` (ein
  mitgeschicktes `password` wird ignoriert)
  - Schalter aus: 404.
  - `website` = Honigtopf: gefuellt -> 200 ohne Wirkung.
  - Pruefung: Name 2-60 Zeichen, E-Mail-Form. Sonst 400.
  - Drossel: 5 je IP und Stunde, 3 je E-Mail und Stunde (E-Mail normiert wie
    beim Gratis-Monat: klein, ohne "+zusatz"). Sonst 429.
  - Antwort immer gleich `{ ok: true }`, egal ob die E-Mail schon einen Laden
    hat - so verraet das Formular nicht, wer Kunde ist:
    - E-Mail hat schon einen Laden: Mail "Du hast schon ein Konto" mit Link
      zum Login (kein neuer Laden, keine Aenderung).
    - offene Anmeldung zur selben E-Mail: Name/Sprache werden ueberschrieben,
      neuer Link; der alte Link gilt nicht mehr.
    - sonst neue offene Anmeldung + Bestaetigungs-Mail.
  - Mail ging nicht raus (Tageslimit, Mail aus, Fehler): 503 "Gerade koennen
    wir keine Mail verschicken". Eigenes Tageskontingent fuer Anmelde-Mails
    (`SELBST_ANMELDUNG_MAILS_PRO_TAG`, Standard 50), damit Anmeldungen nie
    das Brevo-Kontingent der Kunden-Mails aufbrauchen.
- `POST /api/public/anmeldung/erneut` `{ email }` -> immer `{ ok: true }`.
  Offene, unbestaetigte Anmeldung: neuer Link, Frist neu. Hoechstens 5 Mails
  je Anmeldung, Drossel wie oben.
- Link in der Mail: `/anmeldung/bestaetigen?token=...`, bei en/ar/tr davor
  `lang=..&` - die Mail wird oft auf einem anderen Geraet geoeffnet.
- `POST /api/public/anmeldung/link` `{ token }` -> `{ email, name }` oder
  dieselben Fehler wie unten. Fuer die Seite hinter dem Link, legt nichts an.
- `POST /api/public/anmeldung/bestaetigen` `{ token, password }`
  - Passwort 8-72 Zeichen (wie `AuthController.RegisterRequest`, 72 Bytes =
    BCrypt-Grenze), sonst 400 `PASSWORT` - der Link gilt dann weiter.
  - 200 `{ token, shopId, name, rolle: "SHOP" }` - wie der Login, der Laden
    ist sofort drin.
  - 400 `{ fehler: "UNGUELTIG" }`, 410 `{ fehler: "ABGELAUFEN" }`,
    409 `{ fehler: "SCHON_BESTAETIGT" }` (zweiter Klick, Mail-Scanner),
    409 `{ fehler: "KONTO_GIBT_ES" }` (inzwischen vom Admin angelegt).
  - Laden entsteht ueber `ShopService.anlegen` (Gratis-Monat-Regel, Standard-
    Mitarbeiter-Token, maxTokens 3), Tarif bleibt Standard (keine Kette),
    `language` aus der Anmeldung, `selbst_angemeldet_am` = jetzt.

### Laden (`/api/shop/me/einrichtung`, Rolle SHOP)

- `GET` -> `{ selbstAngemeldet, assistentOffen, adresse, branche,
  standortGesetzt, karte, vorlagen[] }`. `assistentOffen` nur bei selbst
  angemeldeten Laeden ohne `einrichtung_fertig_am`.
- `PUT /adresse` `{ strasse, plz, ort }` -> speichert die Adresse und sucht
  die Koordinaten (Nominatim, wie beim Filial-Import). Gefunden: Standort
  gesetzt, Scannen sofort moeglich. Nicht gefunden: Adresse bleibt
  gespeichert, Antwort `standortGefunden: false`, Standort spaeter im Profil.
  Drossel 10 je Laden in 10 Minuten, dann 429.
- `PUT /karte` `{ branche?, rewardThreshold?, rewardText?, colorBackground?,
  colorForeground?, colorLabel?, logoUebernehmen? }` -> legt die Karte des
  Assistenten an oder aendert sie. Karte des Assistenten = erste aktive
  Stempelkarte des Ladens; gibt es keine, wird sie aus der Vorlage der
  Branche angelegt (ohne Branche: SONSTIGES). Neue Branche = Vorlage neu
  anwenden (Texte, Stempelzahl, Farben, Stempel-Symbol). Farben auch auf den
  Laden (Mails, neue Karten). `logoUebernehmen`: Logo des Ladens (vorher
  ueber das bestehende `POST /api/shop/logo` hochgeladen) auf die Karte.
  Die Vorlage setzt den Stil `grid`, sonst steht auf der Karte nur eine Zahl
  und der Stempel ist nicht zu sehen. Ein eigenes Stempelbild bleibt beim
  Wechsel der Branche stehen. Wer die Branche ueberspringt, schickt `{}` und
  bekommt die neutrale Karte; die Branche des Ladens bleibt leer.
- Stempel (Schritt "Dein Stempel"): kein eigener Endpunkt, sondern die des
  Karten-Editors, `PUT /api/shop/cards/{id}/design`
  (`stampIconType`, `stampPreset`, `walletStyle: "grid"`) und
  `POST /api/shop/cards/{id}/stamp-icon`. `karte` nennt dafuer auch
  `stampIconType`, `stampIconUrl` und `stampIconUrls`.
- `POST /fertig` -> `einrichtung_fertig_am`. Ohne Adresse 400. Fehlt die
  Karte noch, legt er sie aus der Vorlage an (ohne Branche SONSTIGES), mit
  derselben Zeilensperre am Laden wie `PUT /karte`: doppelt oder gleichzeitig
  gerufen entsteht trotzdem nur eine.

Logo-Upload, Praemie und Farben spaeter: bestehende Editoren (Karten,
Profil), nichts Neues.

### Admin

`GET /api/admin/shops` liefert zusaetzlich `selbstAngemeldetAm`. Das Panel
zeigt das Schild "Selbst angemeldet TT.MM.JJJJ".

## Vorlagen je Branche (Kartentext Deutsch)

Die Branchen sind die der Website (`/branchen/...`) plus Sonstiges. Der
Text auf der Karte ist Deutsch, weil die Kundenseiten auf Deutsch starten;
der Laden aendert ihn in Schritt 5.

| Branche | Name | Stempel | Praemie | Hintergrund / Schrift / Akzent | Symbol (Farbe) |
|---|---|---|---|---|---|
| CAFE | Kaffeekarte | 10 | 1 Kaffee gratis | #4E342E / #FFFFFF / #F2C894 | coffee (#4E342E) |
| FRISEUR | Stammkunden | 10 | 1 Haarschnitt gratis | #1F2A44 / #FFFFFF / #C9A66B | star (#1F2A44) |
| DOENER | Treuekarte | 10 | 1 Döner gratis | #B3261E / #FFFFFF / #FFD166 | heart (#B3261E) |
| EISCAFE | Eiskarte | 10 | 1 Kugel Eis gratis | #F4A7B9 / #3B1F2B / #7A3E55 | heart (#7A3E55) |
| SONSTIGES | Treuekarte | 10 | 1 Geschenk gratis | #3C3489 / #FFFFFF / #FAC875 | star (#3C3489) |

## Oberflaeche

- Website: "Kostenlos testen" in Hero und Preis-Karte fuehrt auf
  `/anmelden` (nur wenn `aktiv`). Kontaktformular bleibt.
- `/anmelden`: Formular (Name, E-Mail), danach "Schau in dein Postfach" mit
  "Mail nochmal schicken".
- `/anmeldung/bestaetigen?token=...`: prueft den Link, fragt das Passwort,
  bestaetigt, speichert den Login, geht zum Assistenten. Fehlerfaelle mit Knopf "Neuen Link schicken" bzw. Login.
- `/einrichtung` (im Laden-Bereich): 6 Schritte mit Kartenvorschau: Adresse
  (Pflicht), Branche, Logo, Stempel, Praemie, Farben. Ab dem Logo gibt es
  immer eine Karte, "Spaeter machen" laesst den Wert der Vorlage.
  Dashboard schickt selbst angemeldete Laeden dorthin, solange der
  Assistent offen ist.
- Dashboard-Checkliste (nur selbst angemeldete Laeden): "Aushang drucken"
  (erledigt, sobald gedruckt/geladen oder abgehakt, im Browser gemerkt) und
  "Teststempel" (erledigt, sobald die Statistik einen Stempel zeigt).

## Rueckwaertskompatibel

- Altes Frontend + neues Backend: neue Endpunkte werden nicht gerufen, neue
  Spalten sind null, das Admin-Feld wird ignoriert.
- Neues Frontend + altes Backend: `GET /api/public/anmeldung` schlaegt fehl ->
  kein Anmelde-Weg; `GET /api/shop/me/einrichtung` schlaegt still fehl ->
  kein Assistent, keine neue Checkliste.
- Schritt "Dein Stempel" (2026-12-10): Das aeltere Frontend (auch die
  iPhone-App) kennt ihn nicht und legt beim Ueberspringen keine Karte an; das
  macht dann `POST /fertig`. Seine letzte Seite sagt in diesem Fall noch
  "Eine Karte hast du noch nicht", im Dashboard ist sie da. Das neue Frontend
  nutzt nur Endpunkte, die auch das aeltere Backend kennt.
- Deploy-Reihenfolge: Backend zuerst, Schalter erst nach dem Test an.
