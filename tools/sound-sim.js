// Mirror of SoundAnalyzer.kt, tested on synthetic night sounds: node tools/sound-sim.js
// Keep the thresholds here identical to the Kotlin file.
const RATE = 16000, FRAME = 800, FFT = 512, PRE = 40, MAXF = 300;
function makeAnalyzer(onEvent) {
  let steadyLevel = 0, floor = -1, inEv = false, evStart = 0, evFrames = 0, loudF = 0, quiet = 0, peak = -200, L = 0, M = 0, Hh = 0, jump = 0, env = [], lastDb = -200;
  const snoreOn = [], snoreDur = []; let snoring = false, lastSnoreClip = -1e12, coughUntil = -1e12; let move = 0, snoreSec = 0;
  const win = Array.from({ length: FFT }, (_, i) => 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (FFT - 1)));
  function fft(x, y) { const n = x.length; let j = 0; for (let i = 1; i < n; i++) { let bit = n >> 1; while (j & bit) { j ^= bit; bit >>= 1 } j ^= bit; if (i < j) { [x[i], x[j]] = [x[j], x[i]];[y[i], y[j]] = [y[j], y[i]] } }
    for (let len = 2; len <= n; len <<= 1) { const a = -2 * Math.PI / len, wr = Math.cos(a), wi = Math.sin(a); for (let i = 0; i < n; i += len) { let cr = 1, ci = 0; for (let k = 0; k < len / 2; k++) { const p = i + k, q = p + len / 2, tr = x[q] * cr - y[q] * ci, ti = x[q] * ci + y[q] * cr; x[q] = x[p] - tr; y[q] = y[p] - ti; x[p] += tr; y[p] += ti; const ncr = cr * wr - ci * wi; ci = cr * wi + ci * wr; cr = ncr } } } }
  function bands(buf) { const re = new Float64Array(FFT), im = new Float64Array(FFT); for (let i = 0; i < FFT; i++) re[i] = (i < buf.length ? buf[i] : 0) * win[i]; fft(re, im); const hz = RATE / FFT; let lo = 0, mid = 0, hi = 0;
    for (let k = 1; k < FFT / 2; k++) { const f = k * hz, p = re[k] ** 2 + im[k] ** 2; if (f < 60) continue; if (f < 500) lo += p; else if (f < 3000) mid += p; else hi += p } return [lo, mid, hi] }
  function syl(e) { if (e.length < 8) return 0; let pk = 0; for (let i = 1; i < e.length - 1; i++) if (e[i] > e[i - 1] && e[i] >= e[i + 1]) { const lo = Math.min(e[Math.max(0, i - 3)], e[Math.min(e.length - 1, i + 3)]); if (e[i] - lo >= 3) pk++ } return pk / (e.length * 0.05) }
  function steadiness(e) { const v = e.length > 30 ? e.slice(10) : e; if (v.length < 2) return 99; const m = v.reduce((a, b) => a + b, 0) / v.length; return Math.sqrt(v.reduce((a, b) => a + (b - m) ** 2, 0) / v.length) }
  function regular() { if (snoreOn.length < 3) return false; const l = snoreOn.slice(-4); let ok = 0; for (let i = 1; i < l.length; i++) { const g = (l[i] - l[i - 1]) / 1000; if (g >= 2.5 && g <= 8) ok++ } return ok >= 2 }
  function finish() { inEv = false; const n = Math.max(1, evFrames - quiet), durMs = n * 50, dur = durMs / 1000, lf = Math.max(1, loudF), lowR = L / lf, midR = M / lf, highR = Hh / lf, loud = peak - floor, rate = syl(env.slice(0, n)), attack = env.findIndex(v => v >= peak - 3) * 0.05;
    // Room noise: 15 s of continuous, level sound (under 2.5 dB of wobble) is a machine or the weather, not a sleeper.
    if (evFrames >= MAXF && quiet === 0 && steadiness(env) < 2.5) { const tail = env.slice(-20); floor = tail.reduce((a, b) => a + b, 0) / tail.length - 1; steadyLevel = floor; onEvent('steady', evStart, durMs, loud, false, { dur }); return }
    let type;
    if (dur >= 0.4 && dur <= 3.5 && lowR >= 0.55 && highR < 0.2 && (attack >= 0.15 || steadyLevel > 0)) type = 'snore';
    else if (dur >= 0.8 && dur <= 15 && midR >= 0.40 && rate >= 2 && rate <= 9 && loud >= 10) type = 'talk';
    else if (dur <= 0.8 && attack <= 0.1 && highR >= 0.12 && lowR < 0.4 && loud >= 14) type = 'cough';
    else if (loud < 18 && highR >= 0.25 && dur <= 6) type = 'move';
    else type = 'noise';
    const info = { attack: +attack.toFixed(2), lowR: +lowR.toFixed(2), midR: +midR.toFixed(2), highR: +highR.toFixed(2), rate: +rate.toFixed(1), loud: +loud.toFixed(1), dur };
    if (type === 'snore') { snoreOn.push(evStart); snoreDur.push(dur); while (snoreOn.length && evStart - snoreOn[0] > 60000) { snoreOn.shift(); snoreDur.shift() } if (regular()) { snoreSec += snoring ? dur : snoreDur.reduce((a, b) => a + b, 0); const keep = !snoring || evStart - lastSnoreClip > 600000; snoring = true; if (keep) lastSnoreClip = evStart; onEvent('snore', evStart, durMs, loud, keep, info) } else onEvent('snore?', evStart, durMs, loud, false, info) }
    else if (type === 'cough') { if (evStart > coughUntil) onEvent('cough', evStart, durMs, loud, true, info); coughUntil = evStart + 4000; move += 1 }
    else if (type === 'talk') { onEvent('talk', evStart, durMs, loud, true, info); move += 2 }
    else if (type === 'move') { move += Math.min(3, .5 + dur); onEvent('move', evStart, durMs, loud, false, info) }
    else { move += .5; onEvent('noise', evStart, durMs, loud, loud >= 20, info) }
    if (type !== 'snore' && snoring && snoreOn.length && evStart - snoreOn[snoreOn.length - 1] > 20000) snoring = false }
  return { frame(buf, t) { let s = 0; for (const v of buf) s += v * v; const rms = Math.sqrt(s / buf.length), db = 20 * Math.log10(Math.max(rms, 1) / 32768) + 96;
      if (floor < 0) floor = db; if (steadyLevel > 0 && floor < steadyLevel - 4) steadyLevel = 0; floor = db < floor ? floor + (db - floor) * 0.3 : floor + Math.min(0.002, (db - floor) * 0.001);
      const [lo, mid, hi] = bands(buf), above = db - floor;
      if (!inEv && above >= 8) { inEv = true; evStart = t; evFrames = 0; loudF = 0; quiet = 0; peak = db; L = M = Hh = 0; env = []; jump = db - lastDb }
      if (inEv) { evFrames++; peak = Math.max(peak, db); if (above >= 5) { const tot = lo + mid + hi + 1e-9; L += lo / tot; M += mid / tot; Hh += hi / tot; loudF++ } env.push(db); quiet = above < 5 ? quiet + 1 : 0; if (quiet >= 12 || evFrames >= MAXF) finish() }
      lastDb = db },
    minute() { const r = [move, snoreSec]; move = 0; snoreSec = 0; return r } };
}

// ---------- synthetic night ----------
let seed = +(process.env.SEED || 7); const BG = +(process.env.BG || 1), SN = +(process.env.SN || 1); const rnd = () => (seed = seed * 16807 % 2147483647) / 2147483647, gauss = () => { let a = 0; for (let i = 0; i < 6; i++) a += rnd(); return a - 3 };
function render(totalSec, events) { // events: [{at, fn(tSec, local) => sample}]
  const n = totalSec * RATE, out = new Float64Array(n);
  for (let i = 0; i < n; i++) out[i] = gauss() * 25 * BG; // quiet room hiss (~30 dB on this scale)
  for (const e of events) { const s0 = Math.floor(e.at * RATE), len = Math.floor(e.dur * RATE); for (let i = 0; i < len && s0 + i < n; i++) out[s0 + i] += e.fn(i / RATE, e.dur) }
  return out }
const env = (t, d, a = .05) => Math.min(1, t / a, (d - t) / a);
const lowpass = () => { let y = 0; return (x, k) => (y += k * (x - y)) };
function snore(at) { const lp = lowpass(); return { at, dur: 1.2, fn: (t, d) => { const f = 95 + 10 * Math.sin(t * 3); let v = 0; for (let h = 1; h <= 4; h++) v += Math.sin(2 * Math.PI * f * h * t) / h; return lp(v * 1800 + gauss() * 400, .3) * Math.sin(Math.PI * t / d) * 1.6 * SN } } }
function talk(at, dur) { return { at, dur, fn: (t, d) => { const syl = 0.2 + 0.8 * Math.sin(Math.PI * 4.5 * t) ** 2; const f0 = 180 + 30 * Math.sin(t * 5); let v = 0; for (const fo of [700, 1200, 2400]) v += Math.sin(2 * Math.PI * fo * t + Math.sin(2 * Math.PI * f0 * t)); return v * 600 * syl * syl * env(t, d) } } }
function cough(at) { return { at, dur: 0.35, fn: (t, d) => gauss() * 5000 * Math.exp(-t * 14) * Math.min(1, t / 0.005) } }
function rustle(at) { let y = 0; return { at, dur: 1.5, fn: (t, d) => { const x = gauss(); y = 0.6 * y + x; return (x - 0.5 * y) * 160 * Math.sin(Math.PI * t / d) } } }
function door(at) { const lp = lowpass(); return { at, dur: 0.6, fn: (t, d) => lp(gauss() * 30000, .04) * Math.exp(-t * 6) * Math.min(1, t / 0.003) } }

const plan = [];
for (let k = 0; k < 8; k++) plan.push(snore(20 + k * 4.2 + rnd() * .6)); // a snoring episode
plan.push(talk(70, 3.5));
plan.push(cough(85)); plan.push(cough(86.2));
plan.push(rustle(95)); plan.push(rustle(110));
plan.push(door(125));
plan.push(snore(140)); // a lone snore-like sound (should not count as snoring)
// An air conditioner: compressor hum and fan noise switching on at 150 s and off at 330 s, loud against the quiet room.
const AC = +(process.env.AC || 1);
if (AC) { const lp = lowpass(); plan.push({ at: 150, dur: 180, fn: (t, d) => (Math.sin(2 * Math.PI * 50 * t) * 900 + Math.sin(2 * Math.PI * 100 * t) * 500 + lp(gauss() * 2600, .25)) * Math.min(1, t / 0.8, (d - t) / 0.8) * AC });
  for (let k = 0; k < 6; k++) plan.push(snore(250 + k * 4.4 + rnd() * .5)); plan.push(cough(300)) }
const audio = render(AC ? 340 : 150, plan);
const got = []; const A = makeAnalyzer((type, t, d, loud, clip, info) => got.push({ type, t: +(t / 1000).toFixed(1), d, loud: +loud.toFixed(0), clip, info }));
for (let i = 0; i + FRAME <= audio.length; i += FRAME) { const b = new Int16Array(FRAME); for (let j = 0; j < FRAME; j++) b[j] = Math.max(-32768, Math.min(32767, Math.round(audio[i + j]))); A.frame(b, Math.round(i / RATE * 1000)) }
const want = [['snore', 20, 60], ['talk', 70, 74], ['cough', 85, 87], ['move', 95, 97], ['move', 110, 112], ['noise', 125, 127]];
if (AC) want.push(['steady', 150, 170]); if (AC === 1 && SN >= 1) want.push(['snore', 249, 280]); // quiet snores under a loud machine can be lost, as they can be to a listener
let pass = true;
for (const [type, a, b] of want.filter(w => !(BG > 2 && w[0] === 'move'))) { const hit = got.find(g => g.type === type && g.t >= a - .5 && g.t <= b); console.log((hit ? 'OK  ' : 'MISS') + ' ' + type.padEnd(6) + ' at ' + a + 's', hit ? JSON.stringify(hit.info) : ''); if (!hit) pass = false }
const snores = got.filter(g => g.type === 'snore'), loneCounted = snores.some(g => g.t > 135 && g.t < 146);
console.log('snore events counted as snoring:', snores.length, '| lone snore at 140 s counted:', loneCounted); if (loneCounted || snores.length < 5) pass = false;
const coughs = got.filter(g => g.type === 'cough').length; console.log('cough reports for a 2-cough burst:', coughs); if (coughs !== 1) pass = false;
const falseTalk = got.filter(g => g.type === 'talk' && (g.t < 65 || g.t > 80)).length; if (falseTalk) { console.log('false talk events:', falseTalk); pass = false }
got.forEach(g => console.log('  ', g.type.padEnd(6), g.t, JSON.stringify(g.info)));
if (AC) { const acNoise = got.filter(g => g.t > 165 && g.t < 330 && (g.type === 'noise' || g.type === 'move')).length; console.log('noise/move events while the air conditioner ran (after it settled):', acNoise); if (acNoise > 1) pass = false;
  const acSnore = got.some(g => g.type === 'snore' && g.t > 245 && g.t < 280); console.log('snoring heard over the air conditioner:', acSnore) }
console.log(pass ? 'SOUND CLASSIFIER OK' : 'SOUND CLASSIFIER FAIL');
// For the Kotlin parity check: dump the exact audio and the JS events.
if (process.env.DUMP) { const pcm = new Int16Array(audio.length); for (let i = 0; i < audio.length; i++) pcm[i] = Math.max(-32768, Math.min(32767, Math.round(audio[i])));
  require('fs').writeFileSync(process.env.DUMP + '.pcm', Buffer.from(pcm.buffer)); require('fs').writeFileSync(process.env.DUMP + '.json', JSON.stringify(got.filter(g => g.type !== 'snore?').map(g => [g.type, g.t]))) }
