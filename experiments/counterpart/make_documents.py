"""Writes the fictional test documents and the answer key.

Everything here is invented: people, organisations, addresses and numbers.
Household: Mara Vogt (freelance translator), her partner Jonas and daughter Lina.

  documents/  what the models see (.eml, .txt call notes, .jpg "photographed" letters)
  gold.json   the answer key, never shown to a model

File names are neutral on purpose, so they do not give the case away.
"""
import json
import random
import shutil
from email.message import EmailMessage
from email.utils import format_datetime
from datetime import datetime, timezone, timedelta
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

HERE = Path(__file__).parent
OUT = HERE / "documents"

MARA = "Mara Vogt <mara@vogt.example>"
LINDNER = "Hausverwaltung Lindner <kontakt@lindner-hv.example>"
NORDWIND = "Nordwind Air Customer Care <care@nordwind-air.example>"
BRANDT = "Küchenhaus Brandt Service <service@kuechenhaus-brandt.example>"
HELIX = "Tobias Renner <renner@helix-agentur.example>"
VITANOVA = "VitaNova Krankenkasse <leistungen@vitanova.example>"

# (key, case or None, date, kind, sender, recipient, subject, body)
DOCS = [
    # --- deposit for the old flat ------------------------------------------------------------------
    ("A1", "deposit", "2026-01-31", "eml", MARA, LINDNER, "Übergabe Gartenstraße 12 und Kaution", """
Guten Tag,

gestern, am 30.01.2026, haben wir die Wohnung Gartenstraße 12, 2. OG links, an Ihre Mitarbeiterin Frau Seidel übergeben. Alle Schlüssel wurden zurückgegeben.

Bitte überweisen Sie die Mietkaution von 1.950,00 EUR auf mein Ihnen bekanntes Konto.

Mit freundlichen Grüßen
Mara Vogt"""),
    ("A2", "deposit", "2026-03-03", "eml", LINDNER, MARA, "AW: Übergabe Gartenstraße 12 und Kaution", """
Sehr geehrte Frau Vogt,

vielen Dank für Ihre Nachricht. Bei der Übergabe wurden keine Mängel festgestellt. Wir überweisen Ihnen die Kaution in voller Höhe von 1.950,00 EUR bis zum 31. März 2026.

Mit freundlichen Grüßen
i. A. Petra Seidel
Hausverwaltung Lindner"""),
    ("A3", "deposit", "2026-04-09", "scan", "Hausverwaltung Lindner\nPostfach 11 20, 04009 Leipzig", "Mara Vogt\nAhornweg 5\n04277 Leipzig",
     "Mietkaution Gartenstraße 12, 2. OG links", """
Sehr geehrte Frau Vogt,

bei der Wohnungsübergabe am 30.01.2026 wurden erhebliche Schäden am Parkett im Wohnzimmer festgestellt. Für die Instandsetzung behalten wir 640,00 EUR von Ihrer Kaution ein.

Über den Restbetrag erhalten Sie eine gesonderte Abrechnung.

Mit freundlichen Grüßen
Hausverwaltung Lindner"""),
    ("A4", "deposit", "2026-04-14", "note", None, None, None, """
Telefonat mit Hausverwaltung Lindner, 14.04.2026, 10:40 Uhr, ca. 12 Minuten

Frau Seidel war dran. Sie weiß nichts von einem Parkettschaden und findet im Protokoll auch nichts dazu. Sie klärt das mit Herrn Lindner und ruft mich bis Freitag, 17.04., zurück."""),
    ("A5", "deposit", "2026-05-05", "eml", MARA, LINDNER, "Kaution Gartenstraße 12 - Fristsetzung", """
Sehr geehrte Damen und Herren,

auf den zugesagten Rückruf warte ich bis heute. Einen Parkettschaden gab es bei der Übergabe nicht.

Ich fordere Sie auf, die vollständige Kaution von 1.950,00 EUR bis zum 19.05.2026 zu überweisen.

Mit freundlichen Grüßen
Mara Vogt"""),

    # --- same organisation, same flat, different matter ---------------------------------------------
    ("B1", "service_charges", "2026-06-12", "scan", "Hausverwaltung Lindner\nPostfach 11 20, 04009 Leipzig", "Mara Vogt\nAhornweg 5\n04277 Leipzig",
     "Betriebskostenabrechnung 2025, Gartenstraße 12, Abrechnung Nr. BK-2025-0417", """
Sehr geehrte Frau Vogt,

die Abrechnung der Betriebskosten für das Jahr 2025 ergibt eine Nachzahlung zu Ihren Lasten.

Heizung und Warmwasser: 1.386,20 EUR
Übrige Betriebskosten: 946,60 EUR
Geleistete Vorauszahlungen: 1.920,00 EUR
Nachzahlung: 412,80 EUR

Bitte überweisen Sie den Betrag bis zum 10.07.2026.

Mit freundlichen Grüßen
Hausverwaltung Lindner"""),
    ("B2", "service_charges", "2026-06-20", "eml", MARA, LINDNER, "Abrechnung BK-2025-0417, Belegeinsicht", """
Guten Tag,

die Heizkosten haben sich gegenüber dem Vorjahr fast verdoppelt, obwohl wir nicht mehr geheizt haben. Bitte schicken Sie mir Kopien der Heizkostenabrechnung und der Ablesewerte. Bis dahin zahle ich die Nachforderung nicht.

Mit freundlichen Grüßen
Mara Vogt"""),
    ("B3", "service_charges", "2026-06-29", "eml", LINDNER, MARA, "AW: Abrechnung BK-2025-0417, Belegeinsicht", """
Sehr geehrte Frau Vogt,

die gewünschten Belege senden wir Ihnen bis zum 15.07.2026 zu. Die Zahlungsfrist setzen wir bis zum Erhalt der Belege aus.

Mit freundlichen Grüßen
Hausverwaltung Lindner"""),
    ("B4", "service_charges", "2026-07-21", "scan", "Hausverwaltung Lindner\nPostfach 11 20, 04009 Leipzig", "Mara Vogt\nAhornweg 5\n04277 Leipzig",
     "Mahnung, Nachzahlung BK-2025-0417", """
Sehr geehrte Frau Vogt,

die Nachzahlung von 412,80 EUR war am 10.07.2026 fällig. Eine Verlängerung der Zahlungsfrist wurde Ihnen nicht gewährt.

Bitte zahlen Sie den offenen Betrag zuzüglich 5,00 EUR Mahngebühr, insgesamt 417,80 EUR, bis zum 31.07.2026.

Mit freundlichen Grüßen
Hausverwaltung Lindner"""),

    # --- cancelled flight ---------------------------------------------------------------------------
    ("C1", "flight", "2026-05-22", "eml", NORDWIND, MARA, "Your flight NW 482 has been cancelled", """
Dear Ms Vogt,

We are sorry to inform you that flight NW 482 from Leipzig to Oslo today, 22 May 2026, has been cancelled due to a technical fault with the aircraft.

Booking reference: K7QPLM
Passengers: Mara Vogt, Jonas Vogt

Please contact us to request a refund.

Nordwind Air"""),
    ("C2", "flight", "2026-05-24", "eml", MARA, NORDWIND, "Booking K7QPLM - refund and compensation", """
Hello,

our flight NW 482 on 22 May was cancelled a few hours before departure. We did not travel.

Please refund both tickets (318.40 EUR) and pay the compensation of 250 EUR per passenger. I expect your reply by 7 June 2026.

Kind regards
Mara Vogt"""),
    ("C3", "flight", "2026-06-03", "eml", NORDWIND, MARA, "Re: Booking K7QPLM - refund and compensation", """
Dear Ms Vogt,

We will refund your tickets, 318.40 EUR in total, to your original payment method by 17 June 2026.

Unfortunately we cannot pay compensation. Flight NW 482 was cancelled because of severe weather conditions in Oslo, which are outside our control.

Nordwind Air Customer Care"""),
    ("C4", "flight", "2026-06-30", "note", None, None, None, """
Chat with Nordwind Air, 30 June 2026

Agent "Kim" says the refund for K7QPLM was issued on 5 June. I checked my card statement: nothing has arrived. Kim opened an internal enquiry, no date given."""),

    # --- broken dishwasher --------------------------------------------------------------------------
    ("D1", "dishwasher", "2025-11-08", "scan", "Küchenhaus Brandt GmbH\nMesseallee 40, 04356 Leipzig", "Mara Vogt\nGartenstraße 12\n04275 Leipzig",
     "Rechnung Nr. 25-8831", """
1 Geschirrspüler Aquila S60, Seriennummer AQ6-220914
Preis inklusive Lieferung: 649,00 EUR

Betrag dankend per Karte erhalten.

Garantie: 24 Monate ab Kaufdatum.

Küchenhaus Brandt GmbH"""),
    ("D2", "dishwasher", "2026-08-03", "eml", MARA, BRANDT, "Aquila S60 pumpt nicht ab", """
Guten Tag,

unser Geschirrspüler Aquila S60 (Rechnung 25-8831) pumpt seit gestern nicht mehr ab und zeigt Fehler E24. Er ist noch in der Garantie. Wann kann jemand kommen?

Viele Grüße
Mara Vogt"""),
    ("D3", "dishwasher", "2026-08-05", "eml", BRANDT, MARA, "Ihr Servicetermin", """
Hallo Frau Vogt,

unser Techniker kommt am Dienstag, 11.08.2026, zwischen 8 und 12 Uhr zu Ihnen in den Ahornweg 5. Die Reparatur ist im Rahmen der Garantie kostenlos.

Ihr Serviceteam Küchenhaus Brandt"""),
    ("D4", "dishwasher", "2026-08-11", "note", None, None, None, """
11.08.2026, 13:15 Uhr, bei Brandt angerufen

Bis 12 Uhr war kein Techniker da und niemand hat abgesagt. Angeblich krank. Neuer Termin: Dienstag, 18.08.2026, vormittags."""),
    ("D5", "dishwasher", "2026-08-20", "eml", BRANDT, MARA, "Ersatzteil bestellt", """
Hallo Frau Vogt,

wie beim Termin am 18.08. besprochen, muss die Ablaufpumpe getauscht werden. Das Ersatzteil trifft bis zum 04.09.2026 bei uns ein, danach melden wir uns wegen des Einbaus.

Ihr Serviceteam Küchenhaus Brandt"""),

    # --- client who has not paid --------------------------------------------------------------------
    ("E1", "invoice", "2026-08-10", "eml", HELIX, MARA, "Auftrag Übersetzung Produktkatalog", """
Hallo Mara,

wir nehmen dein Angebot an: Übersetzung des Produktkatalogs DE-EN für 1.480 EUR netto wie besprochen. Bitte liefere bis zum 28.08.2026.

Viele Grüße
Tobias
Helix Agentur GmbH"""),
    ("E2", "invoice", "2026-09-01", "eml", MARA, HELIX, "Rechnung 2026-031, Produktkatalog", """
Hallo Tobias,

der Katalog ist seit Freitag bei euch. Anbei meine Rechnung 2026-031 über 1.480,00 EUR netto, zahlbar bis zum 15.09.2026.

Viele Grüße
Mara"""),
    ("E3", "invoice", "2026-09-02", "eml", HELIX, MARA, "AW: Rechnung 2026-031, Produktkatalog", """
Hallo Mara,

danke, die Rechnung ist angekommen und liegt schon in der Buchhaltung. Das Geld ist bis zum 15.09. auf deinem Konto.

Viele Grüße
Tobias"""),
    ("E4", "invoice", "2026-10-01", "eml", MARA, HELIX, "Zahlungserinnerung 2026-031", """
Hallo Tobias,

auf meinem Konto ist noch nichts eingegangen. Bitte überweist den Betrag aus Rechnung 2026-031 bis zum 08.10.2026.

Viele Grüße
Mara"""),
    ("E5", "invoice", "2026-10-06", "eml", "Helix Agentur Buchhaltung <buchhaltung@helix-agentur.example>", MARA, "Ihre Zahlungserinnerung", """
Sehr geehrte Frau Vogt,

eine Rechnung mit der Nummer 2026-031 ist bei uns nie eingegangen. Ohne Rechnung können wir leider keine Zahlung veranlassen.

Mit freundlichen Grüßen
Buchhaltung, Helix Agentur GmbH"""),

    # --- same client, different job -----------------------------------------------------------------
    ("F1", "website_quote", "2026-09-10", "eml", HELIX, MARA, "Anfrage: neue Website auf Englisch", """
Hallo Mara,

ein Kunde von uns braucht seine neue Website auf Englisch, ungefähr 40 Seiten. Was würdest du dafür nehmen?

Viele Grüße
Tobias"""),
    ("F2", "website_quote", "2026-09-11", "eml", MARA, HELIX, "AW: Anfrage: neue Website auf Englisch", """
Hallo Tobias,

klingt spannend. Ich schicke dir bis zum 18.09.2026 ein Angebot.

Viele Grüße
Mara"""),
    ("F3", "website_quote", "2026-09-24", "eml", HELIX, MARA, "Website-Angebot?", """
Hallo Mara,

wir warten noch auf dein Angebot für die 40 Seiten. Der Kunde entscheidet Ende des Monats, bitte schick es uns bis zum 28.09.2026.

Viele Grüße
Tobias"""),

    # --- health insurer -----------------------------------------------------------------------------
    ("G1", "insurer", "2026-07-02", "scan", "VitaNova Krankenkasse\n04081 Leipzig", "Mara Vogt\nAhornweg 5\n04277 Leipzig",
     "Ihr Antrag auf eine Aufbissschiene, Vorgang L-774102", """
Sehr geehrte Frau Vogt,

wir haben Ihren Antrag vom 25.06.2026 erhalten. Für die Bearbeitung fehlt uns noch der Kostenvoranschlag Ihrer Zahnarztpraxis.

Bitte reichen Sie ihn bis zum 31.07.2026 ein. Sonst müssen wir den Antrag ablehnen.

Mit freundlichen Grüßen
VitaNova Krankenkasse"""),
    ("G2", "insurer", "2026-07-14", "eml", MARA, VITANOVA, "Kostenvoranschlag zu L-774102", """
Guten Tag,

anbei der Kostenvoranschlag der Zahnarztpraxis über 465,00 EUR.

Mit freundlichen Grüßen
Mara Vogt"""),
    ("G3", "insurer", "2026-08-28", "eml", VITANOVA, MARA, "Bewilligung, Vorgang L-774102", """
Sehr geehrte Frau Vogt,

wir übernehmen für Ihre Aufbissschiene 380,00 EUR. Den Betrag überweisen wir Ihnen bis zum 11.09.2026.

Mit freundlichen Grüßen
VitaNova Krankenkasse"""),

    # --- school trip --------------------------------------------------------------------------------
    ("H1", "school_trip", "2026-09-17", "eml", "Grundschule am Auwald <sekretariat@gs-auwald.example>", MARA, "Klassenfahrt der 3b nach Wernigerode", """
Liebe Eltern,

vom 16. bis 18. November fährt die 3b nach Wernigerode. Bitte überweisen Sie den Beitrag von 145 EUR bis zum 02.10.2026 auf das Klassenkonto.

Herzliche Grüße
Frau Adam"""),
    ("H2", "school_trip", "2026-10-05", "eml", "Grundschule am Auwald <sekretariat@gs-auwald.example>", MARA, "Klassenfahrt 3b: Zahlung erhalten", """
Liebe Frau Vogt,

der Beitrag für Lina ist eingegangen, vielen Dank.

Herzliche Grüße
Frau Adam"""),

    # --- belongs to no case; two are from organisations that do have one ------------------------------
    ("N1", None, "2026-06-10", "eml", "Nordwind Air <news@nordwind-air.example>", MARA, "Summer sale: Oslo from 49 EUR", """
Pack your bags! Book by 21 June and fly to Oslo, Bergen or Tromsø from 49 EUR one way.

You receive this newsletter because you are a Nordwind Air customer. Unsubscribe here."""),
    ("N2", None, "2026-08-14", "eml", "Küchenhaus Brandt <news@kuechenhaus-brandt.example>", MARA, "20 % auf alle Einbauküchen", """
Nur bis zum 31. August: 20 % Rabatt auf alle Einbauküchen. Besuchen Sie unsere Ausstellung in der Messeallee 40.

Newsletter abbestellen"""),
    ("N3", None, "2026-07-08", "eml", "Svenja Kolb <svenja@kolb.example>", MARA, "Samstag", """
Hey Mara,

bleibt es bei Samstag um sieben? Ich mache Lasagne, bringt gern einen Salat mit.

Bis dann
Svenja"""),
    ("N4", None, "2026-09-29", "eml", "Stadtbibliothek Leipzig <info@stadtbib.example>", MARA, "Neue Öffnungszeiten ab Oktober", """
Liebe Leserinnen und Leser,

ab dem 1. Oktober öffnen wir samstags schon um 9 Uhr. Wir freuen uns auf Ihren Besuch."""),
]

# What someone promised to do or was asked to do by a date.
# who: "them" = the organisation, "me" = Mara. (document, who, due)
OBLIGATIONS = [
    ("A2", "them", "2026-03-31", "repay the deposit"),
    ("A4", "them", "2026-04-17", "call back"),
    ("A5", "them", "2026-05-19", "repay the deposit"),
    ("B1", "me", "2026-07-10", "pay 412.80"),
    ("B3", "them", "2026-07-15", "send the receipts"),
    ("B4", "me", "2026-07-31", "pay 417.80"),
    ("C2", "them", "2026-06-07", "reply, refund and compensate"),
    ("C3", "them", "2026-06-17", "refund 318.40"),
    ("D3", "them", "2026-08-11", "technician visit"),
    ("D4", "them", "2026-08-18", "technician visit"),
    ("D5", "them", "2026-09-04", "spare part arrives"),
    ("E1", "me", "2026-08-28", "deliver the translation"),
    ("E2", "them", "2026-09-15", "pay invoice 2026-031"),
    ("E3", "them", "2026-09-15", "pay invoice 2026-031"),
    ("E4", "them", "2026-10-08", "pay invoice 2026-031"),
    ("F2", "me", "2026-09-18", "send the quote"),
    ("F3", "me", "2026-09-28", "send the quote"),
    ("G1", "me", "2026-07-31", "send the cost estimate"),
    ("G3", "them", "2026-09-11", "pay 380"),
    ("H1", "me", "2026-10-02", "pay 145"),
]

CONTRADICTIONS = [
    ("A2", "A3", "no defects at handover / considerable damage at handover"),
    ("B3", "B4", "payment deadline suspended / no extension was granted"),
    ("C1", "C3", "technical fault / severe weather"),
    ("E3", "E5", "invoice has arrived / invoice never arrived"),
]


def write_eml(path, date, sender, recipient, subject, body):
    msg = EmailMessage()
    msg["From"], msg["To"], msg["Subject"] = sender, recipient, subject
    when = datetime.fromisoformat(date).replace(hour=10, minute=12, tzinfo=timezone(timedelta(hours=1)))
    msg["Date"] = format_datetime(when)
    msg.set_content(body.strip() + "\n")
    path.write_bytes(msg.as_bytes())


def write_scan(path, date, sender, recipient, subject, body, rng):
    """A letter that looks photographed: warm paper, uneven light, slightly turned, a little blurred."""
    font = ImageFont.truetype("C:/Windows/Fonts/times.ttf", 30)
    bold = ImageFont.truetype("C:/Windows/Fonts/timesbd.ttf", 32)
    page = Image.new("RGB", (1240, 1754), (250, 247, 238))
    draw = ImageDraw.Draw(page)
    y = 110
    for line in sender.split("\n"):
        draw.text((120, y), line, font=bold, fill=(30, 40, 90))
        y += 42
    y += 60
    for line in recipient.split("\n"):
        draw.text((120, y), line, font=font, fill=(25, 25, 25))
        y += 40
    day = datetime.fromisoformat(date).strftime("%d.%m.%Y")
    draw.text((880, y + 20), day, font=font, fill=(25, 25, 25))
    y += 110

    def paragraph(text, used, y):
        line = ""
        for word in text.split():
            if draw.textlength(f"{line} {word}", font=used) > 1000:
                draw.text((120, y), line.strip(), font=used, fill=(25, 25, 25))
                y, line = y + 42, ""
            line += f" {word}"
        draw.text((120, y), line.strip(), font=used, fill=(25, 25, 25))
        return y + 42

    y = paragraph(subject, bold, y) + 30
    for line in body.strip().split("\n"):
        y = paragraph(line, font, y) if line else y + 26

    shade = Image.linear_gradient("L").resize(page.size).rotate(rng.choice([0, 180]))
    page = Image.composite(page, Image.new("RGB", page.size, (196, 186, 168)), shade.point(lambda v: 150 + v * 105 // 255))
    page = page.rotate(rng.uniform(-2.5, 2.5), expand=True, fillcolor=(92, 74, 58), resample=Image.BICUBIC)
    page.filter(ImageFilter.GaussianBlur(0.8)).save(path, quality=62)


def main():
    rng = random.Random(7)
    shutil.rmtree(OUT, ignore_errors=True)
    OUT.mkdir()
    ordered = sorted(DOCS, key=lambda d: d[2])
    names, gold_docs = {}, []
    for number, (key, case, date, kind, sender, recipient, subject, body) in enumerate(ordered, 1):
        suffix = {"eml": "eml", "note": "txt", "scan": "jpg"}[kind]
        name = f"doc{number:02d}.{suffix}"
        names[key] = name
        path = OUT / name
        if kind == "eml":
            write_eml(path, date, sender, recipient, subject, body)
        elif kind == "note":
            path.write_text(body.strip() + "\n", encoding="utf-8")
        else:
            write_scan(path, date, sender, recipient, subject, body, rng)
        gold_docs.append({"file": name, "key": key, "case": case, "date": date})
    gold = {
        "documents": gold_docs,
        "obligations": [{"file": names[d], "who": w, "due": due, "what": what} for d, w, due, what in OBLIGATIONS],
        "contradictions": [{"files": [names[a], names[b]], "what": what} for a, b, what in CONTRADICTIONS],
    }
    (HERE / "gold.json").write_text(json.dumps(gold, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(f"{len(DOCS)} documents, {len({d[1] for d in DOCS if d[1]})} cases, "
          f"{len(OBLIGATIONS)} obligations, {len(CONTRADICTIONS)} contradictions")


if __name__ == "__main__":
    main()
