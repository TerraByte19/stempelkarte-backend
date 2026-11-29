# Ein Tarif und Testmonat (2026-11-28)

Baustein 1 von 5 aus „Stampit mehr automatisieren“. Die anderen Bausteine
(Selbst-Anmeldung mit Assistent, KI-Karte, Mahnen und Sperren, KI-Hilfe)
bekommen eigene Specs.

## Ziel

Heute stellt der Admin jeden Laden von Hand auf Basic, Pro oder Kette, und
Basic hat gesperrte Funktionen. Das fällt weg: Es gibt einen Tarif mit allem,
der Preis ergibt sich aus der Zahl der Kundenkarten und Filialen. Die
Testphase dauert einen Monat und endet mit einer Schonfrist statt sofort mit
der Sperre.

Ersetzt die Spec `2026-11-04-tarife-design.md`, soweit sie Basic/Pro/Kette
und die Kundengrenze betrifft.

## Entscheidungen (User, 2026-11-28)

- Ein Tarif, alle Funktionen für jeden Laden.
- Preis je Monat, zzgl. MwSt.:
  - ein Standort, bis 200 Kundenkarten: 29 €
  - ein Standort, ab 201 Kundenkarten: 49 €
  - mit Filialen: 49 € für den ersten Standort (egal wie viele Karten),
    29 € je weitere Filiale
  - ab 3 Filialen: kein Preis, „Schreib uns“
- Gezählt werden alle Kundenkarten des Ladens, nicht Kunden und nicht nur
  aktive Karten.
- Über 200 Karten steigt der Preis von selbst ab dem nächsten Monatsersten.
  Der Laden bekommt vorher eine Mail. Gesperrt wird nichts.
- Bestandsläden bekommen alle Funktionen. Ihr Preis bleibt, bis der Admin ihn
  ändert (Feld „fester Preis“).
- Testphase 30 Tage, alles offen. Danach 7 Tage Schonfrist, dann Sperre von
  Scanner und Nachrichten wie bisher.
- Nicht in diesem Baustein: Abbuchen, Mahnen bei zahlenden Läden, Filialen
  selbst dazubuchen. Filialen schaltet weiter der Admin über `maxOrte` frei.

## Preisrechnung

Neue Klasse `service.Preis` (reine Rechnung, ohne Datenbank):

```
monatsPreis(festerPreisCent, kette, weitereFilialen, hoeherAb, heute)
```

| Fall | Ergebnis |
|---|---|
| `festerPreisCent` gesetzt | dieser Betrag, Art `FEST` |
| Laden ist Kette (`Tarif.KETTE`) | kein Betrag, Art `ANFRAGE` |
| `weitereFilialen` >= 2 (also 3 Filialen oder mehr) | kein Betrag, Art `ANFRAGE` |
| `weitereFilialen` == 1 | 49 € + 29 € = 78 €, Art `FILIALEN` |
| keine Filiale, `hoeherAb` gesetzt und `heute` >= `hoeherAb` | 49 €, Art `GROSS` |
| sonst | 29 €, Art `KLEIN` |

- `weitereFilialen` = `Shop.getMaxOrte()` (freigeschaltete weitere Filialen,
  nicht die angelegten). Der Admin schaltet frei, was bezahlt wird.
- Beträge als Konstanten in Cent: `KLEIN_CENT = 2900`, `GROSS_CENT = 4900`,
  `FILIALE_CENT = 2900`, `KARTEN_GRENZE = 200`, `ANFRAGE_AB_FILIALEN = 3`.

### Sprung über 200 Karten

Neue Spalte `shops.preis_hoeher_ab` (Datum, nullable).

- Ein Läufer (`PreisStufenService`, einmal täglich, 9 bis 20 Uhr Berlin) zählt
  je Laden die Kundenkarten. Hat ein Laden mehr als 200 Karten, kein
  `preis_hoeher_ab`, keinen festen Preis und keine weitere Filiale, setzt er
  `preis_hoeher_ab` auf den Ersten des Folgemonats und schickt die Mail
  „Ab dem 01.MM. kostet Stampit 49 € im Monat“.
- Das Datum wird nur gesetzt, wenn der Mailserver die Mail angenommen hat.
  Sonst versucht es der nächste Lauf wieder.
- Läden in der Testphase bekommen das Datum auch, aber keine Mail. Der Preis
  steht dann schon in den Test-Mails und im Profil.
- **Kein automatisches Zurück.** Sinkt die Kartenzahl wieder unter 201, bleibt
  der höhere Preis. Der Admin kann das Datum leeren.
- Läden mit festem Preis oder Filialen bekommen weder Datum noch Mail.

### Kartenzahl

Neue Repository-Abfrage: Anzahl aller `CustomerCard`-Zeilen, deren Karte zum
Laden gehört. Karten mit offenem Willkommensgeschenk zählen mit. Gelöschte
Zeilen zählen nicht, weil es sie nicht mehr gibt.

## Tarif-Sperren fallen weg

- `Tarif.erlaubt(f)` gibt immer `true` zurück, `Tarif.kundenGrenze()` immer
  `null`. Das Enum und die Spalte `shops.tarif` bleiben stehen, damit alte
  Einträge lesbar sind. Gelöscht wird nichts.
- `TarifPruefung.pruefe(shop, f)` prüft nur noch die Testphase. Die Ausnahme
  `Gesperrt` (402, code `TARIF`) wird nicht mehr geworfen, die Klasse und der
  Handler bleiben, bis das neue Frontend live ist.
- Die Läufer (Auto-Nachrichten, Automationen, Geburtstag, geplante Kampagnen)
  überspringen keinen Laden mehr wegen des Tarifs. Einstellungen, die ein
  früherer Basic-Laden gespeichert hat, laufen damit wieder an. Stand heute
  steht kein Laden auf Basic; vor dem Deploy wird das in der Datenbank
  nachgezählt (nur lesen).
- Filialen: Die Tarif-Sperre für `POST /api/shop/me/orte` entfällt. Die Grenze
  `maxOrte` gilt weiter.
- **Kette bleibt ein Schalter.** `Tarif.KETTE` schaltet die Filial-Unterkonten
  frei (`FilialZugangService`, `OrteService.kette`, `JwtAuthFilter`) und wird
  nicht angefasst. `POST /api/admin/shops/{id}/tarif` bleibt deshalb; das
  Admin-Panel zeigt statt Basic/Pro/Kette nur noch „Einzelner Laden“ (PRO)
  oder „Kette“. BASIC wird weiter angenommen und verhält sich wie PRO.
- Der Läufer für den Sprung über 200 Karten lässt Ketten, Demo-Läden und
  gesperrte Läden aus.

## Testphase

- `Shop.TEST_TAGE` = 30. Gilt für neu angelegte Läden. Laufende Testphasen
  werden nicht verlängert.
- Neue Konstante `Shop.SCHONFRIST_TAGE` = 7.
- `TarifPruefung.testVorbei(shop, jetzt)` heißt jetzt: `testBis` plus
  Schonfrist ist vorbei. Erst dann greifen die Sperren (Scanner, Nachrichten),
  unverändert mit 402 und code `TEST_VORBEI`.
- Neu `TarifPruefung.inSchonfrist(shop, jetzt)`: `testBis` ist vorbei, die
  Schonfrist noch nicht.
- Folge für Läden, deren Test beim Deploy schon vorbei ist: Liegt das Ende
  weniger als 7 Tage zurück, sind sie bis zum Ende der Schonfrist wieder
  offen. Ältere bleiben gesperrt.
- Wer bezahlt hat (`AboService` leert `testBis`), ist wie bisher raus aus der
  Testphase.

### Mails an den Laden

`TestphaseErinnerungService` verschickt vier Mails statt zwei, weiter nur
9 bis 20 Uhr Berlin und nur auf Deutsch:

| Wann | Inhalt |
|---|---|
| 7 Tage vor `testBis` | Test endet in einer Woche, dein Preis danach: X € |
| 1 Tag vor `testBis` | Test endet morgen |
| ab `testBis` | Test vorbei, 7 Tage läuft alles weiter, dann Sperre |
| ab `testBis` + 7 Tage | Scanner und Nachrichten sind gesperrt, Karten bleiben |

- Preis X kommt aus `Preis.monatsPreis`. Bei Art `ANFRAGE` steht statt eines
  Betrags „Wir melden uns mit einem Angebot“.
- `Shop.testMailStufe` merkt sich weiter, was raus ist. Die Stufen werden so
  erweitert, dass ein Laden in einer laufenden Testphase keine Mail doppelt
  bekommt: Wer die alte „endet bald“-Mail schon hat, bekommt keine
  7-Tage-Mail mehr; wer die alte „vorbei“-Mail schon hat, bekommt nur noch
  die Sperr-Mail.
- Ist ein Laden beim Deploy schon weiter als ein Mail-Zeitpunkt, werden die
  verpassten Mails nicht nachgeholt, nur die aktuelle.

## Fester Preis

- Neue Spalte `shops.fester_preis_cent` (Integer, nullable).
- `POST /api/admin/shops/{id}/preis` mit `{"cent": 3900}` setzt, `{"cent": null}`
  leert. Erlaubt 0 bis 100000, sonst 400. `"hoeherAbLeeren": true` im selben
  Aufruf leert `preis_hoeher_ab`.
- Nach dem Deploy trägt der User die Preise der Bestandsläden von Hand ein
  (UmaHub, Utopia, doppio, Hafermilch, King of Cut und weitere zahlende).
  Ohne Eintrag gilt die Rechnung.

## Endpunkte

- `GET /api/shop/tarif` liefert zusätzlich:
  `{karten, kartenGrenze: 200, preisCent, preisArt, preisHoeherAb, weitereFilialen,
  inSchonfrist, schonfristBis}`.
  Die alten Felder bleiben für das alte Frontend: `tarif`, `kunden`,
  `kundenGrenze` = null, `grenzeErreicht` = false, `funktionen` alle `true`
  (außer `mails`, das weiter dem Admin-Schalter folgt), `testVorbei`.
- `GET /api/admin/shops` liefert je Laden zusätzlich `karten`, `preisCent`,
  `preisArt`, `festerPreisCent`, `preisHoeherAb`.
- `POST /api/admin/shops/{id}/preis` wie oben.

## Frontend

- `AbPro.jsx` und alle Schlösser fallen weg (`Nachrichten.jsx`, `Profil.jsx`,
  `Team.jsx`, `Dashboard.jsx`). `istTarifSperre` in `tarif.js` bleibt als
  Sicherheitsnetz.
- **Profil:** Block „Dein Preis“: Betrag, „143 von 200 Karten“ mit Balken,
  bei gesetztem Datum „ab 01.12. 49 €“, bei Filialen die Rechnung
  (49 € + 1 × 29 €), bei `ANFRAGE` „Schreib uns“ mit Link zum Kontakt.
  Bei `FEST` nur der Betrag.
- **Dashboard-Streifen:** Testphase zeigt „noch X Tage, danach Y € im Monat“.
  In der Schonfrist roter Streifen „Test vorbei. Noch X Tage, dann sind
  Scanner und Nachrichten gesperrt.“ Der Hinweis „200 Kunden erreicht“
  entfällt.
- **Admin:** Tarif-Auswahl raus. Je Laden Monatsbetrag und Kartenzahl, Feld
  „fester Preis“ unter Verwalten, Markierung „über 200“ solange das Datum in
  der Zukunft liegt. Testphase-Auswahl bleibt.
- **Texte** in `i18n.ausbau.js` in de/en/ar/tr. Nicht mehr gebrauchte
  Tarif-Texte werden entfernt.
- **Preisseite** (`Pricing.jsx`, unveröffentlichter Entwurf des Users): eine
  Karte statt drei, „29 € bis 200 Karten, danach 49 €“, Zeile „Weitere
  Filiale 29 €, erster Standort dann 49 €“, „ab 3 Filialen: schreib uns“,
  „1 Monat gratis, keine Kreditkarte“. Vergleichstabelle Basic/Pro entfällt,
  an ihre Stelle tritt die Liste aller Funktionen. Zeilen zu „Kunde wirbt
  Kunde“ (`lp_price_*_empfehlung`) fliegen raus. Jahresrabatt und „Laden
  wirbt Laden“ bleiben wie im Entwurf. Die Seite geht erst auf Ansage des
  Users live.
- Alle übrigen Stellen, die „14 Tage“ nennen (Landing, Branchenseiten,
  Verkaufsblatt-Texte im Frontend), werden auf „1 Monat“ geändert. Das
  gedruckte Verkaufsblatt unter `docs/verkauf` bekommt den neuen Text, das
  PDF wird neu erzeugt.

## Reihenfolge und Zweige

1. Die PayPal-Verlängerung liegt uncommitted auf `abo-verlaengerung`. Sie wird
   zuerst dort committet (Backend; im Frontend nur `Admin.jsx`,
   `lib/adminAbo.*` und die Abo-Zeilen der i18n-Dateien, die Preisseiten-Zeilen
   bleiben draußen).
2. Neuer Zweig `ein-tarif` von `abo-verlaengerung`, in beiden Repos.
3. Backend zuerst, dann Frontend, Tests am Ende.
4. Push nur auf Ansage. Nach dem Backend-Push Render-Deploy starten, dann
   Frontend.

## Tests

- `PreisTest`: jede Zeile der Preistabelle, Grenzen 200/201, Datum heute,
  gestern und morgen, fester Preis 0.
- `PreisStufenServiceTest`: Datum und Mail bei 201 Karten; nichts bei 200,
  bei festem Preis, bei Filiale, nachts; Mail abgelehnt = kein Datum; zweiter
  Lauf schickt nichts mehr; Testphase = Datum ohne Mail.
- `TarifPruefung`: Schonfrist (Tag 0, Tag 6, Tag 7), `darf` für alle
  Funktionen `true`, früherer Basic-Laden darf Kampagne anlegen.
- `TestphaseErinnerungService`: vier Mails in der richtigen Reihenfolge, keine
  doppelt, alte Stufen 1 und 2 aus laufenden Tests, Preis im Text.
- Admin-Endpunkt Preis: setzen, leeren, 400 bei Unsinn, ohne Admin-Recht 403.
- Bestehende Tarif-Tests werden umgeschrieben: Wo bisher 402 `TARIF` erwartet
  wurde, gilt jetzt Erfolg.
- Frontend: Build, `node --test src/i18n.test.js`, neuer Test für die
  Preis-Anzeige (Betrag, Balken, Anfrage).

## Offen für spätere Bausteine

- Filialen selbst dazubuchen (bis 2 Filialen in der App, ab 3 „Schreib uns“).
- Abbuchen per Stripe-Lastschrift, Mahnen, Sperre nach 14 Tagen ohne Zahlung.
- Wochen- oder Fehler-Meldungen an den Betreiber.
