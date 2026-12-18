# Guthabenkarte und Geschenk-Gutschein - Design

Stand: 2026-12-15. Zweig `guthabenkarte` in beiden Repos. Vom Inhaber im
Gespraech freigegeben.

## Ziel

Kunde zahlt im Laden (z. B. 20 Euro), das Personal tippt den Betrag ein, der
Scanner zeigt einen QR-Code. Der Kaeufer scannt ihn mit dem eigenen Handy und
waehlt: **Fuer mich** (Karte ins eigene Wallet) oder **Verschenken** (Name und
Nachricht schreiben, Link per WhatsApp teilen). Der Beschenkte oeffnet ein
Geschenk und legt die Karte ins Wallet. Beim Einkauf scannt das Personal die
Karte und bucht den Betrag ab.

Nichts wird gedruckt. Kein Online-Kauf, kein Stripe: das Geld nimmt immer der
Laden an seiner eigenen Kasse ein. Stampit fuehrt nur den Stand.

## Grenzen, die Absicht sind

- Stampit ist **keine Kasse**: keine Artikel, keine Preise, keine MwSt., kein
  Kassenbeleg, nie das Wort "Beleg" oder "Rechnung". Nach jeder Buchung zeigt
  der Scanner: "Bitte auch in deiner Kasse buchen."
- Nie werben mit "ersetzt deine Kasse".
- Hoechststand 250 Euro je Karte, hoechstens 250 Euro Aufladung je Karte und
  Kalendermonat (Europe/Berlin). Hoechstens 250 Euro je Gutschein, mindestens
  1 Euro.
- Gilt nur beim ausgebenden Laden samt seiner Filialen (`KartenGeltung` gilt
  wie bei den anderen Karten).
- Guthaben gilt bis 31.12. des dritten Jahres nach der letzten Aufladung. Bei
  Gutscheinen zaehlt der Tag des Verkaufs. Danach lehnt das Abbuchen ab;
  geloescht wird dadurch nichts. Aufladen macht abgelaufenes Guthaben wieder
  gueltig, und das bleibt so, auch wenn die Aufladung zurueckgenommen wird:
  Absicht, zugunsten des Kunden.
- Ob die Karte in einer Filiale gilt, entscheidet beim Buchen, beim
  Gutschein-Verkauf und in `info` die feste Filiale des Geraets. Der aus dem
  GPS geratene Ort steht nur im Protokoll (`ort_id`).

## Schalter

- `GUTHABEN_AKTIV` (application.yml `stempelkarte.guthaben.aktiv`, Standard
  **false**) und je Laden `Shop.guthabenAktiv` (nullable, null = aus), im
  Admin umschaltbar. Beide muessen an sein fuer: Guthabenkarte anlegen,
  aufladen, Gutschein ausstellen.
- **Nie gesperrt** durch Schalter, Testphase oder Nichtzahlung: Abbuchen,
  Stand abfragen, Ruecknahme, Gutschein einloesen/verschenken/sperren. Das ist
  Geld der Kunden. (Standort-, Geo- und Filial-Pruefung gelten weiter.)
- Aufladen und Ausstellen zusaetzlich mit `TarifPruefung.pruefeTestphase`.
- Schalter aus: Endpunkte zum Anlegen/Aufladen/Ausstellen antworten 404.

## Daten

Neuer `CardType.BALANCE`, `Card.createBalance(shop, name, description)`,
`Card.isBalance()`. Schwelle 1, Praemientext leer (wie MEMBER). Hoechstens eine
aktive Guthabenkarte je Laden.

**Der Stand liegt NICHT auf `CustomerCard`.** CustomerCard hat weder `@Version`
noch `@DynamicUpdate`; jeder Nachtjob, der eine frueher geladene Karte
speichert, schriebe den alten Stand zurueck. Deshalb:

- `guthaben_konten` (`GuthabenKonto`): `customer_card_id` (PK), `shop_id`,
  `stand_cents` bigint, `gueltig_bis` date, `nachricht` (300), `nachricht_von`
  (40), `zahl_code` und `seiten_code` (je 43, unique), `@Version`. Nur
  `GuthabenService` und `GuthabenErsatz` schreiben.
- `guthaben_buchungen` (`GuthabenBuchung`): `id`, `customer_card_id`,
  `card_id`, `shop_id`, `customer_id`, `art` (AUFLADUNG, ABBUCHUNG, STORNO,
  GUTSCHEIN), `delta_cents`, `stand_danach_cents`, `staff_label` (nie das
  Token), `geraet` (Kennung des Geräts, für die Tagesgrenze), `ort_id`,
  `gutschein_id`, `storno_von_id`, `storniert_am`,
  `created_at`, `idempotenz_key` mit Unique (`shop_id`, `idempotenz_key`).
  Nie aendern ausser `storniert_am` und Anonymisieren.
- `gutscheine` (`Gutschein`): `id`, `shop_id`, `card_id`, `betrag_cents`,
  `status` (OFFEN, VERSCHENKT, EINGELOEST, GESPERRT, STORNIERT), `kassen_hash`,
  `geschenk_hash`, `verwaltungs_hash` (je SHA-256 hex, unique, nullable),
  `kassen_code_bis`, `von_name` (40), `nachricht` (300), `gueltig_bis`,
  `staff_label`, `geraet`, `ort_id`, `customer_card_id`, `created_at`, `verschenkt_am`,
  `eingeloest_am`, `gesperrt_am`, `storniert_am`, `storniert_von`,
  `idempotenz_key` (unique je Laden), `wiederhol_hash` (SHA-256, nullable),
  `wiederhol_versuch` (nullable), `@Version`.
- `guthaben_ersetzungen` (`GuthabenErsetzung`): `id`, `shop_id`, `alte_karte`
  (unique), `neue_karte`, `idempotenz_key` (unique je Laden), `created_at`.
  Protokoll von "Karte ersetzen", ohne Codes.
- `guthaben_ereignisse` (`GuthabenEreignis`): was kein Geld bewegt, der Inhaber
  aber sehen soll. `id`, `shop_id`, `art` (NEUER_CODE, KARTENLINK, KARTE_ERSETZT,
  GRENZE_GERAET, GRENZE_LADEN, GERAETE_ABGEMELDET), `staff_label`, `ort_id`, `gutschein_id`,
  `customer_card_id`, Beträge vorher und nachher, `anzahl`, `created_at`. Ohne
  Codes und ohne Text des Kunden.
- `shops.guthaben_tagesgrenze_cents` (null = 500 Euro),
  `shops.guthaben_ladengrenze_cents` (null = 1500 Euro),
  `shops.guthaben_grenz_mail_am`, `shops.guthaben_mail_bis`,
  `shops.token_version` (null = 0), `staff_tokens.zaehl_nummer` und
  `staff_tokens.grenz_mail_am`. Die drei Mail-Spalten werden nur gezielt
  geschrieben, nie beim Speichern der ganzen Zeile.

`status` und `art` sind einfacher Text ohne CHECK-Regel (Converter statt
`@Enumerated`): Hibernate legt sonst eine Werteliste an, die `ddl-auto: update`
nie erweitert. An `cards.type` gibt es sie schon, dort entfernt
`KartenTypSpalte` beim Start eine veraltete. Auf Postgres wartet sie dafuer
hoechstens 3 Sekunden auf die Tabelle (`lock_timeout`), sonst versucht sie es
im Hintergrund bis zu fuenfmal wieder (nach 30 s, 1, 2, 5 und 10 Minuten).

Invariante: `stand_cents` = Summe `delta_cents` der Buchungen einer Karte, nie
negativ. Nur Ganzzahlen in Cent, nirgends double.

Tokens: 32 Byte `SecureRandom`, base64url, in der DB nur der Hash. Nie loggen.

## Zahlcode und Seitencode

`CustomerCard.id`, Kunden-ID und Karten-ID stehen in Webhooks, Listen, Logs, als
Seriennummer bei Apple und in der Objekt-ID bei Google. Sie sind bei der
Guthabenkarte deshalb kein Ausweis. Je Konto gibt es zwei eigene Codes aus
`SecureRandom`, voneinander unabhängig:

- **Zahlcode**: Inhalt des QR-Codes, `SG:<code>`. Seit 17.12.2026 16 Byte
  (128 Bit) als Base32 in Grossbuchstaben ohne `=`, 26 Zeichen aus `A-Z2-7`
  (`ZahlCode`): mit `SG:` alles im Alphanumerik-Zeichensatz des QR-Codes, der
  Code wird kleiner und liest sich im Wallet so leicht wie die Stempelkarte
  (ZXing, `ZahlCodeTest`: Stufe L 3 -> 2, M 4 -> 2, Q 4 -> 2, H 6 -> 3).
  Vorher 32 Byte base64url, 43 Zeichen: diese Codes behalten alle bisherigen
  Karten, sie gelten weiter; neu gibt es nur neue Karten und "Karte ersetzen".
  Gelesen wird der neue Code ohne Ruecksicht auf Gross- und Kleinschreibung
  (manche Scanner liefern klein), der alte Zeichen fuer Zeichen.
  Er steht nur im Barcode der
  Apple- und der Google-Karte. Bezahlt, aufgeladen und zurückgenommen wird nur
  mit ihm. `SK:<Kundenkarte>` und `{"cid","cardId"}` geben bei Guthabenkarten 400
  ohne Namen und Stand. Alle anderen Scan-Wege (Stempel, Punkte, 10er-Karte,
  Kiosk, Filial-Korrektur) lehnen `SG:` mit 400 ab.
- **Seitencode**: die Kartenadresse `/g/karte/<code>`. Nur über ihn gibt es
  Seite, Stand, Live-Stand und die Karten für Apple und Google. Alle Adressen
  mit Kunden- und Karten-ID antworten bei einer Guthabenkarte wie bei einer
  Karte, die es nie gab. Der Seitencode steht in der Antwort beim Einlösen, im
  Kartenlink, in der Antwort auf "Karte ersetzen" und als Link auf der
  Wallet-Karte, sonst nirgends.

Beide Codes stehen im Klartext in `guthaben_konten`, anders als die Gutschein-
Tokens: die Wallet-Karte wird nach jeder Buchung neu gebaut und braucht beide,
der Kartenlink den Seitencode. `QrPayload.maskiert` macht aus jedem `SG:...` in
Logs und `toString` ein `SG:***`, auch ohne `SG:`: alte Codes ab 43 Zeichen
base64url am Stueck, neue ab 26 Buchstaben und Ziffern am Stueck. `GuthabenCodesTest` sucht beide Codes in Logs,
Webhooks, Exporten und allen lesenden Adressen.

Falsche Zahlcodes: nach 20 in 10 Minuten nimmt der Server von diesem Gerät keinen
QR-Code einer Guthabenkarte mehr an (429), andere Geräte arbeiten weiter.
Beschädigte Codes (falsche Länge) zählen nicht.

## Karte ersetzen

Verloren, gestohlen oder als Bild im Umlauf: der Inhaber gibt im Dashboard eine
neue Karte aus. Nicht im Support-Zugang, nicht am Scanner.

- Neue Codes allein reichen nicht: Apple und Google kennen die Karte unter ihrer
  Kundenkarten-ID und holten sich den neuen QR-Code aufs alte Handy. Das Konto
  zieht deshalb auf eine **neue Kundenkarten-ID** mit neuem Apple-Schlüssel um.
  Die alte wird entwertet wie eine gelöschte Karte (`WalletEntwertung`): Apple
  bekommt eine ungültige Karte, das Google-Objekt wird geleert.
- Steht im Verlauf (`KARTE_ERSETZT`): Zeit, Stand in dem Moment und "Dashboard",
  dazu in der Tagesmail. Filial-Logins kommen nicht an `/api/shop`, auslösen kann
  es also nur das Login des Inhabers.
- Alte Vorgangs-Schlüssel eines Geräts buchen nach dem Ersetzen nicht doppelt und
  liefern weder die neue Adresse noch die neue Karten-ID.
- Stand, Gültigkeit, Nachricht, Buchungen und der Gutschein ziehen mit um.
  Kunden-ID und Karten-ID bleiben.
- Alter QR-Code, alte Adresse und alte Wallet-Karte sind sofort tot, offene
  Seiten werden getrennt. Auch die Wiederholung einer verlorenen Einlöse-Antwort
  führt nicht zur neuen Adresse.
- Unter der Sperre von Laden und Konto: wer im selben Moment abbucht, kommt
  vorher dran oder findet die Karte nicht mehr.
- Gleicher `idempotencyKey`: dieselbe neue Karte. Karte schon ersetzt: 409.

## Tagesgrenze des Ladens (seit 18.12.2026)

Die feste Grenze (500 Euro je Gerät, 1500 Euro je Laden, Mails) wurde am
17.12.2026 entfernt (Backend `484ad33`, Schutz über den Standort). Seit 18.12.
legt der Laden selbst eine Tagesgrenze fest (Entscheidung des Inhabers, keine
Warn-Mail), `GuthabenTagesgrenze`:

- Spalte `shops.guthaben_tagesgrenze_laden_cents`, null = keine Grenze (so
  stehen alle Läden bis zur ersten Einstellung). Bewusst nicht die alten
  Spalten `guthaben_tagesgrenze_cents`/`guthaben_ladengrenze_cents`: dort
  stehen noch Werte von vor dem 17.12. Geschrieben nur per Update-Abfrage
  (`ShopRepository.guthabenTagesgrenzeSetzen`), damit ein früher geladener
  Laden sie beim Speichern nicht zurückschreibt.
- Gezählt je Laden (Shop, also alle Geräte und Filialen) und Kalendertag in
  Berlin: Aufladungen und verkaufte Gutscheine, jeweils ohne Storniertes.
  Einlösen zählt nicht noch einmal, Abbuchen nie. Zurückgenommenes gibt frei,
  aber nur, solange das Geld wirklich weg ist (Aufladung noch auf der Karte,
  Gutschein noch OFFEN).
- Geprüft in der Transaktion des Verkaufs unter der Sperre des Ladens, die
  Aufladen und Ausstellen ohnehin halten; dieselbe Sperre hält das Ändern.
  Geprüft nach Vorgangs-Schlüssel, Schalter und Monatsgrenze: eine
  Wiederholung mit demselben Schlüssel zeigt das alte Ergebnis.
- Darüber: 409 `{error, code: "TAGESGRENZE_LADEN", restCents, grenzeCents}`.
  Nicht 403 (meldet das Dashboard ab); derselbe code wie früher, ältere
  Scanner übersetzen ihn noch.
- Einstellen nur der Inhaber: `PUT /api/shop/guthaben/ladengrenze {cents}`,
  `cents` ganze Cent 100 bis 10000000 oder null = keine Grenze; das Feld ist
  Pflicht, sonst 400. Support-Zugang 409. Jede Änderung steht im Verlauf
  (`GRENZE_LADEN`, vorher/nachher, null = keine).
- Übersicht additiv `ladenTagesgrenzeCents` (null = keine) und
  `heuteVerkauftCents`. Die alten Felder `tagesgrenzeCents`,
  `tagesgrenzeLadenCents` kommen nicht zurück: Dashboards von vor dem 17.12.
  zeigten sonst ihren alten Abschnitt mit Grenze je Gerät.
- `PUT /api/shop/guthaben/tagesgrenze` (alt, je Gerät) bleibt 410
  `TAGESGRENZE_ENTFALLEN`.

## Auffälliges

Rücknahmen, neue Gutschein-Codes, gezeigte Kartenlinks, ersetzte Karten und "alle
Geräte abgemeldet", je Gerät
(`GuthabenAuffaellig`).

- In der Übersicht heute und die sechs Tage davor, dazu ein Kennzeichen an
  Buchung und Gutschein.
- Mail an den Inhaber um 7:10 Uhr für gestern, nur wenn es etwas gab: Gerät,
  Anzahl, Summe, keine Kundendaten. Nur an Läden, die Guthaben nutzen
  (`GuthabenNutzung`: freigeschaltet, oder noch Konten oder offene Gutscheine),
  ebenso die Mail "Grenze erhöht". Abmelden kann jeder Laden; der Verlauf hält es
  bei allen fest. Erst vormerken, dann senden: zwei Läufe
  ergeben eine Mail. Nimmt der Mailserver sie nicht an oder ist das
  Tageskontingent leer, kommt es am nächsten Morgen mit, höchstens sieben Tage
  zurück. Ein Versuch am Tag.

## Alle Geräte abmelden

`POST /api/shop/team/abmelden`: jedes Gerät des Ladens, auch Filialen und Tablets,
bekommt einen neuen Schlüssel, der alte gilt sofort nicht mehr. Name, Rolle,
Filiale und Tagesgrenze bleiben. Filial-Logins bleiben angemeldet und sehen die
neuen Schlüssel ihrer Filiale: wer sie aussperren will, sperrt das Login.

## Buchen (GuthabenService)

Reihenfolge in jeder Buchung: Karte und Laden pruefen, dann
`sperrePerId`-Muster (Zeile des Kontos `for update`), Idempotenz-Key pruefen,
Grenzen pruefen, Buchung und Konto in einer Transaktion schreiben. Wallet-Push
erst nach dem Commit, ein Push-Fehler bricht nie eine Buchung.

- `idempotencyKey` (UUID vom Client) ist Pflicht bei Aufladen, Abbuchen,
  Ausstellen, Storno. Gleicher Key mit gleicher Aktion, Karte und Betrag: das
  alte Ergebnis noch einmal, keine zweite Buchung. Gleicher Key mit anderen
  Werten: 409. Auch der echte Wettlauf zweier gleicher Anfragen muss so enden.
  Wurde die Buchung oder der Gutschein zu diesem Key inzwischen storniert:
  ebenfalls 409, denn "gebucht" stimmt dann nicht mehr.
- Abbuchen: Betrag 1 Cent bis Stand. Zu wenig: 400 mit "Nur noch 13,50 EUR
  Guthaben", nichts gebucht, kein Teilabzug.
- Storno: nur die **letzte** nicht stornierte Buchung der Karte (AUFLADUNG
  oder ABBUCHUNG), hoechstens 24 Stunden alt. Aufladung nur, wenn der Stand
  reicht. Nicht fuer AUSHILFE. Eine stornierte Aufladung zaehlt nicht mehr in
  die Monatsgrenze. Eine stornierte Abbuchung darf immer zurueck, auch ueber
  Grenzen. GUTSCHEIN wird nicht storniert.
- Rolle KIOSK darf nichts davon (wie `PointsController`). AUSHILFE sieht den
  Stand und bucht ab, sonst nichts: kein Aufladen, Verkauf, neuer Code, Storno
  oder Kartenlink (403 mit "Dieser Zugang darf nur stempeln und Guthaben
  abbuchen. Alles andere braucht einen Mitarbeiter-Zugang."; die Stempel-Wege
  behalten "darf nur stempeln").
- `/api/scan`, NFC, Kiosk, API v1 und Reset lehnen BALANCE mit 400 ab:
  "Das ist eine Guthabenkarte. Bitte Scanner oder App neu laden." Alte
  Laden-Apps duerfen nie stempeln.
- Abbuchen zaehlt als Besuch (`lastVisitAt`, ScanLog mit 0 Stempeln).

## Gutschein: Zustaende

```
OFFEN --fuer mich--> EINGELOEST
OFFEN --verschenken--> VERSCHENKT --einloesen--> EINGELOEST
OFFEN | VERSCHENKT --sperren--> GESPERRT
OFFEN --stornieren--> STORNIERT
```

- **GET veraendert nie etwas.** WhatsApp und Browser laden Links vorab. Jeder
  Wechsel ist ein POST unter Zeilensperre; von zwei gleichzeitigen gewinnt
  genau einer, der andere sieht "schon verwendet".
- Kassen-Code gilt 24 Stunden. Das Personal kann einen neuen Code holen, der alte
  ist dann tot: nur solange OFFEN, nie verschenkt, nur am Geraet, das den
  Gutschein verkauft hat (Zaehlnummer, bleibt bei neuem Schluessel gleich), bis
  30 Minuten nach dem Verkauf und nicht als AUSHILFE. Sonst 409 `NUR_INHABER`,
  danach nur der Inhaber im Dashboard. Ein wiederholter
  Ausstellen-Aufruf mit gleichem Idempotenz-Key erzeugt keinen zweiten Gutschein,
  sondern einen neuen Code fuer denselben, unter denselben Bedingungen.
- "Verschenken" verbraucht den Kassen-Code und erzeugt Geschenk-Token und
  Verwaltungs-Token. Der Kaeufer landet auf der Verwaltungsseite: Link teilen,
  Link kopieren, Stand sehen, sperren. Da nur Hashes gespeichert sind, steht
  der Geschenk-Link nur in der Antwort; die Seite merkt ihn in `localStorage`.
  Verloren: "Neuen Link erstellen" auf der Verwaltungsseite, der alte stirbt.
- "Sperren" durch den Kaeufer heisst: der Link ist tot, das **Geld bleibt**.
  Er kann danach auf derselben Seite einen neuen Link erstellen (zurueck nach
  VERSCHENKT) oder den Gutschein selbst nehmen ("Fuer mich").
- Nur der Inhaber im Dashboard (nicht der Support-Zugang) kann einen
  verschenkten oder gesperrten Gutschein neu ausstellen: neuer Kassen-Code,
  Status OFFEN, alle alten Tokens tot. So geht bezahltes Geld nie verloren, und
  kein Mitarbeiter holt sich ein Geschenk, das schon jemandem gehoert. Jeder neue
  Code steht im Verlauf; `verschenkt_am` und `gesperrt_am` bleiben stehen, was
  gerade gilt, sagt nur `status`.
- **Stornieren** fuer versehentliche Verkaeufe, nur aus OFFEN, unter derselben
  Zeilensperre. Alle Hashes werden geleert: der alte Code ist danach ein
  unbekannter Link (404), die Kundenseiten brauchen keinen neuen Zustand. Der
  Betrag zaehlt nicht mehr als offen und blockiert das Loeschen nicht. Am
  Scanner bis 24 Stunden nach dem Verkauf und nicht fuer AUSHILFE, der Inhaber
  im Dashboard ohne Zeitgrenze. Geht bei ausgeschaltetem Schalter. Zweimal
  stornieren liefert zweimal dasselbe. STORNIERT ist das Ende: kein neuer Code.
- Einloesen legt immer einen eigenen Kunden ohne Mail an
  (`Customer.createOhneMail`), die Kundenkarte, das Konto und die Buchung
  GUTSCHEIN, alles in einer Transaktion. Ohne Ruecksicht auf
  `anmeldungOhneMail` des Ladens. Kein Willkommensgeschenk, kein Kunde wirbt
  Kunde, keine Werbe-Einwilligung. `nachricht` und `von_name` wandern ins Konto.
- Nach dem Einloesen Weiterleitung auf die Kartenseite
  `/g/karte/{seitenCode}`. Die Seite merkt sich die Adresse im Browser:
  oeffnet derselbe Browser den verbrauchten Link noch einmal, geht es zur Karte.
  Alle anderen sehen nur "Dieses Geschenk wurde schon abgeholt".
- **Antwort verloren** (Funkloch, Abbruch nach 25 Sekunden): der Gutschein ist
  verbraucht, aber niemand kennt die Adresse der Karte. Dagegen der
  Wiederhol-Schluessel: der Browser erzeugt vor dem Senden 32 Byte Zufall, legt
  sie zuerst in `localStorage` ab und schickt sie im Rumpf mit, nie in einer
  Adresse und nie im Log. Gespeichert wird nur `wiederhol_hash` = SHA-256 aus
  Vorgang und Schluessel, verglichen in konstanter Zeit.
  - Gleicher Schluessel, gleicher Gutschein, gleicher Vorgang: "Fuer mich",
    "Doch selbst nehmen" und Einloesen liefern dieselbe Kartenadresse und
    schreiben nichts. "Verschenken" stellt neue Links aus, die alten sind tot;
    Name, Nachricht und Zeitpunkt bleiben die der ersten Anfrage. Nur solange
    das Geschenk nicht abgeholt und der Gutschein nicht abgelaufen ist.
  - `versuch` zaehlt je Schluessel hoch. Beim Verschenken verliert ein aelterer
    Versuch gegen einen neueren (410): eine abgebrochene Anfrage kann den Server
    erst nach ihrer Wiederholung erreichen und darf dann nicht die Links toeten,
    die der Kunde schon verschickt hat.
  - Gueltig 24 Stunden ab dem ersten Mal, eine Wiederholung verlaengert nicht.
    Jeder weitere Wechsel (sperren, neuer Link, neuer Code, Storno, Abholen)
    macht ihn ungueltig. Ohne, mit falschem oder unlesbarem Schluessel: 410 wie
    sonst.
  - Die Seite fragt nach unklarem Ausgang einmal von selbst nach, danach ueber
    einen Knopf. Wird ein verbrauchter Link neu geladen und ist noch ein
    Schluessel offen, holt ihr Skript das Ergebnis per POST ab. Ist der
    Gutschein beim Neuladen noch OFFEN, kam nichts an: der Kunde waehlt neu.
  - Nach dem Erfolg loescht die Seite den Schluessel, den Geschenk-Link, sobald
    sie sieht, dass das Geschenk abgeholt ist.
- Karte verloren, bevor sie im Wallet war: Personal (nicht AUSHILFE) kann zu
  einer Guthabenkarte den Link der Kartenseite als QR zeigen. Dafuer braucht es
  den Zahlcode aus dem Scan, und es steht mit Geraet im Verlauf.
- Guthabenkarten lassen sich nicht ueber die oeffentliche Anmeldeseite holen:
  `/karte-neu/{cardId}` zeigt "Diese Karte bekommst du an der Kasse", alle
  Register-Wege und `getOrCreateCustomerCard` lehnen ab.

## Name beim Verkauf (Nachtrag 17.12.2026)

Der Verkaeufer fragt den Kunden nach seinem Namen und traegt ihn im Scanner
ein, beim Geschenk den Namen, den der Kunde nennt (meist der des
Beschenkten). Pflicht, 1-40 Zeichen nach dem Kuerzen, dieselbe Bereinigung
wie beim Namen zum Geschenk (`GeschenkText.kundenName`: Unsichtbares raus,
ein Buchstabe oder eine Ziffer, kein "Stampit").

- Gespeichert in `gutscheine.kunden_name` (nullable: Altbestand). Beim
  Einloesen wird er der Name des neuen Kunden (ohne Mail) und steht damit auf
  der Karte: Apple vorne neben "Gueltig bis" der Vorname, hinten der ganze
  Name; Google `accountName`; Dashboard und Exporte wie bei jedem Namen.
  Danach, und nach einem Storno, steht er am Gutschein nicht mehr.
- Gilt bei "Fuer mich" und beim Einloesen des Geschenks. Nimmt der Kaeufer
  ein Geschenk ueber die Verwaltungsseite doch selbst, bekommt die Karte
  keinen Namen: der eingetragene war fuer jemand anderen gedacht.
- Der Name des Schenkenden (`vonName`) ist etwas anderes und bleibt, wo er
  war: hinten bei der Nachricht.
- Gutscheine ohne Namen (vor diesem Nachtrag verkauft) bleiben einloesbar,
  die Karte hat dann keinen Namen wie bisher.
- Kunden ohne Mail zeigen ihren Namen jetzt an, ausser dem alten Platzhalter
  "Kunde 12345" (`Customer.anzeigeName`).

## Seiten fuer Kunden (Backend-HTML, de/en/ar/tr, RTL)

Farben, Logo und Name vom Laden. Handy zuerst, schoen, ruhig animiert,
`prefers-reduced-motion` beachten, Kontrast ueber die vorhandenen Helfer.
Alles Nutzereigene escapen (Name und Nachricht sind Fremdtext: XSS). Antworten
mit `Cache-Control: no-store`, `Referrer-Policy: no-referrer`,
`X-Robots-Tag: noindex`. Vorschau-Tags ohne Betrag, Name und Nachricht.

**Name und Nachricht** liest eine andere Person auf einer Seite mit dem Logo
des Ladens. Sie duerfen nicht amtlich wirken (`GeschenkText`):
- Steuerzeichen, unsichtbare Zeichen, Richtungs-Umschalter, Tag-Zeichen und
  Zeichen eines einzelnen Geraets (Apple-Logo) fallen weg. ZWJ und ZWNJ bleiben
  nur, wo sie etwas bewirken: zwischen Emojis und in Schriften, die sie
  brauchen (Arabisch, Persisch, Hindi und andere).
- Hoechstens eine Leerzeile am Stueck, hoechstens vier Kombinationszeichen
  uebereinander. Halbe Emojis (einsame Surrogate): 400.
- Ein Name braucht einen Buchstaben oder eine Ziffer und darf nicht "Stampit"
  enthalten, auch nicht getrennt geschrieben oder mit gleich aussehenden
  Zeichen: 400 mit `code: NAME`, die Seite erklaert es in ihrer Sprache.
- Vor jeder Nachricht steht "Persoenliche Nachricht von {Name}", ohne Namen
  "Persoenliche Nachricht": Vorschau, Geschenk-, Verwaltungs- und Kartenseite,
  Apple und Google Wallet.

**Geschenk-Link im Browser** (`localStorage` oder hinter `#g=`): angenommen wird
nur, was genau mit der Kundenadresse des Servers beginnt (`basis` im Datenblock,
aus `KundenLink.basis`), dann `/geschenk/` und 43 Zeichen. Alles andere wird
weder gezeigt noch geteilt und aus dem Speicher geloescht.

1. `GET /g/{kassenToken}` - Auswahl. Betrag gross, zwei Knoepfe:
   **Fuer mich** und **Verschenken**. Direkt darunter, gut sichtbar, der
   Sicherheitsblock (Wunsch des Inhabers):
   - "Dieser QR-Code geht nur einmal. Danach ist er fuer alle anderen wertlos."
   - "Der Geschenk-Link geht auch nur einmal. Schick ihn nur an die Person,
     die das Geschenk bekommen soll."
   - "Falsche Person? Du kannst den Link sperren, solange das Geschenk nicht
     abgeholt wurde. Dein Geld bleibt erhalten."
   - "Pass auf deine Karte auf wie auf Bargeld: Wer ihren QR-Code zeigt, kann
     damit bezahlen."
   Dazu klein: "Guthaben bei {Laden}, gueltig bis {Datum}. Anbieter des
   Guthabens ist {Laden}, nicht Stampit."
   "Verschenken" klappt Name (40) und Nachricht (300, mit Zaehler) auf, samt
   Vorschau, wie es beim Beschenkten aussieht.
2. `GET /g/verwalten/{verwaltungsToken}` - Link teilen (Web Share, sonst
   WhatsApp-Link und Kopieren), Stand, sperren, neuer Link, doch selbst nehmen.
3. `GET /geschenk/{geschenkToken}` - Geschenk zum Antippen, es geht auf:
   Nachricht, Name, Betrag, Laden, Knopf **"Pack mich in dein Wallet"**.
   Hinweis "Diese Karte ist wie Bargeld" und Gueltigkeit.
4. `GET /g/karte/{seitenCode}` - Kartenseite fuer BALANCE: Stand gross, gueltig
   bis, die letzten Buchungen, Nachricht, Wallet-Knoepfe, Status. Dazu
   `/stand` (JSON), `/live` (SSE, Ereignis `balance`), `/apple` (pkpass) und
   `/google` (Weiterleitung zu Google). Unbekannter oder ersetzter Code: 404.
   Je Adresse (IP) 300 Aufrufe in 10 Minuten, `/stand` und `/live` zusammen
   3000. Loesch-Seite warnt mit dem Betrag.

POSTs (JSON, offen, je IP gedrosselt wie `DIREKT_DROSSEL`):
`POST /g/{kassenToken}/fuer-mich {language}` -> `{url}`;
`POST /g/{kassenToken}/verschenken {vonName, nachricht, language}` ->
`{geschenkUrl, verwaltungsUrl}`;
`POST /g/verwalten/{t}/sperren`; `POST /g/verwalten/{t}/neuer-link` ->
`{geschenkUrl}`; `POST /g/verwalten/{t}/fuer-mich` -> `{url}`;
`POST /geschenk/{t}/einloesen {language}` -> `{url}`.
Die drei mit `{url}` und `verschenken` nehmen dazu freiwillig
`wiederholung: {schluessel, versuch}` (siehe "Antwort verloren").
Unbekannter Token 404, verbraucht/gesperrt/abgelaufen 410 mit `code`
(`VERWENDET`, `GESPERRT`, `ABGELAUFEN`).

## API fuer Laden und Scanner

Alle Betraege in Cent. `X-Staff-Token` wie `/api/points`, optional `lat`, `lon`.
`amountCents` und `guthabenCents` nur als ganze JSON-Zahl: `19.99`, `1e3` oder
`"1250"` geben 400, nichts wird gebucht (`GanzeCents`, nur an diesen Feldern).
Nachsehen (`stand`, `info`) fragt nicht nach dem Ort, wie `/api/scan/state`.

`qrPayload` ist immer `SG:<Zahlcode>`.

- `POST /api/guthaben/stand {qrPayload}` -> `GuthabenAntwort`
- `POST /api/guthaben/aufladen {qrPayload, amountCents, idempotencyKey}`
- `POST /api/guthaben/abbuchen {qrPayload, amountCents, idempotencyKey}`
- `POST /api/guthaben/storno {qrPayload, bookingId, idempotencyKey}`
- `GuthabenAntwort {customerCardId, customerName, cardId, cardName,
  standCents, gueltigBis, abgelaufen, aufladbarCents, darfAufladen, hinweis,
  letzteBuchung{id, art, deltaCents, createdAt, stornierbar}, tagesRestCents}`
- `POST /api/guthaben/kartenlink {qrPayload}` -> `{url}` (nicht AUSHILFE)
- `POST /api/guthaben/verlauf {qrPayload}` -> die letzten 10 Buchungen der Karte,
  fuer AUSHILFE nur die letzte (gleiche Form, ein Eintrag)
- `POST /api/guthaben/vorgang {idempotencyKey}` -> was aus diesem Vorgang wurde;
  AUSHILFE nur fuer Vorgaenge des eigenen Geraets; fremde: `{gebucht: null,
  code: FREMDES_GERAET}` = keine Auskunft (nie false, sonst sendet der Scanner nach).
- `GET /api/guthaben/info` -> `{aktiv, cardId, cardName, minCents, maxCents,
  tagesRestCents, rechte{abbuchen, aufladen, verkaufen, zuruecknehmen, neuerCode,
  kartenlink}}`. `tagesRestCents` = was dieses Geraet heute noch verkaufen darf,
  der kleinere Rest aus Geraet und Laden. `rechte` haengt nur an der Rolle.
  `aktiv` ist auch false, solange Aufladen und Ausstellen 402 gaeben
  (Testphase vorbei, Nichtzahlung, Loeschantrag); `darfAufladen` nutzt dieselbe
  Regel (`GuthabenSchalter.darfVerkaufen`)
- `POST /api/guthaben/gutscheine {amountCents, name, idempotencyKey}` ->
  `{id, url, betragCents, codeBis}`. `name` ist Pflicht (siehe "Name beim
  Verkauf"), sonst 400 mit `code` `NAME_FEHLT`, `NAME_ZU_LANG` oder
  `NAME_UNGUELTIG`. Gleicher `idempotencyKey` mit anderem Namen: 409 wie bei
  anderem Betrag (verglichen wird der bereinigte Name).
- `GET /api/guthaben/gutscheine/{id}` -> `{id, status}` (Scanner fragt alle
  2 s; ab Status ungleich OFFEN verschwindet der QR-Code vom Bildschirm)
- `POST /api/guthaben/gutscheine/{id}/neuer-code` -> wie Ausstellen, sonst 409
  `NUR_INHABER`
- `POST /api/guthaben/gutscheine/{id}/storno` -> `{id, status, betragCents}`
  (nicht AUSHILFE, 24 Stunden). Schon abgeholt: 409 mit `code` = Status
  (`VERSCHENKT`, `GESPERRT`, `EINGELOEST`)
- `POST /api/scan/state` lehnt Guthabenkarten mit 400 ab. Der Scanner erkennt
  `SG:` selbst und ruft direkt `/api/guthaben/stand`.
- Tagesgrenze des Ladens erreicht (Aufladen, Ausstellen): 409 `{error, code:
  "TAGESGRENZE_LADEN", restCents, grenzeCents}`. Zu viele falsche Codes: 429.

Laden (JWT, `/api/shop`):
- `POST /api/shop/cards/balance {name, description, Farben, logoUrl,
  heroImageUrl}` -> `CardResponse` mit `type: BALANCE`
- `GET /api/shop/guthaben/uebersicht` -> `{aktiv, offenCents, karten,
  aufgeladenMonatCents, abgebuchtMonatCents, gutscheineOffenCents,
  gutscheineOffen, verkauftMonatCents, ladenTagesgrenzeCents (null = keine),
  heuteVerkauftCents, auffaelligAb, auffaellig[{geraet, ruecknahmen,
  ruecknahmenCents, neueCodes, neueCodesCents, kartenlinks,
  ersetzteKarten, ersetzteKartenCents, abmeldungen}]}`. Nicht abgeholte
  Gutscheine zaehlen zum offenen Geld. `verkauftMonatCents` = Aufladungen plus in diesem Monat
  (Europe/Berlin) verkaufte Gutscheine, beides ohne Storniertes; das Einloesen
  zaehlt nicht noch einmal. `aufgeladenMonatCents` sind nur die Aufladungen.
- `GET /api/shop/guthaben/buchungen?seite=0` (50 je Seite, neueste zuerst).
  `auffaellig`: RUECKNAHME oder NEUER_CODE (dann `neuerCodeVon`), sonst leer
- `GET /api/shop/guthaben/gutscheine?seite=0` (ohne Nachricht: die ist privat).
  `neuausstellungen[{am, von, statusVorher, verschenktAm, gesperrtAm}]` und
  `auffaellig`
- `GET /api/shop/guthaben/verlauf?seite=0` -> `guthaben_ereignisse`, neueste zuerst
- `POST /api/shop/guthaben/gutscheine/{id}/neuer-code`
- `POST /api/shop/guthaben/gutscheine/{id}/storno` -> wie am Scanner, ohne
  Zeitgrenze
- `PUT /api/shop/guthaben/ladengrenze {cents}` -> Uebersicht (seit 18.12.2026,
  siehe "Tagesgrenze des Ladens"). `PUT /api/shop/guthaben/tagesgrenze` (bis
  17.12. je Geraet und Laden): immer 410 `TAGESGRENZE_ENTFALLEN`
- `POST /api/shop/team/abmelden` -> `{abgemeldet}`
- `POST /api/shop/guthaben/karten/{customerCardId}/ersetzen {idempotencyKey}` ->
  `{url, customerCardId, standCents}`. `url` nur als QR-Code zeigen. Schon
  ersetzt: 409, unbekannt oder fremd: 404
- Der Support-Zugang des Betreibers darf unter `/api/shop/guthaben` nur lesen:
  409 bei jeder schreibenden Adresse (409 statt 403: auf 403 meldet
  das Frontend ab). Gesperrte Wege tragen `@NichtImSupport`, geprüft in
  `SupportSperre`; `SupportSchreibwegeTest` kennt jede schreibende Adresse unter
  `/api/shop` und wird bei einer neuen ohne Eintrag rot. Dazu im Support-Zugang (für
  den Inhaber unverändert):
  - `GET /api/shop/team`, `GET /api/shop/staff-tokens` und die Antwort auf
    `PUT /api/shop/team/{token}`: `token` leer, `tokenVerborgen` true.
    `POST /api/shop/team` und `POST /api/shop/staff-token`: 409.
  - Filial-Logins anlegen und Passwort setzen, Webhook ändern, entfernen und
    testen, API-Schlüssel anlegen: 409. Der Webhook-Stand zeigt nur den Rechner
    der Adresse, Sperren und Löschen von Logins und Schlüsseln bleibt offen.
  - Kundenliste: bei der Guthabenkarte `customerCardId` und `customerId` null,
    `idVerborgen` true. Hat der Kunde noch andere Karten, fehlt auch dort die
    `customerId` (sie gilt für alle seine Karten); die `customerCardId` der
    anderen Karte bleibt.
  - Buchungen, Gutscheine und Verlauf: `customerCardId` null, `idVerborgen` true.
  - `POST /api/shop/team/abmelden`: 409.
- `/api/admin/debug/dupes` zeigt dieselben Kennungen ebenfalls nicht (null).
- Die Seite einer Guthabenkarte setzt kein NFC-Cookie: es gibt dort keinen
  NFC-Weg.
- Kundenliste (`Kunde`): additiv `standCents`.
- `CardResponse`, `GET /api/shop/me`: additiv `guthabenAktiv`
  (= beide Schalter an).

Admin: `POST /api/admin/shops/{id}/guthaben {aktiv}`; `GET /shops` additiv
`guthabenAktiv` und `guthabenOffenCents`.
`DELETE /api/admin/customers/{id}?guthabenCents=`: hat der Kunde noch Guthaben,
409 `GUTHABEN_OFFEN` mit `offenCents`, bis genau dieser Betrag bestaetigt ist.

## Logins und Geheimnisse

- Laden-Login und Support-Login tragen die Versionszahl `ver`
  (`shops.token_version`), wie der Filial-Login. Ein neues Passwort zaehlt sie
  hoch, alle bisherigen Logins des Ladens sind damit abgemeldet. Tokens ohne
  Angabe gelten als Version 0, deshalb meldet der Deploy niemanden ab.
- Im Profil `prod` startet der Server nicht, wenn `JWT_SECRET` oder
  `ADMIN_SECRET` leer ist oder auf dem Wert aus application.yml steht
  (`GeheimnisPruefung`). Die Meldung nennt nur den Namen der Variable.

## Loeschen und Export

- Daten-Export des Ladens enthaelt Konten, Buchungen, Gutscheine und Verlauf
  (ohne Hashes und Tokens, ohne Nachricht).
- Der Verlauf zieht beim Ersetzen der Karte mit um, vergisst die Karte, wenn der
  Kunde geloescht wird, und geht mit dem Laden weg.
- Laden loeschen: Dialog und alle automatischen Loeschdienste pruefen auf
  offenes Guthaben (Konten und nicht abgeholte Gutscheine). Automatisch wird
  ein Laden mit offenem Guthaben **nie** geloescht (Log und Admin-Hinweis). Von
  Hand nur mit ausdruecklicher Bestaetigung des Betrags.
- Loescht der Inhaber sein Konto bei offenem Guthaben, nennen die Mail an ihn
  und der Hinweis an den Betreiber kein festes Datum, sondern: fruehestens am
  {Datum} und erst, wenn kein Guthaben mehr offen ist, dazu den offenen Betrag
  und dass Abbuchen am Scanner weitergeht. Ohne Guthaben bleibt die Mail, wie
  sie war.
- Codes stehen nicht im Export.
- Loescht der Admin einen Kunden mit Guthaben: nur mit genau bestaetigtem Betrag,
  unter der Sperre der Konten.
- Kunde loescht seine Daten selbst: erlaubt, vorher Warnung mit Betrag. Konto
  geht mit, Buchungen bleiben anonymisiert (wie `PointsBooking`).
- Karte archivieren/loeschen durch den Laden: bei offenem Guthaben ablehnen.

## Wallet

- Apple: StoreCard. Kopf-Key bleibt bei jedem Update gleich (bestehende
  Konvention, sonst keine Mitteilung), Hauptfeld Stand als Text in der Sprache
  des Kunden ("13,50 EUR" mit Euro-Zeichen), changeMessage "Neuer Stand: %@".
  Felder: gueltig bis, Laden. Rueckseite: Nachricht samt Name, "Anbieter des
  Guthabens ist {Laden}", Gueltigkeit.
- Google: Stand als Hauptwert, Nebenwert gueltig bis, Nachricht als Textmodul,
  Meldungen fuer Aufladen und Abbuchen.
- Wallet-Vorschau kennt den Typ.

## Ueberall sonst, wo nach Kartenart verzweigt wird

Wie MEMBER/PACKAGE: kein Willkommensgeschenk, kein Kunde-wirbt-Kunde, kein
Praemien- oder Fast-voll-Text, Stempel-Statistik unberuehrt. `switch` ueber
`CardType` und alle `isMember() || isPackage()`-Stellen einzeln durchgehen.
Webhooks: `balance.topup`, `balance.debited`, `balance.reversed`,
`balance.card_replaced` (`customerId`, `cardId`, `previousCustomerCardId`,
`customerCardId`), `voucher.created`, `voucher.redeemed`, `voucher.cancelled`,
`voucher.reissued` (`voucherId`, `cardId`, `amountCents`, `previousStatus`,
`staff`, `locationId`). Alle ohne Tokens und Codes, ohne Nachricht.

## Frontend

- Scanner: Guthabenkarte gescannt -> Stand gross, "Abbuchen" mit Betragsfeld
  (Komma und Punkt, deutsche und arabische Ziffern), "Aufladen" 10/20/50/freier
  Betrag, Storno der letzten Buchung, "Bitte auch in deiner Kasse buchen".
  Eigener Knopf "Gutschein verkaufen" (nur wenn `info.aktiv`): Betrag und
  Pflichtfeld "Name des Kunden" -> QR gross -> verschwindet, sobald abgeholt. Idempotenz-Key je Vorgang **einmal**
  erzeugen und bei Wiederholung nach Netzfehler behalten.
- Karten: Typ Guthabenkarte nur bei `guthabenAktiv`. Kunden: Stand statt
  Stempel. Dashboard: offenes Guthaben. Eigener Bereich mit Buchungen und
  Gutscheinen. Admin: Schalter je Laden und offenes Guthaben.
- Aelteres Backend (404, fehlende Felder) bedeutet: nichts davon zeigen.
- Texte de/en/ar vollstaendig.

## Vor dem Einschalten (nicht Teil des Baus)

- Satz fuer die AGB: "Stampit fuehrt fuer den Laden nur den Stand von Guthaben.
  Aussteller und Schuldner des Guthabens ist allein der Laden. Stampit ist kein
  Kassensystem; Kassenfuehrung, Belege und Steuern sind Sache des Ladens."
  Die AGB **nicht** in diesem Zweig aendern: eine neue Fassung loest die
  Zustimmungs-Abfrage bei allen Laeden aus.
- Handy-Test, dann `GUTHABEN_AKTIV=true` nur mit Ja des Inhabers.
