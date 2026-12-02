# Zahlung per SEPA-Lastschrift über Stripe

Stand: 2026-12-01. Status: Backend gebaut auf Zweig `stripe-sepa` (Adham: „fang mit dem backend an“), Frontend und Testlauf in der Stripe-Sandbox stehen aus.

## Ziel

Ein Laden richtet am Ende des Testmonats einmal seine Zahlung ein. Danach bucht
Stripe jeden Monat (oder jedes Jahr, alle 2 Jahre) per SEPA-Lastschrift ab,
schreibt die Rechnung und schickt sie dem Laden. Stampit verlängert „bezahlt
bis" von selbst. Schlägt eine Abbuchung fehl, wird der Laden gemahnt und nach
einer Frist gesperrt. Adham muss dafür nichts von Hand tun.

## Entscheidungen von Adham (2026-12-01)

- IBAN erst am Ende des Testmonats, nicht bei der Anmeldung. „Keine Kreditkarte
  nötig" bleibt auf der Preisseite.
- Preise: 49 € im Monat, jährlich 44 € im Monat (528 €), 2 Jahre 42 € im Monat
  (1.008 €). Filialen: 49 € + 29 € je weitere Filiale, ab 3 Filialen Angebot.
- Bezahlt wird nur auf der Website, nie in der App-Store-App.
- Buchhaltungsprogramm: noch offen, wird später geklärt. Nicht Teil dieser Spec.

## Weitere Entscheidungen von Adham (2026-12-01, Rückfragen)

- **Filialpreis bei Jahr und 2 Jahren:** 26 € und 25 € je weitere Filiale im
  Monat (gleiche Abrundung wie beim Grundpreis).
- **Bestandsläden** (UMA Hub, UTOPIA COFFEE, doppio coffe, HAFERMILCH, KING OF
  CUT): bleiben wie bisher. Adham spricht selbst mit ihnen, dass sie umsteigen
  müssen. Für die Technik heißt das (Auslegung von Claude): Sie sehen den Knopf
  „Zahlung einrichten" wie alle, bekommen aber keine automatische Mail und
  keine Frist. Gesperrt wird ein Bestandsladen erst, wenn er die Zahlung
  eingerichtet hat und eine Abbuchung fehlschlägt.

## Offen

- **Mehrwertsteuer.** Die Preisseite sagt „zzgl. MwSt.", im Impressum steht
  keine USt-IdNr. (`rechtliches.js`: `ustId: null`). Adham ist Einzelunternehmer
  mit Gewerbeanmeldung vom Bezirksamt Mitte; ob er Kleinunternehmer ist, steht
  im Fragebogen zur steuerlichen Erfassung beim Finanzamt und ist nicht geklärt.
  Gebaut wird umschaltbar: Ist `STRIPE_TAX_RATE` gesetzt, kommen 19 % auf die
  Rechnung (49 € werden 58,31 €). Ist sie leer, steht keine MwSt. drauf; dann
  muss „zzgl. MwSt." von der Preisseite weg und der Hinweis nach § 19 UStG in
  die Rechnungsvorlage von Stripe. Vor dem Livegang muss das entschieden sein.
- **Steuernummer.** Ohne Steuernummer fürs Gewerbe keine gültigen Rechnungen.
  Ob Adham sie schon hat, ist nicht geklärt.

## Ablauf für den Laden

1. In der App unter „Dein Preis" wählt der Laden die Zahlweise (monatlich,
   jährlich, 2 Jahre) und klickt „Zahlung einrichten".
2. Er landet auf der Bezahlseite von Stripe, gibt Name und IBAN ein und stimmt
   dem SEPA-Mandat zu. Stampit sieht die IBAN nie.
3. Zurück in der App steht „Zahlung eingerichtet". Läuft der Testmonat noch,
   wird erst an dessen Ende abgebucht. Ist er schon vorbei, wird sofort
   abgebucht und eine Sperre sofort aufgehoben.
4. Über „Zahlung verwalten" kommt der Laden in das Kundenportal von Stripe:
   IBAN ändern, Rechnungen ansehen, kündigen (zum Ende des bezahlten Zeitraums).

Die vier Erinnerungs-Mails der Testphase bekommen einen Knopf „Zahlung
einrichten". Wer die Zahlung schon eingerichtet hat, bekommt sie nicht mehr.

## Was im Hintergrund passiert

Eine SEPA-Lastschrift ist erst nach mindestens 6 Werktagen sicher bezahlt. Der
Laden soll in dieser Zeit nicht warten müssen. Deshalb:

| Ereignis von Stripe | Was Stampit tut |
| --- | --- |
| `checkout.session.completed` | Kunde und Abo am Laden speichern, Sperre aufheben. Mail „Zahlung eingerichtet" an den Laden. Die Testphase endet erst mit der ersten Abbuchung; kündigt der Laden vorher, gilt wieder der normale Gratis-Monat. Erinnerungs-Mails gehen ab jetzt nicht mehr raus. |
| `invoice.paid` | „bezahlt bis" auf das Ende des bezahlten Zeitraums setzen, Zahlung in `shop_payments` buchen (Referenz = Rechnungsnummer von Stripe, Quelle `STRIPE`). Laufende Frist löschen. |
| `invoice.payment_failed` | Frist setzen: in 7 Tagen wird gesperrt. Mail an den Laden mit Link zum Kundenportal, Mail an Adham. |
| `charge.dispute.created` (Laden holt die Lastschrift zurück) | Wie fehlgeschlagen: Frist 7 Tage, Mail an den Laden und an Adham. „bezahlt bis" und die Buchung bleiben stehen (Buchungen werden nie geändert). Zahlt der Laden im nächsten Monat wieder, löscht das die Frist; Adham muss den Fall in Stripe selbst prüfen. |
| `customer.subscription.deleted` | Abo am Laden als beendet markieren. Gesperrt wird, wenn „bezahlt bis" vorbei ist. Mail an Adham. |
| `customer.subscription.updated` | Status und Zahlweise am Laden nachziehen. |

Stripe liefert Ereignisse nicht immer in der richtigen Reihenfolge und manchmal
doppelt. Deshalb holt der Server bei jedem Ereignis den aktuellen Stand des Abos
frisch von Stripe und merkt sich die Ereignis-ID, damit nichts doppelt gebucht
wird.

Rechnungen und die SEPA-Ankündigung vor jeder Abbuchung verschickt Stripe selbst.

## Sperre

Heute sperrt nur die abgelaufene Testphase (`TarifPruefung.testVorbei`). Ein
überschrittenes „bezahlt bis" sperrt nichts. Neu kommt ein Feld am Laden dazu:

- `zahlungGesperrtAb` (Zeitpunkt, leer = keine Frist).
- Gesetzt bei fehlgeschlagener oder zurückgeholter Abbuchung auf „jetzt + 7
  Tage", wenn noch keine Frist läuft. Bei beendetem Abo auf das Ende von
  „bezahlt bis"; ohne bezahlten Zeitraum ebenfalls 7 Tage. Läuft der
  Gratis-Monat noch, regelt er die Sperre.
- Gelöscht bei `invoice.paid` und bei neu eingerichteter Zahlung.
- Ausnahme (Sicherheitsprüfung 2026-12-01): Am Laden steht zusätzlich der
  Grund `zahlungSperrGrund` (`AUSFALL` = fehlgeschlagen oder zurückgeholt,
  `ENDE` = Abo beendet, leer = Altbestand, wie `ENDE`). Eine Sperre wegen
  `AUSFALL` fällt nicht mit einem neuen Abo, sondern erst mit `invoice.paid`
  über mehr als 0 €. Das Datum bleibt dabei stehen. Grund: Ein SEPA-Abo ist
  sofort `active`, das Geld kommt Tage später. Sonst könnte ein Laden mit
  geplatzter Lastschrift kündigen, neu abschließen und hätte jedes Mal neue
  Gratis-Tage. Admin (Testphase setzen, Verlängern) löscht Frist und Grund.
- `testVorbei` gilt künftig auch, wenn `zahlungGesperrtAb` erreicht ist. Die
  Sperre selbst (Scanner und Nachrichten aus, Prämien einlösen bleibt) ändert
  sich nicht. Der Text in der App nennt den Grund und zeigt den Knopf „Zahlung
  verwalten".

Läden ohne Stripe (Bestand, fester Preis, Ketten) sind davon nicht betroffen.

## Wer den Knopf bekommt

- Preisart `NORMAL` (ein Standort) und `FILIALEN` (2 Standorte): ja. Weitere
  Filialen sind eine zweite Rechnungszeile mit Anzahl.
- `ANFRAGE` (ab 3 Filialen, Ketten) und `FEST` (fester Preis vom Admin): nein.
  Dort steht wie bisher „Schreib uns", Adham rechnet von Hand ab.
- Ändert der Admin die Zahl der Filialen, passt der Server die Anzahl im Abo an.
  Stripe verrechnet den Unterschied anteilig auf der nächsten Rechnung.

## Technik

**Backend**

- Kein Stripe-SDK: ein schmaler eigener Zugang (`StripeApi`, `StripeHttpApi`) schickt Formulare an die
  Stripe-API und liest JSON. So bleibt die API-Version in unserer Hand (`STRIPE_API_VERSION`, Vorgabe
  `2024-06-20`) und die Tests laufen mit einer Attrappe. Felder, die Stripe in neueren Versionen
  verschoben hat, werden an beiden Stellen gelesen.
- Neue Felder an `Shop`: `stripeCustomerId`, `stripeSubscriptionId`,
  `stripeStatus`, `zahlweise` (`MONAT`, `JAHR`, `ZWEI_JAHRE`),
  `zahlungGesperrtAb`. Neue Tabelle `stripe_events` (Ereignis-ID, Zeitpunkt).
  `ddl-auto: update` legt beides an.
- `ZahlungService`: Bezahlseite anlegen, Kundenportal öffnen, Ereignisse annehmen (Signatur, Daten
  frisch von Stripe holen), Filialzahl nachziehen, Mails. `ZahlungBuchung`: schreibt den Stand in
  einer Transaktion mit Zeilensperre an den Laden.
- `AboService` bekommt eine Methode für Stripe-Zahlungen: „bezahlt bis" ist hier
  das Periodenende von Stripe, nicht der Monatsletzte. Die Regel „ganze
  Kalendermonate" bleibt für Handbuchungen. Die Referenz bleibt eindeutig, eine
  doppelt gemeldete Rechnung ändert nichts.
- Endpunkte:
  - `POST /api/shop/zahlung/checkout` mit `{ zahlweise }`, Antwort `{ url }`.
    Nur eingeloggter Laden. Preis und Anzahl bestimmt der Server, nie der
    Browser.
  - `POST /api/shop/zahlung/portal`, Antwort `{ url }`.
  - `GET /api/shop/zahlung/rechnungen` (2026-12-02): die letzten 24 Rechnungen
    des eingeloggten Ladens von Stripe (`/v1/invoices?customer=…&limit=24`),
    neueste zuerst, als `[{ nummer, datum, betragCent, waehrung, status,
    pdfUrl, ansehenUrl }]`. `datum` ist das Berliner Datum (`JJJJ-MM-TT`),
    `status` wie bei Stripe (`paid`, `open`, `uncollectible`, `void`),
    Entwürfe (`draft`) fallen weg. Ohne Stripe-Kunden oder ohne Schlüssel
    leere Liste, ebenso wenn Stripe den Kunden nicht kennt. Andere Fehler von
    Stripe: im Log, nach außen 502 mit verständlichem Satz.
  - `POST /api/stripe/webhook`: öffentlich, prüft die Signatur von Stripe am
    unveränderten Text der Anfrage. Ohne gültige Signatur 400.
- `TarifPruefung.Stand` bekommt: `zahlungMoeglich`, `zahlungStatus` (`OHNE`,
  `EINGERICHTET`, `FEHLGESCHLAGEN`, `BEENDET`), `zahlweise`, `naechsteAbbuchung`,
  `zahlungGesperrtAb`.
- Testphase und Stripe: Läuft die Testphase noch mehr als 2 Tage, startet das
  Abo mit `trial_end` = Ende der Testphase. Sonst startet es sofort.
- Render-Variablen: `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`, wahlweise `STRIPE_TAX_RATE`,
  `STRIPE_TEST_SHOPS`, `BETREIBER_MAIL`, `STRIPE_API_VERSION`. Fehlt der Schlüssel, ist alles aus:
  kein Knopf, die App läuft wie heute.
- Keine Preis-IDs: Die Beträge stehen im Code (`service.Preis`) und gehen bei jeder Bezahlseite als
  Preis mit. Bei Stripe gibt es nur zwei Produkte mit fester Kennung (`stampit_abo`,
  `stampit_filiale`), die der Server beim ersten Gebrauch selbst anlegt.
- **Schutz im Testbetrieb:** Mit einem Testschlüssel (`sk_test_`) bekommen nur die Läden aus
  `STRIPE_TEST_SHOPS` (Laden-IDs mit Komma) den Knopf. Sonst würde ein echter Laden seine IBAN in
  eine Testseite tippen. Mit dem Live-Schlüssel gilt die Liste nicht mehr.
- **Notausgang für Adham:** „+1 Monat verlängern" und das Setzen der Testphase im Admin-Panel
  löschen eine laufende Zahlungsfrist.

**Frontend**

- `PreisSection` („Dein Preis"): Auswahl der Zahlweise, Knopf „Zahlung
  einrichten", danach Status, nächste Abbuchung und „Zahlung verwalten".
- Rückkehr von Stripe (seit 2026-12-02) auf `/zahlung/fertig?ergebnis=ok`,
  `?ergebnis=abbruch` (Bezahlseite) und `?ergebnis=portal` (Kundenportal).
  Grund: Auf dem iPhone öffnet Stripe außerhalb der installierten App; das
  Fenster dort kennt den Login der App nicht, und `/dashboard` landete
  ausgeloggt auf der Anmeldung. Die Seite braucht keinen Login: Ist der Laden
  in diesem Fenster angemeldet, geht es weiter ins Profil (`/profil?zahlung=…`)
  mit kurzer Meldung über „Dein Preis“. Sonst steht dort nur „Zahlung
  eingerichtet / Abgebrochen / Fertig, du kannst dieses Fenster schließen“ und
  ein Knopf „Zur App“ (Anmeldung). Alte Adressen `/dashboard?zahlung=ok|abbruch`
  leiten auf die neue Seite um.
- Wird die App wieder sichtbar (`visibilitychange`, `focus`), lädt sie den
  Stand (`/api/shop/tarif`) neu, höchstens alle 5 Sekunden. So steht nach dem
  Schließen des Stripe-Fensters „Lastschrift eingerichtet“ ohne Neustart da.
- „Dein Preis“ zeigt unter der Zahlung die Rechnungen (Datum, Betrag, Status,
  Link „PDF“), sobald je eine Lastschrift lief (`zahlungStatus` nicht `OHNE`).
- Sperr-Hinweis und Schonfrist-Hinweis zeigen den passenden Knopf.
- Admin: je Laden Zahlungsstatus, Zahlweise und Link zum Kunden bei Stripe.
- Texte in Deutsch, Englisch, Arabisch, Türkisch.

**Tests**

- Jedes Ereignis aus der Tabelle oben, auch doppelt und in falscher Reihenfolge.
- Ungültige Signatur, fremder Laden, Laden mit `ANFRAGE` oder `FEST`.
- Sperre: Frist läuft, Frist vorbei, Zahlung kommt doch noch.
- Testphase noch offen, Testphase vorbei, Laden schon gesperrt.
- Am Ende ein Durchlauf im Stripe-Testmodus mit Test-IBAN: einrichten, bezahlt,
  fehlgeschlagen, zurückgeholt, gekündigt.

## Nicht in dieser Spec

- Anbindung an ein Buchhaltungsprogramm. Bis dahin: Export aus Stripe.
- Zahlung mit Karte, PayPal oder anderen Wegen.
- Selbstbedienung für Ketten und feste Preise.
- Die App-Store-App. Regel für später: dort kein Preis und kein Bezahlknopf.
- Selbst-Anmeldung mit Assistent (Baustein 2), eigene Spec.

## Was Adham vor dem Bau tun muss

1. Im Stripe-Dashboard prüfen, ob „SEPA-Lastschrift" aktiv ist. Stripe muss sie
   erst freigeben.
2. In Stripe die Rechnungsangaben eintragen: Name, Anschrift, Steuernummer.
3. Mehrwertsteuer und Steuernummer mit dem Finanzamt klären (siehe „Offen“).
4. Die Testschlüssel von Stripe bei Render eintragen, nicht in den Chat.
5. Gebühr je Lastschrift bei Stripe nachsehen. Claude hat sie nicht geprüft.

## Risiken

- Ein Laden kann eine SEPA-Lastschrift 8 Wochen lang ohne Grund zurückholen.
  Stripe berechnet dafür eine Gebühr. Der Laden hat bis dahin schon genutzt.
- Zwischen Einrichten und sicherer Zahlung liegen mindestens 6 Werktage, in
  denen der Laden freigeschaltet ist.
- Mit der Mehrwertsteuer-Frage steht und fällt der Endpreis auf der Rechnung.

## Prüfung durch zwei unabhängige Agenten (2026-12-01)

Ein Agent hat das Backend gelesen, einer das Frontend. Behoben:

- Zwei gleichzeitige Meldungen von Stripe konnten sich überschreiben. Jetzt: Laden sperren, dann
  frisch von Stripe holen, dann schreiben.
- Kündigung im Gratis-Monat sperrte sofort; Kündigung ohne bezahlten Zeitraum ebenfalls.
- „bezahlt bis" stand einen Tag zu spät (das Ende bei Stripe ist der Beginn des nächsten Zeitraums).
- Späte Rechnung eines alten Abos wurde nicht gebucht.
- Stripe-Kunde wurde ohne Sperre angelegt (zwei Klicks = zwei Kunden, veralteter Stand gespeichert).
- App bot „einrichten" an, obwohl das Backend ablehnte (Status `incomplete`).
- Gesperrter Laden ohne Knopf (fester Preis nach beendetem Abo): jetzt „Schreib uns".
- Knopf blieb nach Browser-Zurück von Stripe gesperrt.

Bewusst offen:

- Schließt ein Laden zwei Bezahlseiten ab (zwei Tabs), laufen bei Stripe zwei Abos. Das steht als
  Fehler im Log („ZWEITES ABO"), gekündigt wird nicht von selbst.
- Ist die erste Abbuchung weniger als 49 Stunden entfernt, bucht Stripe sofort ab (Vorgabe von
  Stripe: ein Gratis-Zeitraum muss mindestens 48 Stunden laufen).
- Das Kundenportal braucht eine gespeicherte Einstellung im Stripe-Dashboard, je Modus.
- Kommt der Laden mit abgelaufenem Login von Stripe zurück, sieht er die Bestätigung nicht.
  (Seit 2026-12-02 erledigt: `/zahlung/fertig` braucht keinen Login.)
