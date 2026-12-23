(() => {
  'use strict';
  const opened = () => document.querySelectorAll('.track-menu[open]');
  function close(menu, focus = false) {
    menu.open = false;
    if (focus) menu.querySelector('summary').focus({preventScroll:true});
  }
  function place(menu) {
    const panel = menu.querySelector('.track-dropdown');
    const anchor = menu.querySelector('summary').getBoundingClientRect();
    const rect = panel.getBoundingClientRect();
    const bottom = Math.min(innerHeight - 12, document.querySelector('#player:not([hidden])')?.getBoundingClientRect().top ?? innerHeight - 12);
    const top = anchor.bottom + 6 + rect.height > bottom ? Math.max(12, anchor.top - rect.height - 6) : anchor.bottom + 6;
    panel.style.position = 'fixed';
    panel.style.left = `${Math.max(12, Math.min(anchor.right - rect.width, innerWidth - rect.width - 12))}px`;
    panel.style.top = `${top}px`;
    panel.style.maxHeight = `${Math.max(80, innerHeight - top - 12)}px`;
  }
  // Capture native details events, including menus inserted by live search/navigation.
  document.addEventListener('toggle', event => {
    const menu = event.target.closest('.track-menu');
    if (!menu?.open) return;
    if (event.target === menu) opened().forEach(other => { if (other !== menu) close(other); });
    place(menu);
  }, true);
  document.addEventListener('pointerdown', event => opened().forEach(menu => { if (!menu.contains(event.target)) close(menu); }));
  document.addEventListener('keydown', event => {
    if (event.key !== 'Escape') return;
    const menus = opened();
    if (menus.length) { event.preventDefault(); menus.forEach(menu => close(menu, true)); }
  });
  window.addEventListener('resize', () => opened().forEach(menu => close(menu)));
  document.addEventListener('scroll', event => {
    if (!event.target.closest?.('.track-dropdown')) opened().forEach(menu => close(menu));
  }, true);
})();
