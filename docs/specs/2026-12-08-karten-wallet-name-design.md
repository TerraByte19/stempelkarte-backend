# Eigener Name neben dem Logo im Apple-Pass (je Karte)

Stand: 2026-12-08. Status: gebaut auf Zweig `karten-name` (Backend und Frontend), nicht gepusht.

## Ziel

Im Apple-Pass steht neben dem Logo bisher immer der Ladenname („BackBaron").
Eine Kette hat je Filiale eine eigene Karte mit eigenem Logo und will dort
auch einen eigenen Namen zeigen, z. B. „BackBaron Wittenau". Leer = Ladenname
wie bisher, für bestehende Karten ändert sich nichts.

## Entscheidungen

- **Feld:** `Card.walletName`, Spalte `wallet_name`, nullable, höchstens 20
  Zeichen (Review: 30 war neben Logo und Kopffeld zu lang; „BackBaron
  Wittenau" hat 18). Format-Zeichen (`\p{Cf}`, z. B. Null-Breiten-Leerzeichen)
  fallen ersatzlos weg, Steuer- und Trennzeichen (`\p{Cc}`, `\p{Z}`, auch
  geschütztes Leerzeichen) werden zu einem Leerzeichen, mehrere zu einem,
  dann `strip()`. Leer = null, ein Name aus lauter NBSP/ZWSP wird also wieder
  zum Ladennamen.
  Zu lang = 400 mit „Der Name auf dem iPhone darf höchstens 20 Zeichen haben".
- **Wirksamer Name:** `Card#walletNameOderLaden()` = eigener Name, sonst
  `shop.getName()`. Er steht in `logoText` (ApplePassService) und im
  Logo-Bild mit eigener Namensfarbe (`generateLogoMitName`), außerdem im
  Text-Logo, das gezeichnet wird, wenn kein Logo-Bild geladen werden kann.
  Die Namensfarb-Logik bleibt sonst gleich: mit eigener Farbe kein logoText.
- **Schrift für den gezeichneten Namen:** mitgeliefert,
  `src/main/resources/fonts/DejaVuSans-Bold.ttf` (Lizenz daneben), geladen
  mit `Font.createFont`, sonst Rückfall auf SansSerif. Grund: SansSerif ist
  lokal Arial, auf Render (eclipse-temurin, Linux) DejaVu Sans, deutlich
  breiter. Der erste Fix war deshalb nur unter Windows grün. DejaVu, weil
  Render sie vermutlich schon nutzt: Läden mit Namensfarbe sehen aus wie
  bisher. Gilt auch für das Text-Logo ohne Logo-Bild (vorher „Arial“).
- **Text-Logo** (kein Logo-Bild, keine Namensfarbe): Schrift h/2 wie bisher,
  wenn der Name passt; sonst kleiner bis 0,22 h, erst darunter „…". Vorher
  wurde nur nach Zeichenzahl gekürzt und breite Namen liefen rechts aus dem
  Bild.
- **Langer Name im Logo-Bild:** Was mit der alten Aufteilung passt (eine
  Zeile, Logo bis 45 % der Breite, Schrift 0,36 h bis 0,26 h), bleibt wie
  bisher. Sonst zwei Zeilen, geteilt am Leerzeichen mit der kürzesten
  längeren Zeile, Schrift 0,30 h bis 0,22 h, das Logo gibt nur bei Bedarf
  Breite ab (bis 15 %). Danach eine Zeile bis 0,18 h (Logo mindestens
  30 %). Passt auch das nicht, wird genau wie bisher gekürzt (Logo 45 %,
  Schrift 0,26 h, „…"): das Aussehen ändert sich nur, wenn der Name dann
  ganz passt. Mit
  dieser Schrift passen „BackBaron Wittenau", „Café Mokka Kreuzberg",
  „Döner König Neukölln", „Bäckerei Mustermann1", „Pizzeria Da Giovanni"
  in allen drei Größen neben quadratischem und 3:1-Logo ungekürzt.
- **organizationName bleibt der Ladenname.** Er steht nicht auf der Karte
  (Sperrbildschirm/Mitteilungen nutzen ihn), weniger Risiko.
- **Google bleibt unverändert.** Dort steht der Kartenname schon als
  programName unter dem Ladennamen.
- **Kein Cache-Problem:** Die Pass-Vorlage (Logo-PNG) liegt je Kundenkarte
  (`pass-templates/<cc-id>.pass`), der Pass-Cache je Kundenkarte mit
  `updatedAt` und 20 s TTL. Zwei Karten eines Ladens teilen sich kein Logo.
- **API:** `PUT /api/shop/cards/{id}/design` nimmt `walletName` an
  (null = unverändert, damit ein älteres Panel nichts löscht; "" = zurück zum
  Ladennamen). Geprüft wird vor jeder anderen Änderung. `walletName` steht in
  der Antwort, in `GET /cards/{id}/design` und in der Kartenliste
  (`GET /api/shop/cards`, "" wenn leer).
- **Auffrischen bestehender iPhones** (`KartenPaesseAuffrischer`), nur wenn
  sich der Wert wirklich ändert, direkt nach dem `save` und vor dem
  Google-Aufruf:
  1. Sofort im Request: `updatedAt` ALLER Kundenkarten der Karte in einer
     UPDATE-Zeile anheben (`passStillAuffrischenFuerKarte`). Geht der Server
     vor dem Push neu an, bringt der nächste Abgleich (spätestens der nächste
     Stempel-Push) den Namen trotzdem mit.
  2. Push verzögert: 10 Minuten nach der letzten Änderung dieser Karte. Eine
     weitere Änderung ersetzt den wartenden Lauf, es gibt keinen zweiten. Im
     Lauf bekommt eine Kundenkarte keinen Push, wenn sie heute schon 2 hatte
     (`WalletDiagnose#pushesHeute`, nur im Speicher). Gedrosselt: 10 Pushes,
     dann 5 s Pause.
  Die übrigen Design-Änderungen pushen weiterhin nicht (wie bisher: Apple
  holt sie beim nächsten Pass-Abruf).
- **Panel:** Feld „Name auf dem iPhone" im Karten-Editor (alle Kartentypen),
  Platzhalter = Ladenname, maxLength 20, Hinweis „Leer = Ladenname". Geht mit
  dem Design-Speichern raus. Die Apple-Vorschau zeigt den wirksamen Namen.
  Ein 400 mit Meldung vom Server wird angezeigt statt des allgemeinen Fehlers.
  Beim Anlegen einer Karte gibt es das Feld nicht (erst danach im Editor).
