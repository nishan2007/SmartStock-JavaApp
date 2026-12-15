(() => {
  const form = document.getElementById('issue-code');
  const generate = form.querySelector('button[type=submit]');
  const reason = document.getElementById('override-reason');
  const output = document.getElementById('override-code');
  const issued = document.getElementById('issued-code');
  const history = document.getElementById('override-history');
  const message = document.getElementById('override-message');
  let displayedId = null;

  function time(value) {
    return new Date(value).toLocaleTimeString([], {hour: 'numeric', minute: '2-digit'});
  }

  async function request(action, payload = {}) {
    const response = await fetch('/employees/api/v1/overrides/' + action, {
      method: 'POST',
      headers: {'Content-Type': 'application/json'},
      body: JSON.stringify(payload)
    });
    const result = await response.json();
    if (!result.ok) throw new Error(result.error?.message || 'Could not reach the selected store.');
    return result.data;
  }

  function render(codes) {
    if (displayedId && codes.find(code => code.id === displayedId)?.status !== 'Ready') {
      output.textContent = '';
      issued.hidden = true;
      displayedId = null;
    }
    history.replaceChildren();
    if (!codes.length) {
      const empty = document.createElement('li');
      empty.textContent = 'No codes issued at this store.';
      history.append(empty);
    }
    for (const code of codes) {
      const row = document.createElement('li');
      const title = document.createElement('strong');
      title.textContent = code.employee ? code.status + ' · ' + code.employee : code.status;
      const detail = document.createElement('p');
      detail.textContent = code.reason;
      row.append(title, detail);
      if (code.status === 'Ready' || code.status === 'Active') {
        const expiry = document.createElement('p');
        expiry.textContent = code.status === 'Ready' ? 'Enter by ' + time(code.enterBy)
          : 'Active until ' + time(code.activeUntil);
        const revoke = document.createElement('button');
        revoke.type = 'button';
        revoke.textContent = 'Revoke';
        revoke.addEventListener('click', async () => {
          revoke.disabled = true;
          try {
            const result = await request('revoke', {id: code.id});
            if (displayedId === code.id) {
              output.textContent = '';
              issued.hidden = true;
              displayedId = null;
            }
            render(result.codes);
            message.textContent = 'Code revoked.';
          } catch (failure) {
            revoke.disabled = false;
            message.textContent = failure.message;
          }
        });
        row.append(expiry, revoke);
      }
      history.append(row);
    }
  }

  async function refresh() {
    try {
      const state = await request('list');
      document.getElementById('override-store').textContent = state.storeName;
      const approvals = document.getElementById('available-approvals');
      approvals.replaceChildren(...state.approvals.map(label => {
        const item = document.createElement('li');
        item.textContent = label;
        return item;
      }));
      render(state.codes);
      generate.disabled = false;
    } catch (failure) {
      message.textContent = failure.message;
    }
  }

  form.addEventListener('submit', async event => {
    event.preventDefault();
    generate.disabled = true;
    message.textContent = '';
    try {
      const code = await request('issue', {reason: reason.value});
      displayedId = code.id;
      output.textContent = code.code;
      document.getElementById('override-expiry').textContent =
        'Enter by ' + time(code.enterBy) +
        '. The employee has 30 minutes after entry.';
      issued.hidden = false;
      form.reset();
      await refresh();
    } catch (failure) {
      message.textContent = failure.message;
    } finally {
      generate.disabled = false;
    }
  });
  document.getElementById('copy-code').addEventListener('click', async () => {
    try {
      await navigator.clipboard.writeText(output.textContent);
      message.textContent = 'Code copied.';
    } catch {
      message.textContent = 'Select and copy the code shown above.';
    }
  });
  document.getElementById('refresh-codes').addEventListener('click', refresh);
  refresh();
})();
