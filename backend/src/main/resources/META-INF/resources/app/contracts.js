// Contract radar: which contracts run on by themselves, and the last day to cancel each of them. The server works out
// all dates; nothing here comes from the model without the user having confirmed it.
import { composeCancellation, guessLanguage } from './letter.js';

const MONTHS = { MONTH: 1, QUARTER: 3, HALF_YEAR: 6, YEAR: 12 };
const EVERY = { MONTH: 'per month', QUARTER: 'per quarter', HALF_YEAR: 'every six months', YEAR: 'per year' };
const CANCEL_TO = { ANY_DAY: 'any day', MONTH_END: 'the end of a month', QUARTER_END: 'the end of a quarter', YEAR_END: 'the end of a year' };
/** From here on the last day to cancel is worth a mention on the overview. */
const SOON_DAYS = 45;

/** "P14D" -> { count: 14, unit: 'D' }; weeks are stored as days, years as months. */
export function parsePeriod(iso) {
  const m = /^P(?:(\d+)Y)?(?:(\d+)M)?(?:(\d+)D)?$/.exec(iso || '');
  if (!m) return null;
  const [years, months, days] = [1, 2, 3].map((i) => Number(m[i] || 0));
  if (years || months) return { count: 12 * years + months, unit: 'M' };
  return days && days % 7 === 0 && days !== 14 ? { count: days / 7, unit: 'W' } : { count: days, unit: 'D' };
}

export function periodText(iso) {
  const p = parsePeriod(iso);
  if (!p) return '';
  const name = { D: 'day', W: 'week', M: 'month' }[p.unit];
  return `${p.count} ${name}${p.count === 1 ? '' : 's'}`;
}

/** What the running contracts cost in a month, per currency. */
export function monthlyCost(contracts) {
  const sums = new Map();
  for (const c of contracts) if (c.amount != null) sums.set(c.currency, (sums.get(c.currency) || 0) + Number(c.amount) / MONTHS[c.every]);
  return [...sums].map(([currency, amount]) => ({ currency, amount }));
}

/** Splits contracts by what the user can do about them; those to cancel are sorted by their last day. */
export function groupContracts(contracts, today) {
  const running = contracts.filter((c) => c.status === 'CONFIRMED');
  const over = (c) => c.outlook.endsOn && c.outlook.endsOn < today;
  return {
    review: contracts.filter((c) => c.status === 'SUGGESTED'),
    dated: running.filter((c) => c.outlook.cancelBy).sort((a, b) => a.outlook.cancelBy.localeCompare(b.outlook.cancelBy)),
    incomplete: running.filter((c) => c.outlook.missing),
    free: running.filter((c) => !c.outlook.cancelBy && !c.outlook.missing && !over(c)),
    ended: contracts.filter((c) => c.status === 'CANCELLED' || (c.status === 'CONFIRMED' && !c.outlook.missing && !c.outlook.cancelBy && over(c))),
  };
}

/** The next twelve months with the contracts whose last day to cancel falls into each. */
export function yearAhead(dated, today) {
  const [year, month] = today.split('-').map(Number);
  return Array.from({ length: 12 }, (_, i) => {
    const key = `${year + Math.floor((month - 1 + i) / 12)}-${String(((month - 1 + i) % 12) + 1).padStart(2, '0')}`;
    return { key, contracts: dated.filter((c) => c.outlook.cancelBy.startsWith(key)) };
  });
}

/** @param ui helpers shared with the case pages: ask, change, button, day, money, daysUntil, isoDay, letterSheet, ... */
export function createContracts({ $, h, api, plural, state, go, ui }) {
  const { ask, change, button, day, money, daysUntil, isoDay, inDays, today, send, monogram, letterSheet } = ui;
  const now = () => isoDay(today());
  const url = (path = '') => `/counterpart/contracts${path}?today=${now()}`;
  const load = () => api(url());

  const values = (c) => ({ organisation: c.organisation, name: c.name, startsOn: c.startsOn, endsOn: c.endsOn, term: c.term, notice: c.notice, renewal: c.renewal,
    continuation: c.continuation, cancelTo: c.cancelTo, amount: c.amount, currency: c.currency, every: c.every, status: c.status, cancelledOn: c.cancelledOn });
  const save = (c, patch = {}) => send('PUT', url(`/${c.id}`), { ...values(c), ...patch });
  const decide = (c, patch, message) => change(() => save(c, patch), message, () => save(c));

  // ---------------------------------------------------------------- the form

  const months = (iso) => { const p = parsePeriod(iso); return p && p.unit === 'M' ? p.count : ''; };
  /** Terms are asked for in months; one written in days stays as it is until a number of months is entered. */
  const monthsOr = (entered, before) => (entered === '' ? (months(before) === '' ? before || null : null) : `P${entered}M`);

  function fields(c) {
    const notice = parsePeriod(c.notice) || { count: '', unit: 'M' };
    return [
      { name: 'organisation', label: 'With whom?', value: c.organisation },
      { name: 'name', label: 'What for?', value: c.name },
      { name: 'startsOn', label: 'Start of the contract', type: 'date', value: c.startsOn, required: false },
      { name: 'term', label: 'First term in months (empty if there is none)', type: 'number', min: '1', max: '600', value: months(c.term), required: false },
      { name: 'endsOn', label: 'End of the first term, if you know the day', type: 'date', value: c.endsOn, required: false },
      { name: 'continuation', label: 'If nobody cancels', value: c.continuation, options: [['RENEWS', 'it is renewed for another fixed term'], ['OPEN', 'it runs on until someone cancels'], ['ENDS', 'it ends by itself']] },
      { name: 'renewal', label: 'Renewed by how many months?', type: 'number', min: '1', max: '600', value: months(c.renewal), required: false },
      { name: 'count', label: 'Notice period (0 = at any time)', type: 'number', min: '0', max: '999', value: notice.count, required: false },
      { name: 'unit', label: 'Notice period in', value: notice.unit, options: [['D', 'days'], ['W', 'weeks'], ['M', 'months']] },
      { name: 'cancelTo', label: 'Without a fixed term it can end on', value: c.cancelTo, options: Object.entries(CANCEL_TO) },
      { name: 'amount', label: 'Price (optional)', type: 'number', step: '0.01', min: '0', max: '999999999', value: c.amount, required: false },
      { name: 'every', label: 'Paid', value: c.every || 'MONTH', options: Object.entries(EVERY) },
      { name: 'currency', label: 'Currency', value: c.currency || 'EUR', options: [...new Set(['EUR', 'CHF', 'USD', 'GBP', c.currency].filter(Boolean))].map((x) => [x, x]) },
    ];
  }

  function entered(v, c) {
    const priced = v.amount !== '';
    return { organisation: v.organisation, name: v.name, startsOn: v.startsOn || null, endsOn: v.endsOn || null, term: monthsOr(v.term, c.term),
      continuation: v.continuation, renewal: v.continuation === 'RENEWS' ? monthsOr(v.renewal, c.renewal) : null,
      notice: v.count === '' ? null : `P${v.count}${v.unit}`, cancelTo: v.cancelTo,
      amount: priced ? Number(v.amount) : null, currency: priced ? v.currency : null, every: priced ? v.every : null };
  }

  /** Asks until the entries make sense, and keeps what was typed. */
  async function form(title, submit, contract) {
    let c = contract;
    let hint = contract.quotes?.length ? contract.quotes.map((q) => `“${q}”`).join(' ') : 'You find these in the contract or the order confirmation.';
    for (;;) {
      const v = await ask({ title, submit, hint, fields: fields(c) });
      if (!v) return null;
      const next = entered(v, c);
      const problem = next.continuation === 'RENEWS' && !next.renewal ? 'Please say by how many months it is renewed.'
        : next.startsOn && next.endsOn && next.endsOn < next.startsOn ? 'The end is before the start. Please check the dates.' : null;
      if (!problem) return next;
      c = { ...c, ...next };
      hint = problem;
    }
  }

  async function edit(c) {
    const v = await form('Change this contract', 'Save', c);
    if (v) decide(c, { ...v, status: c.status === 'SUGGESTED' ? 'CONFIRMED' : c.status }, 'Saved');
  }

  async function add() {
    const v = await form('Add a contract', 'Add', { organisation: '', name: '', continuation: 'RENEWS', cancelTo: 'ANY_DAY' });
    if (v) change(() => send('POST', url(), { ...v, status: 'CONFIRMED' }), 'Contract added');
  }

  async function markCancelled(c) {
    const v = await ask({ title: 'When did you cancel?', hint: `${c.organisation}, ${c.name}`, submit: 'Cancelled', fields: [{ name: 'on', label: 'Date', type: 'date', value: now(), max: now() }] });
    if (v) decide(c, { status: 'CANCELLED', cancelledOn: v.on }, 'Marked as cancelled');
  }

  async function remove(c) {
    const v = await ask({ title: 'Delete this contract?', hint: `${c.organisation}, ${c.name} was added by you. This cannot be undone.`, submit: 'Delete', danger: true, fields: [] });
    if (v) change(() => api(`/counterpart/contracts/${c.id}`, { method: 'DELETE' }), 'Contract deleted');
  }

  // ---------------------------------------------------------------- the list

  const until = (iso) => { const n = daysUntil(iso); return n === 0 ? 'today' : n === 1 ? 'tomorrow' : n < 0 ? `${plural(-n, 'day')} ago` : `in ${plural(n, 'day')}`; };
  const isSoon = (c) => c.outlook.cancelBy && daysUntil(c.outlook.cancelBy) <= SOON_DAYS;

  function headline(c) {
    const { cancelBy, endsOn, missing } = c.outlook;
    if (c.status === 'CANCELLED') return endsOn && endsOn >= now() ? `Cancelled, runs until ${day(endsOn)}` : 'Cancelled';
    if (missing === 'START') return 'Start date missing';
    if (missing === 'NOTICE') return 'Notice period missing';
    if (cancelBy) return `Cancel by ${day(cancelBy)}`;
    if (c.continuation === 'ENDS') return `${endsOn < now() ? 'Ended' : 'Ends'} on ${day(endsOn)}`;
    return 'Can be cancelled at any time';
  }

  function explain(c) {
    const { cancelBy, endsOn, missing } = c.outlook;
    if (c.status === 'CANCELLED') return c.cancelledOn ? `You cancelled on ${day(c.cancelledOn)}.` : '';
    if (missing) return missing === 'START' ? 'Without it the last day to cancel cannot be worked out.' : 'Look for it in the contract, so that the last day to cancel can be worked out.';
    if (c.continuation === 'ENDS') return 'It ends by itself. There is nothing to do.';
    if (!cancelBy) return `If you cancel today, it ends on ${day(endsOn)}.`;
    const after = c.continuation === 'RENEWS' ? `Otherwise it is renewed by ${periodText(c.renewal)}.` : 'Otherwise it runs on.';
    return `It then ends on ${day(endsOn)}. ${after}`;
  }

  function terms(c) {
    return [
      c.startsOn ? `since ${day(c.startsOn)}` : null, c.term ? `first term ${periodText(c.term)}` : null,
      c.notice ? (parsePeriod(c.notice).count ? `notice ${periodText(c.notice)}${c.cancelTo === 'ANY_DAY' ? '' : ` to ${CANCEL_TO[c.cancelTo]}`}` : 'no notice period') : null,
    ].filter(Boolean).join(' · ');
  }

  const showQuote = (c) => go({ act: 'contracts', doc: c.path, duty: -c.id });

  function item(c) {
    const actions = c.status === 'SUGGESTED' ? [
      button('Correct', 'check', () => decide(c, { status: 'CONFIRMED' }, 'Contract is on the radar'), 'btn-primary'),
      button('Change', 'pencil', () => edit(c)),
      button('Ignore', null, () => decide(c, { status: 'DISMISSED' }, 'Ignored'), 'btn-ghost'),
    ] : c.status === 'CANCELLED' ? [button('Not cancelled after all', null, () => decide(c, { status: 'CONFIRMED', cancelledOn: null }, 'Back on the radar'), 'btn-ghost')] : [
      c.outlook.missing ? button('Fill in', 'pencil', () => edit(c), 'btn-primary') : null,
      c.continuation === 'ENDS' ? null : button('Write a cancellation', 'send', () => go({ act: 'cancel', duty: -c.id }), isSoon(c) ? 'btn-primary' : ''),
      c.continuation === 'ENDS' ? null : button('I have cancelled', 'check', () => markCancelled(c), 'btn-ghost'),
      c.outlook.missing ? null : button('Change', null, () => edit(c), 'btn-ghost'),
      c.path ? button('Not a contract', null, () => decide(c, { status: 'DISMISSED' }, 'Taken off the radar'), 'btn-ghost') : button('Delete', null, () => remove(c), 'btn-ghost'),
    ];
    return h('li', { class: 'contract', 'data-soon': String(Boolean(isSoon(c) && c.status === 'CONFIRMED')) },
      h('span', { class: 'monogram', 'aria-hidden': 'true', text: monogram(c.organisation) }),
      h('div', { class: 'contract-body' },
        h('h3', { text: c.name }),
        h('p', { class: 'small muted' }, c.organisation, c.amount != null ? [' · ', h('span', { class: 'amount', text: money(c.amount, c.currency) }), ` ${EVERY[c.every]}`] : null),
        h('p', { class: 'contract-when' }, h('strong', { text: headline(c) }), c.outlook.cancelBy && c.status !== 'CANCELLED' ? ` · ${until(c.outlook.cancelBy)}` : null),
        h('p', { class: 'small', text: explain(c) }),
        terms(c) ? h('p', { class: 'small muted', text: terms(c) }) : null,
        c.quotes.length ? h('details', {}, h('summary', { text: 'What the document says' }), c.quotes.map((q) => h('button', { type: 'button', class: 'quote', title: 'Show this passage in the document', onclick: () => showQuote(c) }, h('span', { text: q })))) : null,
        h('div', { class: 'duty-actions' }, actions)));
  }

  const section = (id, title, items, hint) => (items.length ? h('section', { 'aria-labelledby': id },
    h('h2', { id, text: title }), hint ? h('p', { class: 'small muted', text: hint }) : null, h('ul', { class: 'contract-list' }, items.map(item))) : null);

  function year(dated) {
    const label = new Intl.DateTimeFormat(undefined, { month: 'short', year: 'numeric' });
    return h('section', { 'aria-labelledby': 'l-year' }, h('h2', { id: 'l-year', text: 'Last days to cancel in the next twelve months' }),
      h('ol', { class: 'year' }, yearAhead(dated, now()).map((m) => h('li', { 'data-empty': String(!m.contracts.length) },
        h('span', { class: 'year-month', text: label.format(new Date(`${m.key}-01T00:00:00`)) }),
        m.contracts.map((c) => h('button', { type: 'button', class: 'year-mark', 'data-soon': String(isSoon(c)), title: `${c.name}: cancel by ${day(c.outlook.cancelBy)}`, onclick: () => go({ act: 'cancel', duty: -c.id }) },
          h('strong', { text: String(Number(c.outlook.cancelBy.slice(8))) }), h('span', { text: c.organisation })))))));
  }

  function page(contracts) {
    const g = groupContracts(contracts, now());
    const costs = monthlyCost([...g.dated, ...g.incomplete, ...g.free]);
    const next = g.dated[0];
    const running = g.dated.length + g.incomplete.length + g.free.length;
    return h('div', { class: 'contracts' },
      h('div', { class: 'case-heading' },
        h('div', {}, h('h2', { text: next ? `Next: ${next.organisation}, cancel by ${day(next.outlook.cancelBy)}` : 'Your contracts' }),
          h('p', { class: 'muted', text: running ? [plural(running, 'running contract'), ...costs.map((s) => `${money(s.amount, s.currency)} per month`)].join(' · ')
            : 'Contracts found in your documents turn up here. You can also add one yourself.' })),
        h('div', { class: 'case-heading-tools' }, button('Add a contract', 'plus', add))),
      g.dated.length ? year(g.dated) : null,
      section('l-check', `${plural(g.review.length, 'contract')} to check`, g.review, 'Found by the AI model. The passages are proven to be in the document; please compare them before you rely on a date.'),
      section('l-dated', 'Cancel in time', g.dated),
      section('l-missing', 'Something is missing', g.incomplete),
      section('l-free', 'No date to miss', g.free),
      g.ended.length ? h('details', {}, h('summary', { text: `${plural(g.ended.length, 'contract')} cancelled or over` }), h('ul', { class: 'contract-list' }, g.ended.map(item))) : null,
      h('p', { class: 'small muted', text: 'The dates follow from what the documents say. The law often gives you more rights, such as a shorter notice period or a special right to cancel after a price rise.' }));
  }

  /** Confirmed contracts whose last day is near, and whether there is something to check; for the overview. */
  function news(contracts) {
    const g = groupContracts(contracts, now());
    return { soon: g.dated.filter(isSoon), review: g.review.length };
  }

  // ---------------------------------------------------------------- the cancellation

  function cancelPage(contracts, detail, me) {
    const c = contracts.find((x) => x.id === -state.duty);
    if (!c) return h('div', { class: 'state' }, h('h2', { text: 'This contract no longer exists' }));
    const own = detail && detail.summary.id === c.caseId ? detail : null;
    const references = own ? [...new Set(own.documents.filter((d) => d.path === c.path).flatMap((d) => d.references))] : [];
    const settings = { language: guessLanguage(c.quotes.join(' ') || c.name) };
    const subject = h('input', { type: 'text', id: 'letter-subject' });
    const text = h('textarea', { id: 'letter-text', class: 'paper letter-text', rows: 18, spellcheck: 'false' });
    let written = '';
    const write = (patch = {}) => {
      if (text.value !== written && !window.confirm('Write the letter again? Your own changes to the text will be lost.')) return false;
      Object.assign(settings, patch);
      const draft = composeCancellation({ ...settings, me, name: c.name, references, endsOn: c.outlook.cancelBy ? c.outlook.endsOn : null });
      subject.value = draft.subject;
      text.value = draft.body;
      written = text.value;
      return true;
    };
    write();
    const answerBy = inDays(14);
    const sent = async () => {
      const ok = await change(async () => {
        if (own) {
          await send('POST', `/counterpart/cases/${c.caseId}/notes`, { kind: 'LETTER', date: now(), text: `${subject.value}\n\n${text.value}` });
          await send('POST', `/counterpart/cases/${c.caseId}/obligations`, { side: 'THEM', status: 'CONFIRMED', due: answerBy,
            action: settings.language === 'de' ? 'Kündigung schriftlich bestätigen' : 'confirm the cancellation in writing' });
        }
        await save(c, { status: 'CANCELLED', cancelledOn: now() });
      }, own ? `Recorded. Their confirmation is due by ${day(answerBy)}.` : 'Recorded.');
      if (ok) go({ act: 'contracts' });
    };
    return h('div', { class: 'letter' },
      h('section', { class: 'letter-settings', 'aria-label': 'Settings' },
        h('h2', { text: `Cancel ${c.name}` }),
        h('p', { class: 'contract-when' }, h('strong', { text: headline(c) }), c.outlook.cancelBy ? ` · ${until(c.outlook.cancelBy)}` : null),
        h('p', { class: 'small', text: explain(c) }),
        h('p', { class: 'muted small', text: 'The letter must have arrived by that day, not just been sent. Add your customer number and address, and check whether the contract asks for a certain form. This is a template, not legal advice.' }),
        h('div', { class: 'field' }, h('span', { class: 'label', text: 'Language' }), h('div', { class: 'segmented', role: 'radiogroup', 'aria-label': 'Language' }, [['en', 'English'], ['de', 'Deutsch']].map(([value, label]) => [
          h('input', { type: 'radio', name: 'language', id: `language-${value}`, value, checked: settings.language === value, onchange: () => { if (!write({ language: value })) $(`language-${settings.language}`).checked = true; } }),
          h('label', { for: `language-${value}`, text: label })])))),
      letterSheet(subject, text, sent, own ? '“I have sent it” keeps the letter in the case, asks for their confirmation within two weeks and takes the contract off the radar. Quanta itself sends nothing.'
        : '“I have sent it” takes the contract off the radar. Quanta itself sends nothing.', own && own.contact));
  }

  return { load, page, cancelPage, news, until };
}
