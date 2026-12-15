/* Gemeinsames der Guthaben-Seiten. Alle Werte vom Server stehen als JSON in
   #daten, nichts wird in das Skript eingesetzt. Fremdtext kommt nur ueber
   textContent in die Seite. */
const D = JSON.parse(document.getElementById('daten').textContent)
const T = D.texte
const $ = id => document.getElementById(id)
const PFAD = location.pathname.replace(/\/+$/, '')
// Nur der Anfang des Schluessels: reicht zum Wiederfinden, taugt nicht als Link.
const merkName = pfad => 'stampit-gutschein-' + pfad.split('/').pop().slice(0, 16)
const MERK = merkName(PFAD)

function gemerkt() {
  try { return JSON.parse(localStorage.getItem(MERK)) || {} } catch (e) { return {} }
}
/** false = der Browser laesst nichts speichern (privates Fenster, eingebauter Browser). */
function merke(neu, name) {
  const k = name || MERK
  try {
    localStorage.setItem(k, JSON.stringify(Object.assign(k === MERK ? gemerkt() : {}, neu)))
    return localStorage.getItem(k) !== null
  } catch (e) { return false }
}
const istKarte = u => /^\/karte\/[A-Za-z0-9_-]+\/[A-Za-z0-9_-]+$/.test(u || '')
const istVerwaltung = u => /^\/g\/verwalten\/[A-Za-z0-9_-]{43}$/.test(u || '')
const istGeschenk = u => /^https?:\/\/[^\s\/?#]+\/geschenk\/[A-Za-z0-9_-]{43}$/.test(u || '')
const mitSprache = u => D.sprache ? u + '?lang=' + D.sprache : u

function melde(text, neuLaden) {
  const m = $('meldung')
  if (!m) return
  m.replaceChildren(document.createTextNode(text))
  if (neuLaden) {
    const b = document.createElement('button')
    b.type = 'button'
    b.textContent = T.neuLaden
    b.addEventListener('click', () => location.reload())
    m.appendChild(b)
  }
  m.hidden = false
  m.scrollIntoView({ block: 'nearest' })
}

let laeuft = false
/**
 * Ein Knopf, der etwas aendert. Doppeltipps zaehlen einmal. Ergebnis null =
 * die Meldung steht schon da.
 *
 * Drei Faelle, die der Kunde unterscheiden muss: sicher nichts passiert (vor
 * dem Senden kein Netz), sicher abgelehnt (410, 404: neu laden, die Seite
 * sagt dann warum), und unklar (Verbindung riss nach dem Senden). Unklar ist
 * nie "fehlgeschlagen": vielleicht ist der Gutschein laengst eingeloest.
 */
async function sende(knopf, weg, rumpf) {
  if (laeuft) return null
  if ($('meldung')) $('meldung').hidden = true
  if (navigator.onLine === false) { melde(T.offline); return null }
  laeuft = true
  const text = knopf.querySelector('[data-text]') || knopf
  const vorher = text.textContent
  knopf.disabled = true
  text.textContent = T.moment
  let fertig = false
  const stopp = typeof AbortController === 'function' ? new AbortController() : null
  const uhr = stopp ? setTimeout(() => stopp.abort(), 25000) : 0
  try {
    const res = await fetch(PFAD + '/' + weg, {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, cache: 'no-store',
      body: JSON.stringify(rumpf || {}), signal: stopp ? stopp.signal : undefined
    })
    if (res.status === 410 || res.status === 404) { fertig = true; location.reload(); return null }
    if (res.status === 429) { melde(T.zuViel); return null }
    if (res.status === 400) { melde(T.eingabe); return null }
    if (!res.ok) { melde(T.unklar, true); return null }
    const j = await res.json()
    fertig = true
    return j
  } catch (e) {
    melde(T.unklar, true)
    return null
  } finally {
    clearTimeout(uhr)
    // Geklappt: der Knopf bleibt zu, die Seite wechselt gleich.
    laeuft = fertig
    if (!fertig) {
      knopf.disabled = false
      text.textContent = vorher
    }
  }
}
/** Karte da: merken und hin. replace, damit "Zurueck" nicht auf dem verbrauchten Link landet. */
function zurKarte(url) {
  if (!istKarte(url)) { melde(T.unklar, true); return }
  merke({ karte: url })
  location.replace(url + '#neu')
}
// Zurueck-Taste: eine Seite aus dem Zwischenspeicher zeigt den Stand von vorhin.
window.addEventListener('pageshow', e => { if (e.persisted) location.reload() })
