// Counterpart: cases, timelines, and who owes what by when. Rendered with the helpers of app.js; like there, all
// document content is inserted as text nodes, never as markup.

const IMAGE_EXT = ['jpg', 'jpeg', 'png', 'gif', 'webp', 'bmp'];
const DAY = 86400000;

const localDay = (iso) => new Date(`${iso}T00:00:00`);
function today() {
  const now = new Date();
  return new Date(now.getFullYear(), now.getMonth(), now.getDate());
}
/** Whole days from today to the date; negative = in the past. Rounding absorbs daylight saving changes. */
const daysUntil = (iso) => Math.round((localDay(iso) - today()) / DAY);

/** Splits open obligations into the lists of the home screen. Suggestions never show up as real deadlines. */
export function groupObligations(obligations, until = daysUntil) {
  const confirmed = obligations.filter((o) => o.status === 'CONFIRMED');
  const open = confirmed.filter((o) => until(o.due) >= 0);
  return {
    review: obligations.filter((o) => o.status === 'SUGGESTED'),
    overdue: confirmed.filter((o) => until(o.due) < 0),
    them: open.filter((o) => o.side === 'THEM'),
    me: open.filter((o) => o.side === 'ME'),
  };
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

export function createCounterpart({ $, h, icon, mount, api, enc, plural, fmtDate, fileName, fileIcon, toast, state, navigate }) {
  let status = null;
  let overview = null;
  let detail = null;
  let source = null; // { path, text, highlights, error }
  let justOpened = false; // a new source is scrolled into view once, on narrow screens
  let error = null;
  let editing = null; // id of the obligation whose form is open
  let renaming = false;
  let seq = 0;
  let timer = null;

  const body = () => $('cases-body');
  const visible = () => state.view === 'cases';
  const put = (url, data) => api(url, { method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data) });
  const day = (iso) => (iso ? fmtDate(localDay(iso)) : 'No date');
  const open = (o) => navigate({ view: 'cases', caseId: o.caseId, doc: o.path, duty: o.id });

  // ---------------------------------------------------------------- loading

  async function load() {
    const mine = ++seq;
    clearTimeout(timer);
    try {
      const results = await Promise.all([
        api('/counterpart/status'),
        api('/counterpart/overview'),
        state.caseId ? api(`/counterpart/cases/${enc(state.caseId)}`) : null,
      ]);
      if (mine !== seq) return;
      [status, overview, detail] = results;
      error = null;
    } catch (e) {
      if (mine !== seq) return;
      error = e;
    }
    await loadSource(mine);
    if (mine !== seq || !visible()) return;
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
      const changed = next && status && (next.running !== status.running || next.done !== status.done || next.finishedAt !== status.finishedAt);
      if (changed && editing === null && !renaming && document.activeElement?.tagName !== 'SELECT') load();
      else schedule();
    }, status && status.running ? 4000 : 15000);
  }

  async function loadSource(mine) {
    if (!state.doc) { source = null; return; }
    if (source && source.path === state.doc && !source.error) return;
    let next;
    try {
      next = await api(`/counterpart/source?path=${enc(state.doc)}`);
    } catch (e) {
      next = { path: state.doc, error: e };
    }
    if (mine === seq) { source = next; justOpened = true; }
  }

  /** Runs a change, then shows the new state; errors leave everything as it was. */
  async function change(action, message) {
    try {
      await action();
      editing = null;
      renaming = false;
      if (message) toast(message);
    } catch (e) {
      toast(e.message, true);
      return;
    }
    await load();
    $('cases-title').focus({ preventScroll: true });
  }

  const decide = (o, patch, message) => change(() => put(`/counterpart/obligations/${o.id}`,
    { side: o.side, action: o.action, due: o.due, status: o.status, ...patch }), message);

  // ---------------------------------------------------------------- obligations

  function dueText(o) {
    const n = daysUntil(o.due);
    if (n === 0) return 'Due today';
    return n < 0 ? `${plural(-n, 'day')} overdue` : `Due in ${plural(n, 'day')}`;
  }
  const sideText = (o) => (o.side === 'ME' ? 'You' : o.organisation || 'They');

  function duty(o, { showCase = true } = {}) {
    if (editing === o.id) return dutyForm(o);
    const late = o.status === 'CONFIRMED' && daysUntil(o.due) < 0;
    const buttons = o.status === 'SUGGESTED' ? [
      h('button', { type: 'button', class: 'btn btn-sm btn-primary', onclick: () => decide(o, { status: 'CONFIRMED' }, 'Confirmed') }, icon('check', 'icon-sm'), 'Correct'),
      h('button', { type: 'button', class: 'btn btn-sm', onclick: () => { editing = o.id; render(); $('duty-action').focus(); } }, icon('pencil', 'icon-sm'), 'Change'),
      h('button', { type: 'button', class: 'btn btn-sm btn-ghost', onclick: () => decide(o, { status: 'DISMISSED' }, 'Removed from the list') }, 'Ignore'),
    ] : o.status === 'CONFIRMED' ? [
      h('button', { type: 'button', class: 'btn btn-sm', onclick: () => decide(o, { status: 'DONE' }, 'Marked as done') }, icon('check', 'icon-sm'), 'Done'),
      h('button', { type: 'button', class: 'btn btn-sm btn-ghost', onclick: () => { editing = o.id; render(); $('duty-action').focus(); } }, 'Change'),
    ] : [
      h('button', { type: 'button', class: 'btn btn-sm btn-ghost', onclick: () => decide(o, { status: 'CONFIRMED' }, 'Open again') }, 'Reopen'),
    ];
    return h('li', { class: 'duty', 'data-status': o.status },
      h('div', { class: 'duty-head' },
        h('span', { class: 'duty-side', 'data-side': o.side, text: sideText(o) }),
        h('strong', { class: 'duty-action', text: o.action })),
      h('p', { class: `duty-due${late ? ' late' : ''}` },
        h('time', { datetime: o.due, text: day(o.due) }),
        o.status === 'DONE' ? ' · done' : o.status === 'DISMISSED' ? ' · ignored' : ` · ${dueText(o)}`),
      showCase && o.caseId ? h('p', { class: 'small muted', text: o.caseTitle }) : null,
      h('button', { type: 'button', class: 'quote', title: 'Show this passage in the document', onclick: () => open(o) }, o.action === o.quote ? 'Show in the document' : `“${o.quote}”`),
      h('div', { class: 'duty-actions' }, buttons));
  }

  function dutyForm(o) {
    const submit = (e) => {
      e.preventDefault();
      const form = new FormData(e.target);
      decide(o, { action: form.get('action'), due: form.get('due'), side: form.get('side'), status: 'CONFIRMED' }, 'Saved');
    };
    return h('li', { class: 'duty' }, h('form', { class: 'duty-form', onsubmit: submit },
      h('div', { class: 'field' }, h('label', { for: 'duty-side', text: 'Who has to act?' }),
        h('select', { class: 'select', id: 'duty-side', name: 'side' },
          h('option', { value: 'ME', selected: o.side === 'ME' }, 'I do'),
          h('option', { value: 'THEM', selected: o.side === 'THEM' }, o.organisation || 'They do'))),
      h('div', { class: 'field' }, h('label', { for: 'duty-action', text: 'What?' }),
        h('input', { type: 'text', id: 'duty-action', name: 'action', required: true, value: o.action })),
      h('div', { class: 'field' }, h('label', { for: 'duty-due', text: 'By when?' }),
        h('input', { type: 'date', id: 'duty-due', name: 'due', required: true, value: o.due })),
      h('blockquote', { class: 'quote-text', text: `“${o.quote}”` }),
      h('div', { class: 'duty-actions' },
        h('button', { type: 'submit', class: 'btn btn-sm btn-primary' }, 'Save'),
        h('button', { type: 'button', class: 'btn btn-sm btn-ghost', onclick: () => { editing = null; render(); } }, 'Cancel'))));
  }

  function list(id, title, items, empty, tone) {
    return h('section', { class: 'card duty-list', 'aria-labelledby': id, 'data-tone': tone },
      h('h2', { id }, `${title} `, h('span', { class: 'count', text: String(items.length) })),
      items.length ? h('ul', {}, items.map((o) => duty(o))) : h('p', { class: 'muted small', text: empty }));
  }

  // ---------------------------------------------------------------- home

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
    const text = status.running ? `Sorting ${status.done} of ${status.total}…`
      : last ? `Last run ${fmtDate(status.finishedAt, true)}${last.failed ? `, ${plural(last.failed, 'document')} failed and will be tried again` : ''}`
        : 'New documents are sorted after every scan.';
    return h('div', { class: 'case-run' },
      h('span', { class: 'small muted', role: 'status', text }),
      h('button', { type: 'button', class: 'btn btn-sm', disabled: status.running,
        onclick: () => change(() => api('/counterpart/run', { method: 'POST' })) },
      icon(status.running ? 'loader' : 'refresh', `icon-sm${status.running ? ' spin' : ''}`), status.running ? 'Sorting…' : 'Sort new documents'));
  }

  function home() {
    if (!status.enabled || status.missing) return setup();
    const groups = groupObligations(overview.obligations);
    const openCases = overview.cases.filter((c) => !c.closed);
    const closed = overview.cases.filter((c) => c.closed);
    return [
      runLine(),
      groups.review.length ? h('section', { class: 'card duty-list review', 'aria-labelledby': 'l-review' },
        h('h2', { id: 'l-review' }, 'Please check ', h('span', { class: 'count', text: String(groups.review.length) })),
        h('p', { class: 'muted small', text: 'Found by the AI. Nothing counts as a deadline until you confirm it.' }),
        h('ul', {}, groups.review.map((o) => duty(o)))) : null,
      h('div', { class: 'duty-columns' },
        list('l-overdue', 'Overdue', groups.overdue, 'Nothing is overdue.', 'late'),
        list('l-them', 'Waiting on them', groups.them, 'Nobody owes you anything with a date.', 'them'),
        list('l-me', 'They’re waiting on you', groups.me, 'You have no open deadlines.', 'me')),
      h('section', { 'aria-labelledby': 'l-cases' },
        h('h2', { id: 'l-cases', class: 'case-heading', text: 'Cases' }),
        openCases.length ? h('ul', { class: 'case-list' }, openCases.map(caseRow)) : h('p', { class: 'muted', text: 'No open cases yet.' }),
        closed.length ? h('details', {}, h('summary', { text: plural(closed.length, 'closed case') }), h('ul', { class: 'case-list' }, closed.map(caseRow))) : null,
        overview.unsorted.length ? h('details', {}, h('summary', { text: `${plural(overview.unsorted.length, 'document')} without a case` }),
          h('ol', { class: 'timeline' }, overview.unsorted.map((d) => entry(d, [])))) : null),
    ];
  }

  function caseRow(c) {
    const span = c.firstDate && c.firstDate !== c.lastDate ? `${day(c.firstDate)} – ${day(c.lastDate)}` : day(c.lastDate);
    return h('li', {}, h('button', { type: 'button', class: 'result case-row', onclick: () => navigate({ view: 'cases', caseId: c.id, doc: '', duty: null }) },
      h('span', { class: 'result-icon' }, icon('briefcase')),
      h('span', { class: 'result-body' },
        h('span', { class: 'result-name', text: c.title }),
        h('span', { class: 'result-summary', text: c.organisation }),
        h('span', { class: 'result-meta' }, plural(c.documents, 'document'), h('span', { text: span })))));
  }

  // ---------------------------------------------------------------- one case

  function entry(d, duties) {
    const others = overview.cases.filter((c) => c.id !== d.caseId);
    const move = (e) => {
      const value = e.target.value;
      if (value === 'new') {
        const title = window.prompt('What is the new case about?');
        if (!title || !title.trim()) { e.target.value = ''; return; }
        const organisation = detail ? detail.summary.organisation : window.prompt('Which organisation or person is it with?');
        if (!organisation || !organisation.trim()) { e.target.value = ''; return; }
        sort(d, { organisation, title });
      } else if (value) {
        sort(d, value === 'none' ? {} : { caseId: Number(value) });
      }
    };
    return h('li', { class: 'entry', 'data-mine': String(d.writtenByMe), 'aria-current': state.doc === d.path ? 'true' : null },
      h('p', { class: 'entry-when' }, d.date ? h('time', { datetime: d.date, text: day(d.date) }) : 'No date',
        h('span', { class: 'badge', text: d.writtenByMe ? 'You' : (detail && detail.summary.organisation) || 'They' })),
      h('p', { class: 'entry-matter', text: d.matter || fileName(d.path) }),
      duties.length ? h('ul', { class: 'entry-duties' }, duties.map((o) => duty(o, { showCase: false }))) : null,
      h('div', { class: 'entry-actions' },
        d.available ? h('button', { type: 'button', class: 'btn btn-sm btn-ghost', onclick: () => navigate({ view: 'cases', caseId: d.caseId, doc: d.path, duty: null }) },
          icon(fileIcon(d.path), 'icon-sm'), fileName(d.path)) : h('span', { class: 'small muted', text: `${fileName(d.path)} (file no longer there)` }),
        h('select', { class: 'select select-sm', 'aria-label': `Move ${fileName(d.path)} to another case`, onchange: move },
          h('option', { value: '' }, 'Move to…'),
          h('option', { value: 'new' }, 'A new case'),
          d.caseId ? h('option', { value: 'none' }, 'No case') : null,
          others.map((c) => h('option', { value: String(c.id) }, `${c.organisation}: ${c.title}`)))));
  }

  async function sort(d, target) {
    const wasLast = detail && detail.documents.length === 1;
    await change(async () => {
      await put(`/counterpart/documents/case?path=${enc(d.path)}`, target);
      if (wasLast) Object.assign(state, { caseId: null, doc: '', duty: null }); // the empty case is gone
    }, 'Document moved');
    if (wasLast) navigate({ caseId: null, doc: '', duty: null }, { push: false });
  }

  function caseHead() {
    const c = detail.summary;
    const save = (patch, message) => change(() => put(`/counterpart/cases/${c.id}`,
      { organisation: c.organisation, title: c.title, closed: c.closed, ...patch }), message);
    if (renaming) {
      return h('form', { class: 'card case-head case-form', onsubmit: (e) => {
        e.preventDefault();
        const form = new FormData(e.target);
        save({ title: form.get('title'), organisation: form.get('organisation') }, 'Saved');
      } },
      h('div', { class: 'field' }, h('label', { for: 'case-title', text: 'What is it about?' }), h('input', { type: 'text', id: 'case-title', name: 'title', required: true, maxlength: 300, value: c.title })),
      h('div', { class: 'field' }, h('label', { for: 'case-org', text: 'With whom?' }), h('input', { type: 'text', id: 'case-org', name: 'organisation', required: true, maxlength: 300, value: c.organisation })),
      h('div', { class: 'duty-actions' }, h('button', { type: 'submit', class: 'btn btn-sm btn-primary' }, 'Save'),
        h('button', { type: 'button', class: 'btn btn-sm btn-ghost', onclick: () => { renaming = false; render(); } }, 'Cancel')));
    }
    const references = [...new Set(detail.documents.flatMap((d) => d.references))];
    return h('div', { class: 'card case-head' },
      h('div', {},
        h('p', { class: 'muted', text: c.organisation }),
        h('h2', {}, c.title, c.closed ? h('span', { class: 'badge', text: 'Closed' }) : null),
        references.length ? h('p', { class: 'small muted', text: `Reference: ${references.join(', ')}` }) : null),
      h('div', { class: 'duty-actions' },
        h('button', { type: 'button', class: 'btn btn-sm', onclick: () => { renaming = true; render(); $('case-title').focus(); } }, icon('pencil', 'icon-sm'), 'Rename'),
        h('button', { type: 'button', class: 'btn btn-sm', onclick: () => save({ closed: !c.closed }, c.closed ? 'Case reopened' : 'Case closed') }, c.closed ? 'Reopen case' : 'Close case')));
  }

  function sourcePane() {
    if (!source) return null;
    const original = `/files/original?path=${enc(source.path)}`;
    const name = fileName(source.path);
    const ext = name.split('.').pop().toLowerCase();
    return h('aside', { class: 'card source-pane', 'aria-label': `Document ${name}` },
      h('div', { class: 'source-head' },
        h('h3', { text: name }),
        h('a', { class: 'btn btn-sm', href: original, target: '_blank', rel: 'noopener' }, icon('external', 'icon-sm'), 'Original'),
        h('button', { type: 'button', class: 'icon-btn', 'aria-label': 'Close document', onclick: () => navigate({ doc: '', duty: null }) }, icon('x'))),
      source.error ? h('p', { class: 'field-error', role: 'alert', text: source.error.message })
        : h('div', { class: 'text-view', tabindex: '0', role: 'region', 'aria-label': 'Extracted text' },
          highlightParts(source.text, source.highlights).map((p) => (p.id ? h('mark', { 'data-active': String(p.id === state.duty), text: p.text }) : p.text))),
      !source.error && IMAGE_EXT.includes(ext) ? h('img', { class: 'source-image', src: original, alt: `Original of ${name}`, loading: 'lazy' }) : null);
  }

  function casePage() {
    const duties = detail.obligations.filter((o) => o.status !== 'DISMISSED');
    return [
      caseHead(),
      h('ol', { class: 'timeline' }, detail.documents.map((d) => entry(d, duties.filter((o) => o.path === d.path)))),
    ];
  }

  // ---------------------------------------------------------------- render

  function render() {
    if (!visible()) return;
    if (error) {
      mount(body(), h('div', { class: 'state', role: 'alert' },
        h('div', { class: 'state-icon err' }, icon('alert', 'icon-lg')),
        h('h2', { text: error.status === 404 ? 'This case no longer exists' : 'Could not load your cases' }),
        h('p', { text: error.message }),
        h('div', { class: 'state-actions' }, error.status === 404
          ? h('button', { class: 'btn btn-primary', type: 'button', onclick: () => navigate({ caseId: null, doc: '', duty: null }) }, 'All cases')
          : h('button', { class: 'btn btn-primary', type: 'button', onclick: load }, icon('refresh'), 'Try again'))));
      return;
    }
    if (!status || !overview || (state.caseId && !detail)) {
      mount(body(), h('div', { class: 'skeleton', 'aria-hidden': 'true' }, h('div', { class: 'skeleton-row' }), h('div', { class: 'skeleton-row' })));
      return;
    }
    const inside = state.caseId || state.doc;
    const pane = sourcePane();
    mount(body(),
      inside ? h('button', { type: 'button', class: 'btn btn-ghost btn-sm case-back', onclick: () => navigate({ caseId: null, doc: '', duty: null }) }, icon('arrow-left', 'icon-sm'), 'All cases') : null,
      h('div', { class: `case-layout${pane ? ' has-source' : ''}` },
        h('div', { class: 'case-main' }, state.caseId ? casePage() : state.doc ? null : home()), pane));
    if (pane && justOpened && window.matchMedia('(max-width: 959px)').matches) pane.scrollIntoView({ block: 'start' });
    justOpened = false;
    const active = body().querySelector('mark[data-active="true"]');
    if (active) {
      const box = active.closest('.text-view');
      box.scrollTop += active.getBoundingClientRect().top - box.getBoundingClientRect().top - 60;
    }
  }

  return {
    show() {
      editing = null;
      renaming = false;
      if (detail && detail.summary.id !== state.caseId) detail = null;
      if (source && source.path !== state.doc) source = null;
      if (!state.caseId) detail = null;
      render();
      load();
    },
    hide() { clearTimeout(timer); seq++; },
  };
}
