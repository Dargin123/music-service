(() => {
  'use strict';
  const enhanced = new WeakSet();
  let sequence = 0;
  const arrow = '<svg class="dropdown-chevron" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="m6 9 6 6 6-6"/></svg>';
  const opened = () => document.querySelectorAll('.custom-select[open]');
  function enhance(select) {
    if (enhanced.has(select) || select.multiple || select.size > 1) return;
    enhanced.add(select);
    const wrapper = document.createElement('details'); wrapper.className = 'custom-select';
    const trigger = document.createElement('summary');
    const caption = document.createElement('span'); caption.className = 'custom-select-value';
    const panel = document.createElement('div'); panel.className = 'custom-select-options';
    panel.id = `select-options-${++sequence}`; panel.setAttribute('role', 'listbox');
    const name = select.getAttribute('aria-label') || [...select.labels].map(label => label.textContent.trim()).join(' ') || 'Выбор';
    panel.setAttribute('aria-label', name);
    trigger.setAttribute('aria-haspopup', 'listbox'); trigger.setAttribute('aria-controls', panel.id);
    trigger.append(caption); trigger.insertAdjacentHTML('beforeend', arrow);
    select.before(wrapper); wrapper.append(trigger, panel, select);
    select.classList.add('custom-select-native'); select.tabIndex = -1; select.setAttribute('aria-hidden', 'true');
    let buttons = [], typed = '', lastTyped = 0;
    const enabled = () => buttons.filter(button => !button.disabled);
    const close = (focus = false) => { wrapper.open = false; if (focus) trigger.focus({preventScroll:true}); };
    const focusSelected = () => (buttons.find(button => button.getAttribute('aria-selected') === 'true' && !button.disabled) || enabled()[0])?.focus({preventScroll:true});
    function sync() {
      const option = select.selectedOptions[0];
      caption.textContent = option?.textContent || '';
      trigger.setAttribute('aria-label', `${name}: ${caption.textContent}`);
      trigger.setAttribute('aria-disabled', String(select.disabled));
      trigger.tabIndex = select.disabled ? -1 : 0;
      if (select.disabled) close();
      buttons.forEach((button, index) => {
        button.setAttribute('aria-selected', String(select.options[index].selected));
        button.disabled = select.disabled || select.options[index].disabled || select.options[index].parentElement.disabled === true;
      });
    }
    function rebuild() {
      buttons = [...select.options].map((option, index) => {
        const button = document.createElement('button');
        button.type = 'button'; button.className = 'secondary custom-select-option';
        button.setAttribute('role', 'option'); button.tabIndex = -1; button.textContent = option.textContent;
        button.addEventListener('click', () => {
          if (select.disabled || button.disabled) return;
          const changed = select.selectedIndex !== index;
          select.selectedIndex = index; sync(); close(true);
          if (changed) {
            select.dispatchEvent(new Event('input', {bubbles:true}));
            select.dispatchEvent(new Event('change', {bubbles:true}));
          }
        });
        return button;
      });
      panel.replaceChildren(...buttons); sync();
    }
    trigger.addEventListener('click', event => { if (select.disabled) event.preventDefault(); });
    wrapper.addEventListener('toggle', () => {
      trigger.setAttribute('aria-expanded', String(wrapper.open));
      if (!wrapper.open) return;
      opened().forEach(other => { if (other !== wrapper) other.open = false; });
      sync();
      const rect = trigger.getBoundingClientRect();
      const below = innerHeight - rect.bottom - 16, above = rect.top - 16;
      const upward = below < Math.min(panel.scrollHeight, 280) && above > below;
      wrapper.classList.toggle('opens-up', upward);
      panel.style.maxHeight = `${Math.max(80, Math.min(280, upward ? above : below))}px`;
      focusSelected();
    });
    wrapper.addEventListener('keydown', event => {
      if (select.disabled) return;
      if (event.key === 'Escape' && wrapper.open) {
        event.preventDefault(); event.stopPropagation(); close(true); return;
      }
      if (event.key === 'Tab') { close(true); return; }
      if (['Enter', ' '].includes(event.key) && buttons.includes(document.activeElement)) {
        event.preventDefault(); document.activeElement.click(); return;
      }
      const options = enabled();
      if (['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) {
        event.preventDefault();
        if (!wrapper.open) { wrapper.open = true; return; }
        const current = options.indexOf(document.activeElement);
        const index = event.key === 'Home' ? 0 : event.key === 'End' ? options.length - 1 :
          (current + (event.key === 'ArrowDown' ? 1 : -1) + options.length) % options.length;
        options[index]?.focus();
      } else if (event.key.length === 1 && event.key !== ' ' && !event.ctrlKey && !event.metaKey && !event.altKey) {
        event.preventDefault();
        typed = Date.now() - lastTyped > 700 ? event.key : typed + event.key; lastTyped = Date.now();
        const match = options.find(button => button.textContent.toLocaleLowerCase().startsWith(typed.toLocaleLowerCase()));
        if (match) { wrapper.open = true; requestAnimationFrame(() => match.focus()); }
      }
    });
    select.addEventListener('change', sync);
    select.addEventListener('focus', () => trigger.focus());
    select.addEventListener('invalid', () => trigger.focus());
    select.form?.addEventListener('reset', () => setTimeout(sync));
    new MutationObserver(rebuild).observe(select, {attributes:true, childList:true, subtree:true, characterData:true});
    trigger.setAttribute('aria-expanded', 'false');
    rebuild();
  }
  function scan(root) {
    if (root.matches?.('select')) enhance(root);
    root.querySelectorAll?.('select').forEach(enhance);
  }
  scan(document);
  // Internal navigation and search replace main without reloading the player.
  new MutationObserver(records => records.forEach(record => record.addedNodes.forEach(scan)))
    .observe(document.body, {childList:true, subtree:true});
  document.addEventListener('pointerdown', event => opened().forEach(menu => {
    if (!menu.contains(event.target)) menu.open = false;
  }));
  window.addEventListener('resize', () => opened().forEach(menu => { menu.open = false; }));
})();
