// What the record says about organisations over time. Pure functions: no model, no guesses, only dates and sums.

const DAY = 86400000;
const LEGAL_FORMS = new Set(['gmbh', 'ag', 'kg', 'ohg', 'ug', 'gbr', 'ev', 'eg', 'mbh', 'co', 'cokg', 'ltd', 'limited', 'inc', 'llc', 'plc', 'corp', 'und', 'and', 'the', 'se']);

/** The same key for "Hausverwaltung Lindner GmbH" and "Lindner Hausverwaltung". */
export function organisationKey(name) {
  const words = name.toLowerCase().replace(/e\.\s?v\./g, 'ev').match(/[\p{L}\d]+/gu) || [];
  const kept = words.filter((w) => !LEGAL_FORMS.has(w));
  return [...new Set(kept.length ? kept : words)].sort().join(' ');
}

const daysBetween = (from, to) => Math.round((new Date(`${to}T00:00:00Z`) - new Date(`${from}T00:00:00Z`)) / DAY);

function median(numbers) {
  if (!numbers.length) return null;
  const sorted = [...numbers].sort((a, b) => a - b);
  const middle = sorted.length >> 1;
  return sorted.length % 2 ? sorted[middle] : Math.round((sorted[middle - 1] + sorted[middle]) / 2);
}

/** Days until the other side wrote back. Several letters in a row count from the first one. */
export function replyTimes(events) {
  const times = [];
  let asked = null;
  for (const e of events) {
    if (e.mine) asked = asked || e.date;
    else if (asked) { times.push(daysBetween(asked, e.date)); asked = null; }
  }
  return times;
}

/** One entry per organisation: dates kept, delay, reply time and what is still owed; the least reliable first. */
export function trackRecords({ cases, events, obligations }, today) {
  const byKey = new Map();
  for (const c of cases) {
    const key = organisationKey(c.organisation);
    if (!byKey.has(key)) byKey.set(key, { name: c.organisation, cases: [] });
    byKey.get(key).cases.push(c);
  }
  return [...byKey.values()].map(({ name, cases: own }) => {
    const ids = new Set(own.map((c) => c.id));
    const delays = obligations.filter((o) => o.side === 'THEM' && ids.has(o.caseId)).flatMap((o) => {
      const promised = o.firstDue || o.due;
      const over = o.status === 'DONE' ? o.doneOn || promised : promised < today ? today : null;
      return over ? [Math.max(0, daysBetween(promised, over))] : [];
    });
    const replies = own.flatMap((c) => replyTimes(events.filter((e) => e.caseId === c.id)));
    const kept = delays.filter((d) => d === 0).length;
    const late = delays.filter((d) => d > 0);
    return { name, cases: own, dates: delays.length, kept, delay: median(late), replies: replies.length, reply: median(replies) };
  }).sort((a, b) => (b.dates - b.kept) - (a.dates - a.kept) || b.dates - a.dates || b.cases.length - a.cases.length || a.name.localeCompare(b.name));
}

/** Open cases in which the user wrote last and nothing came back; those with an agreed date are on the ledger already. */
export function silentCases({ cases, events, obligations }, today, minDays = 14) {
  return cases.filter((c) => !c.closed).flatMap((c) => {
    const last = events.filter((e) => e.caseId === c.id).at(-1);
    const dated = obligations.some((o) => o.caseId === c.id && o.side === 'THEM' && o.status === 'CONFIRMED');
    const days = last && last.mine && !dated ? daysBetween(last.date, today) : 0;
    return days >= minDays ? [{ case: c, days }] : [];
  }).sort((a, b) => b.days - a.days);
}

/** Cases with letters that turned up after the given moment, newest first. */
export function newsSince({ cases, events }, since) {
  return cases.flatMap((c) => {
    const fresh = events.filter((e) => e.caseId === c.id && !e.mine && e.seenAt && e.seenAt > since);
    return fresh.length ? [{ case: c, count: fresh.length, seenAt: fresh.map((e) => e.seenAt).sort().at(-1) }] : [];
  }).sort((a, b) => b.seenAt.localeCompare(a.seenAt));
}
