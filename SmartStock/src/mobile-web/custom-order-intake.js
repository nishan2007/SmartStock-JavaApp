function initializeCustomOrderIntake({permissions, canLookup, request, scan, refresh}) {
  const $ = id => document.getElementById(id);
  const panel = $('customOrderIntake');
  const screen = $('customOrderStep');
  if (!panel || !screen) return null;
  const host = panel.getRootNode().host;

  const money = value => 'G$' + Number(value).toLocaleString('en-GY');
  const escape = value => String(value ?? '').replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
  const manual = permissions.includes('MANUAL_CUSTOM_ORDER_ENTRY');
  const canChargeExpense = permissions.includes('RECORD_STOCK_EXPENSE');
  const api = (action, body = {}, key) => request('/orders/intake', {action, ...body}, key);
  const count = line => line.variants.reduce((total, variant) => total + variant.count, 0);
  const countCart = () => cart.reduce((total, line) => total + count(line), 0);
  const label = (variant, i) => (variant.label || 'Item') + ' · Item ' + (i + 1);
  const option = (value, name) => '<option value="' + escape(value) + '">' + escape(name) + '</option>';
  const button = (text, action, value = '', primary = false) => '<button type="button" data-intake="' +
    action + '" data-value="' + escape(value) + '"' + (primary ? ' class="primary"' : '') + '>' + escape(text) + '</button>';
  const field = (text, id, value = '', attrs = '') => '<label>' + escape(text) +
    '<input id="' + id + '" value="' + escape(value) + '" ' + attrs + '></label>';
  const row = (title, detail, action, value) => '<button class="intake-row" type="button" data-intake="' +
    action + '" data-value="' + escape(value) + '"><span><strong>' + escape(title) + '</strong>' +
    (detail ? '<small>' + escape(detail) + '</small>' : '') + '</span><span aria-hidden="true">›</span></button>';
  const list = rows => '<div class="intake-list">' + rows.join('') + '</div>';
  const back = (target, text = 'Back') => target ? '<div class="intake-back">' + button('‹ ' + text, 'go', target) + '</div>' : '';
  const heading = (title, note = '') => '<h2 tabindex="-1">' + escape(title) + '</h2>' + (note ? '<p>' + escape(note) + '</p>' : '');
  const footer = (...buttons) => { $('customOrderActions').innerHTML = buttons.join(''); };
  const status = message => { $('customOrderMessage').textContent = message; };
  const val = id => $(id)?.value ?? '';
  const numeric = id => val(id) === '' ? null : Number(val(id));
  const totals = (total, balance) => '<dl class="intake-total"><div><dt>Order total</dt><dd>' + money(total) +
    '</dd></div><div><dt>' + (useExpense ? 'Store expense' : 'Down payment') + '</dt><dd>' +
    money(useExpense ? total : 0) + '</dd></div><div><dt>Balance due</dt><dd>' +
    money(balance) + '</dd></div></dl>';
  const withStock = variant => variant.available == null ? '' : variant.available + ' in stock';
  const fileTypes = '.jpg,.jpeg,.png,.webp,.gif,.pdf,.doc,.docx,.xls,.xlsx,.ppt,.pptx,.svg,.tif,.tiff,.eps,.ai,.psd,.cdr,.zip';
  const fileChunkSize = 512 * 1024;
  let page = '', cart = [], draft = null, editing = null, customer = null, due = '', notes = '';
  let catalog = [], customers = [], print = {}, pick = null, textIndex = null, total = null, receipt = null;
  let searchTimer, searchVersion = 0, busy = false, submission = null, cartQuote = null;
  let expenseAccount = '', useExpense = false, hasSignature = false;

  function discard() {
    clearTimeout(searchTimer);
    searchVersion++;
    page = '';
    cart = [];
    draft = null;
    editing = null;
    customer = null;
    expenseAccount = '';
    useExpense = false;
    due = '';
    notes = '';
    catalog = [];
    customers = [];
    print = {};
    textIndex = null;
    total = null;
    receipt = null;
    submission = null;
    cartQuote = null;
    panel.hidden = true;
    host?.removeAttribute('data-order-intake');
    screen.replaceChildren();
    footer();
    status('');
  }

  function open() {
    $('workspace').hidden = true;
    panel.hidden = false;
    host?.setAttribute('data-order-intake','');
    if (page) show(page);
    else show('add');
  }

  function exit() {
    if (!canLookup) return;
    if ((draft || cart.length) && !window.confirm('Leave this order? The cart will be discarded.')) return;
    if (submission) return status('Confirm the pending submission before leaving.');
    const saved = !!receipt;
    discard();
    $('workspace').hidden = false;
    if (saved) refresh();
  }

  function show(next, focus = true) {
    clearTimeout(searchTimer);
    searchVersion++;
    page = next;
    status('');
    footer();
    const results = '<div id="intakeResults" class="intake-results" aria-live="polite"></div>';
    switch (page) {
      case 'add':
        screen.innerHTML = back(canLookup ? 'orders' : null, 'Orders') + heading('Add item') +
          button(useExpense ? 'Store expense' : customer?.name || 'Select customer', 'customer') +
          '<div class="intake-search">' + field('Search items', 'intakeQuery', '', 'type="search" placeholder="Name, SKU or barcode"') +
          button('Scan', 'scan') + '</div>' + results +
          '<div class="intake-section">' + list([
            row('Add from inventory', 'Browse normal inventory', 'inventory'),
            row('Customer item', 'Customize an item the customer brings', 'go', 'supplied'),
            ...(manual ? [row('Manual item', 'Enter a description and base price', 'go', 'manual')] : []),
            row('Quick Picks', 'Use a saved item and print preset', 'quick')
          ]) + '</div>';
        if (cart.length) footer(button('View cart · ' + countCart(), 'cart', '', true));
        break;
      case 'inventory':
        screen.innerHTML = back('add') + heading('Add from inventory') + field('Search inventory', 'intakeQuery', '', 'type="search" placeholder="Name, SKU or barcode"') + results;
        break;
      case 'quick':
        screen.innerHTML = back('add') + heading('Quick Picks') + results;
        break;
      case 'supplied':
      case 'manual': {
        const supplied = page === 'supplied';
        const item = draft?.returnTo === page ? draft : null;
        screen.innerHTML = back('add') + heading(supplied ? 'Customer item' : 'Manual item',
          supplied ? 'The base item is free. Add printing in the next step.' : '') +
          field(supplied ? 'Item type' : 'Item description', 'intakeName', item?.name, 'maxlength="150"') +
          (supplied ? '<div class="intake-grid">' + field('Colour', 'intakeColour', item?.color, 'maxlength="100"') +
            field('Size', 'intakeSize', item?.size, 'maxlength="100"') + '</div>' + field('Brand (optional)', 'intakeBrand', item?.brand, 'maxlength="100"') :
            field('Base price per item (G$)', 'intakePrice', item?.manualPrice, 'type="number" min="0" step="1" inputmode="numeric"')) +
          field('Quantity', 'intakeCount', item?.variants?.[0]?.count ?? 1, 'type="number" min="1" max="200" inputmode="numeric"') +
          itemDetailsFields();
        renderItemFiles();
        footer(button('Next · Print add-ons', 'custom-item', '', true));
        break;
      }
      case 'variants': renderVariants(); break;
      case 'addons': renderAddons(); break;
      case 'text': renderText(); break;
      case 'apply':
        screen.innerHTML = back('addons') + heading('Ready to add', draft.name) + lineDetails(draft);
        footer(button(editing === null ? 'Add to cart' : 'Update cart', 'add-cart', '', true));
        break;
      case 'cart':
        screen.innerHTML = back('add') + heading('Cart', countCart() + ' items') +
          (cart.length ? list(cart.map((line, i) => row(line.name, variantSummary(line) +
            (line.addons.length ? ' · ' + line.addons.length + ' print add-on(s)' : ''), 'edit-line', i))) : '<p>Your cart is empty.</p>') +
          '<div class="intake-section">' + button('+ Add another item', 'go', 'add') + '</div>' +
          (cart.length && canChargeExpense ? '<div class="intake-section">' +
            button('Business order · Store expense', 'business-order') + '</div>' : '') +
          (cartQuote !== null ? '<dl class="intake-total"><div><dt>Cart subtotal</dt><dd>' + money(cartQuote) + '</dd></div></dl>' : '');
        if (cart.length) footer(button('Continue · Due date & account', 'customer', '', true));
        break;
      case 'customer':
        screen.innerHTML = back(cart.length?'cart':'add') + heading('Due date & account') +
          field('Due date', 'intakeDue', due, 'type="date" required') +
          (canChargeExpense ? '<div class="intake-section">' + (useExpense
            ? button('Use a customer account', 'toggle-expense')
            : button('Charge to ' + (expenseAccount || 'store expense account'), 'toggle-expense')) + '</div>' : '') +
          (useExpense ? '' : '<div class="intake-section">' + field('Existing customer', 'intakeCustomerQuery', '', 'type="search" placeholder="Name, phone or account number"') +
          '<div id="intakeCustomers" class="intake-results"></div></div>' +
          '<div class="intake-section">' + button('+ Create new customer account', 'go', 'new-customer') + '</div>') +
          '<p id="intakeSelected" class="intake-selection"></p>' +
          '<div id="intakeMissingPhone"></div>' +
          '<details><summary>Order notes (optional)</summary><label>Notes<textarea id="intakeNotes" maxlength="1000" rows="3">' + escape(notes) + '</textarea></label></details>';
        renderCustomer();
        footer(button('Add items','go','add'), customer && !useExpense ? button('Clear account','clear-account') : '', cart.length ? button('Review order', 'review', '', true) : '');
        break;
      case 'new-customer':
        screen.innerHTML = back('customer') + heading('New customer account', 'The account is created when you place the order.') +
          field('Name', 'intakeCustomerName', customer?.id ? '' : customer?.name, 'maxlength="200" autocomplete="name"') +
          field('Phone', 'intakeCustomerPhone', customer?.id ? '' : customer?.phone, 'type="tel" maxlength="100" autocomplete="tel"') +
          field('Email (optional)', 'intakeEmail', customer?.id ? '' : customer?.email, 'type="email" maxlength="200"') +
          field('Address (optional)', 'intakeAddress', customer?.id ? '' : customer?.address, 'maxlength="300"');
        footer(button('Use this customer', 'new-account', '', true));
        break;
      case 'review':
        screen.innerHTML = back(submission ? null : 'customer') + heading('Review order') +
          '<div class="intake-card"><strong>' + escape(useExpense ? expenseAccount : customer.name) + '</strong><p>Due ' + escape(due) + '</p></div>' +
          '<div class="intake-section intake-list">' + cart.map((line,index) => '<div class="intake-review-item"><strong>' +
            escape(count(line) + ' × ' + line.name) + '</strong><small>' + escape(variantSummary(line)) + '</small>' +
            personalizationSummary(line) + itemDetailsSummary(line) +
            (customer?.id&&!useExpense&&!submission ? button('Choose from Customer Files','library',String(index))+
              '<div id="reviewFiles'+index+'"></div>'+(line.files||[]).map((file,i)=>file.libraryId?
                button('Remove '+file.name,'remove-original',index+'-'+i):'').join('') : '')+'</div>').join('') + '</div>' +
          totals(total, useExpense ? 0 : total) +
          (useExpense ? (submission ? '' : field('Representative name', 'intakeRepresentative', '', 'maxlength="200" required') +
            '<div class="intake-section"><p id="intakeSignatureLabel">Sign to authorize the store expense.</p>' +
            '<canvas id="intakeSignature" width="600" height="160" aria-labelledby="intakeSignatureLabel"></canvas>' +
            button('Clear signature', 'clear-signature') + '</div>')
            : '<p>No payment is collected here. The full balance stays on the order.</p>');
        if ($('intakeSignature')) setupSignature();
        footer(button(submission ? 'Confirm order submission' : 'Place order', 'place', '', true));
        break;
      case 'placed':
        screen.innerHTML = heading('Order placed', receipt.orderNumber) + totals(receipt.total, receipt.balanceDue);
        footer(button(canLookup ? 'Back to Orders' : 'Start another order', canLookup ? 'go' : 'restart', 'orders', true));
        break;
    }
    if (focus) {
      const title = screen.querySelector('h2');
      title?.focus({preventScroll:true});
      panel.scrollIntoView({block:'start'});
    }
  }

  function setupSignature() {
    const canvas = $('intakeSignature');
    const pen = canvas.getContext('2d');
    let pointer = null;
    hasSignature = false;
    pen.lineWidth = 4;
    pen.lineJoin = pen.lineCap = 'round';
    const point = event => {
      const rect = canvas.getBoundingClientRect();
      return [(event.clientX - rect.left) * canvas.width / rect.width,
              (event.clientY - rect.top) * canvas.height / rect.height];
    };
    canvas.onpointerdown = event => {
      if (busy || pointer !== null || event.button !== 0) return;
      pointer = event.pointerId;
      canvas.setPointerCapture(pointer);
      pen.beginPath();
      pen.moveTo(...point(event));
    };
    canvas.onpointermove = event => {
      if (busy || pointer !== event.pointerId) return;
      pen.lineTo(...point(event));
      pen.stroke();
      hasSignature = true;
    };
    canvas.onpointerup = canvas.onpointercancel = canvas.onlostpointercapture = event => {
      if (pointer === event.pointerId) pointer = null;
    };
  }

  function renderVariants() {
    const area = draft.item?.pricingType === 'AREA';
    const variable = !area && draft.variants.some(v => v.price == null);
    screen.innerHTML = back(editing === null ? draft.returnTo : 'cart') +
      heading(draft.variants.length > 1 ? 'Variant quantities' : 'Quantity', draft.name) +
      '<div class="intake-list intake-variants">' + draft.variants.map((variant,i) =>
        '<label><span><strong>' + escape(variant.label) + '</strong><small>' +
        escape([withStock(variant), !area && variant.price != null ? money(variant.price) + ' each' : ''].filter(Boolean).join(' · ')) +
        '</small></span><input aria-label="' + escape(variant.label + ' quantity') + '" data-quantity="' + i +
        '" type="number" min="0" max="' + Math.min(200,variant.available ?? 200) + '" inputmode="numeric" value="' + variant.count + '"></label>').join('') + '</div>' +
      (variable ? field('Base price (G$)', 'intakePrice', draft.manualPrice, 'type="number" min="0" step="1" inputmode="numeric"') : '') +
      (area ? '<div class="intake-grid">' + field('Width (' + (draft.item.dimensionUnit || 'units') + ')', 'intakeWidth', draft.width, 'type="number" min="0.01" step="any" inputmode="decimal"') +
        field('Length (' + (draft.item.dimensionUnit || 'units') + ')', 'intakeHeight', draft.height, 'type="number" min="0.01" step="any" inputmode="decimal"') +
        '</div><label>Orientation<select id="intakeOrientation"><option value="">Choose orientation</option><option>Portrait</option><option>Landscape</option></select></label>' : '') + itemDetailsFields();
    if (area) $('intakeOrientation').value = draft.orientation || '';
    renderItemFiles();
    footer(...(editing === null ? [] : [button('Remove item','remove-line')]),button('Next · Print add-ons','from-variants','',true));
  }

  function renderAddons() {
    const custom = ['supplied', 'manual'].includes(draft.returnTo);
    screen.innerHTML = back(custom && editing === null ? draft.returnTo : 'variants') + heading('Print add-ons', draft.name + ' · ' + count(draft) + ' items') +
      '<div class="intake-card" id="intakePrint"></div>' +
      '<div class="intake-section"><h3>Added to this item</h3>' +
      (draft.addons.length ? '<div class="intake-list">' + draft.addons.map((addon,i) => {
        const personalized = Object.values(addon.texts).filter(Boolean).length;
        return '<div class="intake-addon"><strong>' + escape(addon.material + ' · ' + addon.size) + '</strong><small>' +
          escape([addon.placement,money(addon.price) + ' each'].filter(Boolean).join(' · ')) + '</small><div>' +
          button(personalized ? 'Edit individual text · ' + personalized : 'Customize each item','text',i) +
          (addon.required ? '' : button('Remove','remove-addon',i)) + '</div></div>';
      }).join('') + '</div>' : '<p>No print add-ons added.</p>') + '</div>';
    renderPrint();
    footer(button(draft.itemSource === 'SUPPLIED' || draft.addons.length ? 'Apply all add-ons' : 'Continue without add-ons', 'apply', '', true));
  }

  function renderPrint() {
    const host = $('intakePrint');
    if (!host) return;
    if (!print.materials?.length) {
      host.innerHTML = '<p>No active print materials were returned.</p>' + button('Refresh catalog','refresh-print');
      return;
    }
    const form = pick;
    const presets = print.presets || [];
    const preset = presets.find(p => String(p.printSizePresetId) === form.preset);
    host.innerHTML = '<div class="intake-label-row"><label>Print material<select id="intakeMaterial">' +
      print.materials.map(m=>option(m.printMaterialId,m.materialName)).join('') +
      '</select></label>' + button('Refresh','refresh-print') + '</div>' +
      '<label>Size & pricing<select id="intakePreset">' +
      presets.map(p=>option(p.printSizePresetId,p.presetName + ' · ' + money(p.fixedPrice) + (p.pricingMode === 'PER_LINE' ? ' / line' : ''))).join('') +
      option('custom','Custom size / price') + '</select></label>' +
      (preset?.widthIn && preset?.heightIn ? '<p>' + escape(preset.widthIn + ' × ' + preset.heightIn + ' in') + '</p>' : '') +
      (form.preset === 'custom' ? '<div class="intake-grid">' + field('Width (in)','printWidth',form.width,'type="number" min="0.01" step="any" inputmode="decimal"') +
        field('Height (in)','printHeight',form.height,'type="number" min="0.01" step="any" inputmode="decimal"') + '</div>' +
        field('Custom price per item (G$)','printPrice',form.customPrice,'type="number" min="0" step="1" inputmode="numeric"') : '') +
      (preset?.pricingMode === 'PER_LINE' ? field('Print lines per item','printCount',form.count || 1,'type="number" min="1" max="100" inputmode="numeric"') : '') +
      field('Placement (optional)','printPlacement',form.placement,'list="intakePlacements" maxlength="120"') +
      '<datalist id="intakePlacements">' + (print.placements || []).map(placement => option(placement,placement)).join('') + '</datalist>' +
      '<details><summary>Print colour (optional)</summary>' + field('Print colour','printColour',form.color,'maxlength="120"') + '</details>' +
      (form.preset ? button('+ Add this print add-on','add-addon') : '<p>No preset sizes for this material.</p>');
    $('intakeMaterial').value = form.material;
    $('intakePreset').value = form.preset;
  }

  function renderText() {
    const addon = draft.addons[textIndex];
    screen.innerHTML = back('addons') + heading('Customize each item', addon.material + ' · ' + addon.size) +
      '<p>Enter the name or text for each item. You can leave any field blank.</p>' +
      draft.variants.filter(variant => variant.count > 0).map(variant =>
        '<fieldset><legend>' + escape(variant.label) + '</legend>' +
        Array.from({length:variant.count},(_,i) => '<label>Item ' + (i + 1) + '<input maxlength="500" data-shirt-text="' +
          escape(variant.id + ':' + i) + '" value="' + escape(addon.texts[variant.id + ':' + i]) +
          '" placeholder="Name or text"></label>').join('') + '</fieldset>').join('');
    footer(button('Done','go','addons',true));
  }

  function variantSummary(line) {
    return line.variants.filter(v=>v.count).map(v=>v.label + ' × ' + v.count).join(' · ');
  }

  function personalizationSummary(line) {
    const values = [];
    for (const addon of line.addons) for (const variant of line.variants)
      for (let i=0;i<variant.count;i++) {
        const text = addon.texts[variant.id + ':' + i];
        if (text) values.push(label(variant,i) + ' · ' + addon.material + ' · ' + text);
      }
    return values.length ? '<ul>' + values.map(value=>'<li>' + escape(value) + '</li>').join('') + '</ul>' : '';
  }

  function lineDetails(line) {
    return '<div class="intake-card"><strong>' + escape(variantSummary(line)) + '</strong>' +
      line.addons.map(addon=>'<p>' + escape(addon.material + ' · ' + addon.size + ' · ' + money(addon.price) + ' each') + '</p>').join('') +
      personalizationSummary(line) + itemDetailsSummary(line) + '</div>';
  }

  function itemDetailsFields() {
    return '<fieldset><legend>Item details</legend><label>Item notes (optional)<textarea id="intakeItemNotes" rows="3" maxlength="1000" placeholder="Design or production instructions">' +
      escape(draft?.itemNotes) + '</textarea></label><label>Attach files (optional)<input id="intakeItemFiles" type="file" multiple accept="' +
      fileTypes + '" aria-describedby="intakeFileTypes"></label><small id="intakeFileTypes">Artwork, images, ZIP, PDF and Office files. Up to 15 per item.</small>' +
      (customer?.id && !useExpense ? button('Choose from Customer Files','library') + '<div id="intakeLibrary"></div>' : '') + '<div id="intakeFileList" aria-live="polite"></div></fieldset>';
  }

  function renderItemFiles() {
    const files = draft?.files || [];
    $('intakeFileList').innerHTML = files.length ? '<ul class="intake-files">' + files.map((file, i) =>
      '<li><span>' + escape(file.name) + '</span><button type="button" data-intake="remove-file" data-value="' + i +
      '" aria-label="Remove ' + escape(file.name) + '">Remove</button></li>').join('') + '</ul>' : '';
  }

  function itemDetailsSummary(line) {
    return (line.itemNotes?.trim() ? '<p class="intake-item-notes">' + escape(line.itemNotes.trim()) + '</p>' : '') +
      (line.files?.length ? '<ul>' + line.files.map(file=>'<li>' + escape(file.name) + '</li>').join('') + '</ul>' : '');
  }

  function renderCustomer() {
    $('intakeSelected').textContent = useExpense ? 'Selected: ' + expenseAccount :
      customer ? 'Selected: ' + customer.name + (customer.id ? '' : ' · New account') : '';
    if (useExpense) return;
    const missing = $('intakeMissingPhone');
    if (customer?.needsPhone) {
      if (!$('intakeExistingPhone')) missing.innerHTML = field('Phone for this account','intakeExistingPhone',customer.phone,
        'type="tel" maxlength="100" autocomplete="tel"');
    } else missing.replaceChildren();
    const results = $('intakeCustomers');
    if (!results) return;
    results.innerHTML = customers.length ? list(customers.map((person,i)=>row(person.name,
      [person.accountNumber,person.phone].filter(Boolean).join(' · '),'select-customer',i))) : '';
  }

  async function searchItems(query, scanned = false) {
    const version = ++searchVersion;
    const inventoryOnly = page === 'inventory';
    const host = $('intakeResults');
    if (!host) return;
    if (!query && !inventoryOnly) { host.replaceChildren(); return; }
    host.textContent = 'Searching store catalog…';
    try {
      const data = await api('SEARCH',{query,inventoryOnly,scanned,customerId:accountId()});
      if (searchVersion !== version) return;
      catalog = data.items;
      if (scanned && catalog.length === 1) return await selectItem(catalog[0]);
      host.innerHTML = catalog.length ? list(catalog.map((item,i)=>row(item.name,item.detail,'select-item',i))) :
        '<p>' + (scanned ? 'No item matches this barcode at this store.' : 'No matching items.') + '</p>';
    } catch (error) { if (searchVersion === version) { host.replaceChildren(); status(error.message); } }
  }

  async function searchCustomers(query) {
    const version = ++searchVersion;
    customers = [];
    renderCustomer();
    if (!query) return;
    $('intakeCustomers').textContent = 'Searching customer accounts…';
    try {
      const data = await api('CUSTOMERS',{query});
      if (searchVersion !== version) return;
      customers = data.customers;
      renderCustomer();
      if (!customers.length) $('intakeCustomers').textContent = 'No matching accounts.';
    } catch(error) { if (searchVersion === version) { $('intakeCustomers').replaceChildren(); status(error.message); } }
  }

  async function selectItem(item) {
    const returnTo = page;
    let variants, product;
    if (item.source === 'QUICK') {
      variants = [{id:0,label:'Set',price:item.quote.parts.reduce((n,p)=>n+p.price*p.quantity,0),count:1}];
    } else {
      const data = await api('VARIANTS',{customerId:accountId(),source:item.source,itemId:String(item.id)});
      product = data.item;
      variants = data.variants.map(variant=>({...variant,count:variant.available !== 0 &&
        (data.variants.length === 1 || variant.id === item.matchedVariant) ? 1 : 0}));
      if (!variants.length && !product?.hasVariants) variants = [{id:0,label:'Item',price:product.fixedPrice,count:1}];
      if (!variants.length) throw new Error('No active variants are available.');
    }
    draft = {name:item.name, itemId:item.id,itemSource:item.source,item:product,variants,returnTo,
      quickVersion:item.quote?.version,addons:(item.quote?.prints || []).map(p=>({
        materialId:p.materialId,presetId:p.presetId,material:p.materialName,size:p.presetName,price:p.price,
        count:1,required:true,texts:{}
      }))};
    editing = null;
    show('variants');
  }

  async function printOptions(material = '', remember = false) {
    if (remember) savePrintFields();
    let data = await api('PRINT',{materialId:String(material)});
    if ((!material || !data.materials.some(m=>String(m.printMaterialId)===material)) && data.materials.length) {
      material = String(data.materials[0].printMaterialId);
      data = await api('PRINT',{materialId:material});
    }
    print = data;
    const previous = pick?.material === material ? pick.preset : '';
    const preset = (data.presets || []).some(p=>String(p.printSizePresetId)===previous) || previous==='custom'
      ? previous : String(data.presets?.[0]?.printSizePresetId || 'custom');
    pick = {...(pick || {}),material,preset};
    if (page === 'addons') renderPrint();
  }

  function savePrintFields() {
    if (!$('printPlacement') || !pick) return;
    pick.placement = val('printPlacement');
    if ($('printColour')) pick.color = val('printColour');
    if ($('printWidth')) pick.width = numeric('printWidth');
    if ($('printHeight')) pick.height = numeric('printHeight');
    if ($('printPrice')) pick.customPrice = numeric('printPrice');
    if ($('printCount')) pick.count = numeric('printCount');
  }

  function addAddon() {
    savePrintFields();
    if (draft.addons.length >= 20) throw new Error('Use at most 20 add-ons per item.');
    const preset = print.presets?.find(p => String(p.printSizePresetId) === pick.preset);
    const material = print.materials.find(m=>String(m.printMaterialId)===pick.material);
    if (!material) throw new Error('Select a print material.');
    const custom = pick.preset === 'custom';
    if (!preset && (!custom || !(pick.width>0) || !(pick.height>0) || pick.customPrice==null || pick.customPrice<0))
      throw new Error('Choose a size or enter valid custom dimensions and price.');
    const lines = preset?.pricingMode === 'PER_LINE' ? pick.count : 1;
    if (!Number.isInteger(lines) || lines<1 || lines>100) throw new Error('Enter between 1 and 100 print lines.');
    draft.addons.push({materialId:material.printMaterialId,presetId:preset?.printSizePresetId,
      material:material.materialName,size:preset?.presetName || pick.width + ' × ' + pick.height + ' in',
      count:lines, width:custom ? pick.width : null, height:custom ? pick.height : null,
      customPrice:custom ? pick.customPrice : null,price:custom ? pick.customPrice : preset.fixedPrice * lines,
      placement:pick.placement,color:pick.color,texts:{}});
    show('addons',false);
  }

  const accountId = () => useExpense ? null : customer?.id ?? null;

  async function changeAccount(next, expense) {
    const nextId = expense ? null : next?.id ?? null;
    if (nextId !== accountId() && cart.length) {
      const data = orderDraft();
      data.customer = expense ? null : next;
      const allowed = await api('CHECK_ITEMS',{draft:data});
      if (!Array.isArray(allowed) || allowed.length !== data.units.length)
        throw new Error('Could not verify item access.');
      let offset=0;
      const removed=new Set();
      for (const line of cart) {
        for (const variant of line.variants) {
          const start=offset;
          offset+=variant.count;
          if (variant.count && !allowed[start]) {
            removed.add(line.name + (variant.label ? ' · '+variant.label : ''));
            variant.count=0;
          }
        }
        line.variants=line.variants.filter(v=>v.count>0);
      }
      cart=cart.filter(count);
      cartQuote=null;
      total=null;
      if (removed.size) window.alert('Removed for this customer: '+[...removed].join(', '));
    }
    customer=next;
    useExpense=expense;
    searchVersion++;
    catalog=[];
    editing=null;
    draft=null;
    if (cart.length) {
      cartQuote=await api('QUOTE',{draft:orderDraft()});
    }
  }

  function orderDraft(attachments = new Map()) {
    // A cart entry can expand into several production lines. Store its shared files once.
    const units = cart.flatMap(line=>line.variants.flatMap(variant=>Array.from({length:variant.count},(_,i)=>({
      source:line.itemSource,itemId:line.itemSource==='INVENTORY' ? variant.id : line.itemId,
      variantId:line.itemSource==='CATALOG' && line.item.hasVariants ? variant.id : null,
      quickVersion:line.quickVersion,name:line.name,size:line.size,color:line.color,brand:line.brand,
      manualPrice:line.manualPrice,width:line.width,height:line.height,orientation:line.orientation,itemNotes:line.itemNotes,
      files:i===0 && variant===line.variants.find(v=>v.count>0) ? attachments.get(line) : undefined,
      addons:line.addons.map(addon=>({materialId:addon.materialId,presetId:addon.presetId,count:addon.count,
        width:addon.width,height:addon.height,customPrice:addon.customPrice,placement:addon.placement,
        color:addon.color,text:addon.texts[variant.id + ':' + i] || ''}))
    }))));
    return {units, customer:useExpense ? null : customer, dueDate:due, notes, expectedTotal:total};
  }

  async function showCart() {
    cartQuote = null;
    show('cart');
    if (!cart.length) return;
    try {
      cartQuote = await api('QUOTE',{draft:orderDraft()});
      if (page==='cart') show('cart',false);
    } catch(error) { if(page==='cart') status(error.message); }
  }

  async function selectExpense() {
    if (!expenseAccount) {
      const account = await api('EXPENSE_ACCOUNT');
      expenseAccount = account.name;
    }
    await changeAccount(customer,true);
    show('customer');
  }

  async function place() {
    try {
      if (!submission) {
        let storeExpense;
        if (useExpense) {
          const representativeName = val('intakeRepresentative').trim();
          if (!representativeName || !hasSignature) throw new Error('Enter the representative name and sign the store expense.');
          storeExpense = {representativeName, signaturePngBase64:$('intakeSignature').toDataURL('image/png').split(',')[1]};
        }
        const key = crypto.randomUUID(), attachments = new Map();
        for (const line of cart) {
          if (!line.files?.length) continue;
          const manifest = [];
          for (const file of line.files) {
            const id = crypto.randomUUID();
            if(file.libraryId){
              manifest.push({id,name:file.name,size:file.size,libraryId:file.libraryId});
              continue;
            }
            status('Uploading ' + file.name + '…');
            for (let offset = 0; offset < file.size; offset += fileChunkSize) {
              const bytes = new Uint8Array(await file.slice(offset, offset + fileChunkSize).arrayBuffer());
              let binary = '';
              for (let i = 0; i < bytes.length; i += 8192) binary += String.fromCharCode(...bytes.subarray(i, i + 8192));
              await api('FILE_CHUNK', {id, offset, bytes: btoa(binary)}, key);
            }
            manifest.push({id, name:file.name, size:file.size});
          }
          attachments.set(line, manifest);
        }
        submission = {key, draft:{...orderDraft(attachments), storeExpense}};
        status('Placing order…');
      }
      receipt = await api('CREATE',{draft:submission.draft},submission.key);
      submission = null;
      cart = [];
      draft = null;
      show('placed');
    } catch(error) {
      if (!submission) {
        status(error.message);
      } else if (error.code==='ORDER_PRICE_CHANGED') {
        submission = null;
        total = await api('QUOTE',{draft:orderDraft()});
        show('review',false);
        status('Catalog prices changed. Review the updated total before placing the order.');
      } else {
        if (error.status>=400 && error.status<500 && error.status!==408 && error.status!==429) submission = null;
        show('review',false);
        status(error.message + (submission ? ' Use Confirm order submission to retry without placing a duplicate.' : ''));
      }
    }
  }

  async function handle(action,value) {
    switch (action) {
      case 'go':
        if (value==='orders') return exit();
        if (value==='cart') return showCart();
        if (page==='add' && ['manual','supplied'].includes(value)) draft={returnTo:value};
        if (value==='add' && ['manual','supplied'].includes(page)) draft=null;
        show(value);break;
      case 'restart': discard();open();break;
      case 'inventory': show('inventory');searchItems('');break;
      case 'scan':
        scan(async barcode=>{
          if (page!=='add') return;
          $('intakeQuery').value=barcode;
          await searchItems(barcode,true);
        },true);
        break;
      case 'select-item': await selectItem(catalog[Number(value)]);break;
      case 'quick': {
        show('quick');
        const response = await api('QUICK_PICKS',{customerId:accountId()});
        catalog = response.quickPicks.map(p=>({...p,source:'QUICK'}));
        $('intakeResults').innerHTML = catalog.length ? list(catalog.map((item,i)=>item.quote ?
          row(item.name,item.quote.parts.map(p=>p.quantity + ' × ' + p.name).join(', '),'select-item',i) :
          '<p>' + escape(item.name + ': ' + item.unavailable) + '</p>')) : '<p>No active Quick Picks.</p>';
        break;
      }
      case 'custom-item': {
        const name=val('intakeName').trim(), quantity=numeric('intakeCount'), supplied=page==='supplied', price=supplied?0:numeric('intakePrice');
        if(!name || !Number.isInteger(quantity) || quantity<1 || quantity>200 || price===null || price<0)
          throw new Error('Enter an item name, quantity and any required price.');
        draft={...draft,name,itemSource:supplied?'SUPPLIED':'MANUAL',size:val('intakeSize'),color:val('intakeColour'),
          brand:val('intakeBrand'),manualPrice:price,variants:[{id:0,label:val('intakeSize')||'Item',price,count:quantity}],addons:draft?.addons || [],returnTo:page};
        editing=null;pick=null;print={};show('addons');await printOptions();break;
      }
      case 'from-variants': {
        const quantities = [...screen.querySelectorAll('[data-quantity]')].map(input=>Number(input.value));
        if (!quantities.some(n=>n>0) || quantities.some((n,i)=>!Number.isInteger(n)||n<0||n>Math.min(200,draft.variants[i].available??200)))
          throw new Error('Enter a quantity within available stock for at least one variant.');
        if (quantities.reduce((a,b)=>a+b,0)>200) throw new Error('Use at most 200 items per order.');
        if (draft.item?.pricingType==='AREA') {
          draft.width=numeric('intakeWidth');draft.height=numeric('intakeHeight');draft.orientation=val('intakeOrientation');
          if (!(draft.width>0) || !(draft.height>0) || !draft.orientation) throw new Error('Enter the design dimensions and orientation.');
        } else if (draft.variants.some((v,i)=>v.price==null && quantities[i]>0)) {
          draft.manualPrice=numeric('intakePrice');
          if (draft.manualPrice===null || draft.manualPrice<0) throw new Error('Enter a valid base price.');
        }
        for (const [i,variant] of draft.variants.entries()) {
          for (const addon of draft.addons) for(let j=quantities[i];j<variant.count;j++) delete addon.texts[variant.id+':'+j];
          variant.count=quantities[i];
        }
        pick=null;print={};show('addons');await printOptions();break;
      }
      case 'refresh-print': await printOptions(pick?.material, true);break;
      case 'add-addon': addAddon();break;
      case 'remove-addon': draft.addons.splice(Number(value),1);show('addons',false);break;
      case 'text': textIndex=Number(value);show('text');break;
      case 'apply':
        if (draft.itemSource==='SUPPLIED'&&!draft.addons.length) throw new Error('Add at least one print add-on to a customer item.');
        show('apply');break;
      case 'add-cart':
        if (countCart() + count(draft) - (editing===null ? 0 : count(cart[editing])) > 200) throw new Error('Use at most 200 items per order.');
        if (editing===null) cart.push(draft);else cart[editing]=draft;
        draft=null;editing=null;await showCart();break;
      case 'edit-line': editing=Number(value);draft=structuredClone(cart[editing]);show('variants');break;
      case 'remove-line': cart.splice(editing,1);draft=null;editing=null;await showCart();break;
      case 'remove-original': {
        const [index,i]=value.split('-').map(Number);
        cart[index].files.splice(i,1);show('review',false);break;
      }
      case 'library': {
        const reviewing=page==='review',line=reviewing?cart[Number(value)]:draft;
        const owner=customer?.id, holder=$(reviewing?'reviewFiles'+value:'intakeLibrary');
        if(!owner || !holder) break;
        const result=await api('CUSTOMER_FILES',{customerId:owner,op:'list'});
        if(customer?.id!==owner||!holder.isConnected)break;
        holder.replaceChildren();
        if(!result.files.length)holder.textContent='No files saved yet.';
        for(const file of result.files){
          const pick=document.createElement('button');
          pick.type='button';
          pick.textContent=file.name+' · '+(file.size/1048576).toFixed(2)+' MB · '+file.date.slice(0,10);
          pick.onclick=()=>{
            if(customer?.id!==owner||busy)return;
            if((line.files||[]).length>=15)return status('Choose up to 15 files for this item.');
            line.files=[...(line.files||[]),{name:file.name,size:file.size,libraryId:file.id,owner}];
            holder.replaceChildren();
            if(reviewing)show('review',false);else renderItemFiles();
          };
          holder.append(pick);
        }
        break;
      }
      case 'remove-file':
        draft.files.splice(Number(value),1);renderItemFiles();$('intakeItemFiles').focus();break;
      case 'cart': await showCart();break;
      case 'customer':
        customers=[];
        show('customer');
        break;
      case 'business-order':
        customers=[];
        show('customer');
        await selectExpense();
        break;
      case 'toggle-expense':
        customers=[];
        if (useExpense) {
          await changeAccount(customer,false);
          show('customer');
        } else await selectExpense();
        break;
      case 'clear-account':
        await changeAccount(null,false);
        customers=[];
        show('customer');
        break;
      case 'select-customer': {
        const person=customers[Number(value)];
        await changeAccount({id:person.customerId,name:person.name,phone:person.phone,needsPhone:!person.phone?.trim()},false);
        show('customer');
        $('intakeMissingPhone').replaceChildren();renderCustomer();break;
      }
      case 'new-account':
        if(!val('intakeCustomerName').trim()||!val('intakeCustomerPhone').trim()||!$('intakeEmail').validity.valid)
          throw new Error('Enter a customer name, phone and a valid email if provided.');
        await changeAccount({name:val('intakeCustomerName').trim(),phone:val('intakeCustomerPhone').trim(),email:val('intakeEmail').trim(),address:val('intakeAddress').trim()},false);
        customers=[];show('customer');break;
      case 'review':
        if (!due) throw new Error('Choose a due date.');
        if (!useExpense && !customer) throw new Error('Select or create a customer account.');
        if (!useExpense && customer.needsPhone && !customer.phone?.trim()) throw new Error('Enter a phone number for the selected account.');
        for(const line of cart)if(line.files)line.files=line.files.filter(f=>!f.libraryId||(!useExpense&&f.owner===customer?.id));
        total=await api('QUOTE',{draft:orderDraft()});show('review');break;
      case 'clear-signature': {
        const canvas=$('intakeSignature');
        canvas.getContext('2d').clearRect(0,0,canvas.width,canvas.height);
        setupSignature();
        break;
      }
      case 'place': await place();break;
    }
  }

  function interactive(operation) {
    if (busy) return;
    busy=true;
    panel.setAttribute('aria-busy','true');
    panel.querySelectorAll('button').forEach(control=>control.disabled=true);
    status('');
    Promise.resolve().then(operation).catch(error=>status(error.message)).finally(()=>{
      busy=false;
      panel.removeAttribute('aria-busy');
      panel.querySelectorAll('button').forEach(control=>control.disabled=false);
    });
  }

  panel.addEventListener('click',event=>{
    const control=event.target.closest('[data-intake]');
    if (control) interactive(()=>handle(control.dataset.intake,control.dataset.value));
  });
  panel.addEventListener('input',event=>{
    const input=event.target;
    if (input.id==='intakeDue') due=input.value;
    if (input.id==='intakeNotes') notes=input.value;
    if (input.id==='intakeItemNotes') draft.itemNotes=input.value;
    if (input.id==='intakeExistingPhone' && customer?.needsPhone) customer.phone=input.value;
    if (input.dataset.shirtText) draft.addons[textIndex].texts[input.dataset.shirtText]=input.value.trim();
    if (input.id==='intakeQuery'||input.id==='intakeCustomerQuery') {
      clearTimeout(searchTimer);
      searchVersion++;
      searchTimer=setTimeout(()=>input.id==='intakeQuery'?searchItems(input.value.trim()):searchCustomers(input.value.trim()),250);
    }
  });
  panel.addEventListener('change',event=>{
    const {id,value}=event.target;
    if (id==='intakeItemFiles') {
      const files = Array.from(event.target.files);
      event.target.value = '';
      if (busy || !files.length) return;
      const selected = draft.files || [];
      if (selected.length + files.length > 15) return status('Choose up to 15 files for this item.');
      if (files.some(file=>!file.size || file.name.length>180 || file.name.includes('..') ||
        !fileTypes.split(',').some(ext=>file.name.toLowerCase().endsWith(ext))))
        return status('Choose a supported, non-empty file with a filename of up to 180 characters.');
      draft.files = selected.concat(files);
      renderItemFiles();
      status('');
    }
    if (id==='intakeMaterial') interactive(()=>printOptions(value,true));
    if (id==='intakePreset') {
      savePrintFields();
      pick.preset=value;
      renderPrint();
      $('intakePreset').focus();
    }
  });
  window.addEventListener('beforeunload', event=>{if (draft || cart.length || submission) event.preventDefault();});
  $('newCustomOrder').onclick=open;
  $('newCustomOrder').hidden=false;
  if (!canLookup) open();
  return {discard};
}
