// Verbrauchter Link, aber dieses Handy war es selbst: weiter zur Karte oder zur Verwaltung.
if (D.weiter) {
  const m = gemerkt()
  if (istKarte(m.karte)) location.replace(m.karte)
  else if (istVerwaltung(m.verwalten)) location.replace(mitSprache(m.verwalten))
  else holeNach($('inhalt'))
}
if ($('neu-laden')) $('neu-laden').addEventListener('click', () => location.reload())
