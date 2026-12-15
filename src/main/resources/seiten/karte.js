const ua = navigator.userAgent || ''
const ios = /iPad|iPhone|iPod/.test(ua), android = /Android/.test(ua)
if (ios && $('google-btn')) $('google-btn').hidden = true
if (android) $('apple-btn').hidden = true
if (!ios && !android) $('am-rechner').hidden = false
// Kein Element darf "neu" heissen: der Browser spraenge sonst dorthin.
if (location.hash === '#neu') {
  $('willkommen').hidden = false
  // Beim naechsten Laden ist die Karte nicht mehr neu.
  history.replaceState(null, '', location.pathname + location.search)
}

const ADRESSE = '/api/customer/' + PFAD.split('/').slice(2).join('/card/')
let gezeigt = D.standCents

// Nach einer Buchung neu zeichnen. Aufbau ueber die DOM-Schnittstelle, nie innerHTML.
function zeichne(d) {
  $('stand').textContent = d.standText
  if (d.standCents !== gezeigt) {
    gezeigt = d.standCents
    $('stand').classList.remove('frisch')
    void $('stand').offsetWidth
    $('stand').classList.add('frisch')
    $('ansage').textContent = T.neuerStand.replace('{0}', d.standText)
  }
  $('bis').textContent = d.bisText
  $('buchungen').replaceChildren(...d.buchungen.map(b => {
    const li = document.createElement('li')
    if (b.storniert) li.className = 'weg'
    const was = document.createElement('span')
    was.textContent = b.text
    const geld = document.createElement('bdi')
    geld.className = 'geld'
    geld.dir = 'ltr'
    geld.textContent = b.betrag
    const wann = document.createElement('span')
    wann.className = 'wann'
    const zeit = document.createElement('bdi')
    zeit.dir = 'ltr'
    zeit.textContent = b.wann
    wann.append(zeit)
    li.append(was, geld, wann)
    return li
  }))
  $('buchungen-teil').hidden = !d.buchungen.length
}
async function hole() {
  if (document.hidden) return
  try {
    const r = await fetch(ADRESSE + '/balance', { cache: 'no-store' })
    if (r.ok) zeichne(await r.json())
  } catch (e) {}
}
// Sofort ueber den Live-Kanal; faellt er aus, holt die Seite den Stand selbst.
try {
  new EventSource(ADRESSE + '/stream').addEventListener('balance', hole)
} catch (e) {}
setInterval(hole, 10000)
document.addEventListener('visibilitychange', hole)
window.addEventListener('online', hole)
