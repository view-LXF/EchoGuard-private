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
const card = {
  dataset: {eventId:'current', cached:'1', deadline:'16000'},
  querySelector(key) {return {'.ttl-text':text, '.play-tag':tag, '.ttl-fill':fill}[key];},
  querySelectorAll(key) {assert.equal(key, '[data-replay]'); return buttons;}
};
// Compile the complete page script before exercising the selected functions.
new vm.Script(section('<script>', '</script>').slice('<script>'.length));
const started = [], messages = [];
const api = {
  token:0, toneGain:null, source:null, tel:{playingEventId:'current'},
  document:{querySelectorAll:()=>[card]}, Date:{now:()=>wall}, performance:{now:()=>elapsed},
  atob:()=>'', send:(key, body)=>messages.push([key, body.id]),
  stop:()=>{api.token++;},
  audio:()=>({
    resume:async()=>{}, decodeAudioData:async()=>{elapsed+=decodeMs;return {duration:5};},
    createBufferSource:()=>({connect:()=>({connect:()=>{}}),start:(...args)=>started.push(args)}),
    createStereoPanner:()=>({pan:{}})
  })
};
vm.runInNewContext(section('let elapsedOffset =', 'function state(data)')+
    section('async function play(m)', "el('testTone').onclick"), api);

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
}
run().catch(error=>{console.error(error);process.exitCode=1;});
