# Eigener Name neben dem Logo im Apple-Pass (je Karte)

Stand: 2026-12-08. Status: gebaut auf Zweig `karten-name` (Backend und Frontend), nicht gepusht.

## Ziel

Im Apple-Pass steht neben dem Logo bisher immer der Ladenname („BackBaron").
Eine Kette hat je Filiale eine eigene Karte mit eigenem Logo und will dort
auch einen eigenen Namen zeigen, z. B. „BackBaron Wittenau". Leer = Ladenname
wie bisher, für bestehende Karten ändert sich nichts.

## Entscheidungen

- **Feld:** `Card.walletName`, Spalte `wallet_name`, nullable, höchstens 30
  Zeichen. Steuerzeichen werden zu Leerzeichen, außen getrimmt, leer = null.
  Zu lang = 400 mit „Der Name auf dem iPhone darf höchstens 30 Zeichen haben".
- **Wirksamer Name:** `Card#walletNameOderLaden()` = eigener Name, sonst
  `shop.getName()`. Er steht in `logoText` (ApplePassService) und im
  Logo-Bild mit eigener Namensfarbe (`generateLogoMitName`), außerdem im
  Text-Logo, das gezeichnet wird, wenn kein Logo-Bild geladen werden kann.
  Die Namensfarb-Logik bleibt sonst gleich: mit eigener Farbe kein logoText.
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
- **Auffrischen bestehender iPhones:** Nur wenn sich der Wert wirklich
  ändert (jeder Push zählt gegen Apples Tageslimit), nach dem Speichern.
  Neuer Dienst `KartenPaesseAuffrischer`: Kundenkarten dieser Karte mit
  registriertem iPhone (`AppleDeviceRepository#findSerialsFuerKarte`), je
  Karte `passStillAuffrischen` (nur updatedAt, als UPDATE-Zeile) und
  stiller Push. Im eigenen Hintergrund-Thread, 10 Karten, dann 5 s Pause,
  damit die Pass-Abrufe nicht alle auf einmal kommen. Die übrigen
  Design-Änderungen pushen weiterhin nicht (wie bisher: Apple holt sie beim
  nächsten Pass-Abruf).
- **Panel:** Feld „Name auf dem iPhone" im Karten-Editor (alle Kartentypen),
  Platzhalter = Ladenname, maxLength 30, Hinweis „Leer = Ladenname". Geht mit
  dem Design-Speichern raus. Die Apple-Vorschau zeigt den wirksamen Namen.
  Beim Anlegen einer Karte gibt es das Feld nicht (erst danach im Editor).
