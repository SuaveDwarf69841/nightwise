// Validation harness: synthetic users with known sleep need, chronotype and energy phase.
// Runs Nightwise's own model (build()) on their data and measures estimation error.
const { chromium } = require('/opt/npm-tools/node_modules/playwright');
const H = 3.6e6, D = 864e5;
let seed = 12345;
const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647;
const gauss = () => { let u = 0, v = 0; while (!u) u = rnd(); v = rnd(); return Math.sqrt(-2 * Math.log(u)) * Math.cos(2 * Math.PI * v); };
const clamp = (x, a, b) => Math.max(a, Math.min(b, x));
const midnight = t => { const d = new Date(t); d.setHours(0, 0, 0, 0); return d.getTime(); };
const locH = t => { const d = new Date(t); return d.getHours() + d.getMinutes() / 60 + d.getSeconds() / 3600; };
const hn = t => (locH(t) + 12) % 24;
const C = (t, mid) => { const p = hn(t) - mid; return .22 * Math.cos(2 * Math.PI * (p - 12.5) / 24) + .14 * Math.cos(4 * Math.PI * (p - 4.7) / 24); };

function makeUser(kind) {
  const mid = { lark: 2.6 + rnd() * .6, mid: 3.6 + rnd() * .8, owl: 5.0 + rnd() * 1.2 }[kind.chrono]; // natural mid-sleep, clock hours
  return { kind, mid, need: 6.8 + rnd() * 2.2, delta: (rnd() - .5) * 2.4, rateP: kind.rate, alarmWake: kind.job ? 6.25 + rnd() * 1.0 : null, irregular: kind.irregular };
}
function simulate(u, days) {
  const now = Date.now(), nights = [], today = midnight(now); let debt = 0;
  for (let i = days; i >= 1; i--) {
    const day = today - (i - 1) * D, dow = new Date(day).getDay();
    let alarm = !!u.alarmWake && dow >= 1 && dow <= 5; if (u.irregular) alarm = rnd() < .5;
    const natOn = u.mid - u.need / 2 + gauss() * .35 + (u.irregular ? gauss() * .8 : 0); // natural sleep onset (clock h, may be <0 or >24 around midnight)
    let onset, wake;
    if (alarm) {
      const w = (u.alarmWake || 6.5 + rnd()) + gauss() * .05;
      onset = Math.min(natOn, natOn - .5 + .25 * Math.max(0, (u.mid + u.need / 2) - w)) + gauss() * .2; // go to bed a bit earlier, can't fully advance
      wake = w; if (onset > 12) onset -= 24; const dur = wake - onset; if (dur < 3.5) onset = wake - 3.5;
    } else { onset = natOn; if (onset > 12) onset -= 24; wake = onset + u.need + Math.min(1.5, .35 * debt) + gauss() * .3; }
    const dur = wake - onset; debt = Math.max(0, debt * .85 + (u.need - dur));
    const lat = Math.round(clamp(10 + rnd() * 15 + gauss() * 3, 3, 60));
    const onMs = day + onset * H, wakeMs = day + wake * H, bed = onMs - lat * 6e4;
    const mis = Math.abs(((onset + wake) / 2) - u.mid);
    const q = 4.1 - .8 * Math.abs(dur - u.need) - .25 * mis + gauss() * .45;
    const rated = rnd() < u.rateP;
    nights.push({ id: 'u' + i, bed: Math.round(bed), wake: Math.round(wakeMs), lat, ups: 0, alarm, mood: rated ? Math.round(clamp(q, 1, 5)) : null, energy: rated ? Math.round(clamp(q + gauss() * .4, 1, 5)) : null, tags: [], note: '' });
  }
  // energy check-ins generated from the true two-process curve
  const eps = nights.map(n => [n.bed + n.lat * 6e4, n.wake]); const t0 = midnight(nights[0].bed) - D, step = 10 * 6e4, Sp = []; let s = .4, ei = 0;
  for (let t = t0; t <= now; t += step) { while (ei < eps.length && eps[ei][1] <= t) ei++; const asleep = ei < eps.length && t >= eps[ei][0] && t < eps[ei][1]; s = asleep ? s * Math.exp(-(step / H) / 4.2) : 1 - (1 - s) * Math.exp(-(step / H) / 18.2); Sp.push(s); }
  const Sat = t => Sp[clamp(Math.round((t - t0) / step), 0, Sp.length - 1)];
  const last7 = nights.slice(-7), habit = last7.reduce((a, n) => a + hn(n.bed + n.lat * 6e4 + (n.wake - n.bed - n.lat * 6e4) / 2), 0) / last7.length;
  const checks = [];
  nights.slice(-Math.min(days, 21)).forEach(n => { if (rnd() > u.checkP) return; for (let k = 0; k < 2; k++) { const t = n.wake + (1 + rnd() * 13) * H; if (t >= now) continue; const w = eps.reduce((b, e) => e[1] <= t ? e[1] : b, 0); const inert = .24 * Math.exp(-(t - w) / H / .75); const A = C(t, habit + u.delta) - Sat(t) - inert; checks.push({ t: Math.round(t), e: Math.round(clamp(3 + (A + .45) * 5 + gauss() * .55, 1, 5)) }); } });
  return { nights, checks };
}
const KINDS = [
  { name: 'Lark, 9-to-5 job', chrono: 'lark', job: true, rate: .6 },
  { name: 'In-between, 9-to-5', chrono: 'mid', job: true, rate: .6 },
  { name: 'Owl, early job', chrono: 'owl', job: true, rate: .6 },
  { name: 'Owl, no alarms', chrono: 'owl', job: false, rate: .6 },
  { name: 'Irregular schedule', chrono: 'mid', job: true, irregular: true, rate: .6 },
  { name: 'Rates rarely', chrono: 'mid', job: true, rate: .15 },
];
(async () => {
  const b = await chromium.launch({ executablePath: '/usr/bin/google-chrome', args: ['--no-sandbox'] });
  const p = await b.newPage(); const NWP = JSON.parse(process.argv[4] || '{}'); await p.addInitScript(P => { window.__NW_TEST__ = true; window.__NWP = P; }, NWP);
  await p.goto('file://' + (process.argv[2] || '/home/claude/nightwise/index.html')); await p.waitForTimeout(400);
  const PER = +(process.argv[3] || 8), DAYS = [7, 14, 30, 60], rows = [];
  for (const kind of KINDS) for (const dd of DAYS) {
    const err = { need: [], chrono: [], phase: [], bias: [], cbias: [], pbias: [] };
    seed = 1000 + KINDS.indexOf(kind) * 97;
    for (let k = 0; k < PER; k++) {
      const u = makeUser(kind); u.checkP = .7; const data = simulate(u, dd);
      const m = await p.evaluate(d => { window.__nw.load(d); const m = window.__nw.build(); return { need: m.need, msfsc: m.msfsc, delta: m.delta, chk: m.chk }; }, data);
      err.need.push(Math.abs(m.need - u.need)); err.bias.push(m.need - u.need);
      if (m.msfsc != null) { err.chrono.push(Math.abs((m.msfsc - 12) - u.mid)); err.cbias.push((m.msfsc - 12) - u.mid); }
      if (m.chk >= 6) { err.phase.push(Math.abs(m.delta - u.delta)); err.pbias.push(m.delta - u.delta); }
    }
    const avg = a => a.length ? (a.reduce((x, y) => x + y, 0) / a.length * 60).toFixed(0) : '—';
    rows.push({ kind: kind.name, days: dd, need: avg(err.need), bias: avg(err.bias), chrono: avg(err.chrono), cbias: avg(err.cbias), phase: avg(err.phase), pbias: avg(err.pbias) });
  }
  console.table(rows);
  const tot = k => { const v = rows.filter(r => r[k] !== '—').map(r => +r[k]); return (v.reduce((a, b) => a + b, 0) / v.length).toFixed(1); };
  console.log('MEAN abs error (min): need', tot('need'), '| chronotype', tot('chrono'), '| energy phase', tot('phase'));
  await b.close();
})();
