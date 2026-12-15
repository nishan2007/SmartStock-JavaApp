(() => {
  const byId = id => document.getElementById(id);
  const publicIds = new Set(['downloads', 'downloadAuth', 'managedStaff', 'networkSetup', 'pics']);
  let busy = false, issuesOnly = false, snapshot;
  const time = ms => new Date(ms).toLocaleTimeString([], {hour:'numeric',minute:'2-digit',second:'2-digit'});
  function duration(ms) {
    const minutes = Math.floor(ms / 60000);
    if (minutes >= 1440) return Math.floor(minutes / 1440) + 'd ' + Math.floor(minutes / 60) % 24 + 'h';
    return minutes >= 60 ? Math.floor(minutes / 60) + 'h ' + minutes % 60 + 'm' : minutes + 'm';
  }
  function bytes(n) {
    if (!Number.isFinite(n) || n < 0) return '—';
    if (n < 1024) return n + ' B';
    if (n < 1048576) return (n / 1024).toFixed(1) + ' KB';
    return n >= 1073741824 ? (n / 1073741824).toFixed(1) + ' GB' : Math.round(n / 1048576) + ' MB';
  }
  function node(tag, text, style) {
    const el = document.createElement(tag);
    el.textContent = text;
    if (style) el.className = style;
    return el;
  }
  function state(row) {
    if (row.pending) return 'Checking';
    if (row.error || row.healthy === false) return 'Needs attention';
    if (publicIds.has(row.id)) return row.running ? 'Connected' : 'Unavailable';
    return row.running ? 'Running' : 'Stopped';
  }
  function issue(row) {
    return !row.pending && (!row.running || row.healthy === false || row.error || row.metrics?.errors > 0);
  }
  function service(row, open) {
    const item = document.createElement('details');
    item.dataset.service = row.id;
    item.open = open;
    const title = document.createElement('summary');
    const tone = row.pending ? 'pending' : !row.running || row.error || row.healthy === false ? 'warning' : 'good';
    title.append(node('strong', row.name), node('span', state(row), tone));
    item.append(title);
    const metrics = row.metrics;
    const detail = node('div', '', 'details');
    const showNote = row.running || row.pending || !publicIds.has(row.id);
    for (const value of [row.description, row.url, showNote && row.note]) if (value) detail.append(node('p', value));
    const since = row.startedAt || metrics?.startedAt;
    if (since && row.running) detail.append(node('p', 'Uptime · ' + duration(Math.max(0, snapshot.checkedAt - since))));
    if (metrics?.available) detail.append(node('p', metrics.requests + ' requests · ' + bytes(metrics.responseBytes) + ' sent'));
    item.append(detail);
    const card = node('article', '');
    card.append(item);
    if (row.error) card.append(node('p', row.error, 'problem'));
    else if (!row.pending && !row.running && publicIds.has(row.id)) card.append(node('p', row.note, 'problem'));
    if (metrics?.errors) {
      let message = metrics.errors + ' server error' + (metrics.errors === 1 ? '' : 's') + ' since startup';
      if (metrics.lastErrorAt) message += ' · Last HTTP ' + metrics.lastErrorCode + ' on ' + new Date(metrics.lastErrorAt).toLocaleString();
      card.append(node('p', message, 'history'));
    }
    return card;
  }
  function renderServices() {
    const list = byId('services');
    const open = new Set(Array.from(list.querySelectorAll('details[open]'), item => item.dataset.service));
    const rows = snapshot.services;
    const issues = rows.filter(issue);
    byId('all').textContent = 'All (' + rows.length + ')';
    byId('issues').textContent = 'Issues (' + issues.length + ')';
    byId('all').setAttribute('aria-pressed', String(!issuesOnly));
    byId('issues').setAttribute('aria-pressed', String(issuesOnly));
    list.replaceChildren();
    const groups = new Map();
    for (const row of issuesOnly ? issues : rows) {
      const heading = row.group || 'Store Infrastructure';
      if (!groups.has(heading)) groups.set(heading, []);
      groups.get(heading).push(row);
    }
    for (const [heading, group] of groups) {
      list.append(node('h2', heading));
      for (const row of group) list.append(service(row, open.has(row.id)));
    }
    if (!list.childElementCount) list.append(node('p', 'No issues reported.'));
  }
  function render(data) {
    const usage = data.usage;
    byId('server').textContent = 'Store ' + data.store + ' · ' + data.role.toLowerCase() + ' server';
    const metrics = byId('usage');
    metrics.replaceChildren();
    for (const [name, value] of [['Uptime',duration(usage.uptimeMs)], ['CPU',usage.cpuPercent < 0 ? '—' : usage.cpuPercent.toFixed(1) + '%'],
      ['Memory',bytes(usage.heapUsed)], ['Threads',usage.threads]]) {
      const metric = document.createElement('div');
      metric.append(node('dt',name),node('dd',value));
      metrics.append(metric);
    }
    snapshot = data;
    renderServices();
    byId('snapshot').hidden = false;
    byId('updated').textContent = 'Updated ' + time(data.checkedAt);
  }
  async function refresh() {
    if (busy) return;
    busy = true;
    byId('refresh').disabled = true;
    byId('refresh').textContent = 'Checking…';
    try {
      const response = await fetch('/employees/api/v1/web/status', {method:'POST',headers:{'Content-Type':'application/json'},body:'{}'});
      const result = await response.json();
      if (!result.ok) throw new Error(result.error?.message || 'Could not check this store.');
      render(result.data);
      byId('failure').hidden = true;
    } catch (error) {
      if (error.name === 'AbortError') return;
      byId('snapshot').hidden = true;
      byId('updated').textContent = 'Status unavailable';
      byId('failure').textContent = error.message + ' Tap Refresh to try again.';
      byId('failure').hidden = false;
    } finally {
      byId('refresh').disabled = false;
      byId('refresh').textContent = 'Refresh';
      busy = false;
    }
  }
  byId('all').onclick = () => { issuesOnly = false; renderServices(); };
  byId('issues').onclick = () => { issuesOnly = true; renderServices(); };
  byId('refresh').onclick = refresh;
  function autoRefresh() { if (byId('auto').checked && !document.hidden) refresh(); }
  document.addEventListener('visibilitychange', autoRefresh);
  setInterval(autoRefresh, 15000);
  refresh();
})();
