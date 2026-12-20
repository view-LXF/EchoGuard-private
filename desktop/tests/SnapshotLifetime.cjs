// Exercise the functions embedded in the shipped page, including async decode.
// This test has no WebView, system clock, audio device, or network dependency.
'use strict';
const assert = require('node:assert/strict');
const vm = require('node:vm');
const html = require('node:fs').readFileSync('desktop/assets/desktop.html', 'utf8');
function section(start, stop) {
  const a = html.indexOf(start), b = html.indexOf(stop, a);
  assert.ok(a >= 0 && b > a, start);
  return html.slice(a, b);
}

let elapsed = 0, wall = 60000, decodeMs = 0;
const buttons = [{}, {}], tag = {}, text = {}, fill = {style:{}};
const duration = {textContent:'2.0s 快照'}, wave = {classList:{toggle(){}}};
const elements = new Map();
function el(id) {
  if (!elements.has(id)) elements.set(id, {classList:{remove(){},toggle(){}},
    replaceChildren(...children){this.children=children;},focus(){},showModal(){},close(){}});
  return elements.get(id);
}
const card = {
  dataset: {eventId:'current', cached:'1', deadline:'16000'},
  querySelector(key) {return {'.ttl-text':text, '.play-tag':tag, '.ttl-fill':fill, '.mini-wave':wave, '.snap-duration':duration}[key];},
  querySelectorAll(key) {assert.equal(key, '[data-replay]'); return buttons;}
};
// Compile the complete page script before exercising the selected functions.
new vm.Script(section('<script>', '</script>').slice('<script>'.length));
const started = [], messages = [], chimes=[];
let resume = async()=>{};
function oscillator(){
  return {type:'', frequency:{setValueAtTime(){}},connect:()=>({connect(){}}),
    start(){chimes.push('start');},stop(at){if(at==null)chimes.push('cancel');}};
}
const api = {
  token:0, toneGain:null, source:null, ctx:null, tel:{playingEventId:'current'},
  st:{events:[]}, serverSkewMs:0, editing:'', el, node:(tag,textContent)=>({textContent}),
  document:{querySelectorAll:s=>s==='#events .event'?[card]:[]}, Date:{now:()=>wall}, performance:{now:()=>elapsed},
  atob:()=>'', send:(key, body)=>messages.push([key, body.id]),
  audio:()=>({
    currentTime:0, resume:()=>resume(), createOscillator:oscillator,
    createGain:()=>({gain:{setValueAtTime(){},linearRampToValueAtTime(){},exponentialRampToValueAtTime(){}}}),
    decodeAudioData:async()=>{elapsed+=decodeMs;return {duration:5};},
    createBufferSource:()=>({connect:()=>({connect:()=>{}}),start:(...args)=>started.push(args)}),
    createStereoPanner:()=>({pan:{}})
  })
};
vm.runInNewContext(section('function approxServerNow()', 'function state(data)')+
    section('function category()', 'const commands=')+
    section('function stop(){', "el('testTone').onclick"), api);

async function run(){
  api.syncElapsed({serverMonoMs:1000});
  api.refreshEventCountdowns();
  assert.equal(tag.textContent, '正在回放');
  assert.ok(buttons.every(b=>!b.disabled));
  wall -= 60000;
  elapsed = 14999;
  api.syncElapsed({serverMonoMs:1000}); // stale telemetry
  assert.equal(api.snapshotRemaining(16000), 1);
  await api.play({id:'short',serverMonoMs:15999,expiresMonoMs:16000});
  assert.deepEqual(started[0], [0,0,.001]);
  elapsed++;
  api.refreshEventCountdowns();
  assert.equal(tag.textContent, '音频已过期');
  assert.equal(fill.style.width,'0.0%');
  assert.ok(buttons.every(b=>b.disabled));
  await api.play({id:'expired',serverMonoMs:16000,expiresMonoMs:16000});
  decodeMs = 500;
  await api.play({id:'slow',serverMonoMs:16000,expiresMonoMs:16500});
  assert.equal(started.length,1);
  assert.deepEqual(messages,[['audio_finished','expired'],['audio_finished','slow']]);
  await api.play({id:'demo',serverMonoMs:16500,expiresMonoMs:null});
  assert.deepEqual(started[1],[]);
  console.log('PASS desktop snapshot countdown, delayed decode, playback budget and independent audio');
  const failures=[];
  function verify(condition, detail){if(!condition)failures.push(detail);}
  verify(wave.hidden===true && !duration.textContent.includes('快照'),'expired snapshot UI');
  el('category').value='PERSONAL_NAME'; el('ttl').value='0'; api.category();
  verify(el('ttl').disabled===true && !el('ttl').required,'hidden invalid field blocks saving a name');
  el('category').value='QUEUE_NUMBER'; api.category();
  verify(el('ttl').disabled===false && el('ttl').required,'queue time validation lost');
  wall=61000;
  api.edit({id:'id',keyword:'A38',category:'QUEUE_NUMBER',expiresAtMs:120000,minutes:2});
  verify(Number(el('ttl').value)===1,'stale minutes in editor');
  verify(!el('ttlHint').hidden && el('ttlHint').textContent.includes('按原计划'),'missing original deadline');
  let payload;
  const send=api.send;
  api.send=(type,data)=>{payload=[type,data];};
  el('taskForm').reportValidity=()=>true;
  el('keyword').value='B39';
  el('taskForm').onsubmit({preventDefault(){}});
  verify(payload?.[0]==='add_task' && payload[1].keepDeadline===true,'word edit reset deadline');
  api.edit({id:'id',keyword:'A38',category:'QUEUE_NUMBER',expiresAtMs:120000,minutes:2});
  el('ttl').value='2'; el('ttl').oninput();
  el('taskForm').onsubmit({preventDefault(){}});
  verify(el('ttlHint').textContent==='从保存时开始计时。','renewal still shows original deadline');
  verify(payload[1].keepDeadline===false && Number(payload[1].ttl)===2,'explicit time edit ignored');
  api.send=send;
  verify(api.taskTimeLabel('排号',120000)==='排号 · 1 分钟后结束','task countdown stale');
  wall=120000;
  verify(api.taskTimeLabel('排号',120000)==='排号 · 已结束','expired task labelled active');
  let release;
  resume=()=>new Promise(resolve=>{release=resolve;});
  const pending=api.wakeChime({id:'old',keyword:'A38',serverMonoMs:16500});
  api.stop();
  release();
  await pending;
  verify(chimes.length===0,'late wake after clear');
  chimes.length=0; resume=async()=>{};
  await api.wakeChime({id:'current',keyword:'B39',serverMonoMs:16500});
  api.stop();
  verify(chimes.join(',')==='start,cancel','active wake not cancelled by clear');
  const first = {id:'first',title:'A38',transcript:'old',bannerUntilMs:elapsed+1000+12000};
  const next = {id:'next',title:'B39',transcript:'new',bannerUntilMs:elapsed+1000+12000};
  api.presentBanner(first);
  const oldDismiss=el('dismiss').onclick;
  api.presentBanner(next);
  oldDismiss();
  verify(!el('banner').hidden && el('bannerTitle').textContent==='B39','stale dismiss');
  wall=0; elapsed+=11999;
  api.refreshEventCountdowns();
  verify(!el('banner').hidden,'banner hidden too early');
  elapsed+=1;
  api.refreshEventCountdowns();
  verify(el('banner').hidden && el('miniText').children[0].textContent!=='B39' && !el('bannerTitle').textContent,'expired banner');
  await api.wakeChime({id:'late',serverMonoMs:16500});
  verify(chimes.join(',')==='start,cancel' && el('banner').hidden,'late wake resurrected');
  api.st.events=[{...next,bannerUntilMs:elapsed+13000}];
  api.updateBanner();
  el('dismiss').onclick();
  verify(el('banner').hidden && messages.at(-1).join(',')==='dismiss,next','dismiss did not name its event');
  assert.deepEqual(failures,[]);
  console.log('PASS hidden task deadlines, expired snapshot visuals and wake cancellation');
}
run().catch(error=>{console.error(error);process.exitCode=1;});
