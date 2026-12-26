// Counterpart: cases, timelines, and who owes what by when. Rendered with the helpers of app.js; like there, all
// document content is inserted as text nodes, never as markup.
import { composeDataRequest, composeLetter, guessLanguage, longDate } from './letter.js';
import { createContracts } from './contracts.js';
import { newsSince, silentCases, trackRecords } from './insights.js';

const IMAGE_EXT = ['jpg', 'jpeg', 'png', 'gif', 'webp', 'bmp'];
const DAY = 86400000;
const READABLE = '.pdf,.jpg,.jpeg,.png,.webp,.tif,.tiff,.eml,.msg,.txt,.doc,.docx,.odt,.rtf';
const SEEN_KEY = 'quanta-cases-seen';
const IDEAS = ['What did they promise?', 'What is still open?', 'What reasons did they give?'];
const NOTE_KINDS = { CALL: ['phone', 'Phone call'], NOTE: ['note', 'Note'], LETTER: ['send', 'You sent a letter'] };

const localDay = (iso) => new Date(`${iso}T00:00:00`);
const isoDay = (d) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
function today() {
  const now = new Date();
  return new Date(now.getFullYear(), now.getMonth(), now.getDate());
}
function inDays(n) {
  const d = today();
  d.setDate(d.getDate() + n);
  return isoDay(d);
}
/** Whole days from today to the date; negative = in the past. Rounding absorbs daylight saving changes. */
const daysUntil = (iso) => Math.round((localDay(iso) - today()) / DAY);

/** Splits open obligations by side, the most urgent first. Suggestions never show up as real deadlines. */
export function groupObligations(obligations) {
  const confirmed = obligations.filter((o) => o.status === 'CONFIRMED').sort((a, b) => a.due.localeCompare(b.due));
  return {
    review: obligations.filter((o) => o.status === 'SUGGESTED'),
    them: confirmed.filter((o) => o.side === 'THEM'),
    me: confirmed.filter((o) => o.side === 'ME'),
  };
}

/** Sums per currency. The same amount in the same case is one debt, however often it was promised or demanded. */
export function openAmounts(obligations) {
  const debts = new Map();
  for (const o of obligations) if (o.amount != null) debts.set(`${o.caseId}|${o.amount}|${o.currency}`, o);
  const sums = new Map();
  for (const o of debts.values()) sums.set(o.currency, (sums.get(o.currency) || 0) + Number(o.amount));
  return [...sums].map(([currency, amount]) => ({ currency, amount }));
}

/** How many of their dates that are settled or over they kept. */
export function keptDates(obligations, until = daysUntil) {
  const over = obligations.filter((o) => o.side === 'THEM' && (o.status === 'DONE' || (o.status === 'CONFIRMED' && (o.firstDue || until(o.due) < 0))));
  return { total: over.length, kept: over.filter((o) => o.status === 'DONE' && (!o.doneOn || o.doneOn <= (o.firstDue || o.due))).length };
}

/** Cuts a text into plain and highlighted parts; overlapping highlights are merged into the first one. */
export function highlightParts(text, highlights) {
  const parts = [];
  let at = 0;
  for (const mark of [...highlights].sort((a, b) => a.start - b.start)) {
    if (mark.start < at) continue;
    if (mark.start > at) parts.push({ text: text.slice(at, mark.start) });
    parts.push({ text: text.slice(mark.start, mark.end), id: mark.obligationId });
    at = mark.end;
  }
  if (at < text.length) parts.push({ text: text.slice(at) });
  return parts;
}

/**
 * Places deadlines on a time axis from left (0) to right (100), long overdue ones at the left edge. Each side has lanes
 * of its own: labels that would overlap move to another lane, and what does not fit into three keeps only its mark.
 */
export function placeOnAxis(obligations, until = daysUntil, labelWidth = 19) {
  const days = obligations.map((o) => Math.max(-60, Math.min(90, until(o.due))));
  const from = Math.min(-14, ...days) - 3;
  const to = Math.max(21, ...days) + 3;
  const at = (day) => ((day - from) / (to - from)) * 100;
  const free = { THEM: [0, 0, 0], ME: [0, 0, 0] };
  const points = obligations.map((o, i) => ({ o, x: at(days[i]) })).sort((a, b) => a.x - b.x).map((p) => {
    const flip = p.x > 100 - labelWidth; // near the right edge the label goes to the left of the mark
    const start = flip ? p.x - labelWidth : p.x;
    const lanes = free[p.o.side];
    const lane = lanes.findIndex((end) => end <= start);
    if (lane >= 0) lanes[lane] = start + labelWidth;
    return { ...p, lane, flip };
  });
  return { now: at(0), points };
}

export function createCounterpart({ $, h, icon, mount, api, enc, plural, fmtDate, fileName, fileIcon, toast, copy, state, navigate }) {
  let status = null;
  let overview = null;
  let history = null;
  let contracts = null;
  let inbox = null; // whether letters can be added here, and the mailbox
  let insight = null; // { caseId, question, busy, answer, check, error }: what the model was asked about the open case
  let detail = null;
  let source = null; // { path, text, highlights, error }
  let justOpened = false; // a new source is scrolled into view once, on narrow screens
  let error = null;
  let letter = null; // what is set in the letter composer
  let filter = '';
  let skipped = new Set(); // suggestions put off in this review
  let seq = 0;
  let timer = null;

  const body = () => $('cases-body');
  const visible = () => state.view === 'cases';
  const send = (method, url, data) => api(url, data === undefined ? { method }
    : { method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data) });
  const day = (iso) => (iso ? fmtDate(localDay(iso)) : 'No date');
  const go = (patch) => navigate({ view: 'cases', caseId: null, doc: '', duty: null, act: '', ...patch });
  const goCase = (id, patch = {}) => go({ caseId: id, ...patch });
  const openQuote = (o) => goCase(o.caseId, { doc: o.path, duty: o.id });
  const money = (amount, currency) => new Intl.NumberFormat(undefined, { style: 'currency', currency }).format(amount);
  const radar = createContracts({ $, h, api, plural, state, go, ui: { ask, change, button: (...args) => button(...args), day, money, daysUntil, isoDay, inDays, today, send, monogram, letterSheet } });
  const isLate = (o) => o.status === 'CONFIRMED' && daysUntil(o.due) < 0;
  const button = (label, name, onclick, cls = '', attrs = {}) => h('button', { type: 'button', class: `btn btn-sm ${cls}`, onclick, ...attrs },
    name ? icon(name, 'icon-sm') : null, label);

  // ---------------------------------------------------------------- loading

  async function load() {
    const mine = ++seq;
    clearTimeout(timer);
    try {
      const results = await Promise.all([
        api('/counterpart/status'),
        api('/counterpart/overview'),
        api('/counterpart/history'),
        api('/inbox/status'),
        radar.load(),
        state.caseId ? api(`/counterpart/cases/${enc(state.caseId)}`) : null,
      ]);
      if (mine !== seq) return;
      [status, overview, history, inbox, contracts, detail] = results;
      const caseId = state.act === 'cancel' && (contracts.find((c) => c.id === -state.duty) || {}).caseId;
      if (caseId) {
        const own = await api(`/counterpart/cases/${enc(caseId)}`);
        if (mine !== seq) return;
        detail = own;
      }
      error = null;
    } catch (e) {
      if (mine !== seq) return;
      error = e;
    }
    await loadSource(mine);
    if (mine !== seq || !visible()) return;
    showBadge();
    render();
    schedule();
  }

  /** Watches for background runs. The page is only redrawn when something changed and nobody is filling in a form. */
  function schedule() {
    clearTimeout(timer);
    timer = setTimeout(async () => {
      const mine = seq;
      let next = null;
      try { next = document.hidden ? null : await api('/counterpart/status'); } catch { /* shown on the next action */ }
      if (mine !== seq || !visible()) return;
      const changed = next && status && (next.enabled !== status.enabled || next.running !== status.running || next.done !== status.done || next.finishedAt !== status.finishedAt);
      const busy = state.act || document.querySelector('dialog[open]') || ['SELECT', 'INPUT', 'TEXTAREA'].includes(document.activeElement?.tagName);
      if (changed && !busy) load();
      else schedule();
    }, status && status.running ? 4000 : 15000);
  }

  /** The document that belongs on screen: the opened one, or in a review the one of the current suggestion. */
  function wantedDocument() {
    if (state.act === 'review') return overview ? (current() || {}).path || '' : '';
    return state.doc;
  }

  async function loadSource(mine) {
    const path = wantedDocument();
    if (!path) { source = null; return; }
    if (source && source.path === path && !source.error) return;
    let next;
    try {
      next = await api(`/counterpart/source?path=${enc(path)}`);
    } catch (e) {
      next = { path, error: e };
    }
    if (mine === seq) { source = next; justOpened = true; }
  }

  function showBadge() {
    const tab = document.querySelector('.tab[data-view="cases"]');
    tab.querySelector('.tab-badge')?.remove();
    const late = overview ? overview.obligations.filter(isLate).length : 0;
    if (late) tab.append(h('span', { class: 'tab-badge' }, String(late), h('span', { class: 'visually-hidden', text: ' overdue' })));
  }

  // ---------------------------------------------------------------- changing things

  /** Runs a change, then shows the new state; errors leave everything as it was. */
  async function change(action, message, undo) {
    try {
      await action();
    } catch (e) {
      toast(e.message, true);
      return false;
    }
    if (message) notify(message, undo);
    await load();
    const next = state.act === 'review' && body().querySelector('.review-card .btn-primary');
    (next || $('cases-title')).focus({ preventScroll: true });
    return true;
  }

  function notify(message, undo) {
    if (!undo) { toast(message); return; }
    const el = h('div', { class: 'toast', role: 'status' }, icon('check'), message,
      h('button', { type: 'button', class: 'toast-undo', onclick: () => { el.remove(); change(undo, 'Undone'); } }, 'Undo'));
    $('toasts').append(el);
    setTimeout(() => el.remove(), 7000);
  }

  const save = (o, patch = {}) => send('PUT', `/counterpart/obligations/${o.id}`, {
    side: o.side, action: o.action, due: o.due, status: o.status, amount: o.amount, currency: o.currency, doneOn: o.doneOn, firstDue: o.firstDue, ...patch,
  });
  const decide = (o, patch, message) => change(() => save(o, patch), message, () => save(o));
  /** For a date that has passed the day matters: it decides whether the date was kept. */
  async function markDone(o, suggested = isoDay(today())) {
    let doneOn = isoDay(today());
    if (daysUntil(o.due) < 0) {
      const v = await ask({ title: 'When was it done?', hint: `${o.action}, due ${day(o.due)}`, submit: 'Done', fields: [{ name: 'doneOn', label: 'Date', type: 'date', value: suggested, max: isoDay(today()) }] });
      if (!v) return;
      doneOn = v.doneOn;
    }
    decide(o, { status: 'DONE', doneOn }, 'Done');
  }

  /** A small form in a dialog; resolves to the entered values, or null if it was cancelled. */
  function ask({ title, hint, fields, submit = 'Save', danger }) {
    return new Promise((resolve) => {
      let result = null;
      const control = (f) => {
        const attrs = { id: `ask-${f.name}`, name: f.name, required: f.required !== false };
        if (f.options) return h('select', { class: 'select', ...attrs }, f.options.map(([value, label]) => h('option', { value, selected: value === f.value }, label)));
        if (f.type === 'textarea') return h('textarea', { rows: 5, ...attrs }, f.value || '');
        return h('input', { type: f.type || 'text', value: f.value ?? '', maxlength: f.type ? null : 300, step: f.step, min: f.min, max: f.max, ...attrs });
      };
      const dialog = h('dialog', { class: 'ask', 'aria-labelledby': 'ask-title' }, h('form', {
        onsubmit: (e) => {
          e.preventDefault();
          result = Object.fromEntries(new FormData(e.target));
          dialog.close();
        },
      },
      h('h2', { id: 'ask-title', text: title }),
      hint ? h('p', { class: 'muted small', text: hint }) : null,
      fields.map((f) => (f.type === 'checkbox'
        ? h('label', { class: 'ask-check' }, h('input', { type: 'checkbox', name: f.name, checked: f.value }), f.label)
        : h('div', { class: 'field' }, h('label', { for: `ask-${f.name}`, text: f.label }), control(f)))),
      h('div', { class: 'ask-actions' },
        h('button', { type: 'button', class: 'btn btn-ghost', onclick: () => dialog.close() }, 'Cancel'),
        h('button', { type: 'submit', class: `btn ${danger ? 'btn-danger' : 'btn-primary'}` }, submit))));
      dialog.addEventListener('close', () => { dialog.remove(); resolve(result); });
      document.body.append(dialog);
      dialog.showModal();
    });
  }

  const dutyFields = (o, other) => [
    { name: 'side', label: 'Who has to act?', value: o.side, options: [['THEM', other || 'They do'], ['ME', 'I do']] },
    { name: 'action', label: 'What?', value: o.action },
    { name: 'due', label: 'By when?', type: 'date', value: o.due },
    { name: 'amount', label: 'Amount (optional)', type: 'number', step: '0.01', min: '0', max: '999999999', value: o.amount, required: false },
    { name: 'currency', label: 'Currency', value: o.currency || 'EUR', options: [...new Set(['EUR', 'CHF', 'USD', 'GBP', o.currency].filter(Boolean))].map((c) => [c, c]) },
  ];
  const dutyValues = (v) => ({ side: v.side, action: v.action, due: v.due, amount: v.amount === '' ? null : Number(v.amount), currency: v.amount === '' ? null : v.currency });

  async function editDuty(o) {
    const v = await ask({ title: 'Change this entry', hint: o.quote ? `“${o.quote}”` : null, fields: dutyFields(o, o.organisation) });
    if (v) decide(o, { ...dutyValues(v), status: o.status === 'SUGGESTED' ? 'CONFIRMED' : o.status }, 'Saved');
  }

  async function addDuty(c) {
    const v = await ask({ title: 'Add a deadline', hint: 'For something agreed on the phone or in person.', submit: 'Add', fields: dutyFields({ side: 'THEM', due: inDays(14) }, c.organisation) });
    if (v) change(() => send('POST', `/counterpart/cases/${c.id}/obligations`, { ...dutyValues(v), status: 'CONFIRMED' }), 'Deadline added');
  }

  async function addNote(c) {
    const v = await ask({
      title: 'Add to the record', hint: 'Who said what? Names and times make a note worth more later.', submit: 'Add',
      fields: [
        { name: 'kind', label: 'What was it?', value: 'CALL', options: [['CALL', 'Phone call'], ['NOTE', 'Note'], ['LETTER', 'Letter I sent']] },
        { name: 'date', label: 'When?', type: 'date', value: isoDay(today()) },
        { name: 'text', label: 'What was said?', type: 'textarea' },
      ],
    });
    if (v) change(() => send('POST', `/counterpart/cases/${c.id}/notes`, v), 'Added to the record');
  }

  async function removeNote(note) {
    const v = await ask({ title: 'Delete this note?', hint: 'This cannot be undone.', submit: 'Delete', danger: true, fields: [] });
    if (v) change(() => send('DELETE', `/counterpart/notes/${note.id}`), 'Note deleted');
  }

  async function removeDuty(o) {
    const v = await ask({ title: 'Delete this deadline?', hint: `“${o.action}” was added by you. This cannot be undone.`, submit: 'Delete', danger: true, fields: [] });
    if (v) change(() => send('DELETE', `/counterpart/obligations/${o.id}`), 'Deadline deleted');
  }

  const updateCase = (c, patch) => send('PUT', `/counterpart/cases/${c.id}`, { organisation: c.organisation, title: c.title, closed: c.closed, ...patch });

  async function renameCase(c) {
    const v = await ask({ title: 'Rename this case', fields: [{ name: 'title', label: 'What is it about?', value: c.title }, { name: 'organisation', label: 'With whom?', value: c.organisation }] });
    if (v) change(() => updateCase(c, v), 'Saved', () => updateCase(c, {}));
  }

  async function mergeCase(c) {
    const others = overview.cases.filter((x) => x.id !== c.id);
    const v = await ask({
      title: 'Join with another case', submit: 'Join cases',
      hint: `Everything in “${c.title}” moves to the other case. This cannot be undone in one step.`,
      fields: [{ name: 'into', label: 'Move everything to', options: others.map((x) => [String(x.id), `${x.organisation}: ${x.title}`]) }],
    });
    if (!v) return;
    try {
      await send('POST', `/counterpart/cases/${c.id}/merge`, { into: Number(v.into) });
      toast('Cases joined');
      goCase(Number(v.into));
    } catch (e) { toast(e.message, true); }
  }

  /** Moves a document; on request also the others of its case that carry the same file number. */
  async function move(d, value) {
    const siblings = detail ? detail.documents.filter((x) => x.path !== d.path && x.references.some((r) => d.references.includes(r))) : [];
    const together = siblings.length ? [{ name: 'together', type: 'checkbox', value: true, label: `Also move ${plural(siblings.length, 'other document')} with ${d.references.join(', ')}` }] : [];
    let target = value === 'none' ? {} : { caseId: Number(value) };
    let answer = {};
    if (value === 'new') {
      answer = await ask({
        title: 'Open a new case', submit: 'Open case',
        fields: [{ name: 'title', label: 'What is it about?' }, { name: 'organisation', label: 'With whom?', value: detail ? detail.summary.organisation : '' }, ...together],
      });
      if (answer) target = { title: answer.title, organisation: answer.organisation };
    } else if (together.length) {
      answer = await ask({ title: `Move ${fileName(d.path)}`, submit: 'Move', fields: together });
    }
    if (!answer) return;
    const all = [d, ...(answer.together ? siblings : [])];
    try {
      for (const x of all) {
        const { caseId } = await send('PUT', `/counterpart/documents/case?path=${enc(x.path)}`, target);
        if (caseId) target = { caseId };
      }
      toast(`${plural(all.length, 'document')} moved`);
    } catch (e) { toast(e.message, true); }
    const emptied = detail && detail.documents.length === all.length && !detail.notes.length;
    if (emptied) go({}); else load();
  }

  // ---------------------------------------------------------------- one obligation

  function dueText(o) {
    const n = daysUntil(o.due);
    if (n === 0) return 'today';
    if (n === 1) return 'tomorrow';
    return n < 0 ? `${plural(-n, 'day')} late` : `in ${plural(n, 'day')}`;
  }
  const sideText = (o) => (o.side === 'ME' ? 'You' : o.organisation || 'They');

  function due(o) {
    return h('p', { class: `duty-due${isLate(o) ? ' late' : ''}` },
      h('time', { datetime: o.due, text: day(o.due) }),
      o.status === 'DONE' ? ` · done${o.doneOn ? ` ${day(o.doneOn)}` : ''}` : o.status === 'DISMISSED' ? ' · ignored' : ` · ${dueText(o)}`,
      o.firstDue ? ` · first due ${day(o.firstDue)}` : '',
      o.calculated ? h('span', { class: 'calculated', title: 'The document names a period; it is counted from the date of the document.' }, ' · calculated') : null);
  }
  const quote = (o) => (o.quote ? h('button', { type: 'button', class: 'quote', title: 'Show this passage in the document', onclick: () => openQuote(o) }, h('span', { text: o.quote })) : null);
  const amount = (o) => (o.amount != null ? h('span', { class: 'amount', text: money(o.amount, o.currency) }) : null);

  /** A line of the ledger on the overview. */
  function ledgerRow(o) {
    return h('li', { class: 'row', 'data-late': String(isLate(o)) },
      h('div', { class: 'row-when' }, h('strong', { text: dueText(o) }), h('time', { datetime: o.due, text: day(o.due) })),
      h('div', { class: 'row-what' },
        h('button', { type: 'button', class: 'row-title', onclick: () => goCase(o.caseId) }, o.action), amount(o),
        h('p', { class: 'small muted', text: o.organisation ? `${o.organisation} · ${o.caseTitle}` : 'No case' }),
        quote(o)),
      h('div', { class: 'row-actions' },
        o.side === 'THEM' && isLate(o) && o.caseId ? button('Remind', 'send', () => goCase(o.caseId, { act: 'letter' }), 'btn-primary') : null,
        button('Done', 'check', () => markDone(o))));
  }

  /** The same obligation inside a case, below the document it comes from. */
  function duty(o) {
    const actions = o.status === 'SUGGESTED' ? [
      button('Correct', 'check', () => decide(o, { status: 'CONFIRMED' }, 'Confirmed'), 'btn-primary'),
      button('Change', 'pencil', () => editDuty(o)),
      button('Ignore', null, () => decide(o, { status: 'DISMISSED' }, 'Ignored'), 'btn-ghost'),
    ] : o.status === 'CONFIRMED' ? [
      button('Done', 'check', () => markDone(o)),
      button('Change', null, () => editDuty(o), 'btn-ghost'),
      o.path ? null : button('Delete', null, () => removeDuty(o), 'btn-ghost'),
    ] : [button('Reopen', null, () => decide(o, { status: 'CONFIRMED' }, 'Open again'), 'btn-ghost')];
    return h('li', { class: 'duty', 'data-status': o.status, 'data-late': String(isLate(o)) },
      o.status === 'SUGGESTED' ? h('p', { class: 'duty-flag', text: 'Suggestion, please check' }) : null,
      h('div', { class: 'duty-head' }, h('span', { class: 'duty-side', 'data-side': o.side, text: sideText(o) }), h('strong', { class: 'duty-action', text: o.action }), amount(o)),
      due(o), quote(o), h('div', { class: 'duty-actions' }, actions));
  }

  // ---------------------------------------------------------------- overview

  function setup() {
    const code = (text) => h('code', { text });
    return h('div', { class: 'state' },
      h('div', { class: 'state-icon' }, icon('briefcase', 'icon-lg')),
      h('h2', { text: status.enabled ? 'Who are you?' : 'Cases are switched off' }),
      status.enabled
        ? h('p', {}, 'Set ', code('QUANTA_COUNTERPART_ME'), ' to your name and mail addresses, separated by commas, and restart Quanta. It needs them to tell your own mail from everyone else’s.')
        : h('p', {}, 'Counterpart sorts letters, mails and call notes into cases and shows who owes whom what, and by when. Set ',
          code('QUANTA_COUNTERPART_ENABLED=true'), ' and ', code('QUANTA_COUNTERPART_ME'), ' (your name and mail addresses) and restart Quanta.'),
      h('p', { class: 'small' }, 'Every document needs a few seconds of the AI model. ', code('QUANTA_COUNTERPART_FOLDER'), ' limits it to one folder.'));
  }

  function runLine() {
    const last = status.lastResult;
    const mailProblem = inbox.mail.lastResult && inbox.mail.lastResult.error;
    const text = mailProblem ? `Mail import: ${mailProblem}` : status.running ? `Reading document ${Math.min(status.done + 1, status.total)} of ${status.total}`
      : last && last.failed ? `${plural(last.failed, 'document')} could not be read and will be tried again`
        : status.finishedAt ? `Up to date, checked ${fmtDate(status.finishedAt, true)}` : 'New mail is sorted after every scan';
    return h('div', { class: 'case-run' },
      status.running ? h('progress', { max: status.total, value: status.done, 'aria-label': 'Documents read' }) : null,
      h('span', { class: 'small muted', role: 'status', text }),
      button(status.running ? 'Sorting…' : 'Sort new mail', status.running ? 'loader' : 'refresh', () => change(() => send('POST', '/counterpart/run')), 'btn-ghost', { disabled: status.running }),
      inbox.uploads ? addLetters() : null,
      inbox.mail.configured ? button(inbox.mail.running ? 'Fetching mail…' : 'Fetch mail', inbox.mail.running ? 'loader' : 'mail', fetchMail, 'btn-ghost', { disabled: inbox.mail.running }) : null,
      h('a', { class: 'btn btn-sm btn-ghost', href: '/counterpart/calendar.ics', download: 'counterpart.ics', title: 'Confirmed deadlines as a calendar file. The same address works as a calendar subscription.' }, icon('calendar', 'icon-sm'), 'Calendar'));
  }

  // ---------------------------------------------------------------- getting letters in

  function addLetters() {
    const input = h('input', { type: 'file', multiple: true, accept: READABLE, class: 'visually-hidden', tabindex: '-1', 'aria-hidden': 'true', onchange: () => upload([...input.files]) });
    return [input, button('Add letters', 'plus', () => input.click(), 'btn-ghost', { title: 'Photos, scans, PDFs or saved mails. You can also drop files on this page.' })];
  }

  async function upload(files) {
    let saved = 0;
    for (const file of files) {
      try {
        await api(`/inbox/files?name=${enc(file.name)}`, { method: 'PUT', headers: { 'Content-Type': 'application/octet-stream' }, body: file });
        saved++;
      } catch (e) { toast(`${file.name}: ${e.message}`, true); }
    }
    if (!saved) return;
    try { await api('/extraction/run', { method: 'POST' }); } catch (e) { if (e.status !== 409) toast(e.message, true); }
    toast(`${plural(saved, 'file')} added. Reading takes a moment.`);
    load();
  }

  async function fetchMail() {
    try { await api('/inbox/mail', { method: 'POST' }); toast('Fetching mail'); } catch (e) { toast(e.message, true); }
    load();
  }

  const acceptsFiles = (e) => visible() && inbox && inbox.uploads && e.dataTransfer && [...e.dataTransfer.types].includes('Files');
  document.addEventListener('dragover', (e) => {
    if (!acceptsFiles(e)) return;
    e.preventDefault();
    $('view-cases').dataset.drop = 'true';
  });
  document.addEventListener('dragleave', (e) => { if (!e.relatedTarget) delete $('view-cases').dataset.drop; });
  document.addEventListener('drop', (e) => {
    delete $('view-cases').dataset.drop;
    if (!acceptsFiles(e)) return;
    e.preventDefault();
    upload([...e.dataTransfer.files]);
  });

  // ---------------------------------------------------------------- what has changed, and who keeps their word

  function seenUntil() {
    let seen = null;
    try {
      seen = localStorage.getItem(SEEN_KEY);
      if (!seen) localStorage.setItem(SEEN_KEY, new Date().toISOString());
    } catch { /* private window: nothing counts as new */ }
    return seen || new Date().toISOString();
  }

  /** Things no deadline points to: letters that came in, and cases where nobody answers. */
  function worthALook() {
    const news = newsSince(history, seenUntil());
    // a signed contract looks like a letter of one's own, but nobody has to answer it
    const contractOnly = (c) => overview.cases.some((x) => x.id === c.id && x.documents === 1) && contracts.some((x) => x.caseId === c.id);
    const silent = silentCases(history, isoDay(today())).filter((s) => !contractOnly(s.case));
    const { soon, review } = radar.news(contracts);
    if (!news.length && !silent.length && !soon.length && !review) return null;
    const line = (c, name, title, note, open = () => goCase(c.id)) => h('li', {}, h('button', { type: 'button', class: 'look', onclick: open },
      icon(name), h('span', {}, h('strong', { text: title }), h('span', { class: 'muted', text: note }))));
    return h('section', { 'aria-labelledby': 'l-look' },
      h('div', { class: 'case-heading' }, h('h2', { id: 'l-look', text: 'Worth a look' }),
        news.length ? button('Mark as read', 'check', () => { try { localStorage.setItem(SEEN_KEY, new Date().toISOString()); } catch { /* nothing to remember */ } render(); }, 'btn-ghost') : null),
      h('ul', { class: 'looks' },
        soon.map((c) => line(c, 'calendar', `Last day to cancel ${c.organisation}: ${day(c.outlook.cancelBy)}`, `${c.name}, ${radar.until(c.outlook.cancelBy)}`, () => go({ act: 'cancel', duty: -c.id }))),
        review ? line(null, 'sparkle', `${plural(review, 'contract')} found`, 'Check the terms to put them on the radar', () => go({ act: 'contracts' })) : null,
        news.slice(0, 6).map((n) => line(n.case, 'mail', `${plural(n.count, 'new letter')} from ${n.case.organisation}`, n.case.title)),
        silent.slice(0, 6).map((s) => line(s.case, 'message', `No answer from ${s.case.organisation} for ${plural(s.days, 'day')}`, `You wrote last: ${s.case.title}`))));
  }

  function orgsPage() {
    const records = trackRecords(history, isoDay(today()));
    const figure = (value, label, tone) => h('div', { class: 'figure', 'data-tone': tone }, h('strong', { text: value }), h('span', { class: 'small muted', text: label }));
    return h('section', { class: 'orgs', 'aria-labelledby': 'l-orgs' },
      h('div', {}, h('h2', { id: 'l-orgs', text: 'Who keeps their word?' }),
        h('p', { class: 'muted', text: 'Counted from deadlines you confirmed and from the dates of the letters. Nothing here is an opinion of the AI.' })),
      h('ul', { class: 'org-list' }, records.map((r) => h('li', { class: 'org' },
        h('div', { class: 'org-name' }, h('span', { class: 'monogram', 'aria-hidden': 'true', text: monogram(r.name) }),
          h('div', {}, h('h3', { text: r.name }), h('p', { class: 'small' }, r.cases.map((c, i) => [i ? ', ' : '', h('button', { type: 'button', class: 'link-btn', onclick: () => goCase(c.id) }, c.title)])))),
        r.dates ? h('div', { class: 'org-bar' },
          h('div', { class: 'org-dots', 'aria-hidden': 'true' }, Array.from({ length: Math.min(r.dates, 20) }, (_, i) => h('i', { 'data-kept': String(i < Math.round((r.kept / r.dates) * Math.min(r.dates, 20))) }))),
          figure(`${r.kept} of ${r.dates}`, 'dates kept', r.kept === r.dates ? 'ok' : 'late')) : h('p', { class: 'small muted', text: 'No date has passed yet' }),
        figure(r.delay == null ? '–' : plural(r.delay, 'day'), 'typical delay'),
        figure(r.reply == null ? '–' : r.reply === 0 ? 'same day' : plural(r.reply, 'day'), 'typical time to reply')))));
  }

  // ---------------------------------------------------------------- asking about one case

  async function consult(patch, call) {
    const caseId = detail.summary.id;
    insight = { caseId, question: '', ...(insight && insight.caseId === caseId ? insight : {}), error: null, ...patch };
    const mine = insight;
    render();
    try {
      Object.assign(mine, await call());
    } catch (e) {
      mine.error = e.message;
    }
    mine.busy = null;
    if (insight === mine && detail && detail.summary.id === caseId && visible()) {
      render();
      $('insight-result')?.focus({ preventScroll: true });
    }
  }
  const askCase = (question) => consult({ question, busy: 'ask', answer: null }, async () => ({ answer: await send('POST', `/counterpart/cases/${detail.summary.id}/ask`, { question }) }));
  const checkCase = () => consult({ busy: 'check', check: null }, async () => ({ check: await api(`/counterpart/cases/${detail.summary.id}/check`, { method: 'POST' }) }));

  /** Words from the record with who said them and when; opens the document. */
  function passage(p) {
    const who = p.path ? (p.mine ? 'You' : detail.summary.organisation) : 'Your note';
    return h('div', { class: 'passage' },
      p.path ? h('button', { type: 'button', class: 'quote', title: 'Open the document', onclick: () => goCase(detail.summary.id, { doc: p.path }) }, h('span', { text: p.quote }))
        : h('blockquote', { class: 'quote-text' }, h('span', { text: p.quote })),
      h('p', { class: 'small muted', text: `${who}, ${day(p.date)}` }));
  }

  function answerView(a) {
    return h('div', { class: 'insight-block' }, h('h3', { text: a.question }),
      a.points.length ? h('ol', { class: 'points' }, a.points.map((p) => h('li', {}, h('p', { text: p.statement }), passage(p.source))))
        : h('p', { text: 'The record does not answer this. Nothing in the letters or notes could be shown as proof.' }),
      a.leftOut ? h('p', { class: 'small muted', text: `${plural(a.leftOut, 'letter')} did not fit into the question and ${a.leftOut === 1 ? 'was' : 'were'} not read.` }) : null);
  }

  function checkView(c) {
    const open = c.questions.filter((q) => !q.answer);
    const answered = c.questions.filter((q) => q.answer);
    return h('div', { class: 'insight-block' },
      h('h3', { text: open.length ? `${plural(open.length, 'question')} without an answer` : c.questions.length ? 'All your questions were answered' : 'You asked no questions in your letters' }),
      open.length ? h('ul', { class: 'points' }, open.map((q) => h('li', {}, passage(q.question),
        q.unsure ? h('p', { class: 'small', text: 'There may be an answer, but the passage could not be shown. Please check.' }) : null))) : null,
      answered.length ? h('details', {}, h('summary', { text: plural(answered.length, 'answered question') }), h('ul', { class: 'points' }, answered.map((q) => h('li', {}, passage(q.question), passage(q.answer))))) : null,
      h('h3', { text: c.changes.length ? 'This does not fit together' : 'No contradictions found in what they wrote' }),
      c.changes.map((x) => h('div', { class: 'change' }, h('p', { class: 'change-topic', text: x.topic }), h('div', { class: 'change-sides' }, passage(x.earlier), passage(x.later)))),
      h('p', { class: 'small muted', text: 'Found by the AI model, so it can miss things. The quotes are checked against the documents.' }));
  }

  function insightPanel() {
    const own = insight && insight.caseId === detail.summary.id ? insight : null;
    const busy = Boolean(own && own.busy);
    const input = h('input', { type: 'text', id: 'case-question', maxlength: '500', placeholder: 'What did they say about…?', value: own ? own.question : '', autocomplete: 'off' });
    return h('section', { class: 'insight', 'aria-label': 'Ask about this case' },
      h('form', { onsubmit: (e) => { e.preventDefault(); if (input.value.trim() && !busy) askCase(input.value.trim()); } },
        h('label', { for: 'case-question', text: 'Ask about this case' }),
        h('div', { class: 'insight-row' }, input,
          h('button', { type: 'submit', class: 'btn', disabled: busy }, icon('message'), 'Ask'),
          h('button', { type: 'button', class: 'btn', disabled: busy, onclick: checkCase, title: 'Looks for questions they never answered and for statements that contradict each other' }, icon('search'), 'Find gaps'))),
      own ? null : h('div', { class: 'ideas' }, IDEAS.map((q) => h('button', { type: 'button', class: 'idea', onclick: () => askCase(q) }, q))),
      own ? h('div', { id: 'insight-result', tabindex: '-1', 'aria-live': 'polite' },
        busy ? h('p', { class: 'muted insight-busy' }, icon('loader', 'icon-sm'), own.busy === 'ask' ? 'Reading the record…' : 'Comparing the letters. This can take a minute…') : null,
        own.error ? h('p', { class: 'field-error', role: 'alert', text: own.error }) : null,
        own.answer ? answerView(own.answer) : null, own.check ? checkView(own.check) : null) : null);
  }

  /** One sentence that says where things stand, and the one thing to do about it. */
  function verdict(groups) {
    const lateThem = groups.them.filter(isLate);
    const lateMe = groups.me.filter(isLate);
    const next = [...groups.me, ...groups.them].filter((o) => !isLate(o)).sort((a, b) => a.due.localeCompare(b.due))[0];
    let title; let text; let action = null; let tone = 'calm';
    if (lateMe.length) {
      const o = lateMe[0];
      tone = 'late';
      title = lateMe.length === 1 ? 'One thing is overdue on your side.' : `${lateMe.length} things are overdue on your side.`;
      text = `${o.organisation || 'Someone'} has been waiting ${plural(-daysUntil(o.due), 'day')} for: ${o.action}.`;
      action = button('Open the case', 'briefcase', () => goCase(o.caseId), 'btn-primary btn-lg');
    } else if (lateThem.length) {
      const o = lateThem[0];
      const names = new Set(lateThem.map((x) => x.organisation));
      title = names.size === 1 ? `${o.organisation || 'Someone'} missed ${lateThem.length === 1 ? 'a date' : `${lateThem.length} dates`}.` : `${names.size} organisations missed their dates.`;
      text = `Longest wait: ${plural(-daysUntil(o.due), 'day')} for “${o.action}”.`;
      action = button('Write a reminder', 'send', () => goCase(o.caseId, { act: 'letter' }), 'btn-primary btn-lg');
      tone = 'late';
    } else if (next) {
      title = 'Everything is on time.';
      text = `Next: ${sideText(next)}, ${next.action}, ${dueText(next)}.`;
    } else {
      title = status.running ? 'Reading your mail.' : groups.review.length ? 'Your mail is sorted.' : 'Nothing is waiting.';
      text = groups.review.length ? 'Check what was found, then this page shows what is due and who is late.' : 'As soon as a letter names a date, it shows up here.';
    }
    const review = groups.review.length ? button(`Check ${plural(groups.review.length, 'suggestion')}`, 'sparkle', () => { skipped = new Set(); go({ act: 'review' }); }, `btn-lg${action ? '' : ' btn-primary'}`) : null;
    return h('section', { class: 'verdict', 'data-tone': tone, 'aria-labelledby': 'verdict' },
      h('div', {}, h('h2', { id: 'verdict', text: title }), h('p', { text })),
      h('div', { class: 'verdict-actions' }, action, review));
  }

  /** Both sides on one time axis: theirs above the line, yours below. The lists underneath say the same in words. */
  function axis(groups) {
    const all = [...groups.them, ...groups.me];
    if (all.length < 2) return null;
    const { now, points } = placeOnAxis(all);
    const sides = ['THEM', 'ME'].map((side) => points.filter((p) => p.o.side === side));
    const point = ({ o, x, lane, flip }) => h('button', {
      type: 'button', tabindex: '-1', class: `point${flip ? ' flip' : ''}`, 'data-side': o.side, 'data-late': String(isLate(o)),
      style: `left:${x.toFixed(2)}%;--lane:${Math.max(lane, 0)}`, title: `${sideText(o)}: ${o.action}, ${day(o.due)}`, onclick: () => goCase(o.caseId),
    }, lane < 0 ? null : h('span', {}, h('b', { text: o.organisation || 'No case' }), h('i', { text: o.action })));
    return h('div', { class: 'axis', 'aria-hidden': 'true' },
      h('span', { class: 'axis-side', text: 'They owe you' }),
      h('div', { class: 'axis-half them' }, sides[0].map(point)),
      h('div', { class: 'axis-line' }, h('span', { class: 'axis-past', style: `width:${now.toFixed(2)}%` }), h('span', { class: 'axis-now', style: `left:${now.toFixed(2)}%` }, h('em', { text: 'Today' }))),
      h('div', { class: 'axis-half me' }, sides[1].map(point)),
      h('span', { class: 'axis-side', text: 'You owe them' }));
  }

  function column(id, title, items, empty, side) {
    const sums = openAmounts(items);
    return h('section', { class: 'ledger-side', 'aria-labelledby': id, 'data-side': side },
      h('header', {},
        h('h2', { id }, title, ' ', h('span', { class: 'count', text: String(items.length) })),
        sums.length ? h('p', { class: 'ledger-sum' }, sums.map((s) => h('span', { text: money(s.amount, s.currency) }))) : null),
      items.length ? h('ul', {}, items.map(ledgerRow)) : h('p', { class: 'muted ledger-empty', text: empty }));
  }

  function home() {
    if (!status.enabled || status.missing) return setup();
    if (!overview.cases.length && !overview.unsorted.length) {
      return [runLine(), h('div', { class: 'state' }, h('div', { class: 'state-icon' }, icon('briefcase', 'icon-lg')),
        h('h2', { text: status.running ? 'Reading your mail' : 'No mail yet' }),
        h('p', { text: status.running ? 'The first cases appear in a moment.' : inbox.uploads ? 'Drop letters, photos or saved mails on this page, or save them in the watched folder.' : 'Save letters, mails (.eml, .msg) or call notes in the watched folder. They are sorted after the next scan.' }))];
    }
    const groups = groupObligations(overview.obligations);
    const wanted = filter.trim().toLowerCase();
    const fits = (c) => !wanted || `${c.organisation} ${c.title}`.toLowerCase().includes(wanted);
    const openCases = overview.cases.filter((c) => !c.closed);
    const closed = overview.cases.filter((c) => c.closed);
    const list = h('ul', { class: 'case-list' });
    const fill = () => mount(list, openCases.filter(fits).map(caseRow), openCases.some(fits) ? null : h('li', { class: 'muted', text: wanted ? 'No case matches.' : 'No open cases.' }));
    fill();
    return [
      runLine(), verdict(groups), axis(groups), worthALook(),
      h('div', { class: 'ledger' },
        column('l-them', 'They owe you', groups.them, 'Nobody has a date to keep.', 'THEM'),
        column('l-me', 'You owe them', groups.me, 'You have no open deadlines.', 'ME')),
      h('section', { 'aria-labelledby': 'l-cases' },
        h('div', { class: 'case-heading' }, h('h2', { id: 'l-cases', text: 'Cases' }),
          h('div', { class: 'case-heading-tools' }, button('Contracts', 'calendar', () => go({ act: 'contracts' }), 'btn-ghost'), button('Who keeps their word?', 'layers', () => go({ act: 'orgs' }), 'btn-ghost'),
          openCases.length > 5 ? h('input', { type: 'search', placeholder: 'Find a case', 'aria-label': 'Find a case', value: filter, oninput: (e) => { filter = e.target.value; const wantedNow = filter.trim().toLowerCase(); mount(list, openCases.filter((c) => `${c.organisation} ${c.title}`.toLowerCase().includes(wantedNow)).map(caseRow)); if (!list.children.length) list.append(h('li', { class: 'muted', text: 'No case matches.' })); } }) : null)),
        list,
        closed.length ? h('details', {}, h('summary', { text: plural(closed.length, 'closed case') }), h('ul', { class: 'case-list' }, closed.map(caseRow))) : null,
        overview.unsorted.length ? h('details', {}, h('summary', { text: `${plural(overview.unsorted.length, 'document')} without a case` }),
          h('ol', { class: 'timeline plain' }, overview.unsorted.map((d) => entry(d, [])))) : null),
    ];
  }

  function caseRow(c) {
    const own = overview.obligations.filter((o) => o.caseId === c.id);
    const late = own.filter(isLate);
    const next = own.filter((o) => o.status === 'CONFIRMED' && !isLate(o)).sort((a, b) => a.due.localeCompare(b.due))[0];
    const suggestions = own.filter((o) => o.status === 'SUGGESTED').length;
    const [tone, text] = c.closed ? ['none', 'Closed'] : late.length ? ['late', `${late.length} overdue`]
      : next ? ['open', `Due ${dueText(next)}`] : suggestions ? ['check', `${suggestions} to check`] : ['none', 'Nothing due'];
    return h('li', {}, h('button', { type: 'button', class: 'case-row', onclick: () => goCase(c.id) },
      h('span', { class: 'monogram', 'aria-hidden': 'true', text: monogram(c.organisation) }),
      h('span', { class: 'case-row-body' },
        h('span', { class: 'case-row-org', text: c.organisation }),
        h('span', { class: 'case-row-title', text: c.title }),
        h('span', { class: 'small muted', text: `${plural(c.documents, 'document')} · ${day(c.lastDate)}` })),
      h('span', { class: 'case-state', 'data-tone': tone, text })));
  }
  function monogram(name) {
    const words = name.split(/[\s-]+/).filter((w) => /^\p{L}/u.test(w));
    return (words.length > 1 ? words[0][0] + words[1][0] : name.slice(0, 2)).toUpperCase();
  }

  // ---------------------------------------------------------------- checking suggestions one by one

  const waiting = () => overview.obligations.filter((o) => o.status === 'SUGGESTED');
  const current = () => waiting().find((o) => !skipped.has(o.id)) || null;

  function review() {
    const o = current();
    if (!o) {
      const left = waiting().length;
      return h('div', { class: 'state' }, h('div', { class: 'state-icon' }, icon('check', 'icon-lg')),
        h('h2', { text: left ? 'That was the last one.' : 'All checked.' }),
        h('p', { text: left ? `You put off ${plural(left, 'suggestion')}. They are still waiting for you.` : 'Every deadline on the overview is now one you have confirmed.' }),
        h('div', { class: 'state-actions' }, h('button', { type: 'button', class: 'btn btn-primary', onclick: () => go({}) }, 'Back to the overview')));
    }
    const left = waiting().filter((x) => !skipped.has(x.id)).length;
    const doc = o.documentDate ? `from ${day(o.documentDate)}` : '';
    return h('section', { class: 'card review-card', 'aria-labelledby': 'review-title' },
      h('p', { class: 'small muted', role: 'status', text: `${plural(left, 'suggestion')} left` }),
      h('h2', { id: 'review-title', class: 'review-claim' },
        h('span', { class: 'duty-side', 'data-side': o.side, text: sideText(o) }), h('span', { text: o.action })),
      h('dl', { class: 'info' },
        h('dt', { text: 'By' }), h('dd', {}, due(o)),
        o.amount != null ? [h('dt', { text: 'Amount' }), h('dd', {}, amount(o))] : null,
        h('dt', { text: 'Case' }), h('dd', { text: o.caseId ? `${o.organisation}: ${o.caseTitle}` : 'No case' }),
        h('dt', { text: 'Found in' }), h('dd', { text: `${fileName(o.path)} ${doc}` })),
      h('blockquote', { class: 'quote-text' }, h('span', { text: o.quote })),
      h('div', { class: 'review-actions' },
        h('button', { type: 'button', class: 'btn btn-primary', 'data-key': 'c', onclick: () => decide(o, { status: 'CONFIRMED' }, 'Confirmed') }, icon('check'), 'Correct', h('kbd', { text: 'C' })),
        daysUntil(o.due) < 0 ? h('button', { type: 'button', class: 'btn', 'data-key': 'd', onclick: () => markDone(o, o.due) }, 'Already done', h('kbd', { text: 'D' })) : null,
        h('button', { type: 'button', class: 'btn', 'data-key': 'e', onclick: () => editDuty(o) }, icon('pencil'), 'Change', h('kbd', { text: 'E' })),
        h('button', { type: 'button', class: 'btn', 'data-key': 'o', onclick: () => decide(o, { side: o.side === 'ME' ? 'THEM' : 'ME', status: 'CONFIRMED' }, 'Confirmed for the other side') }, o.side === 'ME' ? 'Correct, but they must' : 'Correct, but I must', h('kbd', { text: 'O' })),
        h('button', { type: 'button', class: 'btn', 'data-key': 'x', onclick: () => decide(o, { status: 'DISMISSED' }, 'Ignored') }, icon('x'), 'Ignore', h('kbd', { text: 'X' })),
        h('button', { type: 'button', class: 'btn btn-ghost', 'data-key': 's', onclick: () => { skipped.add(o.id); load(); } }, 'Later', h('kbd', { text: 'S' }))));
  }

  document.addEventListener('keydown', (e) => {
    if (!visible() || state.act !== 'review' || e.ctrlKey || e.metaKey || e.altKey || e.repeat) return;
    if (document.querySelector('dialog[open]') || ['INPUT', 'TEXTAREA', 'SELECT'].includes(e.target.tagName)) return;
    const key = e.key.toLowerCase();
    if (/^[cdeoxs]$/.test(key)) body().querySelector(`[data-key="${key}"]`)?.click();
  });

  // ---------------------------------------------------------------- one case

  function entry(d, duties) {
    const correct = (e) => {
      const value = e.target.value;
      e.target.value = '';
      if (value === 'author') change(() => send('PUT', `/counterpart/documents/author?path=${enc(d.path)}`, { writtenByMe: !d.writtenByMe }), 'Corrected');
      else if (value) move(d, value);
    };
    const others = overview.cases.filter((c) => c.id !== d.caseId);
    return h('li', { class: 'entry', 'data-mine': String(d.writtenByMe), 'aria-current': state.doc === d.path ? 'true' : null },
      h('div', { class: 'entry-card' },
        h('p', { class: 'entry-when' }, h('strong', { text: d.writtenByMe ? 'You' : (detail && detail.summary.organisation) || 'They' }),
          d.date ? h('time', { datetime: d.date, text: day(d.date) }) : 'No date'),
        h('p', { class: 'entry-matter', text: d.matter || fileName(d.path) }),
        duties.length ? h('ul', { class: 'entry-duties' }, duties.map(duty)) : null,
        h('div', { class: 'entry-actions' },
          d.available ? button(fileName(d.path), fileIcon(d.path), () => goCase(d.caseId, { doc: d.path }), 'btn-ghost')
            : h('span', { class: 'small muted', text: `${fileName(d.path)} (file no longer there)` }),
          h('select', { class: 'select select-sm', 'aria-label': `Correct ${fileName(d.path)}`, onchange: correct },
            h('option', { value: '' }, 'Correct…'),
            h('option', { value: 'author' }, d.writtenByMe ? 'They wrote this, not me' : 'I wrote this'),
            h('option', { value: 'new' }, 'Move to a new case'),
            d.caseId ? h('option', { value: 'none' }, 'Belongs to no case') : null,
            others.length ? h('optgroup', { label: 'Move to' }, others.map((c) => h('option', { value: String(c.id) }, `${c.organisation}: ${c.title}`))) : null))));
  }

  function noteEntry(note) {
    const [name, label] = NOTE_KINDS[note.kind];
    return h('li', { class: 'entry', 'data-mine': 'true', 'data-note': 'true' }, h('div', { class: 'entry-card' },
      h('p', { class: 'entry-when' }, h('strong', {}, icon(name, 'icon-sm'), label), h('time', { datetime: note.date, text: day(note.date) })),
      note.kind === 'LETTER' ? h('details', {}, h('summary', { text: 'Read the letter' }), h('p', { class: 'note-text', text: note.text })) : h('p', { class: 'note-text', text: note.text }),
      h('div', { class: 'entry-actions' }, button('Delete', null, () => removeNote(note), 'btn-ghost'))));
  }

  /** Documents and notes in one order; what has no date comes last. */
  function chronology() {
    return [...detail.documents.map((d) => ({ date: d.date, document: d })), ...detail.notes.map((n) => ({ date: n.date, note: n }))]
      .sort((a, b) => (a.date || '9999').localeCompare(b.date || '9999'));
  }

  function caseHead() {
    const c = detail.summary;
    const references = [...new Set(detail.documents.flatMap((d) => d.references))];
    const { total, kept } = keptDates(detail.obligations);
    const remindable = detail.obligations.some((o) => o.side === 'THEM' && o.status === 'CONFIRMED');
    const more = (e) => {
      const value = e.target.value;
      e.target.value = '';
      ({ rename: () => renameCase(c), merge: () => mergeCase(c), request: () => goCase(c.id, { act: 'request' }), close: () => change(() => updateCase(c, { closed: !c.closed }), c.closed ? 'Case reopened' : 'Case closed', () => updateCase(c, {})) })[value]?.();
    };
    return h('header', { class: 'case-head' },
      h('div', { class: 'case-head-title' }, h('span', { class: 'monogram large', 'aria-hidden': 'true', text: monogram(c.organisation) }),
        h('div', {}, h('p', { class: 'case-row-org', text: c.organisation }),
          h('h2', {}, c.title, c.closed ? h('span', { class: 'badge', text: 'Closed' }) : null),
          h('p', { class: 'small muted', text: [references.length ? `Reference ${references.join(', ')}` : null, detail.contact].filter(Boolean).join(' · ') }))),
      total ? h('p', { class: 'kept', 'data-tone': kept === total ? 'ok' : 'late' }, h('strong', { text: `${kept} of ${total}` }), total === 1 ? 'date kept by them' : 'dates kept by them') : null,
      h('div', { class: 'case-actions' },
        button('Write a reminder', 'send', () => goCase(c.id, { act: 'letter' }), remindable ? 'btn-primary' : '', { disabled: !remindable, title: remindable ? null : 'Needs a confirmed deadline on their side' }),
        button('Log a call or note', 'phone', () => addNote(c)),
        button('Add a deadline', 'plus', () => addDuty(c)),
        button('Print the record', 'printer', () => goCase(c.id, { act: 'record' })),
        h('a', { class: 'btn btn-sm', href: `/counterpart/cases/${c.id}/bundle.zip`, download: `${c.organisation} ${c.title}.zip`, title: 'All originals in order, with an index and checksums' }, icon('briefcase', 'icon-sm'), 'Download all'),
        h('select', { class: 'select select-sm', 'aria-label': 'More for this case', onchange: more }, h('option', { value: '' }, 'More…'),
          h('option', { value: 'rename' }, 'Rename'), h('option', { value: 'request' }, 'Ask what they have stored about you'), overview.cases.length > 1 ? h('option', { value: 'merge' }, 'Join with another case') : null,
          h('option', { value: 'close' }, c.closed ? 'Reopen the case' : 'Close the case'))));
  }

  function casePage() {
    const duties = detail.obligations.filter((o) => o.status !== 'DISMISSED');
    const own = duties.filter((o) => !o.path);
    return [
      caseHead(), insightPanel(),
      own.length ? h('section', { class: 'own-duties', 'aria-label': 'Deadlines you added' }, h('h3', { text: 'Deadlines you added' }), h('ul', { class: 'entry-duties' }, own.map(duty))) : null,
      h('ol', { class: 'timeline' }, chronology().map((x) => (x.note ? noteEntry(x.note) : entry(x.document, duties.filter((o) => o.path === x.document.path))))),
    ];
  }

  function sourcePane() {
    if (!source) return null;
    const original = `/files/original?path=${enc(source.path)}`;
    const name = fileName(source.path);
    const ext = name.split('.').pop().toLowerCase();
    const duty = state.act === 'review' ? (current() || {}).id : state.duty;
    return h('aside', { class: 'card source-pane', 'aria-label': `Document ${name}` },
      h('div', { class: 'source-head' },
        h('h3', { text: name }),
        h('a', { class: 'btn btn-sm', href: original, target: '_blank', rel: 'noopener' }, icon('external', 'icon-sm'), 'Original'),
        state.act && state.act !== 'contracts' ? null : h('button', { type: 'button', class: 'icon-btn', 'aria-label': 'Close document', onclick: () => navigate({ doc: '', duty: null }) }, icon('x'))),
      source.error ? h('p', { class: 'field-error', role: 'alert', text: source.error.message })
        : h('div', { class: 'paper', tabindex: '0', role: 'region', 'aria-label': 'Text of the document' },
          highlightParts(source.text, source.highlights).map((p) => (p.id ? h('mark', { 'data-active': String(p.id === duty), text: p.text }) : p.text))),
      !source.error && IMAGE_EXT.includes(ext) ? h('img', { class: 'source-image', src: original, alt: `Original of ${name}`, loading: 'lazy' }) : null);
  }

  // ---------------------------------------------------------------- the reminder

  function letterPage() {
    const c = detail.summary;
    const open = detail.obligations.filter((o) => o.side === 'THEM' && o.status === 'CONFIRMED').sort((a, b) => a.due.localeCompare(b.due));
    if (!open.length) {
      return h('div', { class: 'state' }, h('h2', { text: 'Nothing to remind them of' }), h('p', { text: 'A reminder needs a confirmed deadline on their side.' }),
        h('div', { class: 'state-actions' }, button('Back to the case', null, () => goCase(c.id))));
    }
    if (!letter || letter.caseId !== c.id) {
      const late = open.filter(isLate);
      letter = { caseId: c.id, chosen: new Set((late.length ? late : open).map((o) => o.id)), tone: 'firm', due: inDays(14), edited: false,
        language: guessLanguage(open.map((o) => o.quote || o.action).join(' ')) };
    }
    const text = h('textarea', { id: 'letter-text', class: 'paper letter-text', rows: 22, spellcheck: 'false', oninput: () => { letter.edited = true; } });
    const subject = h('input', { type: 'text', id: 'letter-subject', oninput: () => { letter.edited = true; } });
    const write = () => {
      const draft = composeLetter({ ...letter, me: status.me, organisation: c.organisation, title: c.title,
        references: [...new Set(detail.documents.flatMap((d) => d.references))],
        items: open.filter((o) => letter.chosen.has(o.id)).map((o) => ({ ...o, due: o.firstDue || o.due, days: -daysUntil(o.firstDue || o.due),
          byMe: detail.documents.find((d) => d.path === o.path)?.writtenByMe })) });
      subject.value = draft.subject;
      text.value = draft.body;
      letter.edited = false;
    };
    const set = (patch, undo) => {
      if (letter.edited && !window.confirm('Write the letter again? Your own changes to the text will be lost.')) { undo(); return; }
      Object.assign(letter, patch);
      write();
    };
    const radio = (name, options) => h('div', { class: 'segmented', role: 'radiogroup', 'aria-label': name }, options.map(([value, label]) => [
      h('input', { type: 'radio', name, id: `${name}-${value}`, value, checked: letter[name] === value, onchange: () => set({ [name]: value }, () => { $(`${name}-${letter[name]}`).checked = true; }) }),
      h('label', { for: `${name}-${value}`, text: label })]));
    const sent = async () => {
      const wanted = open.filter((o) => letter.chosen.has(o.id));
      const ok = await change(async () => {
        await send('POST', `/counterpart/cases/${c.id}/notes`, { kind: 'LETTER', date: isoDay(today()), text: `${subject.value}\n\n${text.value}` });
        for (const o of wanted) await save(o, { due: letter.due, firstDue: o.firstDue || (isLate(o) ? o.due : null) });
      }, `Recorded. You will see it here if nothing happens by ${day(letter.due)}.`);
      if (ok) { letter = null; goCase(c.id); }
    };
    write();
    return h('div', { class: 'letter' },
      h('section', { class: 'letter-settings', 'aria-label': 'Settings' },
        h('h2', { text: `Reminder to ${c.organisation}` }),
        h('p', { class: 'muted small', text: 'Written from your record: their words, their dates, no invented facts.' }),
        h('fieldset', {}, h('legend', { text: 'What are you waiting for?' }), open.map((o) => h('label', { class: 'ask-check' },
          h('input', { type: 'checkbox', checked: letter.chosen.has(o.id), onchange: (e) => {
            const chosen = new Set(letter.chosen);
            if (e.target.checked) chosen.add(o.id); else chosen.delete(o.id);
            if (!chosen.size) { e.target.checked = true; toast('A reminder needs at least one point', true); return; }
            set({ chosen }, () => { e.target.checked = !e.target.checked; });
          } }), h('span', {}, o.action, h('small', { class: isLate(o) ? 'late' : 'muted', text: ` ${day(o.due)}, ${dueText(o)}` }))))),
        h('div', { class: 'field' }, h('span', { class: 'label', text: 'Tone' }), radio('tone', [['friendly', 'Friendly'], ['firm', 'Firm'], ['final', 'Final']])),
        h('div', { class: 'field' }, h('span', { class: 'label', text: 'Language' }), radio('language', [['en', 'English'], ['de', 'Deutsch']])),
        h('div', { class: 'field' }, h('label', { for: 'letter-due', text: 'New deadline' }),
          h('input', { type: 'date', id: 'letter-due', value: letter.due, min: isoDay(today()), onchange: (e) => { if (e.target.value) set({ due: e.target.value }, () => { e.target.value = letter.due; }); } }))),
      letterSheet(subject, text, sent, '“I have sent it” keeps the letter in the record and moves the deadline to the new date. Quanta itself sends nothing.'));
  }

  function letterSheet(subject, text, sent, note, contact = detail && detail.contact) {
    return h('section', { class: 'letter-sheet', 'aria-label': 'Letter' },
      h('div', { class: 'field' }, h('label', { for: 'letter-subject', text: 'Subject' }), subject),
      h('div', { class: 'field' }, h('label', { for: 'letter-text', text: 'Letter' }), text),
      h('div', { class: 'letter-actions' },
        h('button', { type: 'button', class: 'btn btn-primary', onclick: () => { window.location.href = `mailto:${enc(contact || '')}?subject=${enc(subject.value)}&body=${enc(text.value.replace(/\n/g, '\r\n'))}`; } }, icon('mail'), 'Open in your mail program'),
        h('button', { type: 'button', class: 'btn', onclick: () => copy(`${subject.value}\n\n${text.value}`, 'Letter copied') }, icon('copy'), 'Copy'),
        h('button', { type: 'button', class: 'btn', onclick: sent }, icon('check'), 'I have sent it')),
      h('p', { class: 'small muted', text: note }));
  }

  // ---------------------------------------------------------------- what do they have on you

  function requestPage() {
    const c = detail.summary;
    const references = [...new Set(detail.documents.flatMap((d) => d.references))];
    const month = () => { const d = today(); const wanted = d.getMonth() + 1; d.setMonth(wanted); if (d.getMonth() !== wanted % 12) d.setDate(0); return isoDay(d); };
    const settings = { language: guessLanguage(detail.documents.map((d) => d.matter || '').join(' ')), due: month() };
    const subject = h('input', { type: 'text', id: 'letter-subject' });
    const text = h('textarea', { id: 'letter-text', class: 'paper letter-text', rows: 22, spellcheck: 'false' });
    let written = '';
    const write = (patch = {}) => {
      if (text.value !== written && !window.confirm('Write the letter again? Your own changes to the text will be lost.')) return false;
      Object.assign(settings, patch);
      const draft = composeDataRequest({ ...settings, me: status.me, references });
      subject.value = draft.subject;
      text.value = draft.body;
      written = text.value;
      return true;
    };
    write();
    const sent = async () => {
      const ok = await change(async () => {
        await send('POST', `/counterpart/cases/${c.id}/notes`, { kind: 'LETTER', date: isoDay(today()), text: `${subject.value}\n\n${text.value}` });
        await send('POST', `/counterpart/cases/${c.id}/obligations`, { side: 'THEM', status: 'CONFIRMED', due: settings.due,
          action: settings.language === 'de' ? 'Auskunft nach Art. 15 DSGVO erteilen' : 'answer the data access request (Article 15 GDPR)' });
      }, `Recorded. Their answer is due by ${day(settings.due)}.`);
      if (ok) goCase(c.id);
    };
    return h('div', { class: 'letter' },
      h('section', { class: 'letter-settings', 'aria-label': 'Settings' },
        h('h2', { text: `What does ${c.organisation} have on you?` }),
        h('p', { class: 'muted small', text: 'In the EU and the EEA, an organisation has to tell you on request what it has stored about you. This is a template, not legal advice.' }),
        h('div', { class: 'field' }, h('span', { class: 'label', text: 'Language' }), h('div', { class: 'segmented', role: 'radiogroup', 'aria-label': 'Language' }, [['en', 'English'], ['de', 'Deutsch']].map(([value, label]) => [
          h('input', { type: 'radio', name: 'language', id: `language-${value}`, value, checked: settings.language === value, onchange: () => { if (!write({ language: value })) $(`language-${settings.language}`).checked = true; } }),
          h('label', { for: `language-${value}`, text: label })]))),
        h('div', { class: 'field' }, h('label', { for: 'letter-due', text: 'Answer expected by' }),
          h('input', { type: 'date', id: 'letter-due', value: settings.due, min: isoDay(today()), onchange: (e) => { if (!e.target.value || !write({ due: e.target.value })) e.target.value = settings.due; } }))),
      letterSheet(subject, text, sent, '“I have sent it” keeps the letter in the record and adds the deadline. Quanta itself sends nothing.'));
  }

  // ---------------------------------------------------------------- the printable record

  function recordPage() {
    const c = detail.summary;
    const events = chronology();
    const duties = detail.obligations.filter((o) => ['CONFIRMED', 'DONE'].includes(o.status));
    const references = [...new Set(detail.documents.flatMap((d) => d.references))];
    const who = (mine) => (mine ? status.me || 'You' : c.organisation);
    const state_ = (o) => (o.status === 'DONE' ? `Done${o.doneOn ? ` ${longDate(o.doneOn, 'en')}` : ''}` : isLate(o) ? `Open, ${plural(-daysUntil(o.due), 'day')} late` : 'Open');
    return h('div', {},
      h('div', { class: 'record-bar' }, h('p', { class: 'muted small', text: 'Only confirmed deadlines are listed. Choose “Save as PDF” in the print dialog to send it.' }),
        h('button', { type: 'button', class: 'btn btn-primary', onclick: () => window.print() }, icon('printer'), 'Print or save as PDF')),
      h('article', { class: 'record' },
        h('header', {}, h('p', { class: 'record-kind', text: 'Record of correspondence' }), h('h2', { text: c.title }),
          h('dl', {}, h('dt', { text: 'Between' }), h('dd', { text: `${status.me || 'You'} and ${c.organisation}` }),
            references.length ? [h('dt', { text: 'Reference' }), h('dd', { text: references.join(', ') })] : null,
            h('dt', { text: 'As of' }), h('dd', { text: longDate(isoDay(today()), 'en') }))),
        duties.length ? h('section', {}, h('h3', { text: 'Dates and deadlines' }), h('div', { class: 'record-table' }, h('table', {},
          h('thead', {}, h('tr', {}, ['Who', 'What', 'Due', 'Status'].map((t) => h('th', { scope: 'col', text: t })))),
          h('tbody', {}, duties.map((o) => h('tr', {}, h('td', { text: who(o.side === 'ME') }), h('td', { text: o.action + (o.amount != null ? ` (${money(o.amount, o.currency)})` : '') }),
            h('td', { text: longDate(o.due, 'en') + (o.calculated ? ' (calculated)' : '') + (o.firstDue ? `, first due ${longDate(o.firstDue, 'en')}` : '') }), h('td', { class: isLate(o) ? 'late' : null, text: state_(o) }))))))) : null,
        h('section', {}, h('h3', { text: 'What happened' }), h('ol', { class: 'record-events' }, events.map(({ date, document: d, note }) => h('li', {},
          h('p', { class: 'record-when', text: `${date ? longDate(date, 'en') : 'No date'} · ${note ? NOTE_KINDS[note.kind][1] : who(d.writtenByMe)}` }),
          h('p', { class: note ? 'note-text' : null, text: note ? note.text : d.matter || fileName(d.path) }),
          note ? null : duties.filter((o) => o.path === d.path).map((o) => h('blockquote', { text: o.quote })),
          note ? null : h('p', { class: 'record-file', text: fileName(d.path) })))))));
  }

  // ---------------------------------------------------------------- render

  function render() {
    if (!visible()) return;
    $('cases-header').hidden = Boolean(state.caseId || state.act || state.doc);
    if (error) {
      mount(body(), h('div', { class: 'state', role: 'alert' },
        h('div', { class: 'state-icon err' }, icon('alert', 'icon-lg')),
        h('h2', { text: error.status === 404 ? 'This case no longer exists' : 'Could not load your cases' }),
        h('p', { text: error.message }),
        h('div', { class: 'state-actions' }, error.status === 404
          ? h('button', { class: 'btn btn-primary', type: 'button', onclick: () => go({}) }, 'All cases')
          : h('button', { class: 'btn btn-primary', type: 'button', onclick: load }, icon('refresh'), 'Try again'))));
      return;
    }
    if (!status || !overview || !history || !inbox || !contracts || (state.caseId && !detail)) {
      mount(body(), h('div', { class: 'skeleton', 'aria-hidden': 'true' }, h('div', { class: 'skeleton-row' }), h('div', { class: 'skeleton-row' })));
      return;
    }
    const inCase = state.caseId && state.act;
    const cancelling = state.act === 'cancel';
    const back = state.caseId || state.act || state.doc
      ? h('button', { type: 'button', class: 'btn btn-ghost btn-sm case-back', onclick: () => (inCase ? goCase(state.caseId) : go(cancelling ? { act: 'contracts' } : {})) }, icon('arrow-left', 'icon-sm'), inCase ? 'Back to the case' : cancelling ? 'All contracts' : 'All cases') : null;
    if (cancelling) {
      mount(body(), back, radar.cancelPage(contracts, detail, status.me));
      return;
    }
    if (inCase) {
      mount(body(), back, state.act === 'letter' ? letterPage() : state.act === 'request' ? requestPage() : recordPage());
      return;
    }
    const pane = sourcePane();
    const main = state.act === 'review' ? review() : state.act === 'orgs' ? orgsPage() : state.act === 'contracts' ? radar.page(contracts) : state.caseId ? casePage() : state.doc ? null : home();
    mount(body(), back, h('div', { class: `case-layout${pane ? ' has-source' : ''}` }, h('div', { class: 'case-main' }, main), pane));
    if (pane && justOpened && state.act !== 'review' && window.matchMedia('(max-width: 959px)').matches) pane.scrollIntoView({ block: 'start' });
    justOpened = false;
    const active = body().querySelector('mark[data-active="true"]');
    if (active) {
      const box = active.closest('.paper');
      box.scrollTop += active.getBoundingClientRect().top - box.getBoundingClientRect().top - 80;
    }
  }

  return {
    show() {
      if (detail && detail.summary.id !== state.caseId) detail = null;
      if (source && source.path !== wantedDocument()) source = null;
      if (!state.caseId) detail = null;
      if (state.act !== 'letter') letter = null;
      render();
      load();
    },
    hide() { clearTimeout(timer); seq++; },
    /** Shows the number of overdue entries on the tab while another view is open. */
    async badge() {
      try {
        const s = await api('/counterpart/status');
        if (s.enabled && !s.missing && !visible()) { overview = await api('/counterpart/overview'); showBadge(); }
      } catch { /* the tab works without it */ }
    },
  };
}
