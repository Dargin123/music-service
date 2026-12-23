(() => {
  const reducedMotion = matchMedia('(prefers-reduced-motion: reduce)');
  let stage, release;

  function mount() {
    const next = document.querySelector('.wave-stage');
    if (next === stage) return;
    release?.();
    stage = next;
    if (!next) return;
    const canvas = next.querySelector('canvas');
    const context = canvas?.getContext('2d');
    if (!context) return;

    let width = 0, height = 0, frame = 0, phase = .28, last = 0, visible = false;
    const active = () => visible && !document.hidden && !reducedMotion.matches &&
      next.dataset.waveState === 'playing';

    function contour(radius, time, light) {
      const stretch = Math.min(2.55, Math.max(1.05, width / height * .84));
      context.beginPath();
      for (let step = 0; step < 120; step++) {
        const angle = step / 120 * 2 * Math.PI;
        const shape = 1 + .105 * Math.sin(angle * 3 + radius * .75 - time) +
          .062 * Math.sin(angle * 5 - radius * .92 + time * 1.4);
        const x = width / 2 + Math.cos(angle) * radius * height * stretch * shape;
        const y = height / 2 + Math.sin(angle) * radius * height * shape;
        if (step === 0) context.moveTo(x, y);
        else context.lineTo(x, y);
      }
      context.closePath();
      context.globalAlpha = light * .25;
      context.lineWidth = Math.max(5, height * .031);
      context.stroke();
      context.globalAlpha = light;
      context.lineWidth = 1.25;
      context.stroke();
    }

    function paint() {
      if (!width || !height) return;
      context.clearRect(0, 0, width, height);
      context.globalCompositeOperation = 'screen';
      const light = context.createLinearGradient(0, height * .9, width, height * .14);
      light.addColorStop(0, '#5f31c9');
      light.addColorStop(.31, '#a05bff');
      light.addColorStop(.53, '#d9adff');
      light.addColorStop(.76, '#ba65fb');
      light.addColorStop(1, '#6347cc');
      context.strokeStyle = light;
      const travel = phase % 1;
      for (let index = 0; index < 10; index++) {
        const distance = (index + travel) / 10;
        const radius = .11 + distance * .68;
        contour(radius, phase * Math.PI * .6, .66 * Math.sin(distance * Math.PI));
      }
      context.globalAlpha = 1;
    }

    function tick(now) {
      frame = 0;
      if (!active()) { last = 0; return; }
      if (!last || now - last >= 30) {
        phase += last ? Math.min(now - last, 50) * .00065 : 0;
        last = now;
        paint();
      }
      frame = requestAnimationFrame(tick);
    }

    function sync() {
      if (active() && !frame) frame = requestAnimationFrame(tick);
      else if (!active()) { cancelAnimationFrame(frame); frame = last = 0; paint(); }
    }

    const resize = new ResizeObserver(([entry]) => {
      width = entry.contentRect.width;
      height = entry.contentRect.height;
      const scale = Math.min(devicePixelRatio || 1, 1.5);
      canvas.width = Math.round(width * scale);
      canvas.height = Math.round(height * scale);
      context.scale(scale, scale);
      paint();
    });
    resize.observe(canvas);
    const intersection = new IntersectionObserver(([entry]) => { visible = entry.isIntersecting; sync(); });
    intersection.observe(next);
    const state = new MutationObserver(sync);
    state.observe(next, {attributes:true, attributeFilter:['data-wave-state']});
    reducedMotion.addEventListener('change', sync);
    document.addEventListener('visibilitychange', sync);
    release = () => {
      resize.disconnect(); intersection.disconnect(); state.disconnect(); cancelAnimationFrame(frame);
      reducedMotion.removeEventListener('change', sync);
      document.removeEventListener('visibilitychange', sync);
    };
  }

  mount();
  new MutationObserver(mount).observe(document.body, {childList:true});
})();
