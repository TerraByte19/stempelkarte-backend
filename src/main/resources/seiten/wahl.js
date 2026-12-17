const wahl = $('wahl'), formular = $('formular')
$('fuer-mich').addEventListener('click', async e => {
  const j = await sende(e.currentTarget, 'fuer-mich', { language: D.sprache }, true)
  if (j) zurKarte(j)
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
  $('v-vor').hidden = !text
  $('v-von').hidden = !!text || !von
  // Der Name geht als eigener Textknoten in <bdi>: nie als HTML, und ein
  // arabischer Name dreht den deutschen Satz nicht um.
  const teile = (!text ? T.geschenkVon : von ? T.nachrichtVon : T.nachrichtOhne).split('{0}')
  const b = document.createElement('bdi')
  b.className = 'worte'
  b.textContent = von
  $(text ? 'v-vor' : 'v-von').replaceChildren(teile[0], b, teile[1] || '')
}
name.addEventListener('input', zeichne)
nachricht.addEventListener('input', zeichne)

formular.addEventListener('submit', async e => {
  e.preventDefault()
  // Anlass: nur ein Wert aus der festen Liste, leer = Automatisch.
  const anlass = (formular.querySelector('input[name="anlass"]:checked') || {}).value || ''
  const j = await sende($('erstellen'), 'verschenken',
    { vonName: name.value, nachricht: nachricht.value, anlass, language: D.sprache }, true)
  if (j) zurVerwaltung(j)
})
