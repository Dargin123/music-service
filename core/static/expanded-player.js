(() => {
  const opener = document.getElementById('player-expand');
  const dialog = document.getElementById('expanded-player');
  if (!opener || !dialog?.showModal) return;
  const cover = document.getElementById('player-cover');
  const largeCover = dialog.querySelector('.expanded-player-cover');
  const controls = dialog.querySelector('.expanded-player-controls');
  const close = dialog.querySelector('.expanded-player-close');
  const moved = [
    document.querySelector('#player .player-content'),
    document.getElementById('player-progress'),
    document.getElementById('equalizer-panel'),
    document.getElementById('queue'),
  ].map(node => {
    const marker = document.createComment('Docked player control');
    node.before(marker);
    return {node, marker};
  });

  function updateCover() { largeCover.src = cover.src; }
  const artwork = new MutationObserver(updateCover);
  opener.addEventListener('click', () => {
    if (dialog.open) return;
    updateCover();
    moved.forEach(({node}) => controls.append(node));
    dialog.showModal();
    artwork.observe(cover, {attributes:true, attributeFilter:['src']});
  });
  close.addEventListener('click', () => dialog.close());
  dialog.addEventListener('click', event => { if (event.target === dialog) dialog.close(); });
  dialog.addEventListener('close', () => {
    artwork.disconnect();
    moved.forEach(({node, marker}) => marker.after(node));
    opener.focus({preventScroll:true});
  });
  document.addEventListener('click', event => {
    if (dialog.open && event.target.closest('#player-artist a')) dialog.close();
  });
})();
