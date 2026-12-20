// Headless-Chrome checks for how the 1.4 features fit together (tile, weekly notice, widget, vitals, journal file).
// Run: npm i puppeteer-core && node tools/stability-test.js web/index.html
const puppeteer=require('puppeteer-core'),http=require('http'),fs=require('fs');
const html=fs.readFileSync(process.argv[2]);
const srv=http.createServer((q,r)=>{r.setHeader('content-type','text/html');r.end(html)}).listen(8767);
let ok=0,bad=0;const check=(n,c,d='')=>{console.log((c?'ok   ':'FAIL ')+n+(d?'  ('+d+')':''));c?ok++:bad++};
const D=864e5;
(async()=>{
 const b=await puppeteer.launch({executablePath:process.env.CHROME||'/usr/bin/google-chrome',args:['--no-sandbox']});
 const p=await b.newPage();const errs=[];p.on('pageerror',e=>errs.push(e.message));
 await p.evaluateOnNewDocument(()=>{window.__NW_TEST__=1;window.__calls=[];let st={active:false};
  const known={isNative:()=>true,loadData:()=>window.__file||'',saveData:j=>{window.__file=j;return true},hcAvailable:()=>true,trackingState:()=>JSON.stringify(st),
   canExactAlarms:()=>true,liveLevels:()=>'{}',startTracking:(e,w)=>{st={active:true,start:Date.now(),alarmEnd:e,window:w,stoppedAt:0};window.__calls.push(['startTracking',e,w])}};
  window.__setState=s=>{st=s};
  window.Android=new Proxy(known,{get:(o,k)=>k in o?o[k]:((...a)=>{window.__calls.push([k,...a]);return ''})})});
 await p.goto('http://localhost:8767/');await new Promise(r=>setTimeout(r,600));
 await p.evaluate(()=>{__nw.sample();const S=__nw.S();S.sample=false;S.settings.onboarded=true;S.nights=S.nights.filter(x=>x.wake<Date.now());__nw.save()});

 // Weekly notice: the counts sent to the phone agree with whether Tonight shows a summary, on every Monday of the sample.
 const wk=await p.evaluate(D=>{const out=[];const S=__nw.S(),last=Math.max(...S.nights.map(x=>x.wake));
  for(let k=0;k<3;k++){const d=new Date(last-k*7*D);d.setDate(d.getDate()-((d.getDay()+6)%7));d.setHours(9,0,0,0);const t=d.getTime();
   const s=__nw.week(t),c=__nw.weekCounts(t)[0].split(':');out.push([new Date(t).toDateString(),!!s,s?s.n:0,+c[1]])}
  // Thin a week down to 2 nights: no summary, and the count says so too.
  const d=new Date(last);d.setDate(d.getDate()-((d.getDay()+6)%7)+7);d.setHours(9,0,0,0);const mon=d.getTime(),P0=mon-7*D;
  const keep=[];S.nights=S.nights.filter(x=>{const e=x.wake-12*36e5;if(e>=P0&&e<mon){keep.push(x);return keep.length<=2}return true});
  const thin=[!!__nw.week(mon),+__nw.weekCounts(mon)[0].split(':')[1]];
  return {out,thin}},D);
 wk.out.forEach(r=>check(`weekly counts match the summary, week to ${r[0]}`,(r[3]>=3)===r[1]&&(!r[1]||r[3]===r[2]),`summary ${r[1]?r[2]+' nights':'none'}, sent ${r[3]}`));
 check('a week with 2 nights: no summary, count 2',wk.thin[0]===false&&wk.thin[1]===2,JSON.stringify(wk.thin));
 const dism=await p.evaluate(D=>{const S=__nw.S(),last=Math.max(...S.nights.map(x=>x.wake)),d=new Date(last);d.setDate(d.getDate()-((d.getDay()+6)%7));d.setHours(9,0,0,0);const t=d.getTime(),s=__nw.week(t);if(!s)return null;
  S.settings.weekSeen=s.key;return [!!__nw.week(t),+__nw.weekCounts(t)[0].split(':')[1]]},D);
 check('a dismissed summary sends 0, so no notice',dism&&dism[0]===false&&dism[1]===0,JSON.stringify(dism));
 await p.evaluate(()=>{delete __nw.S().settings.weekSeen;__nw.save();window.nwShow('rhythm');window.nwShow('tonight')});
 const sent=await p.evaluate(()=>window.__calls.filter(c=>c[0]==='setWeekNights').map(c=>c[1]));
 check('the counts reach the phone',sent.length>0&&/^\d{4}-\d\d-\d\d:\d+,\d{4}-\d\d-\d\d:\d+$/.test(sent[sent.length-1]),sent[sent.length-1]);

 // Quick Settings tile with last night recorded but not saved: never starts a new night over it.
 await p.evaluate(()=>{window.__calls.length=0;__setState({active:true,start:Date.now()-8*36e5,alarmEnd:0,window:0,stoppedAt:Date.now()-6e4});window.nwTrackNow()});
 await new Promise(r=>setTimeout(r,200));
 const tile=await p.evaluate(()=>({started:window.__calls.some(c=>c[0]==='startTracking'),stopBtn:!!document.querySelector('#qStop'),toast:document.body.innerText.includes('Save last night first')}));
 check('tile: unsaved night is kept (no new start)',!tile.started);
 check('tile: points at "Review and save it"',tile.stopBtn&&tile.toast,JSON.stringify(tile));
 // …and with nothing pending it starts straight away.
 await p.evaluate(()=>{window.__calls.length=0;__setState({active:false});window.nwTrackNow()});
 check('tile: starts tracking when nothing is pending',await p.evaluate(()=>window.__calls.some(c=>c[0]==='startTracking')));

 // Vitals arriving for a night are kept in the journal file.
 const vit=await p.evaluate(()=>{const S=__nw.S(),L=S.nights[S.nights.length-1];
  window.nwVitals(JSON.stringify({ok:true,granted:true,nights:[{id:L.id,t0:L.bed,hr:Array.from({length:90},(_,i)=>58+(i%7)),hrv:[[L.bed+36e5,44]],spo2:[[L.bed+36e5,95],[L.bed+72e5,96],[L.bed+108e5,94]],rr:[[L.bed+36e5,14]]}]}));
  const F=JSON.parse(window.__file||'{}'),f=(F.nights||[]).find(x=>x.id===L.id);return {mem:!!(L.vt&&L.vt.s&&L.vt.s.hr),file:!!(f&&f.vt&&f.vt.s&&f.vt.s.hr)}});
 check('watch vitals saved to the journal file',vit.mem&&vit.file,JSON.stringify(vit));
 check('no page errors',!errs.length,errs.join(' | '));
 console.log(bad?`${bad} FAILED, ${ok} OK`:`ALL ${ok} OK`);await b.close();srv.close();process.exit(bad?1:0);
})();
