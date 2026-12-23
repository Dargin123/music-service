(() => {
  'use strict';
  const busy = new WeakSet();
  let dragged = null;
  const rows = page => [...page.querySelectorAll('[data-entry]')];
  const selected = page => rows(page).filter(row => row.querySelector('[data-select-track]').checked);
  const status = (page, text) => { page.querySelector('[data-playlist-status]').textContent = text; };
  function refresh(page) {
    const count = selected(page).length, all = page.querySelector('[data-select-all]');
    all.checked = count > 0 && count === rows(page).length;
    all.indeterminate = count > 0 && count < rows(page).length;
    page.querySelector('[data-selection-count]').textContent = 'Выбрано: ' + count;
    const target = page.querySelector('[name=target_id]').value;
    page.querySelectorAll('[data-playlist-bulk] button').forEach(button => {
      button.disabled = busy.has(page) || !count || (button.value !== 'remove' && !target);
    });
  }
  async function send(page, data) {
    if (busy.has(page)) return null;
    busy.add(page);
    page.setAttribute('aria-busy', 'true');
    page.querySelectorAll('[data-select-track], [data-select-all], [data-move-up], [data-move-down], [data-drag-handle], [data-playlist-bulk] select').forEach(el => { el.disabled = true; });
    refresh(page);
    try {
      const response = await fetch(page.dataset.manageUrl, {method:'POST', headers:{
        'Content-Type':'application/json', 'X-CSRFToken':page.querySelector('[name=csrfmiddlewaretoken]').value
      }, body:JSON.stringify({...data,revision:Number(page.dataset.revision)})});
      if (!response.ok || response.redirected) {
        throw new Error(response.status === 409 ? 'Плейлист изменился в другой вкладке. Обнови страницу.' : 'Не удалось сохранить изменения. Попробуй ещё раз.');
      }
      const result = await response.json();
      page.dataset.revision = String(result.revision);
      return result;
    } catch (error) { status(page, error.message); return null; }
    finally {
      busy.delete(page);page.removeAttribute('aria-busy');
      page.querySelectorAll('[data-select-track], [data-select-all], [data-move-up], [data-move-down], [data-drag-handle], [data-playlist-bulk] select').forEach(el => { el.disabled = false; });
      refresh(page);
      page.dispatchEvent(new Event('music:playlist-settled', {bubbles:true}));
    }
  }
  async function move(page, row, before) {
    if (!row || row === before || page.dataset.manual !== 'true' || busy.has(page)) return;
    const result = await send(page, {action:'reorder',track_ids:[Number(row.dataset.trackId)],
      before_id:before ? Number(before.dataset.trackId) : null});
    if (!result || !page.isConnected) return;
    row.parentElement.insertBefore(row, before);
    status(page, 'Порядок сохранён.');
  }
  document.addEventListener('change', event => {
    const page = event.target.closest('[data-playlist-page]');
    if (!page || busy.has(page)) return;
    if (event.target.matches('[data-select-all]')) {
      page.querySelectorAll('[data-select-track]').forEach(box => { box.checked = event.target.checked; });
    }
    refresh(page);
  });
  document.addEventListener('submit', async event => {
    if (!event.target.matches('[data-playlist-bulk]')) return;
    event.preventDefault();
    const page = event.target.closest('[data-playlist-page]'), action = event.submitter?.value;
    const chosen = selected(page);
    if (!chosen.length || !['remove','copy','move'].includes(action) || busy.has(page)) return;
    if (chosen.length > 1000) { status(page, 'За один раз можно выбрать до 1000 треков.'); return; }
    const payload = {action,track_ids:chosen.map(row => Number(row.dataset.trackId))};
    if (action !== 'remove') {
      payload.target_id = Number(page.querySelector('[name=target_id]').value);
      if (!payload.target_id) { status(page, 'Выбери плейлист назначения.'); return; }
    }
    const result = await send(page, payload);
    if (!result || !page.isConnected) return;
    if (action !== 'copy') {
      chosen.forEach(row => row.remove());
      const total = page.querySelector('[data-total-count]');
      total.textContent = String(Math.max(0, Number(total.textContent) - chosen.length));
      if (!rows(page).length) {
        const empty = document.createElement('p');empty.className='muted';empty.textContent='В списке пока нет треков.';
        page.querySelector('[data-track-list]').append(empty);
      }
    } else chosen.forEach(row => { row.querySelector('[data-select-track]').checked = false; });
    refresh(page);
    status(page, action === 'copy' ? 'Добавлено: ' + result.added + (result.skipped ? ' · Уже были в плейлисте: ' + result.skipped : '')
      : ({remove:'Убрано из плейлиста: ',move:'Перенесено: '})[action] + result.affected);
  }, true);
  document.addEventListener('click', event => {
    const button = event.target.closest('[data-move-up], [data-move-down]');
    if (!button) return;
    event.preventDefault();
    const row = button.closest('[data-entry]'), page = row.closest('[data-playlist-page]');
    if (button.matches('[data-move-up]')) {
      if (row.previousElementSibling?.matches('[data-entry]')) move(page, row, row.previousElementSibling);
    } else if (row.nextElementSibling?.matches('[data-entry]')) move(page, row, row.nextElementSibling.nextElementSibling);
  });
  document.addEventListener('dragstart', event => {
    const handle = event.target.closest('[data-drag-handle]');
    if (!handle) return;
    const row = handle.closest('[data-entry]'), page = row.closest('[data-playlist-page]');
    if (busy.has(page) || page.dataset.manual !== 'true') { event.preventDefault(); return; }
    dragged = {page,row};event.dataTransfer.effectAllowed='move';
    event.dataTransfer.setData('text/plain', row.dataset.trackId);
  });
  document.addEventListener('dragover', event => {
    const row = event.target.closest('[data-entry]');
    if (dragged && row?.closest('[data-playlist-page]') === dragged.page && !busy.has(dragged.page)) {
      event.preventDefault();row.classList.add('drag-over');
    }
  });
  document.addEventListener('dragleave', event => event.target.closest('[data-entry]')?.classList.remove('drag-over'));
  document.addEventListener('drop', event => {
    const row = event.target.closest('[data-entry]');
    if (!dragged || row?.closest('[data-playlist-page]') !== dragged.page) return;
    event.preventDefault();row.classList.remove('drag-over');
    const bounds = row.getBoundingClientRect();
    const before = event.clientY > bounds.y + bounds.height / 2 ? row.nextElementSibling : row;
    move(dragged.page, dragged.row, before);dragged=null;
  });
  document.addEventListener('dragend', () => {
    dragged?.page.querySelectorAll('.drag-over').forEach(row => row.classList.remove('drag-over'));dragged=null;
  });
})();

