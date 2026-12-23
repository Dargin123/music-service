(() => {
  const first = document.getElementById('disk-warning');
  if (!first) return;
  const url = first.dataset.diskUrl;
  let running = false;
  let stopped = false;
  let timer;
  async function refresh() {
    if (stopped || running || document.visibilityState === 'hidden') return;
    running = true;
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 15000);
    try {
      const response = await fetch(url, {cache:'no-store', signal:controller.signal});
      const banner = document.getElementById('disk-warning');
      if (!banner) return;
      if (response.status === 401 || response.status === 403) {
        stopped = true;clearInterval(timer);banner.hidden = true;return;
      }
      if (!response.ok || response.redirected) throw new Error();
      const data = await response.json();
      banner.hidden = data.status === 'ok' && !data.stale;
      banner.dataset.level = data.status;
      banner.querySelector('span').textContent = data.message;
      document.querySelectorAll('[data-disk-field]').forEach(node => {
        const value = data[node.dataset.diskField];
        node.textContent = typeof value === 'number' ? value.toLocaleString('ru-RU') : value ?? '—';
      });
      document.querySelectorAll('[data-disk-checked]').forEach(node => {
        node.textContent = data.checked_at ? new Date(data.checked_at).toLocaleString('ru-RU') : 'пока нет данных';
      });
    } catch {
      const banner = document.getElementById('disk-warning');
      if (banner) {
        banner.hidden = false;banner.dataset.level = 'unknown';
        banner.querySelector('span').textContent = 'Не удалось обновить состояние диска.';
      }
    } finally { clearTimeout(timeout);running = false; }
  }
  timer = setInterval(refresh, 60000);
  document.addEventListener('visibilitychange', refresh);
})();
