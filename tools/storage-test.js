// Headless-Chrome checks for moving the journal from localStorage to the app's file (Bridge.loadData/saveData).
// Run: npm i puppeteer-core && node tools/storage-test.js web/index.html
const puppeteer=require('puppeteer-core'),http=require('http'),fs=require('fs');
const html=fs.readFileSync(process.argv[2]);
const srv=http.createServer((q,r)=>{r.setHeader('content-type','text/html');r.end(html)}).listen(8765);
const URL='http://localhost:8765/';
let ok=0,bad=0;const check=(n,c,d='')=>{console.log((c?'ok   ':'FAIL ')+n+(d?'  ('+d+')':''));c?ok++:bad++};
// mock native bridge; file + backups live in node, shared across reloads
function mockScript(state){return `(()=>{const st=${JSON.stringify(state)};
 const known={isNative:()=>true,loadData:()=>st.file||'',saveData:j=>{if(st.failSave)return false;st.file=j;window.__saves=(window.__saves||0)+1;window.__file=j;return true},
  listBackups:()=>JSON.stringify(st.backups?[{name:'nightwise-2026-12-19.json',size:1}]:[]),readBackup:()=>st.backups||'',saveBackup:j=>{window.__bk=j},saveToDownloads:(n,t)=>{window.__dl=[n,t.length];return true}};
 const A=new Proxy(known,{get:(o,k)=>k in o?o[k]:(()=>'')});window.Android=A;window.__NW_TEST__=1})()`}
(async()=>{
 const b=await puppeteer.launch({executablePath:'/usr/bin/google-chrome',args:['--no-sandbox']});
 const p=await b.newPage();p.on('pageerror',e=>console.log('PAGEERR',e.message));
 // 1. browser mode: build a big legacy journal with the old storage path
 await p.evaluateOnNewDocument(()=>{window.__NW_TEST__=1});await p.goto(URL);
 const legacy=await p.evaluate(()=>{__nw.sample();const S=__nw.S();S.sample=false;const base=S.nights.slice();let k=1;
  while(JSON.stringify(S).length<4.2e6){base.forEach(n=>{const c=JSON.parse(JSON.stringify(n));c.id=n.id+'_'+k;c.mv=Array.from({length:480},(_,i)=>+(Math.sin(i+k)*0.5+0.5).toFixed(3));c.bed-=k*base.length*864e5;c.wake-=k*base.length*864e5;S.nights.push(c)});k++}
  __nw.save();return {js:localStorage.getItem('nightwise.v1'),n:S.nights.length,csv:__nw.csv()}});
 check('legacy journal written to localStorage (browser mode)',JSON.parse(legacy.js).nights.length===legacy.n,(legacy.js.length/1e6).toFixed(1)+' MB, '+legacy.n+' nights');
 // 2. phone, first run after update: migrate
 const st={file:''};
 // evaluateOnNewDocument copies st at registration; use a fresh page per scenario instead
 const run=async(state,fn,ls)=>{const q=await b.newPage();q.on('pageerror',e=>console.log('PAGEERR',e.message));await q.evaluateOnNewDocument(s=>eval(s),mockScript(state));
  await q.goto(URL+'?blank');if(ls!==undefined)await q.evaluate(v=>{localStorage.clear();if(v!==null)localStorage.setItem('nightwise.v1',v)},ls);await q.reload({waitUntil:'load'});await new Promise(r=>setTimeout(r,500));
  const out=await q.evaluate(fn);await q.close();return out};
 const grab=()=>{const S=__nw.S();return {file:window.__file||'',ls:localStorage.getItem('nightwise.v1'),n:S.nights.length,saves:window.__saves||0,csv:__nw.csv(),leaf:window.SeedlingAdapter.summary()}};
 let r=await run({file:''},grab,legacy.js);
 const L=JSON.parse(legacy.js),F=r.file&&JSON.parse(r.file);
 check('migration copies every night to the file',F&&F.nights.length===legacy.n&&JSON.stringify(F.nights)===JSON.stringify(L.nights));
 check('migrated file is identical to the old journal',r.file===legacy.js||JSON.stringify(F)===JSON.stringify(L));
 check('nothing lost in memory',r.n===legacy.n);
 const sl=JSON.parse(r.ls);
 check('localStorage drops to a small summary',sl.slim===1&&sl.nights.length===legacy.n&&r.ls.length<legacy.js.length/5,(r.ls.length/1e3).toFixed(0)+' KB');
 check('Leaf summary still counts every night',r.leaf.nights_logged===L.nights.filter(n=>n.bed&&n.wake).length,String(r.leaf.nights_logged));
 check('CSV export unchanged',r.csv===legacy.csv);
 // 3. next launch: reads from the file, no rewrite
 r=await run({file:legacy.js},grab,r.ls);
 check('next launch loads from the file without rewriting',r.n===legacy.n&&r.saves===0&&r.csv===legacy.csv);
 // 4. a save goes to the file, past 5 MB
 r=await run({file:legacy.js},()=>{const S=__nw.S();const c=JSON.parse(JSON.stringify(S.nights[0]));for(let i=0;i<500;i++){const d=JSON.parse(JSON.stringify(c));d.id='x'+i;d.mv=Array.from({length:480},(_,j)=>+(Math.cos(i+j)*0.5+0.5).toFixed(3));d.wake-=9e12+i*864e5;d.bed-=9e12+i*864e5;S.nights.push(d)}__nw.save();
  return {f:(window.__file||'').length,n:S.nights.length,ok:JSON.parse(window.__file).nights.length===S.nights.length,ls:localStorage.getItem('nightwise.v1').length}},JSON.stringify({slim:1,nights:[]}));
 check('saves past 5 MB go to the file',r.ok&&r.f>5.2e6,(r.f/1e6).toFixed(1)+' MB file, '+(r.ls/1e3).toFixed(0)+' KB in localStorage');
 // 5. file save fails: localStorage keeps the full journal
 r=await run({file:'',failSave:true},grab,legacy.js);
 check('if the file cannot be written, localStorage keeps the full journal',r.ls===legacy.js&&r.n===legacy.n);
 // 6. crash after the file was written but before the summary: newer localStorage wins only if newer
 const older=JSON.stringify(Object.assign(JSON.parse(legacy.js),{updated:1,nights:L.nights.slice(0,3)}));
 r=await run({file:legacy.js},grab,older);
 check('older full localStorage never overrides the file',r.n===legacy.n&&JSON.parse(r.ls).slim===1);
 const newer=JSON.stringify(Object.assign(JSON.parse(legacy.js),{updated:Date.now()+1e6}));
 r=await run({file:older},grab,newer);
 check('newer full localStorage (missed file save) is copied to the file',r.n===legacy.n&&JSON.parse(r.file).nights.length===legacy.n);
 // 7. file lost, summary present: restore newest daily backup
 const bk=JSON.stringify({nights:L.nights,checks:L.checks,settings:L.settings});
 r=await run({file:'',backups:bk},grab,sl&&JSON.stringify(sl));
 check('journal file lost: newest daily backup restored',r.n===legacy.n&&JSON.parse(r.file).nights.length===legacy.n);
 // 8. fresh install
 r=await run({file:''},grab,null);
 check('fresh install starts empty and writes nothing',r.n===0&&r.saves===0);
 // 9. daily backups still run
 r=await run({file:legacy.js},async()=>{await new Promise(x=>setTimeout(x,2600));return {bk:!!window.__bk&&JSON.parse(window.__bk).nights.length,dl:window.__dl}},JSON.stringify({slim:1,nights:[]}));
 // autoBackup runs 2 s after a save; trigger one
 r=await (async()=>{const q=await b.newPage();await q.evaluateOnNewDocument(s=>eval(s),mockScript({file:legacy.js}));await q.goto(URL);await q.evaluate(()=>{localStorage.removeItem('nw.lastBackup');__nw.save()});await new Promise(x=>setTimeout(x,2600));
  const o=await q.evaluate(()=>({bk:window.__bk&&JSON.parse(window.__bk).nights.length,dl:window.__dl}));await q.close();return o})();
 check('daily backup and Downloads CSV still written',r.bk===legacy.n&&r.dl&&/^nightwise-backup-/.test(r.dl[0]),JSON.stringify(r.dl));
 console.log(bad?`FAILED ${bad}`:`ALL ${ok} OK`);await b.close();srv.close();process.exit(bad?1:0)})();
