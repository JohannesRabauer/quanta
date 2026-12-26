# Inbox: mail import and adding letters

Quanta never writes into your documents folder. Imported mail and letters you add in the browser go into a folder of
their own, the inbox. It is scanned, searched and sorted into cases like everything else.

**Back this folder up.** It is the only place where Quanta keeps documents that may exist nowhere else.

## Adding letters

On the **Cases** tab, choose *Add letters* or drop files on the page: photos, scans, PDFs, Office files, saved mails
(at most 50 MB each). They are saved as `added/<date> <name>` and read at once. Nothing is ever overwritten.

## Mail import

Quanta copies new mail from an IMAP mailbox before every scan (every 10 minutes by default) or when you press *Fetch
mail*. In `.env`:

```
QUANTA_MAIL_HOST=imap.example.com
QUANTA_MAIL_USER=mara@vogt.example
QUANTA_MAIL_PASSWORD=app-password
```

Most providers want an **app password** here, which you create in the security settings of your mail account. Providers
that only allow a sign-in through the browser (OAuth), such as Microsoft 365 and Outlook.com, do not work yet.

| Variable | Default | Meaning |
|---|---|---|
| `QUANTA_MAIL_FOLDERS` | inbox and sent mail | Folders to read, comma separated, as the server names them. Keep the sent folder: your own questions matter to a case |
| `QUANTA_MAIL_FIRST_DAYS` | `90` | How far back the first import goes. Afterwards everything new is taken |
| `QUANTA_MAIL_SKIP_NEWSLETTERS` | `true` | Leaves out mail with an unsubscribe header or marked as bulk. Some shops send invoices that way; then set it to `false` |
| `QUANTA_MAIL_SECURITY` | `TLS` | `TLS` (port 993) or `STARTTLS` (port 143). `NONE` sends the password unencrypted; only for a server on the same machine |
| `QUANTA_MAIL_PORT` | 993 or 143 | |

Outside Docker set `quanta.inbox.path` and `quanta.mail.*` (see `MailConfig`), the password as `QUANTA_MAIL_PASSWORD`.

**What it does to your mailbox: nothing.** Folders are opened read-only, mail is not marked as read, moved or deleted.

**What it stores:** one `.eml` file per mail with all attachments, as `mail/<year>/<date> <subject> [id].eml`. A file you
delete does not come back. `mail/.state.properties` remembers how far each folder was read; delete it to import again
(files that are still there are kept). Mails over 25 MB are left out and counted in the log.

**What it costs:** without `QUANTA_COUNTERPART_ENABLED` mail is only searchable. With it, every mail takes the local model
about ten seconds; 90 days of a busy mailbox can take hours the first time. Start with a smaller number of days.

With the OpenAI profile, the text of your mail is sent to OpenAI, like that of all other documents.

If something fails, the Cases tab says what (login refused, server not reachable, no such folder).

## Limits

One mailbox. Text inside attachments is read by Tika, but scanned pages inside a mail are not recognised; save such an
attachment as a file or add it on the Cases tab.
