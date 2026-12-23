(() => {
  'use strict';
  const el = id => document.getElementById(id);
  let audio = el('audio');
  if (!audio) return;
  let standby = new Audio(), plannedNext = -1, pendingSource = '';
  let queue = [], current = -1, shuffle = false, repeat = 0, navigation = 0;
  const shuffled = new Set();
  let recorded = false;
  const pendingLikes = new Map();
  const likeStates = new Map();
  const format = n => { n = Number.isFinite(n) ? Math.floor(n) : 0; return `${Math.floor(n / 60)}:${String(n % 60).padStart(2, '0')}`; };
  const safeStore = (key, value) => { try { localStorage.setItem(key, value); } catch {} };
  const account = document.body?.dataset.account;
  const playbackKey = account && account !== 'guest' ? `music-playback-v1-${account}` : null;
  const resolveUrl = audio.dataset.resolveUrl;
  const waveUrl = audio.dataset.waveUrl;
  let wave = null, waveRequest = null, listRequest = null;
  let queueNextPage = null, pageRequest = null;
  let activeTrack = null, pendingSeek = null, switching = false, completed = false, selection = 0, lastSaved = 0;
  function clearPlayback() { if (playbackKey) safeStore(playbackKey, 'null'); }
  function savePlayback(force = false) {
    if (!playbackKey || !activeTrack || switching || (!force && Date.now() - lastSaved < 5000)) return;
    const offset = queue.length > 100 ? Math.max(0, current - 20) : 0;
    const ids = [...new Set(queue.slice(offset).map(track => Number(track.id)))].filter(id => Number.isSafeInteger(id) && id > 0).slice(0, 100);
    const id = Number(activeTrack.id);
    if (!Number.isSafeInteger(id) || id <= 0) return;
    if (!ids.includes(id)) { if (ids.length === 100) ids.pop(); ids.push(id); }
    const position = completed ? 0 : pendingSeek ?? audio.currentTime;
    if (!Number.isFinite(position) || position < 0) return;
    safeStore(playbackKey, JSON.stringify({version:1, account, trackId:id, audioVersion:activeTrack.audioVersion,
      position, ids, shuffle, repeat, ...(shuffle ? {shuffled:[...shuffled].filter(id => ids.includes(Number(id)))} : {}),
      ...(wave ? {wave:true} : {}), ...(queueNextPage ? {nextPage:queueNextPage} : {})}));
    lastSaved = Date.now();
  }
  function applySavedPosition() {
    if (pendingSeek === null || !Number.isFinite(audio.duration) || audio.duration <= 0) return;
    const position = pendingSeek < Math.max(0, audio.duration - 1) ? pendingSeek : 0;
    try { audio.currentTime = position; }
    catch { return; }
    pendingSeek = null;
    syncSeek(); savePlayback(true);
  }
  async function restorePlayback() {
    if (!playbackKey || !resolveUrl) return;
    let saved;
    try {
      const raw = localStorage.getItem(playbackKey);
      if (!raw || raw === 'null') return;
      if (raw.length > 16384) throw new Error();
      saved = JSON.parse(raw);
      if (!saved || saved.version !== 1 || saved.account !== account || !Number.isSafeInteger(saved.trackId) || saved.trackId <= 0
          || !Number.isFinite(saved.position) || saved.position < 0 || typeof saved.audioVersion !== 'string'
          || !Array.isArray(saved.ids) || !saved.ids.length || saved.ids.length > 100 || !saved.ids.includes(saved.trackId)
          || saved.ids.some(id => !Number.isSafeInteger(id) || id <= 0)
          || typeof saved.shuffle !== 'boolean' || ![0,1,2].includes(saved.repeat)) throw new Error();
    } catch { clearPlayback(); return; }
    const ticket = selection;
    try {
      const response = await fetch(resolveUrl, {method:'POST', headers:{'Content-Type':'application/json',
        'X-CSRFToken':el('player-like-form').querySelector('[name=csrfmiddlewaretoken]').value}, body:JSON.stringify({ids:saved.ids})});
      if (!response.ok || response.redirected) return;
      const result = await response.json();
      if (selection !== ticket || current !== -1 || result.account !== account) return;
      if (!Array.isArray(result.tracks)) return;
      let index = result.tracks.findIndex(track => Number(track.id) === saved.trackId);
      if (index === -1) { clearPlayback(); return; }
      queue = result.tracks;
      queueNextPage = playbackPage(saved.nextPage, location.href);
      shuffle = saved.shuffle; repeat = saved.repeat;
      if (shuffle && Array.isArray(saved.shuffled)) {
        for (const id of saved.ids) if (saved.shuffled.includes(String(id))) shuffled.add(String(id));
      }
      if (saved.wave === true && waveUrl) {
        wave = {url:waveUrl, recent:saved.ids.filter(id => id !== saved.trackId).map(String)};
        queue = [queue[index]]; index = 0; shuffle = false; repeat = 0;
      }
      el('shuffle').setAttribute('aria-pressed', String(shuffle));
      const label = ['Повтор: выключен', 'Повтор: очередь', 'Повтор: трек'][repeat];
      el('repeat').dataset.repeat = String(repeat);
      el('repeat').setAttribute('aria-label', label); el('repeat').title = label;
      el('repeat').setAttribute('aria-pressed', String(repeat !== 0));
      const position = queue[index].audioVersion === saved.audioVersion ? saved.position : 0;
      play(index, {autoplay:false, position, source:'restored'});
    } catch { /* Keep the saved position when offline; ordinary playback still works. */ }
  }
  try { audio.volume = Math.max(0, Math.min(1, Number(localStorage.getItem('music-volume') ?? .8))); } catch { audio.volume = .8; }
  el('volume').value = audio.volume;
  function renderQueue() {
    el('queue').replaceChildren();
    queue.forEach((track, index) => {
      const button = document.createElement('button');
      button.className = 'secondary';
      button.textContent = `${index + 1}. ${track.artist} — ${track.title}`;
      button.setAttribute('aria-pressed', String(index === current));
      button.addEventListener('click', () => play(index));
      const row = document.createElement('div'); row.className='queue-row'; row.draggable=true;
      row.addEventListener('dragstart',event=>event.dataTransfer.setData('text/plain',String(index)));
      row.addEventListener('dragover',event=>event.preventDefault());
      row.addEventListener('drop',event=>{event.preventDefault();moveQueue(Number(event.dataTransfer.getData('text/plain')),index);});
      row.append(button);
      for(const [symbol,label,action,disabled] of [['↑','Выше',()=>moveQueue(index,index-1),index===0],['↓','Ниже',()=>moveQueue(index,index+1),index===queue.length-1],['×','Убрать из очереди',()=>removeQueue(index),false]]) {
        const control=document.createElement('button');control.className='secondary';control.textContent=symbol;control.disabled=disabled;control.setAttribute('aria-label',label+' '+track.title);control.addEventListener('click',action);row.append(control);
      }
      el('queue').append(row);
    });
  }
  function moveQueue(from,to) {
    if(to<0||to>=queue.length||from===to)return;
    const active=queue[current];queue.splice(to,0,queue.splice(from,1)[0]);current=queue.indexOf(active);
    planNext();prepareNext();renderQueue();controls();savePlayback(true);
  }
  function removeQueue(index) {
    const active=queue[current];const removed=queue.splice(index,1)[0];
    if (removed) shuffled.delete(String(removed.id));
    if(removed===active){if(queue.length)play(Math.min(index,queue.length-1));else{audio.pause();discardPreload();++selection;queueNextPage=null;current=-1;activeTrack=null;clearPlayback();el('player').hidden=true;renderQueue();controls();}}
    else {current=queue.indexOf(active);planNext();prepareNext();renderQueue();controls();savePlayback(true);}
  }
  function trackData(item) {return {id:item.dataset.id,audioVersion:item.dataset.audioVersion,historyUrl:item.dataset.historyUrl,likeUrl:item.dataset.likeUrl,liked:item.dataset.liked==='true',src:item.dataset.src,title:item.dataset.title,artist:item.dataset.artist,artistLinks:JSON.parse(item.dataset.artistLinks || '[]'),genre:item.dataset.genre,cover:item.dataset.cover};}
  function syncPlayerLike() {
    const form = el('player-like-form');
    const track = queue[current];
    const button = form.querySelector('button');
    if (!track) { button.disabled = true; return; }
    form.dataset.likeTrackId = track.id;
    form.setAttribute('action', track.likeUrl);
    const liked = likeStates.has(track.id) ? likeStates.get(track.id) : track.liked;
    form.querySelector('[name=action]').value = liked ? 'unlike' : 'like';
    button.setAttribute('aria-pressed', String(liked));
    button.setAttribute('aria-label', liked ? 'Убрать из любимого' : 'Добавить в любимое');
    button.textContent = liked ? '♥' : '♡';
    button.disabled = pendingLikes.has(track.id);
  }
  function controls() {
    syncPlayerLike();
    document.querySelectorAll('[data-nav]').forEach(link => {
      const active = link.dataset.nav === 'home' ? location.pathname === '/' : link.dataset.nav === 'collection' ? /^\/(library|collection|playlists)\//.test(location.pathname) : link.dataset.nav === 'server' ? location.pathname === '/server-status/' : /^\/(catalog|artists|albums)\//.test(location.pathname);
      if (active) link.setAttribute('aria-current','page'); else link.removeAttribute('aria-current');
    });
    el('player-toggle').dataset.playing = String(!audio.paused);
    el('player-toggle').setAttribute('aria-label', audio.paused ? 'Воспроизвести' : 'Пауза');
    el('player-prev').disabled = current <= 0 && !shuffle && repeat !== 1;
    el('player-next').disabled = !wave && plannedNext < 0 && !queueNextPage && !(repeat === 1 && queue.length === 1);
    el('shuffle').disabled = el('repeat').disabled = !!wave;
    el('queue-toggle').disabled = !!wave;
    const waveButton = document.querySelector('[data-play-wave]');
    if (waveButton) {
      const playing = !!wave && !audio.paused && !audio.ended;
      const loading = waveRequest !== null && waveRequest === selection;
      const state = loading ? 'loading' : playing ? 'playing' : wave ? 'paused' : 'idle';
      waveButton.closest('.wave-stage').dataset.waveState = state;
      waveButton.disabled = loading;
      waveButton.setAttribute('aria-busy', String(loading));
      waveButton.setAttribute('aria-label', loading ? 'Подбираем музыку' : playing ? 'Поставить Мою волну на паузу' :
        wave ? 'Продолжить Мою волну' : 'Запустить Мою волну');
    }
    renderWaveFeedback();
    document.querySelectorAll('[data-play-track]').forEach(button => button.setAttribute('aria-pressed', String(queue[current]?.src === button.dataset.src)));
  }
  async function resume() {
    if (completed) { audio.currentTime = 0; completed = false; }
    applySavedPosition();
    const target = audio;
    window.MusicEqualizer?.attach(target);
    try { await target.play(); } catch { /* A later play gesture can retry silently. */ }
  }
  function discardPreload() {
    standby.pause();
    standby.removeAttribute('src');
    standby.load();
    pendingSource = '';
  }
  function planNext() {
    let index = current + 1;
    if (shuffle) {
      let choices = queue.map((track, at) => at).filter(at => at !== current && !shuffled.has(String(queue[at].id)));
      if (!choices.length && repeat === 1 && !queueNextPage && queue.length > 1) {
        choices = queue.map((track, at) => at).filter(at => at !== current);
      }
      index = choices[Math.floor(Math.random() * choices.length)] ?? -1;
    } else if (repeat === 1 && !queueNextPage && queue.length) {
      index %= queue.length;
    }
    plannedNext = queue[index] && index !== current ? index : -1;
    if (plannedNext < 0) discardPreload();
  }
  function prepareNext() {
    const track = queue[plannedNext];
    if (!track || pendingSource === track.src) return;
    discardPreload();
    pendingSource = track.src;
    standby.preload = 'auto';
    standby.src = track.src;
    standby.load();
  }
  function playbackPage(href, base) {
    if (!href || typeof href !== 'string') return null;
    try {
      const url = new URL(href, base);
      if (url.origin === location.origin && /^\d+$/.test(url.searchParams.get('page'))) return url.href;
    } catch { /* Ignore invalid pagination links. */ }
    return null;
  }
  async function advanceQueuePage(automatic) {
    if (pageRequest?.ticket === selection || listRequest === selection) return;
    const request = {ticket:selection, url:queueNextPage};
    pageRequest = request;
    try {
      const response = await fetch(request.url);
      if (!response.ok || response.redirected) return;
      const page = new DOMParser().parseFromString(await response.text(), 'text/html');
      if (selection !== request.ticket || page.body.dataset.account !== account || !page.querySelector('main')) return;
      const following = playbackPage(page.querySelector('main [data-playback-next]')?.getAttribute('href'), request.url);
      queueNextPage = following !== request.url ? following : null;
      const known = new Set(queue.map(track => String(track.id)));
      const tracks = Array.from(page.querySelectorAll('main [data-play-track]'), trackData);
      queue.push(...tracks.filter(track => !known.has(String(track.id))));
      planNext(); prepareNext(); renderQueue(); controls(); savePlayback(true);
      pageRequest = null;
      if (!automatic || completed) next(1, automatic);
    } catch { /* Keep the page available for a later attempt. */ }
    finally { if (pageRequest === request) pageRequest = null; }
  }
  async function requestWave(state, initial = false) {
    const url = new URL(state.url, location.href);
    const played = initial ? [] : queue.slice(0, current + 1).map(track => track.id);
    const recent = [...new Set([...state.recent, ...played].reverse())].reverse();
    url.searchParams.set('exclude', recent.slice(-100).join(','));
    const response = await fetch(url);
    if (!response.ok || response.redirected) throw new Error();
    const result = await response.json();
    if (result.account !== account || !Array.isArray(result.tracks)) throw new Error();
    return result.tracks;
  }
  function waveStatus(message) {
    const status = document.querySelector('[data-wave-status]');
    if (status) { status.textContent = message; status.hidden = !message; }
  }
  function renderWaveFeedback() {
    const panel = document.querySelector('[data-wave-feedback]');
    if (!panel) return;
    panel.hidden = !wave || !activeTrack;
    if (panel.hidden || panel.dataset.track === activeTrack.id) return;
    const track = activeTrack;
    panel.dataset.track = track.id;
    panel.replaceChildren();
    for (const artist of [null, ...(track.artistLinks || [])]) {
      const button = document.createElement('button');
      button.type = 'button';
      button.className = 'secondary';
      button.textContent = artist ? 'Не предлагать ' + artist.name : 'Не предлагать ' + track.title;
      button.addEventListener('click', async () => {
        const state = wave;
        if (!state || activeTrack !== track) return;
        button.disabled = true;
        const token = el('player-like-form').querySelector('[name=csrfmiddlewaretoken]').value;
        const body = new URLSearchParams({action:artist ? 'hide-artist' : 'hide-track', id:track.id});
        if (artist) body.set('artist', artist.name);
        try {
          const response = await fetch(panel.dataset.url, {method:'POST', body, headers:{
            'X-CSRFToken':token, 'X-Requested-With':'XMLHttpRequest'}});
          if (response.status !== 204) throw new Error();
          if (wave !== state) return;
          wave = {...state, pending:null};
          queue = queue.slice(0, current + 1);
          planNext();
          if (activeTrack === track) next();
          else fillWave();
          button.hidden = true;
        } catch { waveStatus('Не удалось сохранить настройку. Попробуй ещё раз.'); }
        finally { button.disabled = false; }
      });
      panel.append(button);
    }
  }
  async function startWave(automatic = false) {
    if (wave) {
      if (audio.paused) { if (completed) next(); else resume(); }
      else audio.pause();
      return;
    }
    if (!playbackKey || !waveUrl || waveRequest === selection || (automatic && listRequest === selection) ||
        document.querySelector('[data-wave-disabled]')) return;
    const ticket = ++selection;
    const recent = automatic ? (shuffle ? [...shuffled] : queue.slice(0, current + 1).map(track => track.id)) : [];
    const state = {url:waveUrl, recent};
    waveRequest = ticket;
    waveStatus('');
    controls();
    try {
      const tracks = await requestWave(state, true);
      if (ticket !== selection) return;
      if (automatic && (!completed || repeat !== 0 || plannedNext >= 0 || queueNextPage)) return;
      if (document.querySelector('[data-wave-disabled]')) return;
      if (!tracks.length) { if (!automatic) waveStatus('Пока нет треков для потока.'); return; }
      savePlayback(true);
      wave = state; queue = tracks; shuffle = false; repeat = 0;
      queueNextPage = null;
      shuffled.clear();
      el('shuffle').setAttribute('aria-pressed', 'false');
      el('repeat').setAttribute('aria-pressed', 'false');
      el('repeat').dataset.repeat = '0';
      el('repeat').setAttribute('aria-label', 'Повтор: выключен');
      el('repeat').title = 'Повтор: выключен';
      el('queue').hidden = true;
      el('queue-toggle').setAttribute('aria-expanded', 'false');
      play(0, {source:automatic ? 'automatic' : 'recommendation'});
    } catch {
      if (!automatic && ticket === selection) waveStatus('Не удалось запустить поток. Попробуй ещё раз.');
    } finally {
      if (waveRequest === ticket) { waveRequest = null; controls(); }
    }
  }
  function fillWave() {
    const state = wave;
    if (!state || plannedNext >= 0) return Promise.resolve();
    if (state.pending) return state.pending;
    const requestedTrack = activeTrack;
    state.pending = requestWave(state).then(tracks => {
      if (wave !== state || activeTrack !== requestedTrack) return;
      const past = queue.slice(0, current);
      state.recent = [...state.recent, ...past.map(track => track.id)].slice(-99);
      const active = queue[current];
      const incoming = tracks.filter(track => track.id !== active.id);
      const incomingIds = new Set(incoming.map(track => track.id));
      const previous = past.filter(track => !incomingIds.has(track.id)).slice(-8);
      queue = [...previous, active, ...incoming];
      current = previous.length;
      planNext(); prepareNext(); renderQueue(); controls(); savePlayback(true);
    }).catch(() => {}).finally(() => { state.pending = null; });
    return state.pending;
  }
  function renderArtists(track) {
    const container = el('player-artist');
    container.replaceChildren();
    if (!Array.isArray(track.artistLinks) || !track.artistLinks.length) {
      container.textContent = track.artist; return;
    }
    track.artistLinks.forEach((artist, index) => {
      if (index) container.append(document.createTextNode(', '));
      const link = document.createElement('a');
      link.textContent = artist.name;
      link.href = artist.url;
      container.append(link);
    });
  }
  function play(index, {autoplay = true, position = 0, source = 'manual'} = {}) {
    if (!queue[index]) return;
    savePlayback(true);
    ++selection; switching = true;
    const track = queue[index];
    const listening = window.MusicListeningSignals;
    const skipped = source !== 'automatic' && !!activeTrack && activeTrack.id !== track.id &&
      !audio.paused && !audio.error && audio.readyState >= 3;
    listening?.finish(audio, skipped ? 'skip' : 'progress');
    if (pendingSource === track.src && !standby.error) {
      const previous = audio;
      previous.pause();
      standby.volume = previous.volume;
      standby.muted = previous.muted;
      standby.playbackRate = previous.playbackRate;
      previous.removeAttribute('id');
      standby.id = 'audio';
      previous.replaceWith(standby);
      audio = standby;
      standby = previous;
      // Reuse the downloaded element itself: setting src again would lose its buffer.
      pendingSource = '';
      discardPreload();
    } else {
      audio.pause();
      discardPreload();
      audio.preload = autoplay ? 'auto' : 'metadata';
      audio.src = track.src;
      try { audio.currentTime = 0; } catch {}
    }
    current = index; recorded=false;
    if (shuffle) {
      if (repeat === 1 && !queueNextPage && queue.every(item => shuffled.has(String(item.id)))) shuffled.clear();
      shuffled.add(String(track.id));
    }
    activeTrack = track; completed = false; pendingSeek = position > 0 ? position : null;
    listening?.select(track.id, source);
    switching = false;
    el('player').hidden = false;
    el('player-title').textContent = track.title;
    renderArtists(track);
    el('player-cover').src = track.cover;
    el('player-like-form').querySelector('[data-like-status]').textContent = '';
    planNext();
    renderQueue(); controls(); applySavedPosition(); syncSeek(); savePlayback(true);
    if (autoplay) resume();
    if ('mediaSession' in navigator && 'MediaMetadata' in window) navigator.mediaSession.metadata = new MediaMetadata({title:track.title, artist:track.artist});
  }
  function next(direction = 1, automatic = false) {
    if (automatic && repeat === 2) { audio.currentTime = 0; resume(); return; }
    if (direction === 1 && repeat === 1 && !queueNextPage && queue.length === 1) { audio.currentTime = 0; resume(); return; }
    if (direction === 1) {
      const source = automatic ? 'automatic' : wave ? 'recommendation' : 'manual';
      if (wave && plannedNext < 0) {
        const state = wave, track = activeTrack, ticket = selection;
        fillWave().then(() => {
          if (state !== wave || track !== activeTrack || ticket !== selection) return;
          if (plannedNext >= 0) { waveStatus(''); play(plannedNext, {source}); }
          else waveStatus('Поток остановился. Нажми «Следующий трек», чтобы попробовать снова.');
        });
        return;
      }
      if (plannedNext >= 0) play(plannedNext, {source});
      else if (queueNextPage) advanceQueuePage(automatic);
      else if (automatic && repeat === 0) startWave(true);
      return;
    }
    let index = current + direction;
    if (shuffle && queue.length > 1) { const choice = Math.floor(Math.random() * (queue.length - 1)); index = choice >= current ? choice + 1 : choice; }
    if (repeat === 1) index = (index + queue.length) % queue.length;
    play(index);
  }
  el('player-toggle').addEventListener('click', () => audio.paused ? resume() : audio.pause());
  el('player-next').addEventListener('click', () => next());
  el('player-prev').addEventListener('click', () => { if (audio.currentTime > 3) { audio.currentTime = 0; pendingSeek = null; savePlayback(true); } else next(-1); });
  const seek = el('seek'), progress = el('player-progress'), preview = el('seek-preview');
  function previewSeek(fraction) {
    const value = Math.max(0, Math.min(1, fraction));
    preview.textContent = format(Number.isFinite(audio.duration) ? audio.duration * value : 0);
    preview.style.setProperty('left', `clamp(30px, ${value * 100}%, calc(100% - 30px))`);
  }
  function syncSeek() {
    const duration = Number.isFinite(audio.duration) && audio.duration > 0 ? audio.duration : 0;
    const percent = duration ? Math.max(0, Math.min(100, audio.currentTime / duration * 100)) : 0;
    seek.disabled = !duration;
    seek.value = percent;
    progress.style.setProperty('--progress', `${percent}%`);
    el('elapsed').textContent = format(audio.currentTime);
    el('duration').textContent = format(duration);
    seek.setAttribute('aria-valuetext', `${format(audio.currentTime)} / ${format(duration)}`);
  }
  seek.addEventListener('pointermove', event => {
    const bounds = seek.getBoundingClientRect();
    if (bounds.width) previewSeek((event.clientX - bounds.left) / bounds.width);
  });
  seek.addEventListener('focus', () => previewSeek(Number(seek.value) / 100));
  seek.addEventListener('input', event => {
    if (!Number.isFinite(audio.duration) || audio.duration <= 0) return;
    const fraction = Math.max(0, Math.min(1, Number(event.target.value) / 100));
    audio.currentTime = audio.duration * fraction;
    pendingSeek = null; completed = false;
    syncSeek(); previewSeek(fraction); savePlayback(true);
  });
  el('volume').addEventListener('input', event => { audio.volume = Number(event.target.value); audio.muted = false; safeStore('music-volume', audio.volume); });
  el('mute').addEventListener('click', () => { audio.muted = !audio.muted; });
  el('shuffle').addEventListener('click', () => {
    shuffle = !shuffle;
    shuffled.clear();
    if (shuffle && activeTrack) shuffled.add(String(activeTrack.id));
    el('shuffle').setAttribute('aria-pressed', String(shuffle));
    planNext(); if (current >= 0) prepareNext(); controls(); savePlayback(true);
  });
  el('repeat').addEventListener('click', () => {
    repeat = (repeat + 1) % 3;
    const label = ['Повтор: выключен', 'Повтор: очередь', 'Повтор: трек'][repeat];
    el('repeat').dataset.repeat = String(repeat);
    el('repeat').setAttribute('aria-label', label); el('repeat').title = label;
    el('repeat').setAttribute('aria-pressed', String(repeat !== 0));
    planNext(); if (current >= 0) prepareNext(); controls(); savePlayback(true);
  });
  const volumeControl = el('volume-control'), volumeToggle = el('volume-toggle');
  function showVolume(open) {
    volumeToggle.setAttribute('aria-expanded', String(open));
  }
  volumeControl.addEventListener('pointerenter', event => { if (event.pointerType !== 'touch') showVolume(true); });
  volumeControl.addEventListener('pointerleave', () => { if (!volumeControl.contains(document.activeElement)) showVolume(false); });
  volumeControl.addEventListener('focusin', event => { if (event.target !== volumeToggle || volumeToggle.matches(':focus-visible')) showVolume(true); });
  volumeToggle.addEventListener('keydown', event => { if (event.key === 'ArrowUp') { event.preventDefault(); showVolume(true); el('volume').focus(); } });
  volumeToggle.addEventListener('click', () => showVolume(volumeToggle.getAttribute('aria-expanded') !== 'true'));
  volumeControl.addEventListener('focusout', event => { if (!volumeControl.contains(event.relatedTarget) && !volumeControl.matches(':hover')) showVolume(false); });
  volumeControl.addEventListener('keydown', event => { if (event.key === 'Escape') { volumeToggle.focus(); showVolume(false); } });
  document.addEventListener('pointerdown', event => { if (!volumeControl.contains(event.target)) showVolume(false); });
  el('queue-toggle').addEventListener('click', () => { el('queue').hidden = !el('queue').hidden; el('queue-toggle').setAttribute('aria-expanded', String(!el('queue').hidden)); });
  function bindAudio(target) {
    const on = (name, handler) => target.addEventListener(name, () => { if (target === audio) handler(); });
    on('timeupdate', () => { syncSeek(); savePlayback(); window.MusicListeningSignals?.tick(target); });
    on('loadedmetadata', () => { applySavedPosition(); syncSeek(); });
    on('durationchange', () => { applySavedPosition(); syncSeek(); });
    on('emptied', syncSeek);
    on('playing', () => {
      window.MusicListeningSignals?.playing(target);
      prepareNext(); fillWave(); const track=queue[current];
      if(!recorded && track?.historyUrl){recorded=true;fetch(track.historyUrl,{method:'POST',headers:{'X-CSRFToken':el('player-like-form').querySelector('[name=csrfmiddlewaretoken]').value}}).catch(()=>{});}
    });
    on('ended', () => { window.MusicListeningSignals?.finish(target, 'ended'); completed = true; pendingSeek = null; savePlayback(true); controls(); next(1, true); });
    on('play', () => { controls(); savePlayback(true); });
    on('pause', () => { window.MusicListeningSignals?.suspend(target); controls(); savePlayback(true); });
    on('waiting', () => window.MusicListeningSignals?.suspend(target));
    on('seeking', () => window.MusicListeningSignals?.seek());
    on('error', () => window.MusicListeningSignals?.seek());
    on('volumechange', () => {
      const silent = audio.muted || audio.volume === 0;
      volumeToggle.dataset.muted = String(silent);
      const label = audio.muted ? 'Включить звук' : 'Выключить звук';
      el('mute').setAttribute('aria-label', label); el('mute').title = label;
      el('mute').setAttribute('aria-pressed', String(audio.muted));
      el('volume').value = audio.volume;
    });
  }
  bindAudio(audio); bindAudio(standby);
  if ('mediaSession' in navigator) {
    for (const [action, handler] of Object.entries({play:resume, pause:() => audio.pause(), nexttrack:() => next(), previoustrack:() => next(-1)})) {
      try { navigator.mediaSession.setActionHandler(action, handler); } catch {}
    }
  }
  // Replace only page content. The audio element, queue and handlers survive navigation.
  async function navigate(url, options = {}, push = true) {
    const ticket = ++navigation;
    document.querySelector('main').setAttribute('aria-busy', 'true');
    try {
      const response = await fetch(url, options);
      if (!response.ok || !response.headers.get('Content-Type')?.includes('text/html')) throw new Error();
      const page = new DOMParser().parseFromString(await response.text(), 'text/html');
      if (ticket !== navigation) return;
      if (!page.querySelector('main') || page.body.dataset.account !== document.body.dataset.account) { location.assign(response.url); return; }
      const profileName = page.getElementById('profile-name');
      if (profileName && el('profile-name').textContent !== profileName.textContent) el('profile-name').textContent = profileName.textContent;
      document.querySelector('main').replaceWith(page.querySelector('main'));
      if (wave && document.querySelector('[data-wave-disabled]')) {
        // Keep the current song available, then stop advancing the personalized queue.
        wave = null;
        queue = queue.slice(0, current + 1);
        planNext(); renderQueue(); savePlayback(true);
      }
      document.title = page.title;
      if (push) history.pushState({}, '', response.url);
      window.scrollTo(0, 0);
      document.querySelector('main').setAttribute('tabindex', '-1');
      document.querySelector('main').focus({preventScroll:true});
      controls();
    } catch {
      // Keep the current page and audio when navigation fails.
    } finally { document.querySelector('main').removeAttribute('aria-busy'); }
  }
  document.addEventListener('click', async event => {
    const waveButton = event.target.closest('[data-play-wave]');
    if (waveButton) { await startWave(); return; }
    const listButton = event.target.closest('[data-play-list]');
    if (listButton) {
      const ticket = ++selection;
      listRequest = ticket;
      listButton.disabled = true;
      try {
        const response = await fetch(listButton.dataset.playList);
        if (!response.ok || response.redirected) throw new Error();
        const result = await response.json();
        if (ticket !== selection) return;
        if (result.account !== account || !Array.isArray(result.tracks) || !result.tracks.length) throw new Error();
        savePlayback(true);wave=null;queue=result.tracks;queueNextPage=null;shuffle=false;shuffled.clear();
        el('shuffle').setAttribute('aria-pressed', 'false');play(0);
      } catch { /* Keep the existing queue if loading fails. */ }
      finally {
        listButton.disabled = false;
        if (listRequest === ticket) listRequest = null;
        if (ticket === selection && completed && !wave && repeat === 0 && plannedNext < 0) next(1, true);
      }
      return;
    }
    const button = event.target.closest('[data-play-track]');
    if (button) {
      if (queue[current]?.src === button.dataset.src) { audio.paused ? resume() : audio.pause(); return; }
      const buttons = Array.from(button.closest('[data-track-list]')?.querySelectorAll('[data-play-track]') || document.querySelectorAll('main [data-play-track]'));
      savePlayback(true); wave = null; queue = buttons.map(trackData); shuffled.clear();
      queueNextPage = playbackPage(document.querySelector('main [data-playback-next]')?.getAttribute('href'), location.href);
      play(buttons.indexOf(button)); return;
    }
    const link = event.target.closest('a');
    if (!link || event.defaultPrevented || event.button !== 0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey || link.target || link.hasAttribute('download')) return;
    const url = new URL(link.href);
    if (url.origin !== location.origin || url.hash || /^\/(admin|login|logout|register|api)\//.test(url.pathname)) return;
    event.preventDefault(); navigate(url.href);
  });
  document.addEventListener('submit', async event => {
    if (event.defaultPrevented) return;
    const form = event.target;
    if (!(form instanceof HTMLFormElement) || (!form.closest('main') && form !== el('player-like-form'))) return;
    const method = (form.getAttribute('method') || 'get').toUpperCase();
    const url = new URL(form.getAttribute('action') || location.href, location.href);
    if (url.origin !== location.origin || /^\/(admin|login|logout|register)\//.test(url.pathname)) return;
    event.preventDefault();
    const data = new FormData(form);
    if (form.matches('[data-subscription-form]')) {
      const button = form.querySelector('button'); button.disabled = true;
      const output = form.querySelector('[data-subscription-status]');
      try {
        const response = await fetch(url, {method:'POST', body:data, headers:{'X-Requested-With':'XMLHttpRequest'}});
        if (!response.ok || response.redirected) throw new Error();
        const result = await response.json();
        if (form.querySelector('[name=from_collection]')) {
          const grid = form.closest('.artist-grid');
          form.closest('.subscription-card').remove();
          if (!grid.querySelector('.subscription-card')) {
            const empty = document.createElement('p'); empty.className = 'muted'; empty.textContent = 'Подписок пока нет.'; grid.append(empty);
          }
        } else {
          form.querySelector('[name=action]').value = result.following ? 'unfollow' : 'follow';
          button.textContent = result.following ? 'Вы подписаны' : 'Подписаться';
          button.setAttribute('aria-pressed', String(result.following));
          button.classList.toggle('secondary', result.following);
        }
      } catch { output.textContent = 'Не удалось изменить подписку. Попробуй ещё раз.'; }
      finally { button.disabled = false; }
      return;
    }
    if (form.matches('[data-like-form]')) {
      const trackId = form.dataset.likeTrackId || form.closest('[data-track-id]').dataset.trackId;
      const output = form.querySelector('[data-like-status]');
      const forms = () => document.querySelectorAll(`[data-track-id="${trackId}"] [data-like-form], #player-like-form[data-like-track-id="${trackId}"]`);
      const display = liked => {
        likeStates.set(trackId, liked);
        queue.forEach(track => { if (track.id === trackId) track.liked = liked; });
        document.querySelectorAll('[data-play-track]').forEach(item => { if (item.dataset.id === trackId) item.dataset.liked = String(liked); });
        forms().forEach(item => {
        item.querySelector('[name=action]').value = liked ? 'unlike' : 'like';
        const button = item.querySelector('button');
        button.setAttribute('aria-pressed', String(liked));
        button.textContent = liked ? '♥' : '♡';
        button.setAttribute('aria-label', liked ? 'Убрать из любимого' : 'Добавить в любимое');
        });
        syncPlayerLike();
      };
      if (pendingLikes.has(trackId)) { display(pendingLikes.get(trackId)); return; }
      const desired = data.get('action') === 'like';
      pendingLikes.set(trackId, desired);
      output.textContent = '';
      display(desired);
      forms().forEach(item => { item.querySelector('button').disabled = true; });
      try {
        const response = await fetch(url, {method:'POST', body:data, headers:{'X-Requested-With':'XMLHttpRequest'}});
        if (!response.ok || response.redirected) throw new Error();
        const result = await response.json();
        if (typeof result.liked !== 'boolean') throw new Error();
        display(result.liked);
        if (!result.liked && location.pathname === '/collection/liked/') {
          const row = document.querySelector(`[data-track-id="${trackId}"]`);
          if (row) {
            row.remove();
            const count = el('favorites-count');
            if (count) count.textContent = String(Math.max(0, Number(count.textContent) - 1));
            if (!document.querySelector('main [data-track-id]')) {
              const empty = document.createElement('p'); empty.className = 'muted'; empty.textContent = 'На этой странице больше нет любимых треков.'; document.querySelector('main').append(empty);
            }
          }
        }
      } catch {
        display(!desired);
        output.textContent = 'Не удалось сохранить лайк. Попробуй ещё раз.';
      } finally {
        pendingLikes.delete(trackId);
        forms().forEach(item => { item.querySelector('button').disabled = false; });
        syncPlayerLike();
      }
      return;
    }

    if (form.matches('[data-add-track]')) {
      const output = form.querySelector('[data-add-status]');
      const button = form.querySelector('button'); button.disabled = true;
      try {
        const response = await fetch(url, {method:'POST', body:data, headers:{'X-Requested-With':'XMLHttpRequest'}});
        if (!response.ok || response.redirected) throw new Error();
        output.textContent = (await response.json()).status === 'added' ? 'Добавлено' : 'Уже в плейлисте';
      } catch { output.textContent = 'Ошибка добавления. Попробуй ещё раз.'; }
      finally { button.disabled = false; }
      return;
    }
    if (method === 'GET') { url.search = new URLSearchParams(data).toString(); navigate(url.href); }
    else { const button = form.querySelector('[type=submit]'); if (button) button.disabled = true; await navigate(url.href, {method, body:data}); if (button) button.disabled = false; }
  });
  controls();
  document.addEventListener('music:search-updated', controls);
  window.addEventListener('pagehide', () => savePlayback(true));
  document.addEventListener('visibilitychange', () => { if (document.visibilityState === 'hidden') savePlayback(true); });
  restorePlayback();
  document.addEventListener('click', event => { if (!event.target.closest('.profile-menu')) document.querySelector('.profile-menu')?.removeAttribute('open'); });
  window.addEventListener('popstate', () => navigate(location.href, {}, false));
})();
