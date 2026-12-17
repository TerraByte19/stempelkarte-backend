/* Kleine Feier nach dem Auspacken, passend zum Anlass. Welche, sagt der
   Server in D.feier: immer ein Name aus einer festen Liste, nie Text vom
   Schenkenden. Nur leere Kaestchen mit CSS-Animation (feier.css), keine
   Bilder, nichts von aussen. Tippen geht hindurch, nach wenigen Sekunden ist
   alles wieder weg. Wer weniger Bewegung eingestellt hat, sieht nichts. */
const BUNT = ['#FF5A5F', '#FFB400', '#00A699', '#3D7BFF', '#B04BFF', '#FF7AC6', '#34C759', 'var(--knopf)']
const zw = (a, b) => a + Math.random() * (b - a)
const einer = liste => liste[Math.floor(Math.random() * liste.length)]
// Aeltere Handys: weniger Teile, dieselbe Feier.
const MENGE = (navigator.hardwareConcurrency || 2) <= 4 ? 0.6 : 1
const viele = n => Math.max(1, Math.round(n * MENGE))

/** Ein Teil der Feier. v = Verzoegerung, t = Dauer (Sekunden); alles andere wird CSS-Variable. */
function teil(buehne, klasse, w, zeichen) {
  const t = document.createElement('i')
  t.className = klasse
  for (const k in w) t.style.setProperty('--' + k, k === 'v' || k === 't' ? w[k].toFixed(2) + 's' : w[k])
  if (zeichen) t.textContent = zeichen
  buehne.appendChild(t)
  buehne.ende = Math.max(buehne.ende || 0, w.v + w.t)
}

function konfetti(b, n, farben) {
  for (let i = 0; i < viele(n); i++) {
    teil(b, 'fall konfetto' + (Math.random() < 0.3 ? ' rund' : ''), {
      x: zw(0, 100) + '%', v: zw(0, 0.9), t: zw(2.2, 3.4), dx: zw(-70, 70) + 'px',
      r: (Math.random() < 0.5 ? -1 : 1) * zw(360, 900) + 'deg', g: zw(7, 12) + 'px', f: einer(farben || BUNT)
    })
  }
}

function wurf(b, n, klasse, w) {
  for (let i = 0; i < viele(n); i++) {
    const z = w(i)
    teil(b, 'wurf ' + klasse, Object.assign({
      x: zw(4, 88) + '%', v: zw(0, 1.1), t: zw(2.4, 3.1), dx: zw(-80, 80) + 'px',
      hoch: zw(14, 48) + 'vh', r: zw(-220, 220) + 'deg'
    }, z.w), z.zeichen)
  }
}

const FEIERN = {
  konfetti: b => konfetti(b, 70),
  geburtstag: b => {
    konfetti(b, 50)
    for (let i = 0; i < viele(10); i++) {
      teil(b, 'ballon', { x: zw(2, 88) + '%', v: zw(0, 1.2), t: zw(3.2, 4.2), dx: zw(-40, 40) + 'px',
        g: zw(36, 52) + 'px', f: einer(['#FF5A5F', '#FFB400', '#3D7BFF', '#B04BFF', '#FF7AC6', '#00A699']) })
    }
  },
  liebe: b => {
    for (let i = 0; i < viele(26); i++) {
      teil(b, 'herz', { x: zw(2, 94) + '%', v: zw(0, 1.4), t: zw(2.8, 3.8), dx: zw(-36, 36) + 'px',
        g: zw(14, 36) + 'px', f: einer(['#FF2D55', '#FF5A7A', '#E0245E', '#FF8FB1', '#C2185B']) })
    }
  },
  weihnachten: b => {
    for (let i = 0; i < viele(60); i++) {
      teil(b, 'schnee flocke', { x: zw(0, 100) + '%', v: zw(0, 1.4), t: zw(3.4, 4.6), dx: zw(-40, 40) + 'px',
        g: zw(4, 10) + 'px' })
    }
    for (let i = 0; i < viele(12); i++) {
      teil(b, 'schnee kristall', { x: zw(0, 96) + '%', v: zw(0, 1.4), t: zw(3.6, 4.6), dx: zw(-30, 30) + 'px',
        g: zw(14, 26) + 'px' }, '❄︎')
    }
  },
  silvester: b => {
    for (let k = 0; k < 6; k++) {
      const x = zw(14, 86), y = zw(14, 46), los = k * 0.42 + zw(0, 0.2), f = einer(BUNT.slice(0, 7))
      teil(b, 'rakete', { x: x + '%', y: y + 'vh', v: los, t: 0.6, f })
      const n = viele(18)
      for (let i = 0; i < n; i++) {
        const winkel = (i / n) * 2 * Math.PI + zw(-0.1, 0.1), weit = zw(70, 125)
        teil(b, 'funke', { x: x + '%', y: y + 'vh', v: los + 0.55, t: zw(1.1, 1.5),
          dx: (Math.cos(winkel) * weit).toFixed(1) + 'px', dy: (Math.sin(winkel) * weit).toFixed(1) + 'px',
          g: zw(4, 7) + 'px', f: Math.random() < 0.25 ? '#FFF6C9' : f })
      }
    }
  },
  ostern: b => {
    const grund = ['#FFD3E0', '#C9F0D8', '#FFF1B5', '#D6E4FF', '#E9D5FF', '#FFDCC2']
    const streifen = ['#FF8FB1', '#4CBF7F', '#E8B400', '#6F9BFF', '#A86BFF', '#FF9F5A']
    wurf(b, 14, 'ei', () => {
      const i = Math.floor(Math.random() * grund.length)
      return { w: { g: zw(22, 32) + 'px', f: grund[i], h: streifen[(i + 2) % streifen.length] } }
    })
    wurf(b, 5, 'zeichen', () => ({ w: { g: zw(26, 34) + 'px' }, zeichen: einer(['🐣', '🐰', '🌷']) }))
  },
  halloween: b => {
    konfetti(b, 30, ['#FF7518', '#8E44AD', '#1B1B1B', '#FFB347', '#6A0DAD'])
    for (let i = 0; i < viele(6); i++) {
      teil(b, 'flug zeichen', { y: zw(8, 60) + 'vh', v: zw(0, 1.6), t: zw(2.4, 3.4), dy: zw(-50, 50) + 'px',
        g: zw(24, 36) + 'px' }, '🦇')
    }
    wurf(b, 5, 'zeichen', () => ({ w: { g: zw(28, 38) + 'px' }, zeichen: '🎃' }))
    for (let i = 0; i < viele(3); i++) {
      teil(b, 'geist zeichen', { x: zw(8, 80) + '%', v: zw(0.2, 1.4), t: zw(2.6, 3.2), dx: zw(-30, 30) + 'px',
        g: zw(34, 44) + 'px' }, '👻')
    }
  },
  danke: b => {
    konfetti(b, 45, ['#FFC83D', '#FFB400', '#FF7AC6', '#3D7BFF', '#00A699', 'var(--knopf)'])
    for (let i = 0; i < viele(16); i++) {
      teil(b, 'stern', { x: zw(6, 94) + '%', y: zw(8, 80) + 'vh', v: zw(0, 2), t: zw(1.1, 1.6),
        g: zw(16, 30) + 'px', f: einer(['#FFC83D', '#FFD966', '#FFB400']) })
    }
  }
}

function feiere() {
  try {
    const malen = FEIERN[D.feier]
    if (!malen || !document.body) return
    if (window.matchMedia && matchMedia('(prefers-reduced-motion: reduce)').matches) return
    const buehne = document.createElement('div')
    buehne.className = 'feier feier-' + D.feier
    buehne.setAttribute('aria-hidden', 'true')
    malen(buehne)
    document.body.appendChild(buehne)
    setTimeout(() => buehne.remove(), Math.ceil((buehne.ende || 0) * 1000) + 300)
  } catch (e) {}
}
