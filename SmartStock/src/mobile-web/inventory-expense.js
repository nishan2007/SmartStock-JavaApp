(() => {
  const $ = id => document.getElementById('expense' + id);
  const workflow = window.inventoryExpense;
  const store = workflow.current;
  const storeName = store?.name || 'selected store';
  const select = $('Store'), query = $('Query'), quantityInput = $('Quantity');
  const canvas = $('Signature'), pen = canvas.getContext('2d'), reason = $('Reason');
  const scanner = $('Scanner'), video = $('Video');
  let item = null, quantity = 1, photo = '', hasSignature = false, pointer = null;
  let searchVersion = 0, searchTimer, cameraVersion = 0, camera = null, decoder = null;
  let posting = false, pending = null, connected = Boolean(store) && navigator.onLine;

  for (const entry of workflow.stores.filter(Boolean)) {
    const option = document.createElement('option');
    option.value = entry.id;
    option.textContent = entry.name;
    select.append(option);
  }
  select.value = store?.id || '';
  select.disabled = select.options.length < 2;
  $('Scan').disabled = query.disabled = !store;
  $('Post').querySelector('span').textContent = 'Post to ' + storeName;
  document.querySelectorAll('.expense-stock-label').forEach(label => {
    label.textContent = 'Stock at ' + storeName;
  });

  function displayConnection() {
    $('Connection').textContent = connected ? 'Remote • Connected' : 'Remote • Store unavailable';
    $('Dot').classList.toggle('connected', connected);
    updateActions();
  }

  async function api(operation, body = {}, key) {
    const response = await fetch('/employees/api/v1/inventory-expense/' + operation, {
      method: 'POST',
      headers: key ? {'Idempotency-Key': key} : {},
      body: JSON.stringify({ ...body, storeId: store.id })
    });
    const result = await response.json();
    const errorCode = result.error?.code;
    connected = navigator.onLine && !['STORE_UNAVAILABLE', 'WRONG_STORE_SERVER', 'SCREEN_ERROR', 'SERVER_NOT_PRIMARY', 'UNAVAILABLE'].includes(errorCode);
    displayConnection();
    if (!result.ok) {
      const error = new Error(result.error?.message || 'The store could not complete this request.');
      error.code = errorCode;
      error.status = response.status;
      throw error;
    }
    return result.data;
  }

  function show(view) {
    for (const id of ['Entry', 'ReviewPanel', 'Done']) $(id).hidden = id !== view;
    window.scrollTo(0, 0);
    if (view === 'ReviewPanel') $('ReviewTitle').focus({preventScroll: true});
    if (view === 'Done') $('DoneTitle').focus({preventScroll: true});
  }

  function updateActions() {
    $('Review').disabled = !item || !quantity || quantity > item.stock;
    $('Post').disabled = posting || !navigator.onLine;
    $('Post').querySelector('span').textContent = posting ? 'Posting…' : pending ? 'Retry post to ' + storeName : 'Post to ' + storeName;
    $('Home').disabled = $('Back').disabled = posting;
    reason.readOnly = Boolean(pending);
    $('Clear').disabled = Boolean(pending);
  }

  function sku(item) { return item.code ? 'SKU: ' + item.code : ''; }
  function stockChange() {
    return item.stock + ' → ' + (quantity && quantity <= item.stock ? item.stock - quantity : '—');
  }
  function renderQuantity() {
    $('Minus').disabled = quantity <= 1;
    $('Plus').disabled = !quantity || quantity >= Math.min(item.stock, 1000000);
    $('Projected').textContent = stockChange();
    updateActions();
  }
  function setQuantity(next) {
    quantity = Number.isSafeInteger(next) && next > 0 && next <= 1000000 ? next : 0;
    quantityInput.value = quantity || '';
    renderQuantity();
  }

  function displayPhoto(value) {
    photo = value || '';
    for (const id of ['ItemPhoto', 'ReviewPhoto']) {
      $(id).hidden = !photo;
      if (photo) $(id).src = photo;
      else $(id).removeAttribute('src');
    }
  }

  function choose(candidate) {
    item = candidate;
    $('Selected').hidden = false;
    $('Results').hidden = true;
    $('Results').replaceChildren();
    $('SearchStatus').textContent = candidate.stock < 1 ? 'This item is out of stock at ' + storeName + '.' : '';
    $('ItemName').textContent = candidate.name;
    $('ItemSku').textContent = sku(candidate);
    query.value = '';
    setQuantity(1);
    clearSignature();
    displayPhoto('');
    if (candidate.hasPhoto) api('photo', {itemType: candidate.itemType, itemId: candidate.itemId})
      .then(result => { if (item === candidate) displayPhoto(result.photo); }).catch(() => {});
  }

  function cancelSearch() {
    clearTimeout(searchTimer);
    searchVersion++;
    $('Results').replaceChildren();
    $('Results').hidden = true;
    $('SearchStatus').textContent = '';
  }

  async function search(scanned = false) {
    cancelSearch();
    const term = query.value.trim(), version = searchVersion;
    if (!term || !store) return;
    $('SearchStatus').textContent = 'Searching ' + storeName + '…';
    try {
      const data = await api('search', {query: term, scanned});
      if (version !== searchVersion) return;
      if (scanned && !data.confirmScan && data.items.length === 1) { choose(data.items[0]); return; }
      $('SearchStatus').textContent = data.items.length ? '' : scanned
        ? 'No item matches that barcode. Search by name or SKU.'
        : 'No matching inventory at ' + storeName + '.';
      for (const candidate of data.items) {
        const button = document.createElement('button'), detail = document.createElement('small');
        button.type = 'button';
        button.textContent = candidate.name;
        detail.textContent = [candidate.code, candidate.stock + ' in stock'].filter(Boolean).join(' · ');
        button.append(detail);
        button.onclick = () => choose(candidate);
        $('Results').append(button);
      }
      $('Results').hidden = !data.items.length;
    } catch (error) {
      if (version === searchVersion) $('SearchStatus').textContent = error.message;
    }
  }

  function removeItem() {
    item = null;
    $('Selected').hidden = true;
    displayPhoto('');
    clearSignature();
    updateActions();
  }

  function stopCamera() {
    cameraVersion++;
    decoder?.stop();
    decoder = null;
    camera?.getTracks().forEach(track => track.stop());
    camera = null;
    video.srcObject = null;
    video.hidden = true;
  }

  function closeScanner() {
    stopCamera();
    if (scanner.open) scanner.close();
  }

  async function openScanner() {
    cancelSearch();
    const version = ++cameraVersion;
    scanner.showModal();
    $('CameraStatus').textContent = 'Starting rear camera…';
    try {
      if (!navigator.mediaDevices?.getUserMedia) throw new Error();
      const reader = new window.ZXingBrowser.BrowserMultiFormatOneDReader(undefined, {delayBetweenScanAttempts: 250});
      const stream = await navigator.mediaDevices.getUserMedia({
        video: {facingMode: {ideal: 'environment'}, width: {ideal: 1920}, height: {ideal: 1080}}, audio: false
      });
      if (version !== cameraVersion) { stream.getTracks().forEach(track => track.stop()); return; }
      camera = stream;
      video.srcObject = stream;
      video.hidden = false;
      $('CameraStatus').textContent = 'Center the barcode in the frame.';
      const controls = await reader.decodeFromVideoElement(video, (result, _error, active) => {
        if (!result || version !== cameraVersion) return;
        const code = result.getText().trim();
        if (!code || code.length > 300 || /[\x00-\x1f\x7f]/.test(code)) return;
        decoder = active;
        closeScanner();
        query.value = code;
        search(true);
      });
      if (version === cameraVersion) decoder = controls;
      else if (stream.active) controls.stop();
    } catch (error) {
      if (version !== cameraVersion) return;
      stopCamera();
      $('CameraStatus').textContent = error.name === 'NotAllowedError'
        ? 'Camera access was declined. Allow it in Safari or search manually.'
        : 'The camera is unavailable. Search by name, SKU, or barcode.';
    }
  }

  function clearSignature() {
    pen.clearRect(0, 0, canvas.width, canvas.height);
    hasSignature = false;
    pointer = null;
  }
  function point(event) {
    const rect = canvas.getBoundingClientRect();
    return [(event.clientX - rect.left) * canvas.width / rect.width,
            (event.clientY - rect.top) * canvas.height / rect.height];
  }
  canvas.onpointerdown = event => {
    if (pending || pointer !== null || event.button !== 0) return;
    pointer = event.pointerId;
    canvas.setPointerCapture(pointer);
    pen.beginPath();
    pen.moveTo(...point(event));
  };
  canvas.onpointermove = event => {
    if (pointer !== event.pointerId) return;
    pen.lineWidth = 4;
    pen.lineJoin = pen.lineCap = 'round';
    pen.strokeStyle = '#210b20';
    pen.lineTo(...point(event));
    pen.stroke();
    hasSignature = true;
  };
  canvas.onpointerup = canvas.onpointercancel = canvas.onlostpointercapture = event => {
    if (pointer === event.pointerId) pointer = null;
  };

  function review() {
    cancelSearch();
    $('ReviewName').textContent = item.name;
    $('ReviewSku').textContent = sku(item);
    $('ReviewQty').textContent = 'Qty: ' + quantity;
    $('ReviewStock').textContent = stockChange();
    $('PostStatus').textContent = '';
    show('ReviewPanel');
  }

  async function post(event) {
    event.preventDefault();
    if (posting || !item) return;
    if (!pending) {
      if (!reason.value.trim()) {
        $('PostStatus').textContent = 'Enter a business reason.';
        reason.focus();
        return;
      }
      if (!hasSignature) { $('PostStatus').textContent = 'Sign the expense before posting.'; return; }
      pending = {key: crypto.randomUUID(), body: {
        itemType: item.itemType, itemId: item.itemId, quantity, expectedStock: item.stock,
        reason: reason.value.trim(), signaturePngBase64: canvas.toDataURL('image/png').split(',')[1]
      }};
    }
    posting = true;
    $('PostStatus').textContent = '';
    updateActions();
    try {
      const result = await api('post', pending.body, pending.key);
      pending = null;
      $('DoneTitle').textContent = 'Posted to ' + storeName;
      $('Receipt').textContent = quantity + ' × ' + item.name + ' recorded on the Deckers Store Account. '
        + result.remaining + ' remaining at ' + storeName + '. Reference ' + result.entryId + '.';
      reason.value = '';
      removeItem();
      show('Done');
    } catch (error) {
      if (['STOCK_CHANGED', 'ITEM_NOT_FOUND'].includes(error.code)) {
        pending = null;
        const term = item.code || item.name;
        removeItem();
        query.value = term;
        show('Entry');
        await search();
        $('SearchStatus').textContent = error.message;
      } else if (error.code === 'VALIDATION_ERROR') {
        pending = null;
        $('PostStatus').textContent = error.message;
      } else {
        $('PostStatus').textContent = error.message + ' Retry this post before starting another expense.';
      }
    } finally {
      posting = false;
      updateActions();
    }
  }

  select.onchange = async () => {
    const next = select.value;
    select.value = store.id;
    select.disabled = true;
    try { await workflow.switchStore(next); } finally { select.disabled = select.options.length < 2; }
  };
  $('Search').onsubmit = event => { event.preventDefault(); search(); };
  query.oninput = () => { cancelSearch(); searchTimer = setTimeout(search, 250); };
  $('Scan').onclick = openScanner;
  $('CloseScanner').onclick = closeScanner;
  $('Manual').onclick = () => { closeScanner(); query.focus(); };
  scanner.oncancel = event => { event.preventDefault(); closeScanner(); };
  $('Remove').onclick = removeItem;
  $('Minus').onclick = () => setQuantity(quantity - 1);
  $('Plus').onclick = () => setQuantity(quantity + 1);
  quantityInput.oninput = () => setQuantity(/^\d+$/.test(quantityInput.value) ? Number(quantityInput.value) : 0);
  $('Review').onclick = review;
  $('Clear').onclick = clearSignature;
  reason.oninput = () => { if (hasSignature) clearSignature(); };
  $('PostForm').onsubmit = post;
  $('Another').onclick = () => show('Entry');
  $('Home').onclick = workflow.home;
  $('Back').onclick = () => {
    if (!$('ReviewPanel').hidden && !pending) show('Entry');
    else if (!pending) workflow.home();
  };
  window.addEventListener('beforeunload', event => { if (item || pending) event.preventDefault(); });
  window.addEventListener('pagehide', closeScanner);
  window.addEventListener('offline', () => { connected = false; displayConnection(); closeScanner(); });
  window.addEventListener('online', () => {
    if (store) api('search', {query: ''}).catch(() => {});
  });
  document.addEventListener('visibilitychange', () => { if (document.hidden && scanner.open) closeScanner(); });
  displayConnection();
})();
