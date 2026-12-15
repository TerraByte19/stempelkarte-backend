const wahl = $('wahl'), formular = $('formular')
$('fuer-mich').addEventListener('click', async e => {
  const j = await sende(e.currentTarget, 'fuer-mich', { language: D.sprache })
  if (j) zurKarte(j.url)
})
$('verschenken').addEventListener('click', () => {
  if (laeuft) return
  $('meldung').hidden = true
  wahl.hidden = true
  formular.hidden = false
  zeichne()
  window.scrollTo(0, 0)
  $('formular-titel').focus({ preventScroll: true })
})
$('zurueck').addEventListener('click', () => {
  if (laeuft) return
  $('meldung').hidden = true
  formular.hidden = true
  wahl.hidden = false
  $('verschenken').focus()
})

const name = $('name'), nachricht = $('nachricht')
function zeichne() {
  const text = nachricht.value.trim(), von = name.value.trim()
  $('zaehler').textContent = T.zeichen.replace('{0}', nachricht.value.length).replace('{1}', nachricht.maxLength)
  $('v-text').textContent = text || T.fuerDich
  $('v-text').hidden = !text && !!von
  $('v-von').hidden = !von
  // Der Name geht als eigener Textknoten in <bdi>: nie als HTML, und ein
  // arabischer Name dreht den deutschen Satz nicht um.
  const teile = (text ? T.von : T.geschenkVon).split('{0}')
  const b = document.createElement('bdi')
  b.className = 'worte'
  b.textContent = von
  $('v-von').replaceChildren(teile[0], b, teile[1] || '')
}
name.addEventListener('input', zeichne)
nachricht.addEventListener('input', zeichne)

formular.addEventListener('submit', async e => {
  e.preventDefault()
  const j = await sende($('erstellen'), 'verschenken',
    { vonName: name.value, nachricht: nachricht.value, language: D.sprache })
  if (!j) return
  // Auf dieser Adresse bleiben: localStorage gilt je Adresse, und der Server
  // nennt seine eigene. Der Geschenk-Link steht nur in dieser Antwort.
  let ziel = ''
  try { ziel = new URL(j.verwaltungsUrl, location.href).pathname } catch (x) {}
  if (!istVerwaltung(ziel) || !istGeschenk(j.geschenkUrl)) { melde(T.unklar, true); return }
  merke({ verwalten: ziel })
  const da = merke({ geschenk: j.geschenkUrl }, merkName(ziel))
  // Ohne Speicher reist er hinter dem #: das schickt der Browser nie an den Server.
  location.replace(mitSprache(ziel) + (da ? '' : '#g=' + encodeURIComponent(j.geschenkUrl)))
})
