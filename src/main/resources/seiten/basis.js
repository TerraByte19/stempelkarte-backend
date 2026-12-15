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
/**
 * Nur Links, die unser Server ausgestellt hat: genau seine Kundenadresse, dann
 * /geschenk/ und der Schluessel. Sonst zeigte und teilte diese Seite jeden
 * fremden Link, den jemand hinter "#g=" haengt. Die Kundenadresse kann eine
 * andere sein als die dieser Seite, deshalb kommt sie vom Server.
 */
function istGeschenk(u) {
  const anfang = D.basis ? D.basis + '/geschenk/' : ''
  return typeof u === 'string' && !!anfang && u.startsWith(anfang) && /^[A-Za-z0-9_-]{43}$/.test(u.slice(anfang.length))
}
const mitSprache = u => D.sprache ? u + '?lang=' + D.sprache : u

function melde(text, knopfText, tu) {
  const m = $('meldung')
  if (!m) return
  m.replaceChildren(document.createTextNode(text))
  if (knopfText) {
    const b = document.createElement('button')
    b.type = 'button'
    b.textContent = knopfText
    b.addEventListener('click', tu)
    m.appendChild(b)
  }
  m.hidden = false
  m.scrollIntoView({ block: 'nearest' })
}
const neuLaden = () => location.reload()

/*
 * Wiederhol-Schluessel. Geht die Antwort verloren, ist der Gutschein
 * verbraucht, und niemand kennt die Adresse der Karte. Deshalb merkt sich der
 * Browser VOR dem Senden einen zufaelligen Schluessel. Wer ihn noch einmal
 * schickt, bekommt dasselbe Ergebnis noch einmal. Er steht nur im Speicher
 * dieses Browsers und im Rumpf der Anfrage, nie in einer Adresse, und ist
 * nach dem Erfolg weg.
 */
const fluechtig = {} // falls der Browser nichts speichern laesst: reicht, solange die Seite offen ist
const offene = () => Object.assign({}, fluechtig, gemerkt().offen)
function zufall() {
  const b = crypto.getRandomValues(new Uint8Array(32))
  return btoa(String.fromCharCode.apply(null, b)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
}
function naechsterVersuch(weg) {
  const alt = offene()[weg]
  const w = alt && /^[A-Za-z0-9_-]{43}$/.test(alt.schluessel)
    ? { schluessel: alt.schluessel, versuch: (alt.versuch | 0) + 1 } : { schluessel: zufall(), versuch: 1 }
  fluechtig[weg] = w
  merke({ offen: Object.assign(offene(), { [weg]: w }) })
  return w
}
/** Abgelehnt: der Schluessel nuetzt nichts mehr. Ein anderer Tab kann inzwischen weiter sein, dann bleibt er. */
function vergiss(weg, w) {
  const o = offene()
  if (o[weg] && o[weg].versuch !== w.versuch) return
  delete o[weg]
  delete fluechtig[weg]
  merke({ offen: o })
}

/**
 * Eine Anfrage, die etwas aendert. Drei Faelle, die der Kunde unterscheiden
 * muss: sicher nichts passiert (vor dem Senden kein Netz), sicher abgelehnt
 * (410, 404), und unklar (Verbindung riss nach dem Senden). Unklar ist nie
 * "fehlgeschlagen": vielleicht ist der Gutschein laengst eingeloest.
 */
async function schicke(weg, rumpf) {
  if (navigator.onLine === false) return { art: 'offline' }
  const stopp = typeof AbortController === 'function' ? new AbortController() : null
  const uhr = stopp ? setTimeout(() => stopp.abort(), 25000) : 0
  try {
    const res = await fetch(PFAD + '/' + weg, {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, cache: 'no-store',
      body: JSON.stringify(rumpf || {}), signal: stopp ? stopp.signal : undefined
    })
    if (res.status === 410) return { art: 'vorbei' }
    if (res.status === 404) return { art: 'unbekannt' }
    if (res.status === 429) return { art: 'zuViel' }
    if (res.status === 400) return { art: (await res.json().catch(() => ({}))).code === 'NAME' ? 'name' : 'eingabe' }
    if (!res.ok) return { art: 'unklar' }
    return { art: 'ok', j: await res.json() }
  } catch (e) {
    return { art: 'unklar' }
  } finally {
    clearTimeout(uhr)
  }
}
/**
 * Mit Wiederhol-Schluessel: bleibt die Antwort aus, einmal von selbst
 * nachfragen. Ist ein frueherer Versuch noch offen, heisst es auch ohne Netz
 * "unklar" und nicht "nichts passiert".
 */
async function schickeSicher(weg, rumpf) {
  let unklar = !!offene()[weg]
  for (let i = 0; ; i++) {
    if (navigator.onLine === false) return { art: unklar ? 'unklar' : 'offline' }
    const w = naechsterVersuch(weg)
    const r = await schicke(weg, Object.assign({}, rumpf, { wiederholung: w }))
    if (r.art === 'vorbei') vergiss(weg, w)
    // Sicher abgelehnt, bevor etwas geschah: es steht nichts aus.
    if (!unklar && (r.art === 'zuViel' || r.art === 'eingabe' || r.art === 'name' || r.art === 'offline')) vergiss(weg, w)
    if (r.art !== 'unklar') return r
    unklar = true
    if (i) return r
    await new Promise(weiter => setTimeout(weiter, 2000))
  }
}

let laeuft = false
let ausgang = ''
/**
 * Ein Knopf, der etwas aendert. Doppeltipps zaehlen einmal. Ergebnis null =
 * die Meldung steht schon da, warum sagt ausgang.
 */
async function sende(knopf, weg, rumpf, sicher) {
  if (laeuft) return null
  if ($('meldung')) $('meldung').hidden = true
  laeuft = true
  const text = knopf.querySelector('[data-text]') || knopf
  const vorher = text.textContent
  knopf.disabled = true
  text.textContent = T.moment
  const r = await (sicher ? schickeSicher : schicke)(weg, rumpf)
  ausgang = r.art
  // Geklappt oder vorbei: der Knopf bleibt zu, die Seite wechselt gleich.
  if (r.art === 'ok') return r.j
  if (r.art === 'vorbei' || r.art === 'unbekannt') { neuLaden(); return null }
  laeuft = false
  knopf.disabled = false
  text.textContent = vorher
  if (r.art === 'offline') melde(T.offline)
  else if (r.art === 'zuViel') melde(T.zuViel)
  else if (r.art === 'eingabe') melde(T.eingabe)
  else if (r.art === 'name') melde(T.name)
  else if (sicher) melde(T.nochmal, T.nochmalKnopf, () => knopf.click())
  else melde(T.unklar, T.neuLaden, neuLaden)
  return null
}

/** Karte da: merken und hin. replace, damit "Zurueck" nicht auf dem verbrauchten Link landet. */
function zurKarte(j) {
  if (!istKarte(j.url)) { melde(T.unklar, T.neuLaden, neuLaden); return }
  merke({ karte: j.url, offen: undefined, geschenk: undefined })
  location.replace(j.url + '#neu')
}
/**
 * Verschenkt: weiter zur Seite des Kaeufers. Auf dieser Adresse bleiben:
 * localStorage gilt je Adresse, und der Server nennt seine eigene. Der
 * Geschenk-Link steht nur in dieser Antwort.
 */
function zurVerwaltung(j) {
  let ziel = ''
  try { ziel = new URL(j.verwaltungsUrl, location.href).pathname } catch (e) {}
  if (!istVerwaltung(ziel) || !istGeschenk(j.geschenkUrl)) { melde(T.unklar, T.neuLaden, neuLaden); return }
  const da = merke({ geschenk: j.geschenkUrl }, merkName(ziel))
  merke({ verwalten: ziel, offen: undefined })
  // Ohne Speicher reist er hinter dem #: das schickt der Browser nie an den Server.
  location.replace(mitSprache(ziel) + (da ? '' : '#g=' + encodeURIComponent(j.geschenkUrl)))
}

/**
 * Der Link ist verbraucht, aber dieser Browser hat noch eine Anfrage ohne
 * Antwort offen: das Ergebnis abholen. Nur der Kunde kann das ausgeloest
 * haben, er hatte den Knopf schon gedrueckt. inhalt = was solange weg ist.
 */
async function holeNach(inhalt) {
  if (laeuft) return
  const wege = ['einloesen', 'verschenken', 'fuer-mich'].filter(weg => offene()[weg])
  if (!wege.length) return
  laeuft = true
  if (inhalt) inhalt.hidden = true
  melde(T.moment)
  for (const weg of wege) {
    const r = await schickeSicher(weg, { language: D.sprache })
    if (r.art === 'ok') { (weg === 'verschenken' ? zurVerwaltung : zurKarte)(r.j); return }
    if (r.art === 'vorbei' || r.art === 'unbekannt') continue
    laeuft = false
    melde(r.art === 'zuViel' ? T.zuViel : T.nochmal, T.nochmalKnopf, () => holeNach(inhalt))
    return
  }
  laeuft = false
  $('meldung').hidden = true
  if (inhalt) inhalt.hidden = false
}
// Zurueck-Taste: eine Seite aus dem Zwischenspeicher zeigt den Stand von vorhin.
window.addEventListener('pageshow', e => { if (e.persisted) location.reload() })
