(() => {
  const name = document.getElementById('profile-name');
  if (!name) return;
  const viewport = name.parentElement;
  const summary = name.closest('summary');
  const update = () => {
    const overflow = Math.max(0, name.scrollWidth - viewport.clientWidth);
    viewport.classList.toggle('is-overflowing', overflow > 1);
    name.style.setProperty('--name-overflow', `${overflow}px`);
    name.style.setProperty('--name-duration', `${Math.max(7, overflow / 24 * 2 + 3)}s`);
    name.title = name.textContent;
    summary.setAttribute('aria-label', `Профиль: ${name.textContent}`);
  };
  if ('ResizeObserver' in window) {
    const observer = new ResizeObserver(update);
    observer.observe(viewport);
    observer.observe(name);
  } else {
    window.addEventListener('resize', update);
  }
  new MutationObserver(update).observe(name, {childList:true, characterData:true, subtree:true});
  if (document.fonts) document.fonts.ready.then(update);
  update();
})();
