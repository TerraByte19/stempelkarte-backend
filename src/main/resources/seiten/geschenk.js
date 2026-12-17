const seite = document.documentElement
$('auf').addEventListener('click', () => {
  if (!seite.classList.contains('zu')) return
  // Beim Umschalten der Sprache oder Neuladen liegt das Geschenk offen da (siehe Kopf der Seite).
  try { sessionStorage.setItem(MERK + '-offen', '1') } catch (e) {}
  const fertig = () => {
    seite.classList.remove('geht-auf')
    seite.classList.add('offen')
    $('anfang').focus({ preventScroll: true })
    // Erst wenn das Papier weg ist: die kleine Feier zum Anlass (feier.js).
    feiere()
  }
  window.scrollTo(0, 0)
  seite.classList.add('geht-auf')
  seite.classList.remove('zu')
  if (window.matchMedia && matchMedia('(prefers-reduced-motion: reduce)').matches) { fertig(); return }
  try { if (navigator.vibrate) navigator.vibrate(12) } catch (e) {}
  setTimeout(fertig, 1500)
})
$('einloesen').addEventListener('click', async e => {
  const j = await sende(e.currentTarget, 'einloesen', { language: D.sprache }, true)
  if (j) zurKarte(j)
})
