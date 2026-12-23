(() => {
  document.addEventListener('click', event => {
    const button = event.target.closest('[data-album-direction]');
    if (!button) return;
    const strip = button.closest('.album-strip')?.querySelector('.album-carousel');
    const direction = Number(button.dataset.albumDirection);
    if (!strip || ![-1,1].includes(direction)) return;
    strip.scrollBy({left:direction * strip.clientWidth * .85,
      behavior:window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth'});
  });
})();
