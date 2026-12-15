import { createPortraitEditor } from './portrait-editor.mjs';

const byId = id => document.getElementById(id);
const invitation = new URLSearchParams(location.hash.slice(1));
const instance = invitation.get('instance');
const token = invitation.get('token');
const access = byId('access');
const permit = byId('permit');
const permitErrors = byId('permit-errors');
const birthCalendar = byId('birth-calendar');
const birthDateEntry = byId('birth-calendar-date');
const birthCalendarStatus = byId('birth-calendar-status');
const birthMonth = byId('birth-calendar-month');
const birthYear = byId('birth-calendar-year');
const birthDays = byId('birth-calendar-days');
const birthConfirm = byId('birth-calendar-confirm');
const earliestBirthYear = 1800;
const receipt = byId('receipt');
const signIn = byId('sign-in');
const portraitEditor = createPortraitEditor(image => api('REMOVE_BACKGROUND', { image }));
const fields = new Map();
let birthDateDraft;
const fieldDefaults = new Map([
  ['classes', 'E-BIKE'],
  ['placeOfIssue', 'OREALLA VILLAGE'],
]);
const selectFields = new Map([
  ['village', { prompt: 'Choose a village', options: [['Orealla', 'OREALLA VILLAGE'], ['Siparuta', 'SIPARUTA VILLAGE']] }],
  ['sex', { prompt: 'Choose sex', options: [['Male', 'M'], ['Female', 'F']] }],
]);
const eyeColors = new Set(['BROWN', 'BLACK']);
const months = ['JAN', 'FEB', 'MAR', 'APR', 'MAY', 'JUN', 'JUL', 'AUG', 'SEP', 'OCT', 'NOV', 'DEC'];
const guyanaMonth = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'America/Guyana', calendar: 'gregory', numberingSystem: 'latn', year: 'numeric', month: 'numeric',
});
let session = '';
let setup = false;
let schema;
let submissionId = crypto.randomUUID();
let busy = false;

function status(message) {
  byId('status').textContent = message;
}

async function api(action, details = {}) {
  const response = await fetch('/api?' + new URLSearchParams({ instance }), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ action, token, session, ...details }),
    signal: AbortSignal.timeout(45000),
  });
  const result = await response.json();
  if (!response.ok) throw new Error(result.message || 'The store could not complete this request.');
  return result;
}

function showForm(form) {
  const previous = new Map([...fields].map(([key, input]) => [key, input.value]));
  schema = form;
  for (const color of form.eyeColors ?? []) eyeColors.add(color);
  portraitEditor.setSlot(form.photos);
  fields.clear();
  byId('fields').replaceChildren();
  for (const [key, label] of Object.entries(form.fields)) {
    const group = document.createElement('div');
    const caption = document.createElement('label');
    const choices = selectFields.get(key);
    const input = document.createElement(choices ? 'select' : 'input');
    input.id = 'field-' + key;
    input.required = true;
    const defaultValue = fieldDefaults.get(key) ?? '';
    if (choices) {
      const prompt = new Option(choices.prompt, '', true);
      prompt.disabled = true;
      input.add(prompt);
      for (const [name, value] of choices.options) input.add(new Option(name, value));
    } else {
      input.type = 'text';
      input.maxLength = 1000;
      input.defaultValue = defaultValue;
      if (key === 'issueDate' || key === 'expiryDate') input.readOnly = true;
    }
    input.value = previous.get(key) ?? defaultValue;
    caption.htmlFor = input.id;
    caption.textContent = label;
    group.append(caption, input);
    if (key === 'dateOfBirth') addBirthDatePicker(group, caption, input);
    if (key === 'eyeColor') {
      const suggestions = document.createElement('datalist');
      suggestions.id = 'eye-color-suggestions';
      suggestions.append(...[...eyeColors].map(color => new Option(color, color)));
      input.setAttribute('list', suggestions.id);
      input.placeholder = 'Select or type a color';
      group.append(suggestions);
    }
    byId('fields').append(group);
    fields.set(key, input);
  }
  setPermitDates();
  access.hidden = true;
  receipt.hidden = true;
  permit.hidden = false;
  signIn.hidden = false;
  permitErrors.hidden = true;
  status('');
}

async function showAccess() {
  if (!instance || !token) {
    status('Open the invitation link provided by your permit administrator.');
    return;
  }
  try {
    const info = await api('INFO');
    setup = info.setupRequired;
    byId('setup').hidden = !setup;
    byId('confirm').required = setup;
    access.hidden = false;
    status(setup ? 'Choose the organization access code for this invitation.' : 'Enter the access code supplied with your invitation.');
  } catch (error) {
    status(error.message);
  }
}

access.addEventListener('submit', async event => {
  event.preventDefault();
  if (busy) return;
  busy = true;
  const button = access.querySelector('button');
  button.disabled = true;
  try {
    const result = await api(setup ? 'SETUP' : 'LOGIN', { code: byId('code').value, confirm: byId('confirm').value });
    session = result.session;
    access.reset();
    showForm(result.form);
  } catch (error) {
    status(error.message);
  } finally {
    busy = false;
    button.disabled = false;
  }
});

function currentGuyanaMonth() {
  return Object.fromEntries(guyanaMonth.formatToParts(new Date()).map(
    ({ type, value }) => [type, Number(value)]
  ));
}

function setPermitDates() {
  const issue = fields.get('issueDate');
  const expiry = fields.get('expiryDate');
  const { year, month } = currentGuyanaMonth();
  if (issue) issue.value = formatPermitDate(new Date(Date.UTC(year, month, 1)));
  if (expiry) expiry.value = formatPermitDate(new Date(Date.UTC(year + 4, month, 0)));
}

function formatPermitDate(date) {
  const day = String(date.getUTCDate()).padStart(2, '0');
  const year = String(date.getUTCFullYear()).padStart(4, '0');
  return day + ' ' + months[date.getUTCMonth()] + ' ' + year;
}

function parseBirthDate(value) {
  const text = value.trim().toUpperCase();
  const named = /^(\d{1,2})\s+([A-Z]{3})\s+(\d{4})$/.exec(text);
  const parts = named || /^(\d{1,2})\/(\d{1,2})\/(\d{4})$/.exec(text);
  if (!parts) return;
  const day = Number(parts[1]);
  const month = named ? months.indexOf(parts[2]) : Number(parts[2]) - 1;
  const year = Number(parts[3]);
  if (year < earliestBirthYear || year > currentGuyanaMonth().year) return;
  const date = new Date(Date.UTC(year, month, day));
  if (date.getUTCMonth() === month && date.getUTCDate() === day) return date;
}

function addBirthDatePicker(group, caption, input) {
  input.hidden = true;
  const trigger = document.createElement('button');
  trigger.type = 'button';
  trigger.id = 'choose-birth-date';
  trigger.className = 'secondary';
  trigger.textContent = input.value || 'Choose date';
  trigger.setAttribute('aria-haspopup', 'dialog');
  trigger.setAttribute('aria-controls', birthCalendar.id);
  caption.id = 'birth-date-label';
  caption.htmlFor = trigger.id;
  trigger.setAttribute('aria-labelledby', caption.id + ' ' + trigger.id);
  group.append(trigger);

  trigger.addEventListener('click', () => {
    const current = currentGuyanaMonth();
    birthDateDraft = parseBirthDate(input.value);
    birthDateEntry.value = input.value;
    birthDateEntry.removeAttribute('aria-invalid');
    birthMonth.replaceChildren(...months.map((label, index) => new Option(label, index)));
    birthMonth.value = String(birthDateDraft?.getUTCMonth() ?? current.month - 1);
    birthYear.value = String(birthDateDraft?.getUTCFullYear() ?? current.year);
    renderBirthCalendar();
    birthCalendar.showModal();
  });
}

function renderBirthCalendar() {
  const month = Number(birthMonth.value);
  const year = Number(birthYear.value);
  const currentYear = currentGuyanaMonth().year;
  const completeYear = /^[0-9]{4}$/.test(birthYear.value);
  const validYear = completeYear && year >= earliestBirthYear && year <= currentYear;
  birthYear.setAttribute('aria-invalid', String(!validYear));
  birthDays.replaceChildren();
  if (!validYear) {
    birthCalendarStatus.textContent = completeYear
      ? 'Enter a year from ' + earliestBirthYear + ' to ' + currentYear + '.'
      : 'Enter a four-digit year.';
    birthConfirm.disabled = true;
    return;
  }
  birthCalendarStatus.textContent = '';
  const offset = new Date(Date.UTC(year, month, 1)).getUTCDay();
  const count = new Date(Date.UTC(year, month + 1, 0)).getUTCDate();

  for (const weekday of ['Su', 'Mo', 'Tu', 'We', 'Th', 'Fr', 'Sa']) {
    const heading = document.createElement('span');
    heading.textContent = weekday;
    heading.setAttribute('aria-hidden', 'true');
    birthDays.append(heading);
  }
  for (let index = 0; index < offset; index++) {
    const space = document.createElement('span');
    space.setAttribute('aria-hidden', 'true');
    birthDays.append(space);
  }
  for (let day = 1; day <= count; day++) {
    const date = new Date(Date.UTC(year, month, day));
    const button = document.createElement('button');
    button.type = 'button';
    button.className = 'secondary';
    button.textContent = day;
    button.setAttribute('aria-label', formatPermitDate(date));
    button.setAttribute('aria-pressed', String(date.getTime() === birthDateDraft?.getTime()));
    button.addEventListener('click', () => {
      birthDays.querySelector('[aria-pressed="true"]')?.setAttribute('aria-pressed', 'false');
      button.setAttribute('aria-pressed', 'true');
      birthDateDraft = date;
      birthDateEntry.value = formatPermitDate(date);
      birthDateEntry.removeAttribute('aria-invalid');
      birthCalendarStatus.textContent = '';
      birthConfirm.disabled = false;
    });
    birthDays.append(button);
  }
  birthConfirm.disabled = !birthDateDraft;
}

function changeBirthCalendarMonth() {
  birthDateDraft = undefined;
  birthDateEntry.value = '';
  birthDateEntry.removeAttribute('aria-invalid');
  renderBirthCalendar();
}

birthDateEntry.addEventListener('input', () => {
  birthDateDraft = parseBirthDate(birthDateEntry.value);
  birthDateEntry.removeAttribute('aria-invalid');
  if (birthDateDraft) {
    birthMonth.value = String(birthDateDraft.getUTCMonth());
    birthYear.value = String(birthDateDraft.getUTCFullYear());
  }
  renderBirthCalendar();
});
birthDateEntry.addEventListener('blur', () => {
  if (birthDateDraft) {
    birthDateEntry.value = formatPermitDate(birthDateDraft);
  } else if (birthDateEntry.value.trim()) {
    birthDateEntry.setAttribute('aria-invalid', 'true');
    birthCalendarStatus.textContent = 'Enter a valid date, for example 05 NOV 1998 or 05/11/1998.';
  }
});
birthDateEntry.addEventListener('keydown', event => {
  if (event.key === 'Enter' && !birthConfirm.disabled) birthConfirm.click();
});
birthMonth.addEventListener('change', changeBirthCalendarMonth);
birthYear.addEventListener('input', changeBirthCalendarMonth);
birthYear.addEventListener('focus', () => birthYear.select());
byId('birth-calendar-cancel').addEventListener('click', () => birthCalendar.close());
birthConfirm.addEventListener('click', () => {
  const value = formatPermitDate(birthDateDraft);
  fields.get('dateOfBirth').value = value;
  byId('choose-birth-date').textContent = value;
  birthCalendar.close();
});

permit.addEventListener('submit', async event => {
  event.preventDefault();
  if (busy) return;
  const values = Object.fromEntries([...fields].map(([key, input]) => [key, input.value.trim()]));
  const issues = Object.entries(schema.fields).filter(([key]) => !values[key]).map(([, label]) => label + ' is required.');
  const photo = portraitEditor.payload();
  if (portraitEditor.isBusy()) issues.push('Wait for photo processing to finish.');
  else if (!photo) issues.push('Portrait photo is required.');
  status('');
  permitErrors.hidden = !issues.length;
  if (issues.length) {
    const items = issues.map(message => {
      const item = document.createElement('li');
      item.textContent = message;
      return item;
    });
    permitErrors.querySelector('ul').replaceChildren(...items);
    permitErrors.focus();
    return;
  }
  busy = true;
  const controls = [...permit.querySelectorAll('input, select, button'), signIn].map(control => [control, control.disabled]);
  controls.forEach(([control]) => { control.disabled = true; });
  try {
    const result = await api('SUBMIT', { submissionId, schema: schema.schema, payload: { values, photos: photo } });
    if (!/^OSV-[0-9]{4,}$/.test(result.permitNumber || '')) throw new Error('The store has not confirmed a permit number. Retry this submission.');
    if (values.eyeColor) eyeColors.add(values.eyeColor.toUpperCase());
    byId('number').textContent = result.permitNumber;
    permit.reset();
    portraitEditor.reset();
    submissionId = crypto.randomUUID();
    permit.hidden = true;
    receipt.hidden = false;
    status('');
    byId('another').focus();
  } catch (error) {
    status(error.name === 'TimeoutError' ? 'The store did not confirm the save. Keep the same entries and retry.' : error.message);
  } finally {
    busy = false;
    controls.forEach(([control, disabled]) => { control.disabled = disabled; });
  }
});

byId('another').addEventListener('click', () => {
  showForm(schema);
  fields.values().next().value?.focus();
});
signIn.addEventListener('click', () => {
  portraitEditor.cancel();
  session = '';
  signIn.hidden = true;
  permit.hidden = true;
  receipt.hidden = true;
  showAccess();
});
showAccess();

