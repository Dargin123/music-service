const {test} = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');
const code = fs.readFileSync(path.join(__dirname, '../core/static/search.js'), 'utf8');
const settle = () => new Promise(resolve => setImmediate(resolve));

function searchBox(playlist = null) {
  const events = {}, timers = new Map(), requests = [], urls = [];
  let clock = 0;
  const results = {isConnected:true, innerHTML:'initial', state:null, setAttribute(){}, removeAttribute(){}, querySelector(){return this.state;}};
  const status = {textContent:''};
  const form = {isConnected:true, action:'https://music.test/catalog/', fields:[['q','first'],['genre','Rap']],
    parentElement:{querySelector:selector => selector === '#search-results' ? results : selector === '#live-search-status' ? status : null}};
  form.closest = selector => selector === '[data-playlist-page]' ? playlist : form;
  form.getAttribute = name => name === 'action' ? form.action : null;
  const target = {tagName:'INPUT', name:'q', closest:() => form};
  const context = {
    URL, URLSearchParams, AbortController, Event,
    FormData: function(form) {return form.fields;},
    location:{href:form.action},
    document:{addEventListener:(type, callback) => {events[type] = callback;}, dispatchEvent(){}},
    window:{addEventListener(){}},
    history:{replaceState:(state,title,url) => urls.push(String(url))},
    setTimeout(callback){const id = ++clock; timers.set(id, callback); return id;},
    clearTimeout(id){timers.delete(id);},
    fetch(url, options){return new Promise((resolve,reject) => requests.push({url:String(url), options, resolve, reject}));}
  };
  vm.runInNewContext(code, context);
  return {form,results,status,requests,urls,
    input(value, isComposing=false){form.fields[0][1] = value; events.input({target, isComposing});},
    compositionEnd(){events.compositionend({target});},
    change(){events.change({target:{tagName:'SELECT',closest:()=>form}});},
    playlistSettled(){events['music:playlist-settled']({target:playlist});},
    flush(){for (const [id, callback] of timers) {timers.delete(id); callback();}},
    submit(){let prevented=false; events.submit({target:form, preventDefault(){prevented=true;}}); return prevented;},
    respond(index, html){requests[index].resolve({ok:true, headers:{get:()=> 'text/html'}, text:async()=>html});}
  };
}

test('debounce sends only final input and preserves filters', async () => {
  const p = searchBox(); p.input('a'); p.input('ab'); p.input('artist'); p.flush();
  assert.equal(p.requests.length, 1);
  const url = new URL(p.requests[0].url);
  assert.equal(url.searchParams.get('q'), 'artist');
  assert.equal(url.searchParams.get('genre'), 'Rap');
  p.respond(0, 'artist results'); await settle();
  assert.equal(p.results.innerHTML, 'artist results');
});

test('old response cannot overwrite newer search even if abort is ignored', async () => {
  const p = searchBox(); p.input('old'); p.flush(); p.input('new'); p.flush();
  assert.equal(p.requests[0].options.signal.aborted, true);
  p.respond(1, 'new results'); await settle();
  p.respond(0, 'old results'); await settle();
  assert.equal(p.results.innerHTML, 'new results');
  assert.equal(p.urls.length, 1);
  assert.equal(new URL(p.urls[0]).searchParams.get('q'), 'new');
});

test('detached search cannot change another page and explicit submit is handled', async () => {
  const p = searchBox(); assert.equal(p.submit(), true);
  p.form.isConnected = false; p.respond(0, 'late'); await settle();
  assert.equal(p.results.innerHTML, 'initial');
  assert.equal(p.urls.length, 0);
});

test('select changes search immediately and clearing q preserves sort but resets pagination', async () => {
  const p = searchBox();
  p.form.action += '?page=5'; p.form.fields = [['q',''],['sort','artist']];
  p.change();
  assert.equal(p.requests.length, 1);
  const url = new URL(p.requests[0].url);
  assert.equal(url.searchParams.get('q'), '');
  assert.equal(url.searchParams.get('sort'), 'artist');
  assert.equal(url.searchParams.has('page'), false);
  p.respond(0, 'all sorted tracks'); await settle();
  assert.equal(p.results.innerHTML, 'all sorted tracks');
});

test('composition cancels older work and searches only after completed input', async () => {
  const p = searchBox(); p.input('old'); p.flush();
  p.input('partial', true); p.flush();
  assert.equal(p.requests.length, 1);
  p.respond(0, 'old results'); await settle();
  assert.equal(p.results.innerHTML, 'initial');
  p.compositionEnd(); p.flush();
  assert.equal(p.requests.length, 2);
});

test('search waits for playlist edits and updates revision and manual order together', async () => {
  let busy = false;
  const total = {textContent:'3'};
  const playlist = {dataset:{revision:'1',manual:'true'}, getAttribute:()=>String(busy), querySelector:()=>total};
  const p = searchBox(playlist); p.input('track'); p.flush();
  busy = true; p.respond(0, 'stale'); await settle();
  assert.equal(p.results.innerHTML, 'initial');
  busy = false; playlist.dataset.revision = '2'; p.playlistSettled();
  assert.equal(p.requests.length, 2);
  p.results.state = {dataset:{revision:'2',manual:'false',totalCount:'4'}};
  p.respond(1, 'fresh filtered tracks'); await settle();
  assert.equal(p.results.innerHTML, 'fresh filtered tracks');
  assert.equal(playlist.dataset.manual, 'false');
  assert.equal(playlist.dataset.revision, '2');
  assert.equal(total.textContent, '4');
});
