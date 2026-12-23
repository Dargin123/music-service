'use strict';

const $ = selector => document.querySelector(selector);
const screen = $('#screen');
const player = $('#player');
const sheet = $('#sheet');
const audio = $('#audio');
const seek = $('#seek');
const svgs = {
  home: '<path d="m3 11 9-8 9 8v9a1 1 0 0 1-1 1h-5v-6H9v6H4a1 1 0 0 1-1-1z"/>',
  search: '<circle cx="10.5" cy="10.5" r="6.5"/><path d="m16 16 4.5 4.5"/>',
  library: '<path d="M4 5v14M9 5v14m5-13 5 13"/>',
  user: '<circle cx="12" cy="8" r="3.2"/><path d="M5 20v-2a5 5 0 0 1 5-5h4a5 5 0 0 1 5 5v2"/>',
  play: '<path fill="currentColor" d="m8 5 11 7-11 7z"/>',
  pause: '<path stroke-width="3.5" d="M9 6v12m6-12v12"/>',
  next: '<path fill="currentColor" d="m5 6 10 6-10 6z"/><path stroke-width="2.4" d="M18 6v12"/>',
  previous: '<path fill="currentColor" d="m19 6-10 6 10 6z"/><path stroke-width="2.4" d="M6 6v12"/>',
  heart: '<path d="M20.5 5.5a5 5 0 0 0-7 0L12 7l-1.5-1.5a5 5 0 0 0-7 7L12 21l8.5-8.5a5 5 0 0 0 0-7z"/>',
  dots: '<circle cx="5" cy="12" r="1"/><circle cx="12" cy="12" r="1"/><circle cx="19" cy="12" r="1"/>',
  down: '<path d="m5 9 7 7 7-7"/>',
  back: '<path d="m14 5-7 7 7 7"/>',
  queue: '<path d="M4 6h16M4 12h16M4 18h10"/>',
  repeat: '<path d="m17 3 4 4-4 4m4-4H7a4 4 0 0 0-4 4m4 10-4-4 4-4m-4 4h14a4 4 0 0 0 4-4"/>',
  shuffle: '<path d="M3 6h3c6 0 6 12 12 12h3m-4-4 4 4-4 4M3 18h3c2 0 3-1 4-3m4-6c1-2 2-3 4-3h3m-4-4 4 4-4 4"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  history: '<path d="M3 12a9 9 0 1 1 2.5 6.2M3 6v6h6m3-5v5l3 2"/>',
  close: '<path d="m6 6 12 12M18 6 6 18"/>',
};
const glyph = key => '<svg aria-hidden="true" data-glyph="' + key + '" viewBox="0 0 24 24">' + svgs[key] + '</svg>';
const escape = value => String(value ?? '').replace(/[&<>"']/g, char =>
  ({'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'})[char]);
const image = (src, eager = false) => '<img src="' + escape(src || 'cover.svg') + '" alt=""' + (eager ? '' : ' loading="lazy"') + '>';
const btn = (name, icon, label, attrs = '') =>
  '<button class="icon" type="button" data-action="' + name + '" aria-label="' + label +
  '" title="' + label + '" ' + attrs + '>' + glyph(icon) + '</button>';
const message = text => '<p class="notice">' + escape(text) + '</p>';
const path = name => '/api/v1/' + name + '/';

const state = {
  user: null, csrf: '', route: 'home', view: 0, search: '', albums: new Map(),
  tracks: new Map(), lists: new Map(), queue: [], trail: [], playing: null,
  wave: false, moreWave: false, shuffle: false, repeat: false, favorites: new Map(),
};
const signals = window.MusicListeningSignals;
let page = 1;
let searchTimer;
let toastTimer;
let csrfRequest;
let recordedTrack;
const likedPending = new Set();

function notify(text) {
  clearTimeout(toastTimer);
  $('#toast').textContent = text;
  $('#toast').hidden = false;
  toastTimer = setTimeout(() => { $('#toast').hidden = true; }, 3200);
}

async function request(url, options = {}) {
  const {method = 'GET', data, form, html = false} = options;
  const headers = {'X-Requested-With': 'XMLHttpRequest'};
  if (method !== 'GET') {
    headers['X-CSRFToken'] = await prepareCsrf();
  }
  if (data) headers['Content-Type'] = 'application/json';
  let response;
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 15000);
  try {
    response = await fetch(url, {method, headers, body: form || (data ? JSON.stringify(data) : undefined),
      signal: controller.signal});
  } catch {
    throw new Error('Не удалось подключиться к HeavySwagMusic. Проверь интернет и попробуй ещё раз.');
  } finally {
    clearTimeout(timeout);
  }
  if (!response.ok || (html && response.redirected)) {
    const error = new Error(response.status >= 500 ? 'Сервер временно недоступен.' : 'Не удалось выполнить запрос.');
    error.status = response.redirected ? 401 : response.status;
    try {
      const result = await response.json();
      const validation = Object.values(result.fields || {}).flat()[0];
      if (validation) error.message = validation.message;
      if (result.error === 'invalid_credentials') error.message = 'Проверь логин и пароль.';
      if (result.error === 'rate_limited') error.message = 'Слишком много попыток. Попробуй позже.';
    } catch {}
    throw error;
  }
  if (response.status === 204) return null;
  return html ? response.text() : response.json();
}

function remember(rows) {
  return rows.map(item => {
    const id = Number(item.id);
    const track = {...state.tracks.get(id), ...item, id};
    track.src = item.src || item.stream_url || track.src || path('tracks/' + id + '/stream');
    track.cover = item.cover || track.cover || '/tracks/' + id + '/cover/';
    if (track.cover.endsWith('/cover-placeholder.svg')) track.cover = 'cover.svg';
    track.likeUrl = item.likeUrl || track.likeUrl || '/tracks/' + id + '/like/';
    if (typeof item.liked === 'boolean' || item.liked === 'true' || item.liked === 'false') {
      state.favorites.set(id, String(item.liked) === 'true');
    }
    state.tracks.set(id, track);
    return track;
  });
}

function liked(id) {
  return state.favorites.get(id) === true;
}

function time(value) {
  const seconds = Math.floor(value || 0);
  return Math.floor(seconds / 60) + ':' + String(seconds % 60).padStart(2, '0');
}

function trackRows(tracks, list) {
  return tracks.map(track => '<article class="track" data-row="' + track.id + '"><button type="button" class="track-hit" ' +
    'data-action="track" data-id="' + track.id + '" data-list="' + list + '">' + image(track.cover) + '<span class="track-text"><strong>' +
    escape(track.title) + '</strong><small>' + escape(track.artist) + '</small></span></button>' +
    btn('like', 'heart', liked(track.id) ? 'Убрать из любимого' : 'Добавить в любимое', 'data-like="' + track.id +
      '" aria-pressed="' + liked(track.id) + '"') +
    btn('menu', 'dots', 'Действия с треком', 'data-id="' + track.id + '"') + '</article>').join('');
}

function listMarkup(tracks, list, empty = 'Треков пока нет.') {
  state.lists.set(list, tracks.map(track => track.id));
  return tracks.length ? trackRows(tracks, list) : message(empty);
}

function artwork(src, icon) {
  return src ? image(src) : '<span class="card-art">' + glyph(icon) + '</span>';
}

function card(title, subtitle, art, action, id = '') {
  return '<button class="card" type="button" data-action="' + action + '" data-id="' + id + '">' + art + '<strong>' +
    escape(title) + '</strong><small>' + escape(subtitle) + '</small></button>';
}

function section(title, contents) {
  return '<section class="section"><div class="section-head"><h2>' + title + '</h2></div>' + contents + '</section>';
}

function setView(html) {
  screen.innerHTML = html;
  updateCurrent();
}

function failure(target, error) {
  target.innerHTML = message(error.message) + '<button class="pill secondary" data-action="retry">Повторить</button>';
}

function catalog(query = '', currentPage = 1) {
  return request(path('tracks') + '?' + new URLSearchParams({q: query, page: currentPage}));
}

async function webTracks(url, currentPage = 1) {
  const html = await request(url + '?page=' + currentPage, {html: true});
  const parsed = new DOMParser().parseFromString(html, 'text/html');
  // The deployed site exposes these lists as pages with structured playback data.
  const rows = Array.from(parsed.querySelectorAll('main [data-play-track]'), node => node.dataset);
  return {tracks: remember(rows), more: Boolean(parsed.querySelector('main [data-playback-next]'))};
}

async function syncLikes(tracks) {
  if (!state.user || !tracks.length) return;
  const account = state.user.id;
  const ids = tracks.filter(track => !state.favorites.has(track.id)).map(track => track.id).slice(0, 100);
  if (!ids.length) return;
  const result = await request(path('playback/resolve'), {method: 'POST', data: {ids}});
  if (state.user?.id !== account) return;
  for (const track of result.tracks) {
    const id = Number(track.id);
    if (!state.favorites.has(id) && !likedPending.has(id)) state.favorites.set(id, track.liked);
  }
  updateCurrent();
}

function updateProfile() {
  const button = $('#profile');
  button.innerHTML = state.user ? escape((state.user.display_name || state.user.username).trim().slice(0, 1).toUpperCase()) : glyph('user');
  button.setAttribute('aria-label', state.user ? 'Аккаунт ' + state.user.username : 'Войти');
}

async function home(view) {
  setView('<section class="hero"><div class="orbit" aria-hidden="true"></div><h1>Моя волна</h1>' +
    '<p>Персональный поток треков по твоему вкусу</p><button class="pill" data-action="wave">' + glyph('play') +
    'Слушать волну</button></section><div id="home-content" aria-live="polite">' + message('Загружаем музыку…') + '</div>');
  const target = $('#home-content');
  const [latest, history] = await Promise.allSettled([
    Promise.all([catalog('', 1), catalog('', 2), catalog('', 3)]),
    state.user ? webTracks('/collection/history/') : Promise.resolve({tracks: []}),
  ]);
  if (view !== state.view) return;
  if (latest.status === 'rejected') return failure(target, latest.reason);
  const tracks = remember([...new Map(latest.value.flatMap(result => result.results).map(item => [item.id, item])).values()]);
  const cards = new Map();
  for (const t of tracks) {
    const key = t.artist + '\u0000' + t.album;
    if (!t.album || cards.has(key)) continue;
    cards.set(key, card(t.album, t.artist, artwork(t.cover, 'library'), 'album', t.id));
    state.albums.set(t.id, t);
    if (cards.size === 10) break;
  }
  const recent = history.status === 'fulfilled' ? history.value.tracks.slice(0, 4) : [];
  const fresh = tracks.slice(0, 8);
  target.innerHTML = (cards.size ? section('Альбомы из каталога', '<div class="shelf">' + [...cards.values()].join('') + '</div>') : '') +
    (recent.length ? section('Недавно слушал', listMarkup(recent, 'recent')) : '') +
    section('Недавно добавили', listMarkup(fresh, 'new'));
  updateCurrent();
  syncLikes(fresh).catch(() => {});
}

function searchScreen(view) {
  setView('<h1>Поиск</h1><label class="searchbox">' + glyph('search') +
    '<input id="query" type="search" maxlength="200" value="' + escape(state.search) +
    '" placeholder="Трек, исполнитель или альбом" aria-label="Поиск музыки" autocomplete="off"></label><div id="search-results" aria-live="polite"></div>');
  page = 1;
  searchResults(view, page).catch(() => {});
}

async function searchResults(view, selectedPage) {
  const target = $('#search-results');
  const query = state.search.trim();
  if (selectedPage === 1) target.innerHTML = message(query ? 'Ищем музыку…' : 'Загружаем каталог…');
  try {
    const result = await catalog(query, selectedPage);
    if (view !== state.view || query !== state.search.trim() || selectedPage !== page) return;
    const tracks = remember(result.results);
    const previous = selectedPage === 1 ? [] : state.lists.get('search') || [];
    const unique = tracks.filter(track => !previous.includes(track.id));
    const heading = query ? 'Результаты поиска' : 'Весь каталог';
    if (selectedPage === 1) {
      const authors = [...new Set(tracks.flatMap(track => track.artists || [track.artist]))].filter(Boolean).slice(0, 6);
      const chips = query || !authors.length ? '' : '<div class="chips">' + authors.map(name =>
        '<button type="button" data-action="artist" data-name="' + escape(name) + '">' + escape(name) + '</button>').join('') + '</div>';
      target.innerHTML = chips + section(heading, '<div id="search-rows">' +
        listMarkup(unique, 'search', 'Ничего не найдено. Попробуй другое название.') + '</div>');
    } else {
      target.querySelector('.load-more')?.remove();
      state.lists.set('search', [...previous, ...unique.map(track => track.id)]);
      $('#search-rows').insertAdjacentHTML('beforeend', trackRows(unique, 'search'));
    }
    if (selectedPage < result.pages) target.insertAdjacentHTML('beforeend',
      '<button class="pill secondary load-more" data-action="more-search">Показать ещё</button>');
    updateCurrent();
    syncLikes(unique).catch(() => {});
  } catch (error) {
    if (view !== state.view || query !== state.search.trim() || selectedPage !== page) return;
    if (selectedPage > 1) {
      page -= 1;
      const button = target.querySelector('.load-more');
      if (button) button.disabled = false;
      notify(error.message);
    } else failure(target, error);
  }
}

async function playlists() {
  const result = await request(path('playlists'));
  const rows = [...result.results];
  for (let count = 50; count < result.count; count += 50) {
    const next = await request(path('playlists') + '?page=' + (count / 50 + 1));
    rows.push(...next.results);
  }
  return rows;
}

async function library(view) {
  if (!state.user) {
    setView('<h1>Коллекция</h1>' + message('Войди, чтобы открыть любимое и свои плейлисты.') +
      '<button class="pill" data-action="login">Войти</button>');
    return;
  }
  setView('<h1>Коллекция</h1><div id="library-content">' + message('Загружаем плейлисты…') + '</div>');
  const target = $('#library-content');
  try {
    const rows = await playlists();
    if (view !== state.view) return;
    target.innerHTML = '<div class="section"><div class="section-head"><h2>Плейлисты</h2>' +
      '<button class="text-action" data-action="new-playlist">Создать плейлист</button></div><div class="shelf">' +
      card('Любимое', 'Треки с лайком', artwork(null, 'heart'), 'favorites') +
      rows.map(item => card(item.title, item.track_count + ' треков', artwork(item.cover_url, 'library'), 'playlist', item.id)).join('') +
      '</div></div>' + section('История', '<button class="pill secondary" data-action="history">' + glyph('history') + 'Недавно слушал</button>');
  } catch (error) {
    if (view === state.view) failure(target, error);
  }
}

async function detail(view, type, id, currentPage = 1) {
  const title = ({favorites: 'Любимое', history: 'История', playlist: 'Плейлист', album: 'Альбом'})[type];
  const back = type === 'album' ? 'home' : 'library';
  if (currentPage === 1) setView('<div class="page-top">' + btn('back', 'back', 'Назад', 'data-target="' + back + '"') +
    '<span class="muted">' + title + '</span></div><div id="detail-content">' + message('Загружаем треки…') + '</div>');
  const target = $('#detail-content');
  try {
    let info = {title};
    let data;
    if (type === 'favorites' || type === 'history') {
      data = await webTracks('/collection/' + (type === 'favorites' ? 'liked' : 'history') + '/', currentPage);
    } else if (type === 'playlist') {
      info = await request(path('playlists/' + id));
      data = {tracks: remember(info.tracks)};
    } else {
      const anchor = state.albums.get(id) || state.tracks.get(id);
      const result = await request(path('albums/' + id + '/tracks'));
      data = {tracks: remember(result.tracks)};
      info = {title: anchor?.album || title, description: anchor?.artist || data.tracks[0]?.artist, cover_url: anchor?.cover || data.tracks[0]?.cover};
    }
    if (view !== state.view) return;
    if (currentPage === 1) {
      target.innerHTML = '<div class="detail">' + artwork(info.cover_url, type === 'favorites' ? 'heart' : type === 'history' ? 'history' : 'library') +
        '<div><h1>' + escape(info.title) + '</h1>' + (info.description ? '<p class="muted">' + escape(info.description) + '</p>' : '') +
        '</div></div>' + (data.tracks.length ? '<button class="pill" data-action="play-list">' + glyph('play') + 'Слушать</button>' : '') +
        '<div id="detail-rows" class="section">' + listMarkup(data.tracks, 'detail', 'Здесь пока нет треков.') + '</div>';
    } else {
      target.querySelector('.load-more')?.remove();
      const previous = state.lists.get('detail');
      const unique = data.tracks.filter(track => !previous.includes(track.id));
      state.lists.set('detail', [...previous, ...unique.map(track => track.id)]);
      $('#detail-rows').insertAdjacentHTML('beforeend', trackRows(unique, 'detail'));
    }
    if (data.more) target.insertAdjacentHTML('beforeend', '<button class="pill secondary load-more" data-action="more-detail" data-page="' +
      (currentPage + 1) + '">Показать ещё</button>');
    updateCurrent();
    if (type === 'playlist') syncLikes(data.tracks).catch(() => {});
  } catch (error) {
    if (view !== state.view) return;
    if (currentPage > 1) {
      const button = target.querySelector('.load-more');
      if (button) button.disabled = false;
      notify(error.message);
    } else failure(target, error);
  }
}

function render(scroll = true) {
  const [requested, rawId] = location.hash.slice(1).split('/');
  const route = ['home', 'search', 'library', 'favorites', 'history', 'playlist', 'album'].includes(requested) ? requested : 'home';
  const view = ++state.view;
  state.route = route;
  state.lists.clear();
  document.querySelectorAll('[data-tab]').forEach(tab => {
    const section = route === 'album' ? 'home' : ['playlist', 'favorites', 'history'].includes(route) ? 'library' : route;
    if (section === tab.dataset.tab) tab.setAttribute('aria-current', 'page');
    else tab.removeAttribute('aria-current');
  });
  if (scroll) window.scrollTo(0, 0);
  if (route === 'home') home(view);
  else if (route === 'search') searchScreen(view);
  else if (route === 'library') library(view);
  else if (state.user) detail(view, route, Number(rawId));
  else setView('<h1>Вход</h1>' + message('Войди, чтобы открыть этот раздел.') + '<button class="pill" data-action="login">Войти</button>');
}

function updateCurrent() {
  const track = state.playing;
  document.querySelectorAll('[data-row]').forEach(row => row.classList.toggle('current', Number(row.dataset.row) === track?.id));
  document.querySelectorAll('[data-like], #player-like').forEach(button => {
    const id = Number(button.dataset.like || track?.id);
    const label = liked(id) ? 'Убрать из любимого' : 'Добавить в любимое';
    button.setAttribute('aria-pressed', String(liked(id)));
    button.setAttribute('aria-label', label);
    button.title = label;
    button.disabled = likedPending.has(id);
  });
}

function updatePlayback() {
  document.querySelectorAll('[data-play]').forEach(button => {
    const label = audio.paused ? 'Воспроизвести' : 'Пауза';
    button.innerHTML = glyph(audio.paused ? 'play' : 'pause');
    button.setAttribute('aria-label', label);
    button.title = label;
  });
  if (navigator.mediaSession) {
    navigator.mediaSession.playbackState = state.playing ? (audio.paused ? 'paused' : 'playing') : 'none';
  }
}

function updateTime() {
  const duration = Number.isFinite(audio.duration) && audio.duration > 0 ? audio.duration : 0;
  seek.disabled = !duration;
  seek.max = duration || 1;
  seek.value = duration ? audio.currentTime : 0;
  $('#elapsed').textContent = time(audio.currentTime);
  $('#duration').textContent = time(duration);
  $('#mini-progress').value = duration ? audio.currentTime / duration : 0;
}

function playerError(text = '') {
  $('#player-error').textContent = text;
  $('#player-error').hidden = !text;
  if (text && !player.open) notify(text);
}

async function play() {
  playerError();
  try {
    await audio.play();
  } catch (error) {
    if (error.name !== 'AbortError') playerError('Не удалось запустить трек. Попробуй нажать ещё раз.');
  }
}

function select(id, source = 'manual', outcome = 'skip') {
  const track = state.tracks.get(id);
  if (!track) return;
  if (state.playing) signals?.finish(audio, outcome);
  audio.pause();
  state.playing = track;
  recordedTrack = false;
  signals?.select(id, source);
  audio.src = track.src;
  $('#mini').hidden = false;
  for (const prefix of ['mini', 'player']) {
    $('#' + prefix + '-art').innerHTML = image(track.cover, true);
    $('#' + prefix + '-title').textContent = track.title;
    $('#' + prefix + '-artist').textContent = track.artist;
  }
  if (navigator.mediaSession && window.MediaMetadata) {
    navigator.mediaSession.metadata = new MediaMetadata({
      title: track.title, artist: track.artist, album: track.album || '',
      artwork: [{src: new URL(track.cover, location.href).href}],
    });
  }
  updateCurrent();
  updateTime();
  drawQueue();
  play();
}

function listen(ids, id = ids[0], wave = false) {
  if (!ids.length || !id) return;
  if (!state.user) return openLogin(() => listen(ids, id, wave));
  state.queue = [...ids];
  state.trail = [id];
  state.wave = wave;
  select(id, wave ? 'recommendation' : 'manual');
}

async function waveTracks(exclude = []) {
  const result = await request(path('recommendations/wave') + '?' + new URLSearchParams({exclude: exclude.slice(-100).join(',')}));
  const tracks = remember(result.tracks);
  if (!tracks.length) throw new Error('Для волны пока нет подходящих треков.');
  return tracks.map(track => track.id);
}

async function startWave() {
  if (!state.user) return openLogin(startWave);
  const button = screen.querySelector('[data-action="wave"]');
  if (button) button.disabled = true;
  const account = state.user.id;
  const current = state.playing;
  try {
    const ids = await waveTracks();
    if (state.user?.id !== account || state.playing !== current) return;
    listen(ids, ids[0], true);
  } catch (error) {
    notify(error.message);
  } finally {
    if (button) button.disabled = false;
  }
}

async function advance(automatic = false) {
  if (!state.playing) return;
  const {id} = state.playing;
  if (automatic && state.repeat) {
    select(id, 'automatic', 'ended');
    return;
  }
  let next = state.queue[state.queue.indexOf(id) + 1];
  if (state.shuffle) {
    const choices = state.queue.filter(item => !state.trail.includes(item));
    next = choices[Math.floor(Math.random() * choices.length)];
  }
  if (!next && state.wave && !state.moreWave) {
    const queue = state.queue;
    state.moreWave = true;
    try {
      const ids = await waveTracks(state.trail);
      if (state.queue !== queue || state.playing?.id !== id) return;
      const fresh = ids.filter(item => !queue.includes(item));
      state.queue = [...queue, ...fresh];
      next = fresh[0];
    } catch (error) {
      playerError(error.message);
    } finally {
      state.moreWave = false;
    }
  }
  if (!next || state.playing?.id !== id) {
    if (automatic && state.playing?.id === id) signals?.finish(audio, 'ended');
    return;
  }
  state.trail.push(next);
  select(next, state.wave ? 'recommendation' : automatic ? 'automatic' : 'manual', automatic ? 'ended' : 'skip');
}

function previous() {
  if (!state.playing) return;
  if (audio.currentTime > 3) {
    audio.currentTime = 0;
    return;
  }
  const prior = state.trail.length > 1 ? state.trail.at(-2) : state.queue[state.queue.indexOf(state.playing.id) - 1];
  if (!prior) {
    if (Number.isFinite(audio.duration)) audio.currentTime = 0;
    return;
  }
  state.trail.pop();
  if (!state.trail.length) state.trail.push(prior);
  select(prior, state.wave ? 'recommendation' : 'manual');
}

function drawQueue() {
  if ($('#queue').hidden) return;
  const rows = state.queue.map(id => state.tracks.get(id));
  $('#queue').innerHTML = '<h2 class="notice">Очередь</h2>' + listMarkup(rows, 'queue');
  updateCurrent();
}

function dialogMarkup(title, content) {
  sheet.innerHTML = '<header class="dialog-top"><h2>' + escape(title) + '</h2>' +
    btn('close-sheet', 'close', 'Закрыть') + '</header>' + content;
  if (!sheet.open) sheet.showModal();
}

function setUser(user) {
  state.user = user;
  document.body.dataset.account = user?.id || '';
  updateProfile();
}

function openLogin(then, register = false) {
  dialogMarkup(register ? 'Регистрация' : 'Вход в HeavySwagMusic', '<form id="auth-form">' +
    '<label>Логин<input name="username" autocomplete="username" maxlength="150" required></label>' +
    (register ? '<label>Имя в профиле<input name="display_name" autocomplete="nickname" maxlength="80"></label>' : '') +
    '<label>Пароль<input name="' + (register ? 'password1' : 'password') + '" type="password" autocomplete="' +
    (register ? 'new-password' : 'current-password') + '" required></label>' +
    (register ? '<label>Повтори пароль<input name="password2" type="password" autocomplete="new-password" required></label>' : '') +
    '<p class="notice" role="status" hidden></p><button class="pill" type="submit">' + (register ? 'Зарегистрироваться' : 'Войти') +
    '</button></form><button class="text-action" id="auth-switch">' + (register ? 'Уже есть аккаунт' : 'Создать аккаунт') + '</button>');
  $('#auth-switch').onclick = () => openLogin(then, !register);
  $('#auth-form').onsubmit = async event => {
    event.preventDefault();
    const form = event.currentTarget;
    const button = form.querySelector('[type=submit]');
    button.disabled = true;
    try {
      const user = await request(path('auth/' + (register ? 'register' : 'login')), {
        method: 'POST', data: Object.fromEntries(new FormData(form)),
      });
      state.csrf = '';
      $('#player-like-form input').value = '';
      setUser(user);
      sheet.close();
      await prepareCsrf().catch(() => {});
      render(false);
      if (then) then();
    } catch (error) {
      const label = form.querySelector('[role=status]');
      label.textContent = error.message;
      label.hidden = false;
    } finally {
      button.disabled = false;
    }
  };
}

async function prepareCsrf() {
  if (state.csrf) return state.csrf;
  csrfRequest ??= request(path('auth/csrf')).then(result => {
    state.csrf = result.csrfToken;
    $('#player-like-form input').value = state.csrf;
    return state.csrf;
  }).finally(() => { csrfRequest = undefined; });
  return csrfRequest;
}

async function logout() {
  await request(path('auth/logout'), {method: 'POST'});
  signals?.finish(audio, 'skip');
  state.playing = null;
  audio.pause();
  audio.removeAttribute('src');
  audio.load();
  $('#mini').hidden = true;
  if (navigator.mediaSession) navigator.mediaSession.metadata = null;
  if (player.open) player.close();
  state.queue = [];
  state.trail = [];
  state.tracks.clear();
  state.albums.clear();
  state.favorites.clear();
  state.csrf = '';
  $('#player-like-form input').value = '';
  setUser(null);
  sheet.close();
  render(false);
}

async function like(id) {
  if (!state.user) {
    openLogin(() => like(id).catch(error => notify(error.message)));
    return;
  }
  if (likedPending.has(id)) return;
  likedPending.add(id);
  updateCurrent();
  try {
    const result = await request(state.tracks.get(id).likeUrl, {
      method: 'POST', form: new URLSearchParams({action: liked(id) ? 'unlike' : 'like'}),
    });
    state.favorites.set(id, result.liked);
    if (state.route === 'favorites' && !result.liked && state.lists.has('detail')) {
      screen.querySelector('[data-row="' + id + '"]')?.remove();
      const rows = state.lists.get('detail').filter(item => item !== id);
      state.lists.set('detail', rows);
      if (!rows.length) {
        $('#detail-rows').innerHTML = message('Здесь пока нет треков.');
        screen.querySelector('[data-action="play-list"]')?.remove();
      }
    }
  } finally {
    likedPending.delete(id);
    updateCurrent();
  }
}

function newPlaylist() {
  dialogMarkup('Новый плейлист', '<form id="new-list"><label>Название<input name="title" maxlength="120" required></label>' +
    '<p class="notice" role="status" hidden></p><button class="pill" type="submit">Создать</button></form>');
  $('#new-list').onsubmit = async event => {
    event.preventDefault();
    const form = event.currentTarget;
    const button = form.querySelector('[type=submit]');
    button.disabled = true;
    try {
      const playlist = await request(path('playlists'), {method: 'POST', data: Object.fromEntries(new FormData(form))});
      sheet.close();
      location.hash = 'playlist/' + playlist.id;
    } catch (error) {
      const label = form.querySelector('[role=status]');
      label.textContent = error.message;
      label.hidden = false;
    } finally {
      button.disabled = false;
    }
  };
}

function trackMenu(id) {
  const track = state.tracks.get(id);
  const artists = track.artists || track.artist.split(';').map(value => value.trim()).filter(Boolean);
  dialogMarkup(track.title, '<div class="sheet-list">' + (track.album ?
    '<button data-action="album" data-id="' + id + '">Альбом · ' + escape(track.album) + '</button>' : '') +
    artists.map(name => '<button data-action="artist" data-name="' + escape(name) + '">Исполнитель · ' + escape(name) + '</button>').join('') +
    '<button data-action="choose-playlist" data-id="' + id + '">Добавить в плейлист</button></div>');
}

async function choosePlaylist(id) {
  if (!state.user) return openLogin(() => choosePlaylist(id).catch(error => notify(error.message)));
  dialogMarkup('Добавить в плейлист', message('Загружаем плейлисты…'));
  const original = sheet.firstElementChild;
  const rows = await playlists();
  if (!sheet.open || original !== sheet.firstElementChild) return;
  dialogMarkup('Добавить в плейлист', rows.length ? '<div class="sheet-list">' + rows.map(item =>
    '<button data-action="add-to" data-id="' + id + '" data-playlist="' + item.id + '">' + escape(item.title) + '</button>').join('') +
    '</div>' : message('Сначала создай плейлист в коллекции.') + '<button class="pill" data-action="new-playlist">Создать</button>');
}

function go(route) {
  if (sheet.open) sheet.close();
  if (player.open) player.close();
  if (location.hash === '#' + route) render();
  else location.hash = route;
}

const actions = {
  retry: () => render(false),
  wave: startWave,
  login: () => openLogin(),
  player: () => { if (!player.open) player.showModal(); },
  close: () => player.close(),
  'close-sheet': () => sheet.close(),
  toggle: () => audio.paused ? play() : audio.pause(),
  next: () => advance(),
  previous,
  queue: button => {
    $('#queue').hidden = !$('#queue').hidden;
    button.setAttribute('aria-expanded', String(!$('#queue').hidden));
    drawQueue();
  },
  shuffle: button => {
    state.shuffle = !state.shuffle;
    state.trail = state.playing ? [state.playing.id] : [];
    button.setAttribute('aria-pressed', String(state.shuffle));
  },
  repeat: button => {
    state.repeat = !state.repeat;
    button.setAttribute('aria-pressed', String(state.repeat));
  },
  track: button => {
    const id = Number(button.dataset.id);
    if (state.playing?.id === id) return actions.toggle();
    if (button.dataset.list === 'queue') {
      state.trail.push(id);
      return select(id, state.wave ? 'recommendation' : 'manual');
    }
    listen(state.lists.get(button.dataset.list), id);
  },
  'play-list': () => listen(state.lists.get('detail')),
  playlist: button => go('playlist/' + button.dataset.id),
  favorites: () => go('favorites'),
  history: () => go('history'),
  album: button => {
    if (!state.user) return openLogin(() => go('album/' + button.dataset.id));
    go('album/' + button.dataset.id);
  },
  back: button => go(button.dataset.target),
  artist: button => {
    state.search = button.dataset.name;
    go('search');
  },
  'more-search': button => {
    button.disabled = true;
    searchResults(state.view, ++page);
  },
  'more-detail': button => {
    button.disabled = true;
    detail(state.view, state.route, 0, Number(button.dataset.page));
  },
  like: button => like(Number(button.dataset.like || state.playing?.id)),
  menu: button => trackMenu(Number(button.dataset.id)),
  'new-playlist': newPlaylist,
  'choose-playlist': button => choosePlaylist(Number(button.dataset.id)),
  'add-to': async button => {
    button.disabled = true;
    try {
      const result = await request(path('playlists/' + button.dataset.playlist + '/tracks'), {
        method: 'POST', data: {track_id: button.dataset.id},
      });
      sheet.close();
      notify(result.status === 'already_added' ? 'Трек уже есть в плейлисте.' : 'Трек добавлен.');
    } finally {
      button.disabled = false;
    }
  },
  logout,
};

document.addEventListener('click', async event => {
  const button = event.target.closest('[data-action]');
  if (!button) return;
  try {
    await actions[button.dataset.action](button);
  } catch (error) {
    notify(error.message);
  }
});
document.addEventListener('input', event => {
  if (event.target.id !== 'query') return;
  state.search = event.target.value;
  const view = state.view;
  page = 1;
  clearTimeout(searchTimer);
  searchTimer = setTimeout(() => {
    if (view === state.view) searchResults(view, 1);
  }, 250);
});
document.addEventListener('error', event => {
  const target = event.target;
  if (target instanceof HTMLImageElement && !target.src.endsWith('/cover.svg')) target.src = 'cover.svg';
}, true);
$('#profile').onclick = () => state.user ? dialogMarkup('Аккаунт', '<div class="sheet-list"><p class="notice">' +
  escape(state.user.display_name || state.user.username) + '</p><button data-action="logout">Выйти</button></div>') : openLogin();
window.addEventListener('hashchange', () => render());
window.mobileBack = () => {
  if (sheet.open) { sheet.close(); return true; }
  if (player.open) { player.close(); return true; }
  if (state.route !== 'home') {
    go(['favorites', 'playlist', 'history'].includes(state.route) ? 'library' : 'home');
    return true;
  }
  return false;
};
seek.addEventListener('input', () => { audio.currentTime = Number(seek.value); });
audio.addEventListener('playing', () => {
  signals?.playing(audio);
  updatePlayback();
  if (!recordedTrack && state.playing) {
    recordedTrack = true;
    request('/tracks/' + state.playing.id + '/played/', {method: 'POST'}).catch(() => {});
  }
});
audio.addEventListener('pause', () => {
  signals?.suspend(audio);
  updatePlayback();
});
audio.addEventListener('seeking', () => signals?.seek());
audio.addEventListener('waiting', () => signals?.suspend(audio));
audio.addEventListener('timeupdate', () => {
  signals?.tick(audio);
  updateTime();
});
for (const event of ['loadedmetadata', 'durationchange', 'emptied']) audio.addEventListener(event, updateTime);
audio.addEventListener('ended', () => {
  updatePlayback();
  advance(true).catch(error => playerError(error.message));
});
audio.addEventListener('error', () => {
  if (state.playing) playerError('Аудиофайл недоступен. Проверь соединение или включи другой трек.');
});
if (navigator.mediaSession) {
  const handlers = {play, pause: () => audio.pause(), previoustrack: previous,
    nexttrack: () => advance(), seekto: event => { if (Number.isFinite(audio.duration)) audio.currentTime = event.seekTime; }};
  for (const [name, handler] of Object.entries(handlers)) {
    try { navigator.mediaSession.setActionHandler(name, handler); } catch {}
  }
}

document.querySelectorAll('[data-icon]').forEach(node => { node.innerHTML = glyph(node.dataset.icon); });
updateProfile();
updatePlayback();
render();
request(path('profile')).then(async user => {
  setUser(user);
  prepareCsrf().catch(() => {});
  if (!sheet.open) render(false);
}).catch(() => {});
