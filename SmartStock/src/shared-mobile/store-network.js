(() => {
  const main = document.querySelector('main');
  if (!main) return;

  const indicator = document.createElement('p');
  indicator.className = 'connection';
  const dot = document.createElement('span');
  dot.className = 'connection-dot';
  dot.setAttribute('aria-hidden', 'true');
  const status = document.createElement('span');
  status.setAttribute('role', 'status');
  const retry = document.createElement('button');
  retry.type = 'button';
  retry.className = 'text-button';
  retry.textContent = 'Check again';
  indicator.append(dot, status, retry);
  main.prepend(indicator);

  const privatePanels = main.querySelectorAll('#home, #screenPanel, #account');
  const updateVisibility = () => {
    indicator.hidden = [...privatePanels].some(panel => !panel.hidden);
  };
  const panelObserver = new MutationObserver(updateVisibility);
  for (const panel of privatePanels) panelObserver.observe(panel, {attributes: true, attributeFilter: ['hidden']});
  updateVisibility();

  let activeCheck;
  let directory;

  async function stores(signal) {
    if (directory) return directory;
    const response = await fetch('/employees/mobile-management/store-networks', {
      credentials: 'omit', cache: 'no-store', redirect: 'error', signal
    });
    if (!response.ok) throw new Error('Store directory unavailable');
    const rows = await response.json();
    directory = [...new Map(rows.filter(store => Number.isInteger(store?.id) &&
      /^[1-9][0-9]{0,8}$/.test(String(store.id)) &&
      typeof store.name === 'string' && store.name.trim()).map(store => [store.id, store])).values()];
    return directory;
  }

  async function probe(store, signal) {
    try {
      const response = await fetch(`https://store-${store.id}-lan.deckers.gy:8444/mobile-management/network-location`, {
        credentials: 'omit', redirect: 'error', cache: 'no-store', targetAddressSpace: 'local', signal
      });
      return response.ok && (await response.json()).storeId === store.id ? store : null;
    } catch {
      return null;
    }
  }

  async function check() {
    activeCheck?.abort();
    const controller = new AbortController();
    activeCheck = controller;
    const timer = setTimeout(() => controller.abort(), 8000);
    status.textContent = 'Checking store network…';
    indicator.classList.remove('connected');
    retry.disabled = true;
    try {
      const candidates = await stores(controller.signal);
      if (!candidates.length) throw new Error('No managed stores configured');
      const matches = (await Promise.all(candidates.map(store => probe(store, controller.signal)))).filter(Boolean);
      if (activeCheck !== controller) return;
      indicator.classList.toggle('connected', matches.length === 1);
      status.textContent = matches.length === 1 ? `Connected to ${matches[0].name} store network` :
        matches.length > 1 ? `Multiple store networks reached (${matches.map(store => store.name).join(', ')})` :
        'No store network verified';
    } catch {
      if (activeCheck === controller) status.textContent = 'Store network check unavailable';
    } finally {
      clearTimeout(timer);
      if (activeCheck === controller) retry.disabled = false;
    }
  }

  retry.addEventListener('click', check);
  window.addEventListener('online', check);
  window.addEventListener('offline', () => {
    activeCheck?.abort();
    activeCheck = undefined;
    indicator.classList.remove('connected');
    status.textContent = 'No store network verified';
    retry.disabled = false;
  });
  document.addEventListener('visibilitychange', () => {
    if (!document.hidden) check();
  });
  check();
})();
