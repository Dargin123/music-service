(() => {
  let timer, controller, generation = 0, deferredForm = null;
  const isSearch = target => target.closest?.('form.catalog-search, form[data-live-search]');
  function cancel() {
    clearTimeout(timer);
    controller?.abort();
    deferredForm = null;
    generation++;
  }
  async function search(form) {
    cancel();
    const playlist = form.closest('[data-playlist-page]');
    if (playlist?.getAttribute('aria-busy') === 'true') { deferredForm = form; return; }
    const revision = playlist?.dataset.revision;
    const ticket = generation;
    controller = new AbortController();
    const results = form.parentElement.querySelector('#search-results');
    const status = form.parentElement.querySelector('#live-search-status');
    if (!results || !status) return;
    const url = new URL(form.getAttribute('action') || location.href, location.href);
    url.search = new URLSearchParams(new FormData(form)).toString();
    status.textContent = 'Поиск…'; results.setAttribute('aria-busy', 'true');
    try {
      const response = await fetch(url, {signal:controller.signal, headers:{'X-Live-Search':'1'}});
      if (!response.ok || response.redirected || !response.headers.get('Content-Type')?.includes('text/html')) throw new Error();
      const html = await response.text();
      if (ticket !== generation || !form.isConnected || !results.isConnected) return;
      if (playlist?.getAttribute('aria-busy') === 'true') { deferredForm = form; return; }
      if (playlist && playlist.dataset.revision !== revision) { search(form); return; }
      results.innerHTML = html;
      const state = results.querySelector('[data-search-state]');
      const count = form.parentElement.querySelector('[data-search-count]');
      if (count && state) count.textContent = state.dataset.count;
      if (playlist && state) {
        playlist.dataset.manual = state.dataset.manual;
        playlist.dataset.revision = state.dataset.revision;
        playlist.querySelector('[data-total-count]').textContent = state.dataset.totalCount;
      }
      status.textContent = 'Результаты обновлены';
      history.replaceState({}, '', url);
      document.dispatchEvent(new Event('music:search-updated'));
    } catch (error) {
      if (ticket === generation && form.isConnected && error.name !== 'AbortError') status.textContent = 'Не удалось обновить поиск. Попробуй ещё раз.';
    } finally {
      if (ticket === generation) results.removeAttribute('aria-busy');
    }
  }
  document.addEventListener('input', event => {
    const form = isSearch(event.target);
    if (!form || event.target.name !== 'q') return;
    cancel();
    if (event.isComposing) return;
    timer = setTimeout(() => search(form), 250);
  });
  document.addEventListener('compositionend', event => {
    const form = isSearch(event.target);
    if (form && event.target.name === 'q') { cancel(); timer = setTimeout(() => search(form), 250); }
  });
  document.addEventListener('change', event => {
    const form = isSearch(event.target);
    if (form && event.target.tagName === 'SELECT') search(form);
  });
  document.addEventListener('submit', event => {
    const form = isSearch(event.target);
    if (!form) return;
    event.preventDefault(); search(form);
  }, true);
  window.addEventListener('popstate', cancel);
  document.addEventListener('music:playlist-settled', event => {
    const form = deferredForm;
    if (form?.isConnected && form.closest('[data-playlist-page]') === event.target) search(form);
  });
})();
