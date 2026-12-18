# Selbst-Scan

Stand 2026-12-17. Entwurf, noch nichts gebaut.

## Ziel

Im Laden zeigt ein Bildschirm (Scan-Display) einen wechselnden QR-Code. Der Kunde
scannt ihn mit der Handy-Kamera und bekommt den Stempel, ohne Personal.

Das ist der NFC-Weg (`NfcController`) mit einem wechselnden Code statt eines festen
Links. Ein abfotografierter Code ist nach spätestens 2 Minuten wertlos.

## Ablauf

1. Der Inhaber legt im Team-Bereich einen Zugang mit der neuen Rolle `ANZEIGE` an
   (bei Ketten mit Filiale).
2. Das Gerät meldet sich damit im Browser an, wählt eine Stempelkarte und zeigt
   nur noch den QR-Code. Die Auswahl merkt sich das Gerät.
3. Der Kunde scannt. Die Kamera öffnet `<Kundenadresse>/s/<code>`.
4. Der Server prüft Code, Cookie und Regeln, stempelt und zeigt eine
   Ergebnisseite (wie beim NFC-Tippen). Die Wallet bekommt den Push.

Schritt 2 läuft zuerst als Webseite. Später kommt derselbe Bildschirm in die
Laden-App (eigener Schritt, braucht ein neues Apple-Review).

## Code

- Inhalt: Kennung des Zugangs, Karten-ID, Zeitfenster, HMAC-SHA256.
- Kurzes Format (Standard, damit der QR klein und grob bleibt): 29 Zeichen Base32
  aus Karten-ID (4 Byte), Anfang der Zugangs-Kennung (4 Byte) und HMAC (10 Byte)
  über beides plus Zeitfenster. Das Fenster steht nicht im Code, der Server prüft
  das aktuelle und das vorige. Die ganze Adresse steht in Großbuchstaben
  (`HTTPS://KARTE.STAMPIT-APP.DE/S/<code>`, 60 Zeichen) → QR-Alphanumerik-Modus,
  Version 3 (29×29 Module) statt Version 8 (49×49). `/S/` und `/s/` gehen beide,
  der Code ist unabhängig von Groß/Klein. Passt der Anfang auf zwei Displays
  desselben Ladens, gilt der Code nicht. Karten-IDs außerhalb `CARD-XXXXXXXX`
  bekommen weiter das lange Format; das lange Format wird weiter angenommen.
- Schlüssel: `SELBST_SCAN_SECRET`, falls gesetzt, sonst aus `NFC_COOKIE_SECRET`
  abgeleitet (eigener Präfix). Das Kunden-Cookie bleibt bei `NFC_COOKIE_SECRET`.
  Ohne `NFC_COOKIE_SECRET` ist der Selbst-Scan aus, wie NFC. Wird
  `SELBST_SCAN_SECRET` neu gesetzt, gelten offene Display-Codes nicht mehr
  (Display holt in unter einer Minute einen neuen). Der Schlüssel verlässt den
  Server nie.
- Zeitfenster 60 Sekunden. Gültig sind das aktuelle und das vorige Fenster, also
  mindestens 60 und höchstens 120 Sekunden.
- Ein Code gilt für beliebig viele Kunden. Gegen Doppelstempel schützt die Sperrzeit.
- Wird der Zugang gelöscht, gelten auch seine Codes sofort nicht mehr.
- Die Gültigkeit prüft nur der Server.

## Regeln beim Stempeln

Wie beim Tablet (`KioskService`), in einer Transaktion mit Zeilensperre:

- nur Stempelkarten
- Willkommensgeschenk offen oder Karte voll: kein Stempel, Hinweis ans Personal
- Sperrzeit nach jedem Stempel (`Shop.kioskSperreStunden`, Standard 2 h), nicht
  die kurze NFC-Abklingzeit

Dazu die Prüfungen des NFC-Wegs: Laden und Karte aktiv, Testphase, Standort-Pflicht
des Ladens, bei Ketten Kartengeltung und eingeschaltete Filiale. Die Filiale kommt
aus dem Zugang.

Im Protokoll steht `Scan-Display: <Name des Zugangs>`.

## Kunde nicht erkannt

Ohne gültiges Kunden-Cookie (noch keine Karte, anderer Browser, privater Tab) gibt
es keinen Stempel, sondern dieselbe Seite wie beim NFC-Tippen: "Karte anlegen" oder
bei Läden mit Karte ohne Anmeldung der Hinweis auf die Wallet. Der Text sagt, dass
es im normalen Tab geöffnet werden muss. Nach dem Anlegen scannt der Kunde erneut.

Anmeldung: deutlicher Hinweis "bitte im normalen Tab". Private Tabs lassen sich
nicht zuverlässig erkennen, deshalb keine Sperre. Ein dort angelegtes Konto kann in
derselben Sitzung stempeln, mit normaler Sperrzeit.

## Rolle ANZEIGE

Das Gerät steht offen im Laden. Es darf nur Codes und die Liste der Stempelkarten
abrufen.

Wichtig: Die Controller fragen heute `istKiosk()` und `istAushilfe()` ab, alles
andere gilt als Mitarbeiter. Eine neue Rolle hätte damit alle Rechte. Deshalb
sperrt der `StaffTokenFilter` `ANZEIGE` zentral für alles außer den Anzeige-Pfaden
(Erlaubnisliste). Die Anmeldung am Inhaber-Handy nimmt den Zugang nicht an, wie
bei `KIOSK`.

## Schnittstellen

- `GET /api/anzeige/karten` (nur `ANZEIGE`): Stempelkarten des Ladens.
- `GET /api/anzeige/code?cardId=` (nur `ANZEIGE`): URL und Sekunden bis zum
  nächsten Fenster.
- `GET /s/{code}` (öffentlich): HTML-Ergebnisseite, Sprache wie beim NFC-Tippen.

Abgelaufener oder gefälschter Code: Seite "Bitte nochmal scannen".

## Fehlerfälle

- Display ohne Netz: nach Ablauf keinen alten Code zeigen, sondern "keine Verbindung".
- Seite neu geladen oder aus dem Verlauf geöffnet: Sperrzeit oder Code abgelaufen.

## Bekanntes Restrisiko

Wer im Laden den Link weiterschickt, ermöglicht anderen innerhalb von höchstens
2 Minuten einen Stempel von außerhalb, höchstens einen je Sperrzeit. Akzeptiert.
Kein Standort-Check am Kundenhandy, kein Einmal-Code.

## Tests

Backend: Code gültig/abgelaufen/gefälscht/Zugang gelöscht, jede Ablehnungsregel,
zwei gleichzeitige Aufrufe geben einen Stempel, `ANZEIGE` wird auf allen anderen
Staff-Pfaden abgewiesen.

Am Ende gründlich am echten Gerät: iPhone und Android, Kamera-App, normaler und
privater Tab, abgelaufener Code, langsames Netz, Ablauf "Karte anlegen".
