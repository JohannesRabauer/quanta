// Writes a reminder from the record of a case. Plain templates on purpose: a letter that quotes someone must not
// contain a single word a model made up.

const LOCALE = { de: 'de-DE', en: 'en-GB' };

export function longDate(iso, language) {
  return new Intl.DateTimeFormat(LOCALE[language], { dateStyle: 'long' }).format(new Date(`${iso}T00:00:00`));
}

export function guessLanguage(text) {
  const words = text.toLowerCase().match(/\p{L}+/gu) || [];
  const count = (list) => words.filter((w) => list.includes(w)).length;
  const german = count(['der', 'die', 'das', 'und', 'bis', 'wir', 'sie', 'ihnen', 'ich', 'bitte', 'zum', 'den', 'innerhalb', 'von', 'ihre', 'ihren']) + (/[äöüß]/i.test(text) ? 2 : 0);
  const english = count(['the', 'and', 'by', 'we', 'you', 'your', 'will', 'to', 'please', 'of', 'within', 'my']);
  return german > english ? 'de' : 'en';
}

const TEXTS = {
  en: {
    subject: { friendly: 'Reminder', firm: 'Missed deadline', final: 'Final reminder' },
    waiting: 'Request',
    greeting: 'Dear Sir or Madam,',
    intro: { friendly: 'I am writing about the matter above and would like to ask how things stand.', firm: 'I am writing about the matter above. According to my records it is still open.', final: 'I have asked about the matter above before. It is still not settled.' },
    theyWrote: (date) => (date ? `On ${date} you wrote:` : 'You wrote:'),
    iWrote: (date) => (date ? `On ${date} I wrote to you:` : 'I wrote to you:'),
    agreed: (action, date) => `Agreed for ${date}: ${action}.`,
    late: (date, days) => `This was due on ${date}, ${days} ${days === 1 ? 'day' : 'days'} ago. I have not seen it happen.`,
    dueToday: (date) => `This is due today, ${date}.`,
    open: (date) => `This is due on ${date}.`,
    demand: {
      friendly: (date) => `Could you please take care of this by ${date}, or let me know when I can expect it?`,
      firm: (date) => `Please settle this by ${date} and confirm it to me in writing.`,
      final: (date) => `I am setting a final deadline of ${date}. If it passes as well, I will take further steps without another reminder.`,
    },
    crossed: 'If this has crossed with your reply, please disregard this letter.',
    bye: 'Yours faithfully',
    reference: 'Reference',
    marks: ['“', '”'],
  },
  de: {
    subject: { friendly: 'Erinnerung', firm: 'Versäumte Frist', final: 'Letzte Erinnerung' },
    waiting: 'Anfrage',
    greeting: 'Sehr geehrte Damen und Herren,',
    intro: { friendly: 'ich melde mich in der oben genannten Sache und möchte nach dem Stand fragen.', firm: 'ich melde mich in der oben genannten Sache. Nach meinen Unterlagen ist sie noch offen.', final: 'ich habe in der oben genannten Sache bereits nachgefragt. Sie ist noch immer nicht erledigt.' },
    theyWrote: (date) => (date ? `Am ${date} haben Sie geschrieben:` : 'Sie haben geschrieben:'),
    iWrote: (date) => (date ? `Am ${date} habe ich Ihnen geschrieben:` : 'Ich habe Ihnen geschrieben:'),
    agreed: (action, date) => `Vereinbart zum ${date}: ${action}.`,
    late: (date, days) => `Fällig war das am ${date}, also vor ${days} ${days === 1 ? 'Tag' : 'Tagen'}. Geschehen ist nach meinem Stand nichts.`,
    dueToday: (date) => `Fällig ist das heute, am ${date}.`,
    open: (date) => `Fällig ist das am ${date}.`,
    demand: {
      friendly: (date) => `Könnten Sie das bitte bis zum ${date} erledigen oder mir sagen, wann ich damit rechnen kann?`,
      firm: (date) => `Bitte erledigen Sie das bis zum ${date} und bestätigen Sie es mir schriftlich.`,
      final: (date) => `Ich setze Ihnen eine letzte Frist bis zum ${date}. Verstreicht auch sie, werde ich ohne weitere Erinnerung die nächsten Schritte einleiten.`,
    },
    crossed: 'Sollte sich dieses Schreiben mit Ihrer Antwort überschnitten haben, betrachten Sie es bitte als gegenstandslos.',
    bye: 'Mit freundlichen Grüßen',
    reference: 'Zeichen',
    marks: ['„', '“'],
  },
};

/**
 * @param items obligations of the other side: action, due, quote, documentDate, days (late, negative if not yet due),
 *              byMe (whether the quote is from the user's own letter)
 */
export function composeLetter({ language, tone, due, me, title, references = [], items }) {
  const t = TEXTS[language];
  const date = (iso) => (iso ? longDate(iso, language) : null);
  const late = items.some((o) => o.days > 0);
  const points = items.map((o) => {
    const status = o.days > 0 ? t.late(date(o.due), o.days) : o.days === 0 ? t.dueToday(date(o.due)) : t.open(date(o.due));
    if (!o.quote) return `${t.agreed(o.action, date(o.due))}${o.days > 0 ? `\n${status}` : ''}`;
    const words = o.quote.replace(/\s+/g, ' ').trim();
    return `${o.byMe ? t.iWrote(date(o.documentDate)) : t.theyWrote(date(o.documentDate))}\n${t.marks[0]}${words}${t.marks[1]}\n${status}`;
  });
  const kind = tone === 'firm' && !late ? t.waiting : t.subject[tone];
  return {
    subject: `${kind}: ${title}${references.length ? ` (${t.reference} ${references.join(', ')})` : ''}`,
    body: [t.greeting, t.intro[tone], ...points, t.demand[tone](date(due)), tone === 'final' ? null : t.crossed, `${t.bye}\n${me || ''}`.trim()].filter(Boolean).join('\n\n'),
  };
}
