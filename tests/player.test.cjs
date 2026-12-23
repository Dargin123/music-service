const {test} = require('node:test');
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const path = require('node:path');
const source = fs.readFileSync(path.join(__dirname, '../core/static/player.js'), 'utf8');

function player(count = 3, options = {}) {
  const nodes = new Map(), handlers = {}, windowHandlers = {}, audios = [], requests = [];
  const storage = options.storage || new Map(), account = options.account || '1';
  let now = 1700000000000;
  let rowsVisible = true;
  class Element {
    constructor() { this.events = {}; this.dataset = {}; this.attributes = {}; this.value = 0; this.styles = {}; this.style = {setProperty:(name,value)=>{this.styles[name]=value;}}; }
    addEventListener(name, callback) { (this.events[name] ??= []).push(callback); }
    emit(name, data={}) { for (const cb of this.events[name] ?? []) cb({target:this,...data}); }
    setAttribute(name, value) { this.attributes[name] = value; }
    removeAttribute(name) { delete this.attributes[name]; if (name === 'src') this.src = ''; }
    replaceChildren() {}
    append() {}
    replaceWith(other) { nodes.set('audio', other); }
  }
  class Audio extends Element {
    constructor() { super(); this.src = ''; this.paused = true; this.volume = .8; this.muted = false; this.playbackRate = 1; this.currentTime = 0; this.loads = 0; audios.push(this); }
    load() { this.loads++; this.currentTime = 0; this.error = null; }
    pause() { this.paused = true; this.emit('pause'); }
    play() { this.paused = false; this.emit('play'); this.emit('playing'); return Promise.resolve(); }
  }
  class Form extends Element {
    constructor(footer=false) {
      super(); this.footer=footer; this.action = {value:'like'}; this.button = new Element(); this.output = new Element();
    }
    getAttribute(name) { return this.attributes[name] || (name === 'action' ? 'https://music.test/tracks/1/like/' : name === 'method' ? 'post' : null); }
    closest(selector) { return selector === 'main' ? (this.footer ? null : {}) : {dataset:{trackId:'1'}}; }
    matches(selector) { return selector === '[data-like-form]'; }
    querySelector(selector) { return selector === 'button' ? this.button : selector === '[name=action]' ? this.action : this.output; }
  }
  const likeForm = new Form();
  const footerLike = new Form(true);
  nodes.set('player-like-form', footerLike);
  nodes.set('audio', new Audio());
  nodes.get('audio').dataset.resolveUrl = '/api/v1/playback/resolve/';
  nodes.get('audio').dataset.waveUrl = '/wave/';
  nodes.set('player', Object.assign(new Element(), {hidden:true}));
  const buttons = Array.from({length:count}, (_, i) => {
    const button = new Element();
    button.dataset = {id:String(i+1), audioVersion:'a'.repeat(64), likeUrl:`https://music.test/tracks/${i+1}/like/`, liked:'false', src:`/stream/${i}`, title:`Track ${i}`, artist:'Artist', genre:i === 0 ? 'Rap' : '', cover:'/cover'};
    button.closest = selector => selector === '[data-play-track]' ? button : null;
    return button;
  });
  const context = {
    Audio, console, URL, navigator:{}, Date:class extends Date { static now() { return now; } },
    DOMParser:class { parseFromString(page) { return page; } },
    localStorage:{
      getItem(key) { if(options.blockedStorage)throw new Error('blocked');return storage.get(key) ?? null; },
      setItem(key,value) { if(options.blockedStorage)throw new Error('blocked');storage.set(key,String(value)); }
    },
    location:{pathname:'/catalog/', origin:'https://music.test', href:'https://music.test/catalog/?q=artist'},
    HTMLFormElement:Form,
    FormData:class { constructor(form) { this.action = form.action.value; } get(name) { return name === 'action' ? this.action : null; } },
    fetch(url, options) { return new Promise((resolve,reject) => requests.push({url:String(url),options,resolve,reject})); },
    document:{
      body:{dataset:{account}},
      getElementById(id) { if (!nodes.has(id)) nodes.set(id,new Element()); return nodes.get(id); },
      querySelectorAll:selector => {
        if (selector.includes('data-play-track')) return rowsVisible ? buttons : [];
        if (selector.includes('data-like-form')) {
          const id = selector.match(/data-track-id="([^"]+)"/)[1];
          return [...(rowsVisible && id === '1' ? [likeForm] : []), ...(footerLike.dataset.likeTrackId === id ? [footerLike] : [])];
        }
        return [];
      },
      querySelector:selector => {
        if (selector === '[data-wave-disabled]' && options.waveDisabled) return {};
        if (selector === 'main [data-playback-next]' && options.nextPage) return {getAttribute:() => options.nextPage};
        return null;
      },
      createElement:()=>new Element(),
      addEventListener(name, callback) { (handlers[name] ??= []).push(callback); }
    },
    window:{addEventListener(name,callback) { (windowHandlers[name] ??= []).push(callback); }},
    Math:Object.assign(Object.create(Math), {random:()=>.9})
  };
  vm.runInNewContext(source, context);
  return {
    audios, nodes, likeForm, footerLike, requests, storage,
    saved() { return JSON.parse(storage.get(`music-playback-v1-${account}`) || 'null'); },
    advance(ms) { now += ms; },
    pageHide() { for(const callback of windowHandlers.pagehide || [])callback(); },
    background() { context.document.visibilityState='hidden';for(const callback of handlers.visibilitychange || [])callback(); },
    hideRows() {rowsVisible=false;},
    submitLike(footer=false) {
      const event = {target:footer ? footerLike : likeForm,defaultPrevented:false,preventDefault(){this.defaultPrevented=true;}};
      const tasks = handlers.submit.map(callback => callback(event));
      return {prevented:event.defaultPrevented, done:Promise.all(tasks)};
    },
    start(index = 0) { for (const cb of handlers.click) cb({target:buttons[index]}); },
    startList() {
      const button = new Element();button.dataset.playList='/album-tracks/';
      button.closest=selector=>selector==='[data-play-list]' ? button : null;
      return {button,done:Promise.all(handlers.click.map(callback=>callback({target:button})))};
    },
    startWave() {
      const button = new Element(); button.dataset.playWave = '/wave/';
      button.closest = selector => selector === '[data-play-wave]' ? button : null;
      return Promise.all(handlers.click.map(callback => callback({target:button})));
    },
    click(id) { nodes.get(id).emit('click'); },
    active:()=>nodes.get('audio')
  };
}

test('wave continues at the end, excludes played IDs and ignores a late refill after leaving', async () => {
  const p = player();
  const start = p.startWave();
  p.requests[0].resolve({ok:true, json:async()=>({account:'1', tracks:resolvedTracks([1,2])})});
  await start;
  assert.equal(p.saved().wave, true);
  p.click('player-next');
  const refill = p.requests.find(request => request.url.includes('/wave/?exclude=1%2C2'));
  assert.ok(refill);
  p.active().emit('ended');
  refill.resolve({ok:true, json:async()=>({account:'1', tracks:resolvedTracks([3])})});
  await new Promise(setImmediate);
  assert.equal(p.nodes.get('player-title').textContent,'Track 2');
  const late = p.requests.find(request => request.url.includes('/wave/?exclude=1%2C2%2C3'));
  assert.ok(late);
  p.start(0);
  late.resolve({ok:true, json:async()=>({account:'1', tracks:resolvedTracks([2])})});
  await new Promise(setImmediate);
  assert.equal(p.nodes.get('player-title').textContent,'Track 0');
  assert.equal(p.saved().wave, undefined);
});

test('finishing a list starts the wave automatically and excludes the completed queue', async () => {
  const p = player(1), list = p.startList();
  p.requests[0].resolve({ok:true, json:async()=>({account:'1', tracks:resolvedTracks([1,2])})});
  await list.done;
  p.active().emit('ended');
  assert.equal(p.nodes.get('player-title').textContent, 'Track 1');
  assert.equal(p.requests.some(r => r.url.includes('/wave/')), false);
  p.active().emit('ended');
  const wave = p.requests.find(r => r.url.includes('/wave/'));
  assert.equal(new URL(wave.url).searchParams.get('exclude'), '1,2');
  wave.resolve({ok:true, json:async()=>({account:'1', tracks:resolvedTracks([4,5])})});
  await new Promise(setImmediate);
  assert.equal(p.nodes.get('player-title').textContent, 'Track 3');
  assert.equal(p.active().paused, false);
  assert.equal(p.saved().wave, true);
});

test('a shuffled queue plays each track once before switching to the wave', () => {
  const p = player();
  p.start(); p.click('shuffle');
  p.active().emit('ended');
  assert.equal(p.saved().trackId, 3);
  p.active().emit('ended');
  assert.equal(p.saved().trackId, 2);
  p.active().emit('ended');
  assert.equal(new URL(p.requests[0].url).searchParams.get('exclude'), '1,3,2');
});

test('repeat and disabled personalization prevent automatic wave playback', () => {
  const repeated = player(1);
  repeated.start(); repeated.click('repeat'); repeated.active().emit('ended');
  assert.equal(repeated.requests.length, 0);
  const disabled = player(1, {waveDisabled:true});
  disabled.start(); disabled.active().emit('ended');
  assert.equal(disabled.requests.length, 0);
});

test('a new selection wins over a pending automatic wave', async () => {
  const p = player(2);
  p.start(1); p.active().emit('ended');
  const wave = p.requests[0];
  p.start();
  wave.resolve({ok:true, json:async()=>({account:'1', tracks:resolvedTracks([3])})});
  await new Promise(setImmediate);
  assert.equal(p.saved().trackId, 1);
  assert.equal(p.saved().wave, undefined);
});

test('the end of the previous queue does not cancel a requested list', async () => {
  const p = player(1); p.start();
  const list = p.startList();
  p.active().emit('ended');
  assert.equal(p.requests.length, 1);
  p.requests[0].resolve({ok:true, json:async()=>({account:'1', tracks:resolvedTracks([2,3])})});
  await list.done;
  assert.equal(p.saved().trackId, 2);
});

test('paged results retain their filters and finish later tracks before the wave', async () => {
  const p = player(1, {nextPage:'?q=artist&page=2'});
  p.start();
  assert.equal(p.saved().nextPage, 'https://music.test/catalog/?q=artist&page=2');
  p.active().emit('ended');
  assert.equal(p.requests[0].url, p.saved().nextPage);
  const track = resolvedTracks([2])[0];
  const page = {
    body:{dataset:{account:'1'}},
    querySelector:selector => selector === 'main' ? {} : null,
    querySelectorAll:() => [{dataset:{...track, artistLinks:'[]'}}]
  };
  p.requests[0].resolve({ok:true, text:async() => page});
  await new Promise(setImmediate);
  assert.deepEqual(p.saved().ids, [1,2]);
  assert.equal(p.saved().trackId, 2);
  assert.equal(p.requests.some(r => r.url.includes('/wave/')), false);
  p.active().emit('ended');
  assert.equal(new URL(p.requests.find(r => r.url.includes('/wave/')).url).searchParams.get('exclude'), '1,2');
});

test('timeline previews without seeking and seeks accurately with input', () => {
  const p = player(); p.start();
  const audio=p.active(), seek=p.nodes.get('seek'), progress=p.nodes.get('player-progress');
  assert.equal(seek.disabled,true);
  audio.duration=240; audio.currentTime=60; audio.emit('loadedmetadata');
  assert.equal(seek.disabled,false);
  assert.equal(progress.styles['--progress'],'25%');
  assert.equal(seek.attributes['aria-valuetext'],'1:00 / 4:00');
  seek.getBoundingClientRect=()=>({left:100,width:400});
  seek.emit('pointermove',{clientX:300});
  assert.equal(p.nodes.get('seek-preview').textContent,'2:00');
  assert.equal(audio.currentTime,60);
  seek.emit('pointermove',{clientX:900});
  assert.equal(p.nodes.get('seek-preview').textContent,'4:00');
  seek.value=75; seek.emit('input');
  assert.equal(audio.currentTime,180);
  assert.equal(progress.styles['--progress'],'75%');
  audio.duration=Infinity; audio.emit('durationchange');
  assert.equal(seek.disabled,true);
  seek.value=50; seek.emit('input');
  assert.equal(audio.currentTime,180);
});

function playbackSnapshot(overrides={}) {
  return {version:1, account:'1', trackId:1, audioVersion:'a'.repeat(64), position:65,
    ids:[1,2,3], shuffle:false, repeat:0, ...overrides};
}

test('play album uses the full ordered server queue rather than visible page rows', async () => {
  const p=player(1);p.click('shuffle');const task=p.startList();
  assert.equal(task.button.disabled,true);
  p.requests[0].resolve({ok:true,redirected:false,json:async()=>({account:'1',tracks:resolvedTracks([3,2,1])})});
  await task.done;
  assert.equal(p.nodes.get('player-title').textContent,'Track 2');
  assert.deepEqual(p.saved().ids,[3,2,1]);
  assert.equal(p.nodes.get('shuffle').attributes['aria-pressed'],'false');
  p.click('player-next');assert.equal(p.nodes.get('player-title').textContent,'Track 1');
  assert.equal(task.button.disabled,false);
});

test('late album load cannot override an explicit track selection', async () => {
  const p=player(),task=p.startList();p.start(1);
  p.requests[0].resolve({ok:true,redirected:false,json:async()=>({account:'1',tracks:resolvedTracks([3,2,1])})});
  await task.done;
  assert.equal(p.nodes.get('player-title').textContent,'Track 1');
});
function resolvedTracks(ids=[1,2,3], audioVersion='a'.repeat(64)) {
  return ids.map(id=>({id:String(id),audioVersion,src:`/stream/${id-1}`,title:`Track ${id-1}`,
    artist:'Artist',genre:'Rap',cover:'/cover',liked:false,likeUrl:`/tracks/${id}/like/`,historyUrl:`/tracks/${id}/played/`}));
}
async function resolvePlayback(p, tracks=resolvedTracks()) {
  p.requests[0].resolve({ok:true,redirected:false,json:async()=>({account:'1',tracks})});
  await new Promise(setImmediate);
}

test('position is throttled during playback and flushed on pause, seek, background and exit', () => {
  const p=player();p.start();const a=p.active();a.duration=240;
  a.currentTime=12;a.emit('timeupdate');assert.equal(p.saved().position,0);
  p.advance(5001);a.emit('timeupdate');assert.equal(p.saved().position,12);
  a.currentTime=18;a.pause();assert.equal(p.saved().position,18);
  const seek=p.nodes.get('seek');seek.value=25;seek.emit('input');assert.equal(p.saved().position,60);
  a.currentTime=72;p.background();assert.equal(p.saved().position,72);
  a.currentTime=80;p.pageHide();assert.equal(p.saved().position,80);
});

test('reload restores fresh metadata, queue and modes paused without recording a play', async () => {
  const storage=new Map([['music-playback-v1-1',JSON.stringify(playbackSnapshot({shuffle:true,repeat:1}))]]);
  const p=player(3,{storage});
  assert.equal(p.requests[0].url,'/api/v1/playback/resolve/');
  assert.deepEqual(JSON.parse(p.requests[0].options.body),{ids:[1,2,3]});
  await resolvePlayback(p);
  const a=p.active();assert.equal(a.paused,true);assert.equal(p.nodes.get('player').hidden,false);
  assert.equal(p.requests.length,1);assert.equal(p.nodes.get('player-title').textContent,'Track 0');
  assert.equal(p.nodes.get('shuffle').attributes['aria-pressed'],'true');
  assert.equal(p.nodes.get('repeat').dataset.repeat,'1');
  p.pageHide();assert.equal(p.saved().position,65);
  a.duration=240;a.emit('loadedmetadata');assert.equal(a.currentTime,65);
  assert.equal(p.nodes.get('player-toggle').attributes['aria-label'],'Воспроизвести');
  p.click('player-toggle');assert.equal(a.paused,false);
  assert.equal(p.requests[1].url,'/tracks/1/played/');
});

test('late restore responses do not replace a track selected by the user', async () => {
  const p=player(3,{storage:new Map([['music-playback-v1-1',JSON.stringify(playbackSnapshot())]])});
  p.start(1);const active=p.active();await resolvePlayback(p);
  assert.equal(p.active(),active);assert.equal(p.nodes.get('player-title').textContent,'Track 1');
  assert.equal(p.active().paused,false);assert.equal(p.saved().trackId,2);
});

test('missing active tracks clear saved state and missing queue members are dropped', async () => {
  const p=player(3,{storage:new Map([['music-playback-v1-1',JSON.stringify(playbackSnapshot())]])});
  await resolvePlayback(p,[]);assert.equal(p.saved(),null);assert.equal(p.nodes.get('player').hidden,true);
  const q=player(3,{storage:new Map([['music-playback-v1-1',JSON.stringify(playbackSnapshot())]])});
  await resolvePlayback(q,resolvedTracks([1,3]));assert.deepEqual(q.saved().ids,[1,3]);
});

test('changed audio and positions beyond the track end restart from zero', async () => {
  const p=player(3,{storage:new Map([['music-playback-v1-1',JSON.stringify(playbackSnapshot())]])});
  await resolvePlayback(p,resolvedTracks([1,2,3],'b'.repeat(64)));
  assert.equal(p.saved().position,0);assert.equal(p.active().paused,true);
  const q=player(3,{storage:new Map([['music-playback-v1-1',JSON.stringify(playbackSnapshot({position:999}))]])});
  await resolvePlayback(q);q.active().duration=240;q.active().emit('loadedmetadata');
  assert.equal(q.active().currentTime,0);assert.equal(q.saved().position,0);
});

test('accounts are isolated and malformed or blocked browser storage cannot break playback', () => {
  const storage=new Map([['music-playback-v1-1',JSON.stringify(playbackSnapshot())]]);
  const other=player(3,{storage,account:'2'});assert.equal(other.requests.length,0);other.start();
  assert.equal(other.saved().account,'2');assert.equal(JSON.parse(storage.get('music-playback-v1-1')).position,65);
  for(const value of ['{bad json',JSON.stringify(playbackSnapshot({position:-1})),JSON.stringify(playbackSnapshot({ids:[1,'2']}))]) {
    const p=player(3,{storage:new Map([['music-playback-v1-1',value]])});
    assert.equal(p.requests.length,0);assert.equal(p.saved(),null);p.start();assert.equal(p.active().paused,false);
  }
  const blocked=player(3,{blockedStorage:true});blocked.start();blocked.pageHide();assert.equal(blocked.active().paused,false);
});

test('network failure preserves saved state, and a completed final track saves zero', async () => {
  const p=player(3,{storage:new Map([['music-playback-v1-1',JSON.stringify(playbackSnapshot())]])});
  p.requests[0].reject(new Error('offline'));await new Promise(setImmediate);
  assert.equal(p.saved().position,65);
  const q=player(1);q.start();q.active().currentTime=240;q.active().emit('ended');q.pageHide();
  assert.equal(q.saved().position,0);
});

test('next is buffered silently and promoted without resetting its source', () => {
  const p = player(); p.start();
  const first = p.active(), buffered = p.audios[1];
  assert.equal(p.nodes.has('player-genre'), false);
  assert.equal(buffered.src, '/stream/1');
  assert.equal(buffered.preload, 'auto');
  assert.equal(buffered.paused, true);
  const loads = buffered.loads;
  first.volume = .3; first.muted = true;
  p.click('player-next');
  assert.equal(p.active(), buffered);
  assert.equal(p.nodes.has('player-genre'), false);
  assert.equal(buffered.loads, loads);
  assert.equal(buffered.volume, .3);
  assert.equal(buffered.muted, true);
  assert.equal(first.paused, true);
  assert.equal(first.src, '/stream/2');
});

test('automatic end uses the same buffered candidate', () => {
  const p = player(); p.start();
  const prepared = p.audios[1];
  p.active().emit('ended');
  assert.equal(p.active(), prepared);
  assert.equal(p.active().src, '/stream/1');
});

test('shuffle fixes the next choice before downloading it', () => {
  const p = player(); p.start(); p.click('shuffle');
  const prepared = p.audios[1];
  assert.equal(prepared.src, '/stream/2');
  p.click('player-next');
  assert.equal(p.active(), prepared);
  assert.equal(p.active().src, '/stream/2');
});

test('repeat wraps the queue; repeat-one reuses current audio', () => {
  const p = player(2); p.start(1);
  assert.equal(p.audios[1].src, '');
  p.click('repeat');
  assert.equal(p.audios[1].src, '/stream/0');
  p.click('repeat');
  const active = p.active(); active.currentTime = 60; active.emit('ended');
  assert.equal(p.active(), active); assert.equal(active.currentTime, 0);
  const single = player(1); single.start(); single.click('repeat');
  single.active().currentTime = 60; single.active().emit('ended');
  assert.equal(single.active().currentTime, 0);
});

test('changing queue cancels old preload and background errors do not stop playback', () => {
  const p = player(); p.start();
  const active = p.active(); const background = p.audios[1];
  background.error = {code:2}; background.emit('error');
  assert.equal(active.paused, false);
  assert.equal(p.nodes.has('player-status'), false);
  p.start(2);
  assert.equal(p.active().src, '/stream/2');
  assert.equal(background.src, '');
});

test('failed preload falls back to normal playback', () => {
  const p = player(); p.start();
  const active = p.active(); p.audios[1].error = {code:2};
  p.click('player-next');
  assert.equal(p.active(), active);
  assert.equal(active.src, '/stream/1');
  assert.equal(active.paused, false);
});

test('like form action field does not shadow endpoint; state changes immediately without navigation', async () => {
  const p = player();
  const first = p.submitLike();
  assert.equal(first.prevented, true);
  assert.equal(p.requests[0].url, 'https://music.test/tracks/1/like/');
  assert.equal(p.requests[0].options.body.get('action'), 'like');
  assert.equal(p.likeForm.button.attributes['aria-pressed'], 'true');
  assert.equal(p.likeForm.action.value, 'unlike');
  assert.equal(p.likeForm.button.disabled, true);
  await p.submitLike().done;
  assert.equal(p.requests.length, 1);
  p.requests[0].resolve({ok:true, redirected:false, json:async()=>({liked:true,track_id:1})});
  await first.done;
  assert.equal(p.likeForm.button.disabled, false);
  assert.equal(p.requests.length, 1);
  const second = p.submitLike();
  assert.equal(p.likeForm.button.attributes['aria-pressed'], 'false');
  p.requests[1].resolve({ok:true, redirected:false, json:async()=>({liked:false,track_id:1})});
  await second.done;
  assert.equal(p.requests.length, 2);
});

test('failed like save rolls back immediate color and reports failure', async () => {
  const p = player(); const task = p.submitLike();
  assert.equal(p.likeForm.button.attributes['aria-pressed'], 'true');
  p.requests[0].resolve({ok:false}); await task.done;
  assert.equal(p.likeForm.button.attributes['aria-pressed'], 'false');
  assert.equal(p.likeForm.action.value, 'like');
  assert.ok(p.likeForm.output.textContent.length > 0);
  assert.equal(p.likeForm.button.disabled, false);
});

test('footer like synchronizes list and does not overwrite next track when response arrives late', async () => {
  const p = player(); p.start();
  const save = p.submitLike(true);
  assert.equal(save.prevented, true);
  assert.equal(p.likeForm.button.attributes['aria-pressed'], 'true');
  assert.equal(p.footerLike.button.attributes['aria-pressed'], 'true');
  p.click('player-next');
  assert.equal(p.footerLike.dataset.likeTrackId, '2');
  assert.equal(p.footerLike.button.attributes['aria-pressed'], 'false');
  p.requests[0].resolve({ok:true,redirected:false,json:async()=>({liked:true,track_id:1})});
  await save.done;
  assert.equal(p.footerLike.button.attributes['aria-pressed'], 'false');
  p.start(0);
  assert.equal(p.footerLike.button.attributes['aria-pressed'], 'true');
});

test('footer can like a playing track after its rows are no longer on screen', async () => {
  const p=player(); p.start(); const active=p.active(); p.hideRows();
  const save=p.submitLike(true);
  assert.equal(p.footerLike.button.attributes['aria-pressed'],'true');
  assert.equal(p.requests[0].url,'https://music.test/tracks/1/like/');
  p.requests[0].resolve({ok:false}); await save.done;
  assert.equal(p.footerLike.button.attributes['aria-pressed'],'false');
  assert.equal(p.active(),active);
  assert.equal(active.paused,false);
});
