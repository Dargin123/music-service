(() => {
  'use strict';
  const el = id => document.getElementById(id);
  if (!el('equalizer-panel')) return;
  const frequencies = [31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000];
  const presets = {
    flat: [0,0,0,0,0,0,0,0,0,0],
    bass: [6,5,4,2,0,0,0,0,0,0],
    treble: [0,0,0,0,0,1,2,3,4,5],
    vocal: [-3,-2,-1,0,2,4,3,1,0,-1],
    rock: [4,3,1,-1,-2,0,2,3,4,3],
    electronic: [5,4,2,0,-2,0,1,3,4,4]
  };
  const key = 'music-equalizer-v1';
  const presetNames = {flat:'Ровный', bass:'Бас', treble:'Высокие', vocal:'Вокал', rock:'Рок', electronic:'Электроника', custom:'Свой'};
  const clamp = value => Math.max(-12, Math.min(12, Number(value) || 0));
  let state = {preset:'flat', custom:frequencies.map(()=>0)};
  try {
    const saved = JSON.parse(localStorage.getItem(key));
    if (saved && (Object.hasOwn(presets, saved.preset) || saved.preset === 'custom')) {
      state = {preset:saved.preset,
        custom:Array.isArray(saved.custom) && saved.custom.length === 10 ? saved.custom.map(clamp) : state.custom};
    }
  } catch {}
  let context, input, filters, limiter;
  let routed = null;
  const sources = new WeakMap();
  const sliders = [], outputs = [], presetButtons = new Map();
  const gains = () => state.preset === 'custom' ? state.custom : presets[state.preset];
  function save() { try { localStorage.setItem(key, JSON.stringify(state)); } catch {} }
  function apply() {
    if (!context) return;
    const values = gains();
    filters.forEach((filter,index)=>filter.gain.setTargetAtTime(values[index], context.currentTime, .025));
    // Keep unity input gain: boosting one band must not turn down every other band.
    // The limiter handles peaks only, rather than compensating the maximum boost.
    const enabled = values.some(value => value !== 0);
    if (routed !== enabled) {
      input.disconnect();
      input.connect(enabled ? filters[0] : context.destination);
      routed = enabled;
    }
  }
  function render() {
    el('equalizer-preset-label').textContent = presetNames[state.preset];
    presetButtons.forEach((button,preset)=>button.setAttribute('aria-pressed',String(preset === state.preset)));
    el('equalizer-toggle').dataset.enabled = String(gains().some(value=>value !== 0));
    gains().forEach((value,index)=>{
      sliders[index].value = value;
      outputs[index].textContent = (value > 0 ? '+' : '') + value;
      sliders[index].setAttribute('aria-valuetext', `${value} дБ`);
    });
    apply(); save();
  }
  frequencies.forEach((frequency,index)=>{
    const label = document.createElement('label'); label.className = 'equalizer-band';
    const output = document.createElement('output'); output.id = `equalizer-value-${index}`;
    const slider = document.createElement('input'); slider.id = `equalizer-band-${index}`;
    slider.type = 'range'; slider.min = '-12'; slider.max = '12'; slider.step = '1';
    slider.setAttribute('aria-label', `${frequency} Гц`); slider.setAttribute('aria-orientation','vertical');
    output.setAttribute('for',slider.id);
    const caption = document.createElement('span'); caption.textContent = frequency >= 1000 ? `${frequency/1000}k` : String(frequency);
    slider.addEventListener('input',()=>{
      const values = [...gains()]; values[index] = clamp(slider.value);
      state.custom = values; state.preset = 'custom'; render();
    });
    label.append(output,slider,caption); el('equalizer-bands').append(label);
    sliders.push(slider); outputs.push(output);
  });
  Object.entries(presetNames).forEach(([preset,name])=>{
    const button = document.createElement('button');
    button.id = `equalizer-preset-${preset}`; button.type = 'button'; button.className = 'secondary equalizer-preset-option';
    button.textContent = name;
    button.addEventListener('click',()=>{
      state.preset = preset; render(); el('equalizer-presets').open = false;
      el('equalizer-presets').querySelector('summary').focus({preventScroll:true});
    });
    presetButtons.set(preset,button); el('equalizer-preset-options').append(button);
  });
  el('equalizer-reset').addEventListener('click',()=>{ state.preset = 'flat'; render(); el('equalizer-presets').open = false; });
  function show(open, restoreFocus = false) {
    if (open) el('volume-toggle').setAttribute('aria-expanded','false');
    el('equalizer-panel').hidden = !open;
    if (!open) el('equalizer-presets').open = false;
    el('equalizer-toggle').setAttribute('aria-expanded',String(open));
    if (restoreFocus) el('equalizer-toggle').focus();
  }
  el('equalizer-toggle').addEventListener('click',()=>show(el('equalizer-panel').hidden));
  el('equalizer-close').addEventListener('click',()=>show(false,true));
  document.addEventListener('pointerdown',event=>{
    if (!el('equalizer-presets').contains(event.target)) el('equalizer-presets').open = false;
    if (!el('equalizer-panel').contains(event.target) && !el('equalizer-toggle').contains(event.target)) show(false);
  });
  document.addEventListener('keydown',event=>{ if (event.key === 'Escape' && !el('equalizer-panel').hidden) show(false,true); });
  function attach(media) {
    const AudioContext = window.AudioContext || window.webkitAudioContext;
    if (!AudioContext) {
      el('equalizer-status').textContent = 'Этот браузер не поддерживает эквалайзер. Воспроизведение доступно.';
      return;
    }
    try {
      if (!context) {
        context = new AudioContext(); input = context.createGain();
        filters = frequencies.map(frequency=>{
          const filter = context.createBiquadFilter(); filter.type = 'peaking';
          filter.frequency.value = Math.min(frequency, context.sampleRate * .45); filter.Q.value = 1.4;
          return filter;
        });
        limiter = context.createDynamicsCompressor(); limiter.threshold.value = 0; limiter.knee.value = 0;
        limiter.ratio.value = 20; limiter.attack.value = .003; limiter.release.value = .08;
        filters.forEach((filter,index)=>filter.connect(filters[index+1] || limiter));
        limiter.connect(context.destination); apply();
      }
      if (!sources.has(media)) {
        const source = context.createMediaElementSource(media); source.connect(input); sources.set(media,source);
      }
      if (context.state === 'suspended') context.resume().catch(()=>{
        el('equalizer-status').textContent = 'Нажми воспроизведение, чтобы включить звук.';
      });
    } catch {
      el('equalizer-status').textContent = 'Не удалось включить обработку звука в этом браузере.';
    }
  }
  window.MusicEqualizer = {attach};
  render();
})();
