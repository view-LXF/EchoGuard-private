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
  assert.deepEqual(failures,[]);
  console.log('PASS hidden task deadlines, expired snapshot visuals and wake cancellation');
}
run().catch(error=>{console.error(error);process.exitCode=1;});
