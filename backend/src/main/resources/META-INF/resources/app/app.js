// Quanta UI — a single dependency-free ES module. Renders from the backend's JSON API (same origin).
// All dynamic content is inserted as text nodes (never innerHTML), so document content cannot inject markup.

import { createCounterpart } from './counterpart.js';

const STATUSES = ['DONE', 'FAILED', 'CONFLICT', 'UNSUPPORTED', 'SKIPPED'];
const STATUS_INFO = {
  DONE: { label: 'Done', icon: 'check', text: 'Text extracted and searchable.' },
  FAILED: { label: 'Failed', icon: 'alert', text: 'Extraction failed. The error message says why; failed files are retried later.' },
  CONFLICT: { label: 'Conflict', icon: 'merge', text: 'The source changed after its .quanta.txt was edited by hand. Your edit is kept; review it.' },
  UNSUPPORTED: { label: 'Unsupported', icon: 'ban', text: 'File type Quanta cannot read (e.g. HEIC, archives, media).' },
  SKIPPED: { label: 'Skipped', icon: 'skip', text: 'Ignored on purpose, e.g. larger than the size limit.' },
};
const PROBLEM_FILTERS = [
  { value: 'FAILED,CONFLICT', label: 'Failed & conflicts' },
  { value: 'UNSUPPORTED', label: 'Unsupported' },
  { value: 'SKIPPED', label: 'Skipped' },
];
const WIDE = window.matchMedia('(min-width: 960px)');
const IMAGE_EXT = ['jpg', 'jpeg', 'png', 'gif', 'webp', 'bmp', 'tif', 'tiff', 'heic', 'svg'];
const SHEET_EXT = ['xls', 'xlsx', 'ods', 'csv'];
const TEXT_OPEN_LIMIT = 1500;
const DATE_RE = /^\d{4}-\d{2}-\d{2}$/;
const NO_FILTERS = Object.freeze({ ext: '', from: '', to: '', ftag: '' });

const state = {
  view: 'search', q: '', mode: 'all', tag: '', file: '',
  caseId: null, doc: '', duty: null, act: '', // Counterpart: open case, open document, highlighted obligation, activity
  filters: { ...NO_FILTERS }, filtersOpen: false,
  results: null, loading: false, error: null,
  chat: { messages: [], loading: false, error: null, draft: '' },
  selected: null,
  status: null, statusError: null,
  indexing: null, indexingError: null,
  tags: null, tagsError: null,
  problemFilter: 'FAILED,CONFLICT', problems: null, problemsError: null,
};
let detail = null; // { path, meta, metaError, ext (undefined = loading, null = none), extError, editing, draft, editError, textOpen }
let searchKey = null;
let searchSeq = 0;
let detailSeq = 0;

// ------------------------------------------------------------------ helpers

const $ = (id) => document.getElementById(id);
const SVG_NS = 'http://www.w3.org/2000/svg';

function h(tag, attrs, ...children) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v === false || v == null) continue;
    if (k === 'class') el.className = v;
    else if (k === 'text') el.textContent = v;
    else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else if (k === 'dataset') Object.assign(el.dataset, v);
    else el.setAttribute(k, v === true ? '' : v);
  }
  append(el, children);
  return el;
}
function append(el, children) {
  for (const c of children.flat(Infinity)) {
    if (c == null || c === false) continue;
    el.append(c instanceof Node ? c : document.createTextNode(String(c)));
  }
  return el;
}
function icon(name, cls = '') {
  const svg = document.createElementNS(SVG_NS, 'svg');
  svg.setAttribute('class', `icon ${cls}`.trim());
  svg.setAttribute('aria-hidden', 'true');
  const use = document.createElementNS(SVG_NS, 'use');
  use.setAttribute('href', `#i-${name}`);
  svg.append(use);
  return svg;
}
function mount(el, ...children) {
  el.replaceChildren();
  append(el, children);
}
const enc = encodeURIComponent;

function parseList(value) {
  return (value || '').split(',').map((s) => s.trim()).filter(Boolean);
}
function normalizeList(value) {
  const seen = new Map();
  for (const item of parseList(value)) if (!seen.has(item.toLowerCase())) seen.set(item.toLowerCase(), item);
  return [...seen.values()].join(', ');
}
// Summaries come from a small local LLM and often contain Markdown emphasis; show them as plain text.
function plainSummary(value) {
  return (value || '').replace(/\*\*(.+?)\*\*/g, '$1').replace(/__(.+?)__/g, '$1').replace(/^#{1,6}\s+/gm, '').trim();
}
function extOf(name) {
  const i = (name || '').lastIndexOf('.');
  return i < 0 ? '' : name.slice(i + 1).toLowerCase();
}
function fileIcon(name) {
  const ext = extOf(name);
  if (IMAGE_EXT.includes(ext)) return 'image';
  if (SHEET_EXT.includes(ext)) return 'sheet';
  if (['pdf', 'doc', 'docx', 'odt', 'rtf', 'txt', 'md'].includes(ext)) return 'file-text';
  return 'file';
}
function fileName(path) {
  const parts = (path || '').split(/[\\/]/);
  return parts[parts.length - 1] || path;
}
function shortFolder(path) {
  const parts = (path || '').split(/[\\/]/).filter(Boolean);
  parts.pop();
  if (parts.length <= 3) return parts.join('/');
  return '…/' + parts.slice(-3).join('/');
}
function toDate(value) {
  if (value == null || value === '') return null;
  if (typeof value === 'number') return new Date(value < 1e11 ? value * 1000 : value);
  const d = new Date(value);
  return Number.isNaN(d.getTime()) ? null : d;
}
const dateFmt = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium' });
const dateTimeFmt = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' });
const numberFmt = new Intl.NumberFormat();
function fmtDate(value, withTime = false) {
  const d = toDate(value);
  return d ? (withTime ? dateTimeFmt : dateFmt).format(d) : '—';
}
function plural(n, one, many = one + 's') {
  return `${numberFmt.format(n)} ${n === 1 ? one : many}`;
}

// ------------------------------------------------------------------ API

async function api(path, options = {}) {
  let res;
  try {
    res = await fetch(path, { cache: 'no-store', ...options });
  } catch {
    const err = new Error('Cannot reach the Quanta server. Is it still running?');
    err.network = true;
    throw err;
  }
  if (!res.ok) {
    let message = '';
    try { message = (await res.text()).trim(); } catch { /* ignore */ }
    if (message.startsWith('{')) {
      try { const j = JSON.parse(message); message = j.message || j.title || j.details || ''; } catch { /* keep */ }
    }
    if (message.startsWith('<')) message = '';
    const err = new Error(message || `Server answered ${res.status} ${res.statusText}`.trim());
    err.status = res.status;
    throw err;
  }
  if (res.status === 202 || res.status === 204) return null;
  const type = res.headers.get('content-type') || '';
  return type.includes('json') ? res.json() : res.text();
}

// ------------------------------------------------------------------ URL state

function readUrl() {
  const p = new URLSearchParams(location.search);
  const view = ['tags', 'pipeline', 'ask', 'cases'].includes(p.get('view')) ? p.get('view') : 'search';
  const id = (name) => (/^\d{1,15}$/.test(p.get(name) || '') ? Number(p.get(name)) : null);
  const date = (name) => (DATE_RE.test(p.get(name) || '') ? p.get(name) : '');
  return {
    view,
    q: (p.get('q') || '').trim(),
    mode: p.get('mode') === 'exact' ? 'exact' : 'all',
    tag: (p.get('tag') || '').trim(),
    file: p.get('file') || '',
    caseId: id('case'),
    doc: p.get('doc') || '',
    duty: /^-?\d{1,15}$/.test(p.get('duty') || '') ? Number(p.get('duty')) : null, // negative: a contract
    act: ['review', 'letter', 'record', 'orgs', 'request', 'contracts', 'cancel'].includes(p.get('act')) ? p.get('act') : '',
    filters: {
      ext: (p.get('ext') || '').trim().replace(/^\./, '').toLowerCase(),
      from: date('from'),
      to: date('to'),
      ftag: (p.get('ftag') || '').trim(),
    },
  };
}
function activeFilterCount() {
  return Object.values(state.filters).filter(Boolean).length;
}
/** Filters as API query parameters; dates are inclusive whole days in the browser's time zone. */
function filterQuery() {
  const f = state.filters;
  const p = new URLSearchParams();
  if (f.ext) p.set('extension', f.ext);
  if (f.from) p.set('modifiedAfter', String(new Date(`${f.from}T00:00:00`).getTime()));
  if (f.to) p.set('modifiedBefore', String(new Date(`${f.to}T23:59:59.999`).getTime()));
  if (f.ftag) p.set('tag', f.ftag);
  const qs = p.toString();
  return qs ? `&${qs}` : '';
}
function writeUrl(push) {
  const p = new URLSearchParams();
  if (state.view !== 'search') p.set('view', state.view);
  if (state.tag) p.set('tag', state.tag);
  else if (state.q) {
    p.set('q', state.q);
    if (state.mode === 'exact') p.set('mode', 'exact');
    const f = state.filters;
    if (f.ext) p.set('ext', f.ext);
    if (f.from) p.set('from', f.from);
    if (f.to) p.set('to', f.to);
    if (f.ftag) p.set('ftag', f.ftag);
  }
  if (state.file && state.view === 'search') p.set('file', state.file);
  if (state.view === 'cases') {
    if (state.caseId) p.set('case', state.caseId);
    if (state.doc) p.set('doc', state.doc);
    if (state.duty) p.set('duty', state.duty);
    if (state.act) p.set('act', state.act);
  }
  const qs = p.toString();
  const url = qs ? `?${qs}` : location.pathname;
  if (url === location.search || (!qs && !location.search)) return;
  history[push ? 'pushState' : 'replaceState'](null, '', url);
}
function navigate(patch, { push = true } = {}) {
  Object.assign(state, patch);
  writeUrl(push);
  render();
}

// ------------------------------------------------------------------ rendering: shell

function render() {
  for (const view of ['search', 'ask', 'cases', 'tags', 'pipeline']) $(`view-${view}`).hidden = state.view !== view;
  for (const tab of document.querySelectorAll('.tab')) {
    if (tab.dataset.view === state.view) tab.setAttribute('aria-current', 'page');
    else tab.removeAttribute('aria-current');
  }
  syncSearchForm();
  const titles = { search: state.tag ? `#${state.tag}` : state.q, ask: 'Ask', cases: 'Cases', tags: 'Tags', pipeline: 'Pipeline' };
  document.title = titles[state.view] ? `${titles[state.view]} · Quanta` : 'Quanta';

  if (state.view !== 'cases') counterpart.hide();
  if (state.view === 'search') {
    loadResults();
  } else {
    closeSheet(false);
    if (state.view === 'ask') renderChat();
    if (state.view === 'cases') counterpart.show();
    if (state.view === 'tags') loadTags();
    if (state.view === 'pipeline') { renderPipeline(); loadProblems(); }
  }
}

function syncSearchForm() {
  const input = $('q');
  if (document.activeElement !== input) input.value = state.tag ? '' : state.q;
  $(state.mode === 'exact' ? 'mode-exact' : 'mode-all').checked = true;
  updateClearButton();
}
function updateClearButton() {
  const has = $('q').value.length > 0;
  $('q-clear').hidden = !has;
  $('q').parentElement.classList.toggle('has-value', has);
}

// ------------------------------------------------------------------ search

function currentSearchKey() {
  if (state.tag) return `tag:${state.tag.toLowerCase()}`;
  if (state.q) return `${state.mode}:${state.q}${filterQuery()}`;
  return '';
}

async function loadResults(force = false) {
  const key = currentSearchKey();
  if (!force && key === searchKey) {
    renderResults();
    syncSelection();
    return;
  }
  searchKey = key;
  const seq = ++searchSeq;
  closeSheet(false); // a new search (e.g. a tag tapped in the mobile sheet) must show its results
  if (!key) {
    Object.assign(state, { results: null, error: null, loading: false });
    clearDetail();
    renderResults();
    if (state.file) selectFile(state.file);
    return;
  }
  Object.assign(state, { loading: true, error: null });
  renderResults();
  const url = state.tag ? `/searchByTag?tag=${enc(state.tag)}`
    : state.mode === 'exact' ? `/searchFullText?q=${enc(state.q)}${filterQuery()}`
      : `/searchFiles?prompt=${enc(state.q)}${filterQuery()}`;
  try {
    const data = await api(url);
    if (seq !== searchSeq) return;
    state.results = Array.isArray(data) ? data : [];
  } catch (e) {
    if (seq !== searchSeq) return;
    state.results = null;
    state.error = e;
    searchKey = null;
  }
  state.loading = false;
  renderResults();
  syncSelection(true);
}

function syncSelection(fresh = false) {
  const results = state.results || [];
  if (state.file) {
    if (!detail || detail.path !== state.file) selectFile(state.file);
    else markSelected();
    return;
  }
  if (fresh || !detail || !results.some((r) => r.path === detail.path)) {
    if (WIDE.matches && results.length) selectFile(results[0].path);
    else if (!results.length) clearDetail();
  } else {
    markSelected();
  }
}

// ------------------------------------------------------------------ search filters

const EXT_SUGGESTIONS = ['pdf', 'jpg', 'png', 'tif', 'docx', 'xlsx', 'txt', 'md', 'eml'];
const FILTER_LABELS = { ext: 'Type', from: 'From', to: 'To', ftag: 'Tag' };
let filterDraft = { ...NO_FILTERS };
let filterError = null;

function toggleFilters(open = !state.filtersOpen) {
  state.filtersOpen = open;
  if (open) {
    filterDraft = { ...state.filters };
    filterError = null;
    if (!state.tags) loadTagSuggestions();
  }
  renderResults();
  if (open) $('filter-ext')?.focus();
  else $('filter-toggle')?.focus();
}
async function loadTagSuggestions() {
  try {
    state.tags = await api('/tags');
    const list = $('tag-options');
    if (list) mount(list, state.tags.map((t) => h('option', { value: t.tag })));
  } catch { /* suggestions are optional */ }
}
function applyFilters(e) {
  e.preventDefault();
  const f = {
    ext: filterDraft.ext.trim().replace(/^\./, '').toLowerCase(),
    from: filterDraft.from, to: filterDraft.to, ftag: filterDraft.ftag.trim(),
  };
  if (f.from && f.to && f.from > f.to) {
    filterError = 'The start date is after the end date.';
    renderFilterPanel();
    $('filter-from')?.focus();
    return;
  }
  state.filtersOpen = false;
  navigate({ filters: f, file: '' });
}
function removeFilter(key) {
  navigate({ filters: { ...state.filters, [key]: '' }, file: '' });
}
function filterLabel(key, value) {
  if (key === 'from' || key === 'to') return `${FILTER_LABELS[key]} ${fmtDate(`${value}T12:00:00`)}`;
  if (key === 'ext') return `${FILTER_LABELS[key]} .${value}`;
  return `${FILTER_LABELS[key]} #${value}`;
}

function renderFilterPanel() {
  const box = $('filter-panel');
  if (!state.filtersOpen || !state.q || state.tag || state.view !== 'search') { mount(box); return; }
  const field = (id, label, input) => h('div', { class: 'field' }, h('label', { for: id, text: label }), input);
  const bind = (key) => (e) => { filterDraft[key] = e.target.value; };
  mount(box, h('form', { class: 'card filter-form', id: 'filter-form', onsubmit: applyFilters, 'aria-label': 'Search filters' },
    h('div', { class: 'filter-grid' },
      field('filter-ext', 'File type', h('input', { type: 'text', id: 'filter-ext', list: 'ext-options', value: filterDraft.ext, placeholder: 'e.g. pdf', autocomplete: 'off', oninput: bind('ext') })),
      field('filter-from', 'Modified from', h('input', { type: 'date', id: 'filter-from', value: filterDraft.from, oninput: bind('from'), 'aria-invalid': filterError ? 'true' : false, 'aria-describedby': filterError ? 'filter-error' : false })),
      field('filter-to', 'Modified until', h('input', { type: 'date', id: 'filter-to', value: filterDraft.to, oninput: bind('to') })),
      field('filter-tag', 'Tag', h('input', { type: 'text', id: 'filter-tag', list: 'tag-options', value: filterDraft.ftag, placeholder: 'e.g. finance', autocomplete: 'off', oninput: bind('ftag') }))),
    h('datalist', { id: 'ext-options' }, EXT_SUGGESTIONS.map((x) => h('option', { value: x }))),
    h('datalist', { id: 'tag-options' }, (state.tags || []).map((t) => h('option', { value: t.tag }))),
    filterError ? h('p', { class: 'field-error', id: 'filter-error', role: 'alert', text: filterError }) : null,
    h('div', { class: 'filter-actions' },
      h('button', { type: 'submit', class: 'btn btn-primary btn-sm' }, 'Apply filters'),
      activeFilterCount() ? h('button', { type: 'button', class: 'btn btn-sm', onclick: () => { state.filtersOpen = false; navigate({ filters: { ...NO_FILTERS }, file: '' }); } }, 'Clear all') : null,
      h('button', { type: 'button', class: 'btn btn-sm btn-ghost', onclick: () => toggleFilters(false) }, 'Cancel'))));
}

function filterControls() {
  const count = activeFilterCount();
  const chips = Object.entries(state.filters).filter(([, v]) => v).map(([key, value]) =>
    h('span', { class: 'filter-chip' }, filterLabel(key, value),
      h('button', { type: 'button', 'aria-label': `Remove filter ${filterLabel(key, value)}`, onclick: () => removeFilter(key) }, icon('x', 'icon-sm'))));
  return [
    chips,
    h('button', {
      type: 'button', class: 'btn btn-sm btn-ghost filter-toggle', id: 'filter-toggle',
      'aria-expanded': String(state.filtersOpen), 'aria-controls': 'filter-panel', onclick: () => toggleFilters(),
    }, icon('filter', 'icon-sm'), count ? `Filters (${count})` : 'Filters'),
  ];
}

function renderResults() {
  const head = $('results-head');
  const body = $('results');
  body.removeAttribute('aria-busy');
  renderFilterPanel();

  if (state.loading) {
    mount(head, h('span', { text: state.tag ? `Loading files tagged #${state.tag}…` : 'Searching…' }));
    body.setAttribute('aria-busy', 'true');
    mount(body, h('div', { class: 'skeleton', 'aria-hidden': 'true' },
      [0, 1, 2, 3, 4].map(() => h('div', { class: 'skeleton-row' }))));
    return;
  }
  if (state.error) {
    mount(head);
    mount(body, h('div', { class: 'state', role: 'alert' },
      h('div', { class: 'state-icon err' }, icon('alert', 'icon-lg')),
      h('h2', { text: state.error.network ? 'Server not reachable' : 'Search failed' }),
      h('p', { text: state.error.message }),
      h('div', { class: 'state-actions' },
        h('button', { class: 'btn btn-primary', type: 'button', onclick: () => loadResults(true) }, icon('refresh'), 'Try again'))));
    return;
  }
  if (!state.q && !state.tag) {
    mount(head);
    mount(body, renderWelcome());
    return;
  }

  const results = state.results || [];
  const headParts = [];
  if (state.tag) {
    headParts.push(h('span', {}, h('strong', { text: plural(results.length, 'file') }), ' tagged'));
    headParts.push(h('span', { class: 'filter-chip' }, icon('tag', 'icon-sm'), state.tag,
      h('button', { type: 'button', 'aria-label': `Remove tag filter ${state.tag}`, onclick: () => navigate({ tag: '', file: '' }) }, icon('x', 'icon-sm'))));
  } else {
    headParts.push(h('span', {}, h('strong', { text: plural(results.length, 'result') }), ` for “${state.q}”`,
      state.mode === 'exact' ? ' (exact text)' : ''));
    headParts.push(filterControls());
  }
  mount(head, headParts);

  if (!results.length) {
    const actions = [];
    if (!state.tag && activeFilterCount()) {
      actions.push(h('button', { class: 'btn btn-primary', type: 'button', onclick: () => navigate({ filters: { ...NO_FILTERS }, file: '' }) },
        icon('x'), 'Clear filters'));
    }
    if (!state.tag && state.mode === 'exact') {
      actions.push(h('button', { class: 'btn btn-primary', type: 'button', onclick: () => navigate({ mode: 'all', file: '' }) },
        icon('sparkle'), 'Search by meaning too'));
    }
    actions.push(h('button', { class: 'btn', type: 'button', onclick: () => navigate({ view: 'tags' }) }, icon('tag'), 'Browse tags'));
    mount(body, h('div', { class: 'state' },
      h('div', { class: 'state-icon' }, icon('search', 'icon-lg')),
      h('h2', { text: state.tag ? `No files tagged #${state.tag}` : `Nothing found for “${state.q}”` }),
      h('p', {
        text: state.tag ? 'The tag may have been removed from all files.'
          : activeFilterCount() ? 'No document matches the search together with the active filters. Remove a filter or clear them all.'
          : state.mode === 'exact'
            ? 'Exact mode only finds documents that contain these words. Check the spelling, or also search by meaning.'
            : 'Check the spelling, use fewer or different words, or try a German or English term. New files show up after they are extracted.',
      }),
      h('div', { class: 'state-actions' }, actions)));
    return;
  }

  mount(body, h('ul', { class: 'results-list', 'aria-label': 'Search results', onkeydown: onResultsKey },
    results.map((r) => h('li', {}, renderResult(r)))));
  markSelected();
}

/** Text with <mark>…</mark> highlights (from the server's full-text excerpt) as DOM nodes; never parsed as HTML. */
function snippetNodes(text) {
  const out = [];
  const re = /<mark>(.*?)<\/mark>/gs;
  let last = 0;
  let m;
  while ((m = re.exec(text)) !== null) {
    if (m.index > last) out.push(text.slice(last, m.index));
    out.push(h('mark', { text: m[1] }));
    last = re.lastIndex;
  }
  if (last < text.length) out.push(text.slice(last));
  return out;
}

function renderResult(r) {
  const name = r.name || fileName(r.path);
  const tags = parseList(r.tags);
  const meta = [];
  if (r.page) meta.push(h('span', { text: `p. ${r.page}` }));
  if (typeof r.score === 'number') meta.push(h('span', { title: 'Similarity of the best matching passage', text: `${Math.round(r.score * 100)}% match` }));
  if (r.lastModified) meta.push(h('span', { text: fmtDate(r.lastModified) }));
  for (const t of tags.slice(0, 3)) meta.push(h('span', { class: 'mini-tag', text: `#${t}` }));
  if (tags.length > 3) meta.push(h('span', { text: `+${tags.length - 3}` }));
  return h('button', {
    type: 'button', class: 'result', dataset: { path: r.path },
    onclick: () => { state.file = r.path; writeUrl(false); selectFile(r.path, { open: true }); },
  },
  h('span', { class: 'result-icon' }, icon(fileIcon(name))),
  h('span', { class: 'result-body' },
    h('span', { class: 'result-name', text: name }),
    h('span', { class: 'result-path', title: r.path, text: shortFolder(r.path) || r.path }),
    r.summary ? h('span', { class: 'result-summary', text: plainSummary(r.summary) })
      : h('span', { class: 'result-summary pending', text: 'Not summarized yet' }),
    r.snippet ? h('span', { class: 'result-snippet' }, snippetNodes(r.snippet)) : null,
    meta.length ? h('span', { class: 'result-meta' }, meta) : null));
}

function onResultsKey(e) {
  if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return;
  const buttons = [...$('results').querySelectorAll('.result')];
  const i = buttons.indexOf(document.activeElement);
  if (i < 0) return;
  e.preventDefault();
  const next = buttons[Math.max(0, Math.min(buttons.length - 1, i + (e.key === 'ArrowDown' ? 1 : -1)))];
  next.focus();
  if (WIDE.matches) {
    state.file = next.dataset.path;
    writeUrl(false);
    selectFile(next.dataset.path);
  }
}

function markSelected() {
  for (const b of $('results').querySelectorAll('.result')) {
    if (detail && b.dataset.path === detail.path) b.setAttribute('aria-current', 'true');
    else b.removeAttribute('aria-current');
  }
}

function renderWelcome() {
  const examples = ['Rechnung', 'Versicherung', 'contract renewal', 'Steuerbescheid 2024'];
  const count = state.status ? Object.values(state.status.counts || {}).reduce((a, b) => a + b, 0) : null;
  return h('div', { class: 'welcome' },
    h('img', { class: 'welcome-owl', src: 'app/owl.png', alt: '', width: '112', height: '112' }),
    h('div', {},
      h('h2', { text: 'Search your documents' }),
      h('p', {
        text: count ? `${plural(count, 'file')} known to Quanta. Everything stays on this machine.`
          : 'Everything stays on this machine.',
      })),
    h('div', { class: 'examples', role: 'group', 'aria-label': 'Example searches' },
      examples.map((ex) => h('button', { type: 'button', class: 'example', onclick: () => navigate({ q: ex, tag: '', file: '', view: 'search' }), text: ex }))),
    h('div', { class: 'tips' },
      tip('search', 'Exact terms', 'Invoice numbers, names or IBANs are matched word for word in the extracted text — use “Exact” to see only those hits.'),
      tip('sparkle', 'Plain questions', '“Where is my rental contract?” finds documents by meaning, in German or English.'),
      tip('tag', 'Tags', 'Every indexed file gets AI tags.', h('button', { type: 'button', class: 'link-btn', onclick: () => navigate({ view: 'tags' }), text: 'Browse all tags' }))));
}
function tip(iconName, title, text, extra) {
  return h('div', { class: 'tip card' }, h('h3', {}, icon(iconName), title), h('p', { class: 'muted', text }), extra || null);
}

// ------------------------------------------------------------------ detail

function clearDetail() {
  detail = null;
  $('detail').hidden = true;
  $('view-search').classList.remove('has-detail');
  closeSheet(false);
  markSelected();
}

function selectFile(path, { open = false } = {}) {
  const seq = ++detailSeq;
  const fromResults = (state.results || []).find((r) => r.path === path) || null;
  detail = { path, meta: fromResults, metaError: null, ext: undefined, extError: null, editing: false, draft: '', editError: null, textOpen: null };
  $('detail').hidden = false;
  $('view-search').classList.add('has-detail');
  markSelected();
  renderDetailMain();
  renderDetailExt();
  if (open && !WIDE.matches) openSheet();

  if (!fromResults) {
    api(`/files/metadata?path=${enc(path)}`)
      .then((m) => { if (seq === detailSeq) { detail.meta = m; renderDetailMain(); } })
      .catch((e) => { if (seq === detailSeq) { detail.metaError = e; renderDetailMain(); } });
  }
  api(`/extraction/file?path=${enc(path)}`)
    .then((x) => { if (seq === detailSeq) { detail.ext = x; renderDetailExt(); } })
    .catch((e) => {
      if (seq !== detailSeq) return;
      detail.ext = null;
      if (e.status !== 404) detail.extError = e;
      renderDetailExt();
    });
}

function renderDetailMain() {
  const box = $('detail-main');
  if (!detail) { mount(box); return; }
  const m = detail.meta;
  const path = detail.path;
  const name = (m && m.name) || fileName(path);

  if (!m && detail.metaError) {
    mount(box, h('div', { class: 'detail-head' },
      h('div', { class: 'alert', role: 'alert' }, icon('alert'),
        h('div', { class: 'alert-body' }, h('strong', { text: 'File not found' }),
          h('p', { text: detail.metaError.status === 404 ? `Quanta does not know ${path}. It may have been moved or deleted.` : detail.metaError.message })))));
    return;
  }

  const tags = parseList(m && m.tags);
  const relations = parseList(m && m.relations);

  const head = h('div', { class: 'detail-head' },
    h('div', { class: 'detail-title' },
      h('span', { class: 'result-icon' }, icon(fileIcon(name))),
      h('div', { style: 'min-width:0' },
        h('h2', { id: 'detail-title', tabindex: '-1', text: name }),
        h('p', { class: 'detail-path', text: path }))),
    h('div', { class: 'detail-actions' },
      h('a', { class: 'btn btn-sm btn-primary', href: `/files/original?path=${enc(path)}`, target: '_blank', rel: 'noopener' },
        icon('external', 'icon-sm'), 'Open original'),
      h('button', { class: 'btn btn-sm', type: 'button', onclick: () => copy(path, 'Path copied') }, icon('copy', 'icon-sm'), 'Copy path')));

  const summary = h('section', { class: 'detail-section', 'aria-labelledby': 'sec-summary' },
    h('div', { class: 'section-title' }, h('h3', { id: 'sec-summary', text: 'Summary' })),
    !m ? h('p', { class: 'placeholder', text: 'Loading…' })
      : m.summary ? h('p', { class: 'summary', text: plainSummary(m.summary) })
        : h('p', { class: 'placeholder', text: 'Not summarized yet. Summary and tags are created after extraction, during indexing.' }));

  const tagSection = h('section', { class: 'detail-section', 'aria-labelledby': 'sec-tags' },
    h('div', { class: 'section-title' },
      h('h3', { id: 'sec-tags', text: 'Tags' }),
      !detail.editing && m ? h('button', { class: 'btn btn-sm btn-ghost', type: 'button', id: 'edit-tags', onclick: startEditTags }, icon('pencil', 'icon-sm'), 'Edit') : null),
    detail.editing ? renderTagEditor()
      : tags.length ? h('ul', { class: 'chips', 'aria-label': 'Tags' }, tags.map((t) => h('li', {},
        h('button', { type: 'button', class: 'chip', title: `Show all files tagged ${t}`, onclick: () => navigate({ tag: t, q: '', file: '' }) }, icon('tag', 'icon-sm'), t))))
        : h('p', { class: 'placeholder', text: 'No tags.' }));

  const relSection = relations.length ? h('section', { class: 'detail-section', 'aria-labelledby': 'sec-rel' },
    h('div', { class: 'section-title' }, h('h3', { id: 'sec-rel', text: 'Related topics' })),
    h('ul', { class: 'chips', 'aria-label': 'Related topics' }, relations.map((r) => h('li', {},
      h('button', { type: 'button', class: 'chip chip-neutral', title: `Search for “${r}”`, onclick: () => navigate({ q: r, tag: '', mode: 'all', file: '' }) }, icon('link', 'icon-sm'), r))))) : null;

  const info = h('section', { class: 'detail-section', 'aria-labelledby': 'sec-info' },
    h('div', { class: 'section-title' }, h('h3', { id: 'sec-info', text: 'File' })),
    h('dl', { class: 'info' },
      h('dt', { text: 'Type' }), h('dd', { text: extOf(name).toUpperCase() || 'Unknown' }),
      h('dt', { text: 'Modified' }), h('dd', { text: fmtDate(m && m.lastModified, true) })));

  mount(box, head, summary, tagSection, relSection, info);
}

function renderTagEditor() {
  const input = h('input', {
    type: 'text', id: 'tag-input', value: detail.draft, 'aria-describedby': 'tag-hint' + (detail.editError ? ' tag-error' : ''),
    'aria-invalid': detail.editError ? 'true' : false, 'aria-label': 'Tags, comma-separated',
    oninput: (e) => { detail.draft = e.target.value; },
    onkeydown: (e) => {
      if (e.key === 'Enter') { e.preventDefault(); saveTags(); }
      if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); cancelEditTags(); }
    },
  });
  return h('div', { class: 'tag-edit' },
    h('div', { class: 'tag-edit-row' }, input,
      h('button', { class: 'btn btn-primary btn-sm', type: 'button', id: 'tag-save', onclick: saveTags }, 'Save'),
      h('button', { class: 'btn btn-sm', type: 'button', onclick: cancelEditTags }, 'Cancel')),
    h('p', { class: 'hint', id: 'tag-hint', text: 'Separate tags with commas. Enter saves, Esc cancels.' }),
    detail.editError ? h('p', { class: 'field-error', id: 'tag-error', role: 'alert', text: detail.editError }) : null);
}
function startEditTags() {
  Object.assign(detail, { editing: true, draft: normalizeList(detail.meta && detail.meta.tags), editError: null });
  renderDetailMain();
  const input = $('tag-input');
  input.focus();
  input.setSelectionRange(input.value.length, input.value.length);
}
function cancelEditTags() {
  Object.assign(detail, { editing: false, editError: null });
  renderDetailMain();
  $('edit-tags')?.focus();
}
async function saveTags() {
  const d = detail;
  const tags = normalizeList(d.draft);
  const button = $('tag-save');
  if (button) button.disabled = true;
  try {
    await api(`/updateTags?path=${enc(d.path)}`, { method: 'POST', headers: { 'Content-Type': 'text/plain' }, body: tags });
    const value = tags || null;
    if (d.meta) d.meta = { ...d.meta, tags: value };
    for (const r of state.results || []) if (r.path === d.path) r.tags = value;
    if (detail !== d) return;
    Object.assign(d, { editing: false, editError: null });
    state.tags = null; // tag counts changed
    renderDetailMain();
    renderResults();
    $('edit-tags')?.focus();
    toast('Tags saved');
  } catch (e) {
    if (detail !== d) return;
    d.editError = e.status === 404 ? 'This file is not indexed yet, so its tags cannot be edited. Try again after indexing.' : `Could not save tags: ${e.message}`;
    renderDetailMain();
    $('tag-input')?.focus();
  }
}

function renderDetailExt() {
  const box = $('detail-ext');
  if (!detail) { mount(box); return; }
  const x = detail.ext;
  const title = h('div', { class: 'section-title' }, h('h3', { id: 'sec-ext', text: 'Extracted text' }));
  if (x === undefined) {
    mount(box, h('section', { class: 'detail-section', 'aria-labelledby': 'sec-ext', 'aria-busy': 'true' }, title, h('p', { class: 'placeholder', text: 'Loading…' })));
    return;
  }
  if (x === null) {
    mount(box, h('section', { class: 'detail-section', 'aria-labelledby': 'sec-ext' }, title,
      detail.extError ? h('div', { class: 'alert', role: 'alert' }, icon('alert'), h('div', { class: 'alert-body' }, h('strong', { text: 'Could not load the extraction' }), h('p', { text: detail.extError.message })))
        : h('p', { class: 'placeholder', text: 'This file has not been extracted yet.' })));
    return;
  }

  const text = stripFrontMatter(x.text || '');
  if (detail.textOpen === null) detail.textOpen = text.length > 0 && text.length <= TEXT_OPEN_LIMIT;

  const info = h('dl', { class: 'info' },
    h('dt', { text: 'Status' }), h('dd', {}, statusBadge(x.status)),
    x.method ? [h('dt', { text: 'Method' }), h('dd', { text: methodLabel(x.method) })] : null,
    x.model ? [h('dt', { text: 'Model' }), h('dd', { class: 'mono', text: x.model })] : null,
    x.pageCount ? [h('dt', { text: 'Pages' }), h('dd', { text: numberFmt.format(x.pageCount) })] : null,
    [h('dt', { text: 'Extracted' }), h('dd', { text: fmtDate(x.extractedAt, true) })],
    x.outputPath ? [h('dt', { text: 'Text file' }), h('dd', { class: 'mono', text: x.outputPath })] : null);

  const error = x.error ? h('div', { class: 'alert', role: 'note' }, icon('alert'),
    h('div', { class: 'alert-body' }, h('strong', { text: x.status === 'CONFLICT' ? 'Conflict' : 'Error' }), h('p', { class: 'mono', text: x.error }))) : null;

  const unlock = x.status === 'FAILED' && (x.error || '').includes('InvalidPasswordException')
    ? unlockForm(x.sourcePath || detail.path) : null;

  let textBlock = null;
  if (text) {
    const toggle = h('button', {
      type: 'button', class: 'btn btn-sm', 'aria-expanded': String(detail.textOpen), 'aria-controls': 'ext-text',
      onclick: () => { detail.textOpen = !detail.textOpen; renderDetailExt(); $('detail-ext').querySelector('[aria-controls="ext-text"]')?.focus(); },
    }, icon('chevron-down', 'icon-sm'), detail.textOpen ? 'Hide text' : `Show text (${plural(text.length, 'character')})`);
    const copyBtn = h('button', { type: 'button', class: 'btn btn-sm btn-ghost', onclick: () => copy(text, 'Text copied') }, icon('copy', 'icon-sm'), 'Copy text');
    textBlock = [
      h('div', { class: 'detail-actions' }, toggle, copyBtn),
      detail.textOpen ? h('pre', { class: 'text-view', id: 'ext-text', tabindex: '0', 'aria-label': 'Extracted text' }, renderText(text, highlightTerms())) : null,
    ];
  } else if (x.status === 'DONE') {
    textBlock = h('p', { class: 'placeholder', text: 'No text was found in this file.' });
  }

  mount(box, h('section', { class: 'detail-section', 'aria-labelledby': 'sec-ext' }, title, info, error, unlock, textBlock));
}

/** One-time password for a protected PDF: sent once in a POST body, never stored, the field is cleared at once. */
function unlockForm(path) {
  const input = h('input', {
    type: 'password', id: 'unlock-pw', name: 'one-time-password', autocomplete: 'off', spellcheck: 'false',
    'aria-describedby': 'unlock-hint', required: true,
  });
  const msg = h('p', { class: 'field-error', role: 'alert', hidden: true });
  const submit = h('button', { type: 'submit', class: 'btn btn-primary btn-sm' }, 'Unlock and extract');
  const form = h('form', { class: 'unlock', autocomplete: 'off' },
    h('div', { class: 'field' }, h('label', { for: 'unlock-pw', text: 'Password for this PDF' }), input),
    submit, msg,
    h('p', { class: 'muted unlock-hint', id: 'unlock-hint', text: 'Used once for this file and then forgotten: it is not saved, not logged and not kept in the database. The extracted text is stored like any other.' }));
  form.addEventListener('submit', async (ev) => {
    ev.preventDefault();
    const password = input.value;
    input.value = '';
    if (!password) return;
    submit.disabled = true;
    msg.hidden = true;
    try {
      const x = await api('/extraction/unlock', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ path, password }),
      });
      toast('Unlocked and extracted. Indexing started.');
      if (detail && detail.path === path) { detail.ext = x; detail.textOpen = null; renderDetailExt(); }
      pollStatus();
    } catch (e) {
      msg.textContent = e.status === 422 ? 'The password is wrong. Nothing was changed.' : `Could not unlock: ${e.message}`;
      msg.hidden = false;
      input.focus();
    } finally {
      submit.disabled = false;
    }
  });
  return form;
}

function methodLabel(method) {
  return {
    vision: 'Vision model (scan / photo)', 'pdf-text': 'PDF text layer', mixed: 'PDF text layer + vision model',
    tika: 'Document text (Tika)', 'image-description': 'Image description (no text found)',
    'archive-listing': 'Archive contents (file list, not unpacked)',
  }[method] || method;
}
function statusBadge(status) {
  const info = STATUS_INFO[status] || { label: status || 'Unknown', icon: 'file' };
  return h('span', { class: 'badge', dataset: { status: status || '' } }, icon(info.icon), info.label);
}
function stripFrontMatter(text) {
  if (!text.startsWith('---\n') && !text.startsWith('---\r\n')) return text;
  const end = text.indexOf('\n---', 4);
  if (end < 0) return text;
  const after = text.indexOf('\n', end + 4);
  return after < 0 ? '' : text.slice(after + 1);
}
function highlightTerms() {
  if (!state.q || state.tag) return [];
  return [...new Set(state.q.split(/[\s,.;:!?"'()]+/).filter((t) => t.length >= 3).map((t) => t.toLowerCase()))];
}
function renderText(text, terms) {
  const frag = document.createDocumentFragment();
  const parts = text.split(/<!--\s*page\s+(\d+)\s*-->\s*\n?/i);
  // parts: [before, pageNo, content, pageNo, content, ...]
  if (parts[0].trim()) frag.append(highlight(parts[0], terms));
  for (let i = 1; i < parts.length; i += 2) {
    frag.append(h('span', { class: 'page-sep', role: 'separator', text: `Page ${parts[i]}` }));
    frag.append(highlight(parts[i + 1] || '', terms));
  }
  return frag;
}
function highlight(text, terms) {
  if (!terms.length) return document.createTextNode(text);
  const escaped = terms.map((t) => t.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'));
  const re = new RegExp(`(${escaped.join('|')})`, 'gi');
  const frag = document.createDocumentFragment();
  let last = 0;
  for (const m of text.matchAll(re)) {
    if (m.index > last) frag.append(text.slice(last, m.index));
    frag.append(h('mark', { text: m[0] }));
    last = m.index + m[0].length;
  }
  frag.append(text.slice(last));
  return frag;
}

// mobile sheet
let sheetReturnFocus = null;
function openSheet() {
  sheetReturnFocus = document.activeElement;
  $('detail').classList.add('open');
  $('detail').setAttribute('role', 'dialog');
  $('detail').setAttribute('aria-modal', 'true');
  document.body.classList.add('sheet-open');
  $('detail').scrollTop = 0;
  $('detail-back').focus();
}
function closeSheet(restoreFocus = true) {
  const pane = $('detail');
  if (!pane.classList.contains('open')) return;
  pane.classList.remove('open');
  pane.removeAttribute('role');
  pane.removeAttribute('aria-modal');
  document.body.classList.remove('sheet-open');
  if (state.file) { state.file = ''; writeUrl(false); }
  if (restoreFocus && sheetReturnFocus && document.contains(sheetReturnFocus)) sheetReturnFocus.focus();
}

// ------------------------------------------------------------------ tags view

async function loadTags() {
  renderTags();
  try {
    const data = await api('/tags');
    state.tags = Array.isArray(data) ? data : [];
    state.tagsError = null;
  } catch (e) {
    state.tagsError = e;
  }
  renderTags();
}
function renderTags() {
  const body = $('tags-body');
  if (state.tagsError && !state.tags) {
    mount(body, h('div', { class: 'state', role: 'alert' },
      h('div', { class: 'state-icon err' }, icon('alert', 'icon-lg')),
      h('h2', { text: 'Could not load tags' }), h('p', { text: state.tagsError.message }),
      h('div', { class: 'state-actions' }, h('button', { class: 'btn btn-primary', type: 'button', onclick: loadTags }, icon('refresh'), 'Try again'))));
    return;
  }
  if (!state.tags) {
    mount(body, h('div', { class: 'skeleton', 'aria-hidden': 'true' }, h('div', { class: 'skeleton-row' })));
    return;
  }
  if (!state.tags.length) {
    mount(body, h('div', { class: 'state' },
      h('div', { class: 'state-icon' }, icon('tag', 'icon-lg')),
      h('h2', { text: 'No tags yet' }),
      h('p', { text: 'Tags appear once documents have been extracted and indexed.' })));
    return;
  }
  const filter = $('tag-filter').value.trim().toLowerCase();
  const shown = filter ? state.tags.filter((t) => t.tag.toLowerCase().includes(filter)) : state.tags;
  mount(body, h('div', { class: 'card tag-cloud' },
    h('p', { class: 'muted small', 'aria-live': 'polite', style: 'margin-bottom:12px', text: filter ? `${plural(shown.length, 'tag')} matching “${filter}”` : `${plural(state.tags.length, 'tag')}, most used first` }),
    shown.length ? h('ul', { class: 'chips', 'aria-label': 'All tags' }, shown.map((t) => h('li', {},
      h('button', { type: 'button', class: 'chip', onclick: () => navigate({ view: 'search', tag: t.tag, q: '', file: '' }) },
        icon('tag', 'icon-sm'), t.tag, h('span', { class: 'count', 'aria-label': `${t.count} files`, text: numberFmt.format(t.count) })))))
      : h('p', { class: 'placeholder', text: 'No tag matches the filter.' })));
}

// ------------------------------------------------------------------ pipeline

let pollTimer = null;
const anyRunning = () => !!((state.status && state.status.running) || (state.indexing && state.indexing.running));

async function pollStatus() {
  clearTimeout(pollTimer);
  const wasRunning = anyRunning();
  const [ext, idx] = await Promise.allSettled([api('/extraction/status'), api('/indexing/status')]);
  if (ext.status === 'fulfilled') { state.status = ext.value; state.statusError = null; } else state.statusError = ext.reason;
  if (idx.status === 'fulfilled') { state.indexing = idx.value; state.indexingError = null; } else state.indexingError = idx.reason;
  renderStatusPill();
  if (state.view === 'pipeline') {
    renderPipeline();
    if (wasRunning && !anyRunning()) loadProblems();
  }
  if (state.view === 'search' && !state.q && !state.tag && !state.loading && !state.error) renderResults();
  scheduleNextPoll();
}
function scheduleNextPoll() {
  clearTimeout(pollTimer);
  if (document.hidden) return;
  pollTimer = setTimeout(pollStatus, anyRunning() ? 3000 : 30000);
}

function progressText(verb, s) {
  return s.total ? `${verb} ${numberFmt.format(s.done)} / ${numberFmt.format(s.total)}` : `${verb}…`;
}

function renderStatusPill() {
  const pill = $('status-pill');
  const label = $('status-pill-label');
  const s = state.status;
  const ix = state.indexing;
  let text;
  let st;
  if (!s) { text = state.statusError ? 'Server not reachable' : 'Checking pipeline…'; st = state.statusError ? 'error' : ''; }
  else if (s.running) { text = progressText('Extracting', s); st = 'running'; }
  else if (ix && ix.running) { text = progressText('Indexing', ix); st = 'running'; }
  else if (!s.enabled) { text = 'Extraction off'; st = ''; }
  else {
    const problems = (s.counts?.FAILED || 0) + (s.counts?.CONFLICT || 0);
    if (problems) { text = `${plural(problems, 'file')} ${problems === 1 ? 'needs' : 'need'} attention`; st = 'warn'; }
    else { text = 'Pipeline idle'; st = 'ok'; }
  }
  label.textContent = text;
  pill.dataset.state = st;
  pill.setAttribute('aria-label', `Pipeline status: ${text}. Open pipeline view.`);
}

/** One pipeline stage (extraction or indexing): state line, progress bar, current file, timing. */
function renderStage({ id, step, title, s, error, runningText, idleText, disabledText, meta }) {
  if (!s) {
    return h('div', { class: 'stage', role: 'group', 'aria-labelledby': `${id}-title` },
      h('div', { class: 'run-state' },
        h('div', { class: 'state-icon err' }, icon('alert')),
        h('div', {}, h('h3', { id: `${id}-title` }, h('span', { class: 'stage-step', text: step }), title),
          h('p', { class: 'muted small', text: error ? error.message : 'Loading…' }))));
  }
  const pct = s.total ? Math.round((s.done / s.total) * 100) : 0;
  const text = s.running ? (s.total ? `${runningText(s)} (${pct} %)` : 'Preparing…') : s.enabled ? idleText : disabledText;
  return h('div', { class: 'stage', role: 'group', 'aria-labelledby': `${id}-title` },
    h('div', { class: 'run-state' },
      h('div', { class: 'state-icon' }, icon(s.running ? 'loader' : s.enabled ? 'check' : 'ban', s.running ? 'spin' : '')),
      h('div', {},
        h('h3', { id: `${id}-title` }, h('span', { class: 'stage-step', text: step }), title,
          h('span', { class: 'stage-state', text: s.running ? 'Running' : s.enabled ? 'Idle' : 'Off' })),
        h('p', { class: 'muted small', text }))),
    s.running ? h('div', {
      class: `progress${s.total ? '' : ' indeterminate'}`, role: 'progressbar', 'aria-label': `${title} progress`,
      'aria-valuemin': '0', 'aria-valuemax': String(s.total || 0), 'aria-valuenow': String(s.done || 0),
    }, h('div', { class: 'progress-bar', style: `width:${pct}%` })) : null,
    h('div', { class: 'run-meta' },
      s.running ? h('div', {}, h('span', { text: 'Current file' }), h('span', { class: 'mono', text: s.currentFile || '—' })) : null,
      s.startedAt ? h('div', {}, h('span', { text: s.running ? 'Started' : 'Last run started' }), h('span', { text: fmtDate(s.startedAt, true) })) : null,
      meta || null));
}

function renderPipeline() {
  const s = state.status;
  const ix = state.indexing;
  const runBox = $('pipeline-run');
  const countsBox = $('pipeline-counts');
  if (!s) {
    mount(runBox, state.statusError
      ? h('div', { class: 'alert', role: 'alert' }, icon('alert'), h('div', { class: 'alert-body' }, h('strong', { text: 'Status unavailable' }), h('p', { text: state.statusError.message })))
      : h('div', { class: 'skeleton', 'aria-hidden': 'true' }, h('div', { class: 'skeleton-row' })));
    mount(countsBox);
    return;
  }
  const busy = anyRunning();
  const runButton = h('button', {
    type: 'button', class: 'btn btn-primary', id: 'run-btn', disabled: busy || !s.enabled,
    onclick: runExtraction,
  }, icon(busy ? 'loader' : 'play', busy ? 'spin' : ''), busy ? 'Running…' : 'Run pipeline now');
  const reindexButton = h('button', {
    type: 'button', class: 'btn', id: 'reindex-btn', disabled: busy || !(ix && ix.enabled),
    title: 'Create summary, tags and embeddings of every file again (e.g. after changing models or prompts)',
    onclick: runReindex,
  }, icon('refresh'), 'Re-index all');

  const last = ix && ix.lastResult;
  const lastMeta = !ix || ix.running || !last ? null : h('div', {},
    h('span', { text: `Last run finished ${fmtDate(ix.finishedAt, true)}` }),
    h('span', {
      text: [`${numberFmt.format(last.indexed)} indexed`, last.renamed ? `${numberFmt.format(last.renamed)} moved` : null,
        last.deleted ? `${numberFmt.format(last.deleted)} removed` : null, last.failed ? `${numberFmt.format(last.failed)} failed` : null]
        .filter(Boolean).join(' · '),
    }));

  mount(runBox, h('section', { class: 'card run-card', 'aria-labelledby': 'run-title' },
    h('div', { class: 'run-top' },
      h('div', {},
        h('h2', { id: 'run-title', text: busy ? 'Pipeline running' : 'Pipeline' }),
        h('p', { class: 'muted small', text: 'Runs automatically at a fixed interval (10 minutes by default, quanta.scan.every): extraction first, then indexing of new and changed text.' })),
      h('div', { class: 'run-actions' }, runButton, reindexButton)),
    renderStage({
      id: 'stage-ext', step: '1', title: 'Extraction', s, error: state.statusError,
      runningText: (x) => `${numberFmt.format(x.done)} of ${plural(x.total, 'file')} checked`,
      idleText: 'The text of every file is stored in the database and in the .quanta.txt files.',
      disabledText: 'Disabled (quanta.extraction.enabled=false); new files are not extracted.',
    }),
    renderStage({
      id: 'stage-idx', step: '2', title: 'Indexing', s: ix, error: state.indexingError,
      runningText: (x) => `${numberFmt.format(x.done)} of ${plural(x.total, 'step')} done — summary, tags and embeddings`,
      idleText: 'Summaries, tags and embeddings are created after each extraction run.',
      disabledText: 'Disabled (quanta.indexing.enabled=false); new files get no summary, tags or semantic search.',
      meta: lastMeta,
    })));

  const counts = s.counts || {};
  mount(countsBox, h('ul', { class: 'stats', 'aria-label': 'Files per extraction status' },
    STATUSES.map((key) => h('li', { class: 'card stat' },
      h('div', { class: 'stat-top' }, statusBadge(key)),
      h('span', { class: 'stat-value', text: numberFmt.format(counts[key] || 0) }),
      h('p', { text: STATUS_INFO[key].text })))));
}

async function runExtraction() {
  const btn = $('run-btn');
  if (btn) btn.disabled = true;
  try {
    await api('/extraction/run', { method: 'POST' });
    toast('Pipeline run started');
  } catch (e) {
    toast(e.status === 409 ? e.message : `Could not start the run: ${e.message}`, true);
  }
  pollStatus();
}

async function runReindex() {
  if (!window.confirm('Re-index all files? Summaries, tags and embeddings are created again. With a local model this can take a long time.')) return;
  const btn = $('reindex-btn');
  if (btn) btn.disabled = true;
  try {
    await api('/indexing/run?force=true', { method: 'POST' });
    toast('Re-indexing started');
  } catch (e) {
    toast(e.status === 409 ? e.message : `Could not start re-indexing: ${e.message}`, true);
  }
  pollStatus();
}

async function loadProblems() {
  const filter = state.problemFilter;
  renderProblems();
  try {
    const data = await api(`/extraction/files?status=${enc(filter)}&limit=200`);
    if (filter !== state.problemFilter) return;
    state.problems = Array.isArray(data) ? data : [];
    state.problemsError = null;
  } catch (e) {
    if (filter !== state.problemFilter) return;
    state.problemsError = e;
  }
  renderProblems();
}
function renderProblems() {
  const box = $('pipeline-problems');
  const select = h('select', {
    id: 'problem-filter', 'aria-label': 'Show files with status',
    onchange: (e) => { state.problemFilter = e.target.value; state.problems = null; loadProblems(); },
  }, PROBLEM_FILTERS.map((f) => h('option', { value: f.value, selected: f.value === state.problemFilter, text: f.label })));
  select.className = 'select';

  let list;
  if (state.problemsError) {
    list = h('div', { style: 'padding:16px 20px' }, h('div', { class: 'alert', role: 'alert' }, icon('alert'), h('div', { class: 'alert-body' }, h('strong', { text: 'Could not load the list' }), h('p', { text: state.problemsError.message }))));
  } else if (!state.problems) {
    list = h('p', { class: 'placeholder', style: 'padding:16px 20px', text: 'Loading…' });
  } else if (!state.problems.length) {
    list = h('div', { class: 'state' }, h('div', { class: 'state-icon' }, icon('check', 'icon-lg')),
      h('h2', { text: 'Nothing here' }), h('p', { text: 'No files with this status.' }));
  } else {
    list = h('ul', { class: 'problem-list' }, state.problems.map((p) => h('li', {},
      h('button', {
        type: 'button', class: 'problem', title: 'Show file details',
        onclick: () => navigate({ view: 'search', file: p.sourcePath }),
      },
      h('span', { class: 'problem-path', text: p.relativePath || p.sourcePath }),
      statusBadge(p.status),
      p.error ? h('span', { class: 'problem-error', text: p.error }) : null,
      p.extractedAt ? h('span', { class: 'problem-when', text: `Last attempt ${fmtDate(p.extractedAt, true)}` }) : null))));
  }
  const count = state.problems ? ` (${numberFmt.format(state.problems.length)}${state.problems.length >= 200 ? '+' : ''})` : '';
  mount(box, h('section', { class: 'card problems', 'aria-labelledby': 'problems-title' },
    h('div', { class: 'problems-head' }, h('h2', { id: 'problems-title', text: `Files to check${count}` }),
      h('div', { class: 'field', style: 'min-width:0' }, select)),
    list));
}

// ------------------------------------------------------------------ ask (chat over the indexed files)

const CHAT_EXAMPLES = ['Welche Versicherungen habe ich?', 'Summarize my most recent invoices', 'Wann läuft mein Mietvertrag aus?'];
let chatSeq = 0;

function renderChat() {
  const chat = state.chat;
  const log = $('chat-log');
  $('chat-new').hidden = !chat.messages.length && !chat.error;
  $('chat-send').disabled = chat.loading;
  const input = $('chat-input');
  if (document.activeElement !== input && input.value !== chat.draft) input.value = chat.draft;

  if (!chat.messages.length && !chat.loading && !chat.error) {
    mount(log, h('div', { class: 'chat-empty' },
      h('div', { class: 'state-icon' }, icon('message', 'icon-lg')),
      h('p', { class: 'muted', text: 'Ask a question in German or English. Quanta looks up the most relevant files and answers from their summaries.' }),
      h('div', { class: 'examples', role: 'group', 'aria-label': 'Example questions' },
        CHAT_EXAMPLES.map((q) => h('button', { type: 'button', class: 'example', text: q, onclick: () => sendChat(q) })))));
    return;
  }

  mount(log,
    chat.messages.map((m) => m.role === 'user'
      ? h('div', { class: 'msg msg-user' }, h('span', { class: 'visually-hidden', text: 'You: ' }), h('p', { text: m.content }))
      : h('div', { class: 'msg msg-assistant' },
        h('span', { class: 'visually-hidden', text: 'Quanta: ' }),
        h('p', { text: plainSummary(m.content) }),
        m.sources && m.sources.length ? h('div', { class: 'msg-sources' },
          h('span', { class: 'msg-sources-label', text: 'Based on' }),
          h('ul', { class: 'chips', 'aria-label': 'Source files' }, m.sources.map((s, i) => h('li', {},
            h('button', {
              type: 'button', class: 'chip chip-neutral', title: s.path,
              onclick: () => navigate({ view: 'search', file: s.path }),
            }, icon(fileIcon(s.name), 'icon-sm'),
            `[${i + 1}] ` + (s.name || fileName(s.path)) + (s.page ? `, p. ${s.page}` : ''))))))
          : h('p', { class: 'msg-sources-label', text: 'No matching files were found for this answer.' }))),
    chat.loading ? h('div', { class: 'msg msg-assistant msg-pending', 'aria-busy': 'true' },
      icon('loader', 'spin'), h('span', { text: 'Thinking… a local model can take a minute.' })) : null,
    chat.error ? h('div', { class: 'alert', role: 'alert' }, icon('alert'),
      h('div', { class: 'alert-body' },
        h('strong', { text: 'No answer' }), h('p', { text: chat.error.message }),
        h('div', {}, h('button', { type: 'button', class: 'btn btn-sm', onclick: retryChat }, icon('refresh', 'icon-sm'), 'Try again')))) : null);
  log.scrollTop = log.scrollHeight;
}

async function requestAnswer() {
  const chat = state.chat;
  const seq = ++chatSeq;
  Object.assign(chat, { loading: true, error: null });
  renderChat();
  try {
    const res = await api('/chat', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ messages: chat.messages.map(({ role, content }) => ({ role, content })) }),
    });
    if (seq !== chatSeq) return;
    chat.messages.push({ role: 'assistant', content: (res && res.answer) || '', sources: (res && res.sources) || [] });
  } catch (e) {
    if (seq !== chatSeq) return;
    chat.error = e;
  }
  chat.loading = false;
  if (state.view === 'ask') {
    renderChat();
    $('chat-input').focus();
  } else if (!chat.error) {
    toast('Your answer is ready in Ask');
  }
}
function sendChat(text) {
  const question = (text ?? $('chat-input').value).trim();
  if (!question || state.chat.loading) return;
  state.chat.messages.push({ role: 'user', content: question });
  state.chat.draft = '';
  $('chat-input').value = '';
  requestAnswer();
}
function retryChat() {
  if (state.chat.loading) return;
  requestAnswer();
}
function resetChat() {
  chatSeq++;
  state.chat = { messages: [], loading: false, error: null, draft: '' };
  renderChat();
  $('chat-input').focus();
}

// ------------------------------------------------------------------ toasts, clipboard, theme

function toast(message, isError = false) {
  const el = h('div', { class: `toast${isError ? ' err' : ''}` }, icon(isError ? 'alert' : 'check'), message);
  $('toasts').append(el);
  setTimeout(() => el.remove(), isError ? 6000 : 3000);
}
async function copy(text, message) {
  try {
    await navigator.clipboard.writeText(text);
    toast(message);
  } catch {
    const ta = h('textarea', { style: 'position:fixed;opacity:0' });
    ta.value = text;
    document.body.append(ta);
    ta.select();
    const ok = document.execCommand('copy');
    ta.remove();
    toast(ok ? message : 'Copy failed', !ok);
  }
}

const THEMES = ['system', 'light', 'dark'];
function getTheme() {
  try { const t = localStorage.getItem('quanta-theme'); return THEMES.includes(t) ? t : 'system'; } catch { return 'system'; }
}
function applyTheme(theme) {
  if (theme === 'system') document.documentElement.removeAttribute('data-theme');
  else document.documentElement.setAttribute('data-theme', theme);
  try { if (theme === 'system') localStorage.removeItem('quanta-theme'); else localStorage.setItem('quanta-theme', theme); } catch { /* ignore */ }
  const btn = $('theme-toggle');
  const next = THEMES[(THEMES.indexOf(theme) + 1) % THEMES.length];
  btn.replaceChildren(icon({ system: 'monitor', light: 'sun', dark: 'moon' }[theme]));
  btn.setAttribute('aria-label', `Theme: ${theme}. Switch to ${next}.`);
  btn.title = `Theme: ${theme} (click for ${next})`;
}

const counterpart = createCounterpart({ $, h, icon, mount, api, enc, plural, fmtDate, fileName, fileIcon, toast, copy, state, navigate });

// ------------------------------------------------------------------ wiring

function init() {
  $('search-form').addEventListener('submit', (e) => {
    e.preventDefault();
    const q = $('q').value.trim();
    const mode = $('mode-exact').checked ? 'exact' : 'all';
    if (q === state.q && mode === state.mode && !state.tag && state.view === 'search') {
      loadResults(true);
      return;
    }
    navigate({ view: 'search', q, mode, tag: '', file: '' });
  });
  $('q').addEventListener('input', updateClearButton);
  $('q').addEventListener('keydown', (e) => {
    if (e.key === 'Escape' && $('q').value) { e.preventDefault(); $('q').value = ''; updateClearButton(); }
  });
  $('q-clear').addEventListener('click', () => { $('q').value = ''; updateClearButton(); $('q').focus(); });
  for (const radio of document.querySelectorAll('input[name="mode"]')) {
    radio.addEventListener('change', () => {
      const mode = $('mode-exact').checked ? 'exact' : 'all';
      if (state.q && !state.tag && state.view === 'search') navigate({ mode, file: '' });
      else state.mode = mode;
    });
  }
  for (const tab of document.querySelectorAll('.tab')) {
    tab.addEventListener('click', (e) => {
      if (e.metaKey || e.ctrlKey || e.shiftKey || e.button !== 0) return;
      e.preventDefault();
      navigate({ view: tab.dataset.view, caseId: null, doc: '', duty: null, act: '' });
    });
  }
  document.querySelector('.brand').addEventListener('click', (e) => {
    if (e.metaKey || e.ctrlKey || e.shiftKey) return;
    e.preventDefault();
    navigate({ view: 'search', q: '', tag: '', file: '', filters: { ...NO_FILTERS } });
    $('q').focus();
  });
  $('status-pill').addEventListener('click', () => navigate({ view: 'pipeline' }));
  $('theme-toggle').addEventListener('click', () => applyTheme(THEMES[(THEMES.indexOf(getTheme()) + 1) % THEMES.length]));
  $('detail-back').addEventListener('click', () => closeSheet());
  $('tag-filter').addEventListener('input', renderTags);
  $('chat-form').addEventListener('submit', (e) => { e.preventDefault(); sendChat(); });
  $('chat-input').addEventListener('input', (e) => { state.chat.draft = e.target.value; });
  $('chat-input').addEventListener('keydown', (e) => {
    if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) { e.preventDefault(); sendChat(); }
  });
  $('chat-new').addEventListener('click', resetChat);

  document.addEventListener('keydown', (e) => {
    const t = e.target;
    const typing = t instanceof HTMLElement && (t.isContentEditable || ['INPUT', 'TEXTAREA', 'SELECT'].includes(t.tagName));
    if ((e.key === '/' && !typing && !e.ctrlKey && !e.metaKey && !e.altKey) || ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k')) {
      e.preventDefault();
      $('q').focus();
      $('q').select();
    } else if (e.key === 'Escape' && $('detail').classList.contains('open')) {
      closeSheet();
    }
  });

  window.addEventListener('popstate', () => { Object.assign(state, readUrl()); render(); });
  WIDE.addEventListener('change', () => { if (WIDE.matches) closeSheet(false); });
  document.addEventListener('visibilitychange', () => { if (!document.hidden) pollStatus(); else clearTimeout(pollTimer); });
  new ResizeObserver(() => {
    document.documentElement.style.setProperty('--header-h', `${$('topbar').offsetHeight}px`);
  }).observe($('topbar'));

  applyTheme(getTheme());
  Object.assign(state, readUrl());
  render();
  pollStatus();
  counterpart.badge();
  if (!state.q && !state.tag && state.view === 'search' && !state.file) $('q').focus();
}

init();
