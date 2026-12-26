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

const REQUEST = {
  en: {
    subject: 'Request for access to my personal data (Article 15 GDPR)',
    body: (references, due) => ['Dear Sir or Madam,',
      `please tell me whether you process personal data about me${references ? ` (your reference: ${references})` : ''}. If you do, I ask for access to this data under Article 15 GDPR and for the information listed there, in particular:`,
      '- the purposes of the processing and the categories of data\n- the recipients to whom my data has been or will be disclosed\n- how long it will be stored, or how that is decided\n- where the data comes from, if not from me\n- whether there is automated decision-making, including profiling, and the logic involved',
      'Please also send me a copy of the data under Article 15(3) GDPR, including internal notes about me and recorded correspondence.',
      `Article 12(3) GDPR gives you one month from receipt to answer. I have noted ${due} for this.`],
  },
  de: {
    subject: 'Auskunft über meine personenbezogenen Daten (Art. 15 DSGVO)',
    body: (references, due) => ['Sehr geehrte Damen und Herren,',
      `bitte teilen Sie mir mit, ob Sie personenbezogene Daten über mich verarbeiten${references ? ` (Ihr Zeichen: ${references})` : ''}. Falls ja, bitte ich um Auskunft über diese Daten nach Art. 15 DSGVO und um die dort genannten Informationen, insbesondere:`,
      '- die Verarbeitungszwecke und die Kategorien der Daten\n- die Empfänger, denen meine Daten offengelegt wurden oder noch werden\n- die Dauer der Speicherung oder die Kriterien dafür\n- die Herkunft der Daten, soweit sie nicht von mir stammen\n- ob es eine automatisierte Entscheidungsfindung einschließlich Profiling gibt, und die Logik dahinter',
      'Bitte senden Sie mir außerdem eine Kopie der Daten nach Art. 15 Abs. 3 DSGVO, einschließlich interner Vermerke über mich und gespeicherter Korrespondenz.',
      `Für die Antwort haben Sie nach Art. 12 Abs. 3 DSGVO einen Monat ab Eingang Zeit. Ich habe mir dafür den ${due} vorgemerkt.`],
  },
};

const CANCELLATION = {
  en: {
    subject: (name) => `Cancellation: ${name}`,
    body: (name, end) => ['Dear Sir or Madam,',
      `I hereby cancel my contract “${name}” with effect from ${end ? `${end}, or otherwise the next possible date` : 'the next possible date'}.`,
      'Please confirm in writing that you have received this cancellation, and the day on which the contract ends.',
      'If you have a direct debit mandate from me for this contract, I revoke it with effect from the end of the contract.'],
  },
  de: {
    subject: (name) => `Kündigung: ${name}`,
    body: (name, end) => ['Sehr geehrte Damen und Herren,',
      `hiermit kündige ich meinen Vertrag „${name}“ ${end ? `zum ${end}, hilfsweise zum nächstmöglichen Termin` : 'zum nächstmöglichen Termin'}.`,
      'Bitte bestätigen Sie mir schriftlich den Eingang dieser Kündigung und den Tag, an dem der Vertrag endet.',
      'Eine für diesen Vertrag erteilte Einzugsermächtigung widerrufe ich zum Vertragsende.'],
  },
};

/** @param endsOn the day the contract ends if it is cancelled in time, or null for "as soon as possible" */
export function composeCancellation({ language, me, name, references = [], endsOn }) {
  const t = CANCELLATION[language];
  return {
    subject: `${t.subject(name)}${references.length ? ` (${TEXTS[language].reference} ${references.join(', ')})` : ''}`,
    body: [...t.body(name, endsOn ? longDate(endsOn, language) : null), `${TEXTS[language].bye}\n${me || ''}`.trim()].join('\n\n'),
  };
}

/** Asks an organisation what it has stored about the user. */
export function composeDataRequest({ language, due, me, references = [] }) {
  const t = REQUEST[language];
  return { subject: t.subject, body: [...t.body(references.join(', '), longDate(due, language)), `${TEXTS[language].bye}\n${me || ''}`.trim()].join('\n\n') };
}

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
