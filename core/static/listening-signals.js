(() => {
  const url = document.body.dataset.listeningUrl;
  if (!url || !globalThis.crypto?.randomUUID) return;
  let attempt, selection;

  function start() {
    if (!selection || attempt) return;
    attempt = {id: crypto.randomUUID(), started: Date.now(), sequence: 0,
      seconds: 0, ranges: [], lastSaved: 0, point: null, clock: 0, countSent: false};
  }

  function sample(media) {
    if (!attempt) return;
    const point = media.currentTime, clock = performance.now();
    const delta = point - attempt.point;
    const allowance = (clock - attempt.clock) / 1000 * Math.max(1, media.playbackRate) + .3;
    if (attempt.point !== null && !media.seeking && delta > 0 && delta <= allowance) {
      attempt.seconds += delta;
      let from = attempt.point, to = point;
      const ranges = [];
      for (const [a, b] of attempt.ranges) {
        if (b < from || a > to) ranges.push([a, b]);
        else { from = Math.min(from, a); to = Math.max(to, b); }
      }
      ranges.push([from, to]);
      attempt.ranges = ranges;
    }
    attempt.point = point;
    attempt.clock = clock;
  }

  function save(outcome = 'progress', force = false) {
    if (!attempt || attempt.seconds <= 0 || (!force && outcome === 'progress' && attempt.seconds - attempt.lastSaved < 1)) return;
    const token = document.querySelector('#player-like-form [name=csrfmiddlewaretoken]')?.value;
    if (!token) return;
    const heard = attempt.ranges.reduce((sum, [from, to]) => sum + to - from, 0);
    const payload = {account:document.body.dataset.account, track:selection.track, source:selection.source,
      id:attempt.id, started:attempt.started, sequence:++attempt.sequence,
      seconds:attempt.seconds, heard, outcome};
    attempt.lastSaved = attempt.seconds;
    const options = {method:'POST', keepalive:true,
      headers:{'Content-Type':'application/json', 'X-CSRFToken':token},
      body:JSON.stringify(payload)};
    const retry = () => setTimeout(() => fetch(url, options).catch(() => {}), 1500);
    fetch(url, options).then(response => { if (response.status >= 500) retry(); }, retry);
  }

  window.MusicListeningSignals = {
    select(track, source) { selection = {track:Number(track), source}; attempt = null; },
    playing(media) { start(); if (attempt) { attempt.point = null; sample(media); } },
    tick(media) {
      if (media.paused || media.seeking || media.readyState < 2) return;
      start(); sample(media);
      if (attempt && !attempt.countSent && Number.isFinite(media.duration) && media.duration > 0) {
        const heard = attempt.ranges.reduce((sum, [from, to]) => sum + to - from, 0);
        if (heard >= Math.min(30, media.duration / 2)) {
          attempt.countSent = true;
          save('progress', true);
        }
      }
      if (attempt && attempt.seconds - attempt.lastSaved >= 45) save();
    },
    suspend(media) { sample(media); if (attempt) attempt.point = null; save(); },
    seek() { if (attempt) attempt.point = null; },
    finish(media, outcome) {
      sample(media);
      save(outcome);
      attempt = null;
      if (outcome === 'ended' && selection) selection.source = 'automatic';
    },
  };
  window.addEventListener('pagehide', () => save());
  document.addEventListener('visibilitychange', () => { if (document.hidden) save(); });
})();
