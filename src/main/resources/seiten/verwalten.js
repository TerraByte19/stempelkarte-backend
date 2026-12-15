let link = gemerkt().geschenk || ''
const ausAdresse = /^#g=(.+)$/.exec(location.hash)
if (ausAdresse) {
  try { link = decodeURIComponent(ausAdresse[1]) } catch (e) {}
  history.replaceState(null, '', location.pathname + location.search)
}
if (!istGeschenk(link)) link = ''
// Abgeholt oder nicht von uns: der Link ist wertlos, also weg damit.
if (gemerkt().geschenk && (D.abgeholt || !istGeschenk(gemerkt().geschenk))) merke({ geschenk: undefined })

if ($('mit-link')) {
  $('mit-link').hidden = !link
  $('ohne-link').hidden = !!link
}
if (link && $('mit-link')) {
  const url = mitSprache(link)
  const feld = $('link')
  feld.value = url
  feld.addEventListener('focus', () => feld.select())
  // Eingebaute Browser (WhatsApp, Instagram) koennen oft nicht teilen: dann
  // ist WhatsApp der Hauptknopf.
  if (navigator.share) {
    $('teilen').hidden = false
    $('whatsapp').classList.add('rand')
    $('teilen').addEventListener('click', () => {
      navigator.share({ text: T.teilenText, url: url }).catch(() => {})
    })
  }
  $('whatsapp').href = 'https://wa.me/?text=' + encodeURIComponent(T.teilenText + ' ' + url)
  $('kopieren').addEventListener('click', async () => {
    let ok = false
    try { await navigator.clipboard.writeText(url); ok = true } catch (e) {
      feld.focus()
      feld.select()
      try { ok = document.execCommand('copy') } catch (x) {}
    }
    $('kopiert').textContent = ok ? T.kopiert : T.vonHand
  })
}

// Rueckfrage in der Seite: der Knopf klappt sie auf, erst "Ja" schickt etwas ab.
document.querySelectorAll('[data-frage]').forEach(knopf => {
  const frage = $(knopf.dataset.frage)
  knopf.addEventListener('click', () => {
    if (laeuft) return
    $('wege').hidden = true
    frage.hidden = false
    frage.querySelector('h3').focus()
  })
  frage.querySelector('.abbrechen').addEventListener('click', () => {
    if (laeuft) return
    frage.hidden = true
    $('wege').hidden = false
    knopf.focus()
  })
})

async function neuerLink(knopf) {
  // Geht die Antwort verloren, ist der alte Link womoeglich tot: nicht weiter
  // anbieten. Die Seite bietet dann beim Neuladen einen neuen an.
  const alt = gemerkt().geschenk
  merke({ geschenk: undefined })
  const j = await sende(knopf, 'neuer-link')
  if (!j) {
    if (ausgang !== 'unklar') merke({ geschenk: alt })
    return
  }
  if (!istGeschenk(j.geschenkUrl)) { melde(T.unklar, T.neuLaden, neuLaden); return }
  if (!merke({ geschenk: j.geschenkUrl })) location.hash = 'g=' + encodeURIComponent(j.geschenkUrl)
  location.reload()
}
const bei = (id, tu) => { if ($(id)) $(id).addEventListener('click', e => tu(e.currentTarget)) }
bei('neu-direkt', neuerLink)
bei('neu-fehlt', neuerLink)
bei('neu-ja', neuerLink)
bei('sperren-ja', async k => {
  if (await sende(k, 'sperren')) { merke({ geschenk: undefined }); location.reload() }
})
bei('selbst-ja', async k => {
  const j = await sende(k, 'fuer-mich', { language: D.sprache }, true)
  if (j) zurKarte(j)
})

const karte = gemerkt().karte
if ($('zur-karte') && istKarte(karte)) {
  $('zur-karte').href = karte
  $('zur-karte').hidden = false
} else if (D.abgeholt) holeNach()

// Zurueck aus WhatsApp: hat sich der Stand geaendert? Nur nachsehen, GET aendert nichts.
document.addEventListener('visibilitychange', async () => {
  if (document.hidden || laeuft) return
  try {
    const r = await fetch(location.pathname + location.search, { cache: 'no-store' })
    if (r.status !== 200) return
    const neu = new DOMParser().parseFromString(await r.text(), 'text/html').getElementById('daten')
    if (!laeuft && neu && JSON.parse(neu.textContent).stand !== D.stand) location.reload()
  } catch (e) {}
})
