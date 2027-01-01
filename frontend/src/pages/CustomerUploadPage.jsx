import { useCallback, useEffect, useRef, useState } from 'react';
import { Link as RouterLink, useLocation } from 'react-router-dom';
import '../site/site.css';
import './customerUpload.css';
import logoSrc from '../../assets/logos/amldock-logo.png';
import {
  confirmGuestUpload, getGuestLink, sendGuestFile, startGuestUpload,
} from '../api/uploadLinks.js';
import { formatBytes, formatDateTime } from '../utils/formatters.js';

/** How long a started upload is worth finishing: its address works for five minutes. */
const REUSE_MS = 4 * 60_000;
const extensionOf = (name) => (name.includes('.') ? name.slice(name.lastIndexOf('.')).toLowerCase() : '');
const megabytes = (bytes) => `${Math.floor(bytes / 1024 / 1024)} MB`;
const sameFile = (a, b) => a.name === b.name && a.size === b.size && a.lastModified === b.lastModified;

/**
 * Where a customer's upload link lands. No account: the secret after the # in the address is the
 * only proof there is, and all it allows is adding files. Nothing about the deal is shown.
 */
export function CustomerUploadPage() {
  const token = useLocation().hash.slice(1);

  useEffect(() => {
    const title = document.title;
    document.title = 'Send your documents | AMLDOCK';
    const robots = document.createElement('meta');
    robots.name = 'robots';
    robots.content = 'noindex';
    document.head.append(robots);
    return () => { document.title = title; robots.remove(); };
  }, []);

  return (
    <div className="site cu">
      <header className="cu-top"><img src={logoSrc} alt="AMLDOCK" /></header>
      <main className="cu-main">{token ? <Upload key={token} token={token} /> : <Message {...INVALID} />}</main>
      <footer className="cu-foot">
        Files are sent over an encrypted connection. <RouterLink to="/privacy">Privacy</RouterLink>
      </footer>
    </div>
  );
}

const INVALID = {
  title: 'This link isn’t valid',
  body: 'Check you opened all of it. If it still doesn’t work, ask the person who sent it for a new one.',
};
const ENDED = {
  EXPIRED: { title: 'This link has expired', body: 'Ask the person who sent it for a new one. Anything you already sent has been received.' },
  STOPPED: { title: 'This link is no longer in use', body: 'If you still have documents to send, ask the person who sent it for a new one.' },
};

function Upload({ token }) {
  const [link, setLink] = useState(null);
  const [problem, setProblem] = useState(null);
  const [items, setItems] = useState([]); // { id, file, status: waiting|sending|done|failed, percent, error, upload }
  const [refused, setRefused] = useState([]);
  const [finished, setFinished] = useState(false);
  const inputRef = useRef(null);
  const nextId = useRef(1);

  const load = useCallback(async () => {
    setProblem(null);
    try {
      setLink(await getGuestLink(token));
    } catch (e) {
      setProblem(e);
    }
  }, [token]);
  useEffect(() => { load(); }, [load]);

  const patch = useCallback((id, change) => {
    setItems((all) => all.map((i) => (i.id === id ? { ...i, ...change } : i)));
  }, []);

  const sendOne = useCallback(async (item) => {
    patch(item.id, { status: 'sending', percent: 0, error: null });
    try {
      // Trying again picks up where it stopped, rather than taking another of the link's places.
      let upload = item.upload && Date.now() - item.upload.at < REUSE_MS ? item.upload : null;
      if (!upload) {
        upload = { ...(await startGuestUpload(token, item.file)), at: Date.now(), sent: false };
        patch(item.id, { upload });
      }
      if (!upload.sent) {
        await sendGuestFile(upload, item.file, (percent) => patch(item.id, { percent }));
        upload = { ...upload, sent: true };
        patch(item.id, { upload, percent: 100 });
      }
      const receipt = await confirmGuestUpload(token, upload.fileId);
      patch(item.id, { status: 'done', percent: 100 });
      setLink((l) => ({ ...l, received: receipt.received }));
    } catch (e) {
      // Answered with a refusal, this upload is over; with no answer, it can still be finished.
      // 415 is about the file itself, so sending the same one again would end the same way.
      const over = [400, 404, 415].includes(e.status);
      patch(item.id, {
        status: 'failed', error: e.message, hopeless: e.status === 415, ...(over ? { upload: null } : {}),
      });
      if (e.status === 410) load();
    }
  }, [token, patch, load]);

  // One at a time: a phone's connection is better spent finishing a file than starting another.
  const sending = items.some((i) => i.status === 'sending');
  const next = sending ? null : items.find((i) => i.status === 'waiting');
  const working = link?.status === 'WORKING';
  useEffect(() => { if (next && working) sendOne(next); }, [next, working, sendOne]);

  const busy = sending || Boolean(next);
  useEffect(() => {
    if (!busy) return undefined;
    const warn = (e) => e.preventDefault();
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [busy]);

  if (problem) {
    return problem.status === 404
      ? <Message {...INVALID} />
      : <Message title="We couldn’t open this page" body={problem.message} action={{ label: 'Try again', onClick: load }} />;
  }
  if (!link) return <p className="cu-loading" role="status">Opening your link…</p>;
  if (ENDED[link.status]) return <Message {...ENDED[link.status]} />;

  const done = items.filter((i) => i.status === 'done');
  const open = items.filter((i) => i.status === 'waiting' || i.status === 'sending').length;
  const room = Math.max(0, link.maxFiles - link.received - open);
  const full = link.received >= link.maxFiles;

  const add = (list) => {
    const no = [];
    const yes = [];
    for (const file of list) {
      if (!link.extensions.includes(extensionOf(file.name))) {
        no.push(`${file.name}: send a PDF, a photo or a Word (.docx) file.`);
      } else if (file.size === 0) {
        no.push(`${file.name}: this file is empty.`);
      } else if (file.size > link.maxBytes) {
        no.push(`${file.name}: over the ${megabytes(link.maxBytes)} limit.`);
      } else if ([...items, ...yes].some((i) => sameFile(i.file, file))) {
        no.push(`${file.name}: already on your list.`);
      } else if (yes.length >= room) {
        no.push(`${file.name}: there is no room left on this link.`);
      } else {
        yes.push({ id: nextId.current++, file, status: 'waiting', percent: 0, error: null, upload: null });
      }
    }
    setRefused(no);
    if (yes.length) setItems((all) => [...all, ...yes]);
  };

  // Files that didn't make it, kept in view on the last screen too: they still need sending.
  const notes = (
    <div className="cu-notes" aria-live="polite">
      {refused.length > 0 && <ul className="cu-refused">{refused.map((r) => <li key={r}>{r}</li>)}</ul>}
    </div>
  );

  if (finished || (full && !busy)) {
    return (
      <div className="cu-card cu-enter">
        <Places link={link} />
        <h1 className="cu-title">Thank you. {link.firmName || 'They'} {link.firmName ? 'has' : 'have'} your documents.</h1>
        <p className="cu-lead">
          {full ? `All ${link.maxFiles} files were received.` : `${link.received} ${link.received === 1 ? 'file was' : 'files were'} received.`}
          {' '}You can close this page.
        </p>
        {notes}
        {items.length > 0 && <ul className="cu-list">{items.map((i) => <Row key={i.id} item={i} />)}</ul>}
        {!full && <button type="button" className="site-btn site-btn--ghost site-btn--block" onClick={() => setFinished(false)}>Add more files</button>}
      </div>
    );
  }

  return (
    <div className="cu-card cu-enter">
      <Places link={link} sending={open} />
      <h1 className="cu-title">{link.firmName} needs some documents from you</h1>
      <p className="cu-lead">
        {link.requestedBy ? `${link.requestedBy} asked for them. ` : ''}Send up to {link.maxFiles} files
        before {formatDateTime(link.expiresAt)}.
      </p>

      <input
        ref={inputRef}
        type="file"
        multiple
        hidden
        accept={[...link.extensions, 'image/*'].join(',')}
        onChange={(e) => { add([...e.target.files]); e.target.value = ''; }}
      />
      <button
        type="button"
        className="cu-drop"
        disabled={room === 0}
        onClick={() => inputRef.current.click()}
        onDragOver={(e) => e.preventDefault()}
        onDrop={(e) => { e.preventDefault(); if (room > 0) add([...e.dataTransfer.files]); }}
      >
        <svg viewBox="0 0 24 24" width="28" height="28" aria-hidden="true"><path d="M12 16V4m0 0L7 9m5-5 5 5M4 16v3a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-3" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" /></svg>
        <b>{items.length ? 'Choose more files' : 'Choose files or take a photo'}</b>
        <span>PDF, photo or Word, up to {megabytes(link.maxBytes)} each</span>
      </button>

      {notes}

      {items.length > 0 && (
        <ul className="cu-list">
          {items.map((i) => (
            <Row key={i.id} item={i}
              onRetry={room > 0 && !i.hopeless ? () => patch(i.id, { status: 'waiting', error: null }) : null}
              onRemove={() => setItems((all) => all.filter((x) => x.id !== i.id))} />
          ))}
        </ul>
      )}

      {done.length > 0 && (
        <button type="button" className="site-btn site-btn--primary site-btn--block" disabled={busy} onClick={() => setFinished(true)}>
          {busy ? 'Sending…' : 'I’m finished'}
        </button>
      )}
    </div>
  );
}

/** The link's places, one mark each: filled as files are received. */
function Places({ link, sending = 0 }) {
  return (
    <div className="cu-places">
      <div className="cu-places__marks" aria-hidden="true">
        {Array.from({ length: link.maxFiles }, (_, i) => (
          <i key={i} data-state={i < link.received ? 'in' : i < link.received + sending ? 'moving' : 'free'}
            style={{ animationDelay: `${i * 35}ms` }} />
        ))}
      </div>
      <p role="status">{link.received} of {link.maxFiles} received</p>
    </div>
  );
}

function Row({ item, onRetry, onRemove }) {
  const { file, status, percent, error } = item;
  const state = {
    waiting: 'Waiting', done: 'Received', failed: error,
    sending: percent < 100 ? `Sending ${percent}%` : 'Checking…',
  }[status];
  return (
    <li className="cu-row" data-status={status}>
      <div className="cu-row__text">
        <b>{file.name}</b>
        <span>{status === 'failed' ? state : `${formatBytes(file.size)} · ${state}`}</span>
      </div>
      {status === 'done' && (
        <svg viewBox="0 0 24 24" width="22" height="22" aria-hidden="true"><path d="m5 12.5 4.5 4.5L19 7.5" fill="none" stroke="currentColor" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" /></svg>
      )}
      {status === 'failed' && (
        <div className="cu-row__acts">
          {onRetry && <button type="button" onClick={onRetry} aria-label={`Try ${file.name} again`}>Try again</button>}
          {onRemove && <button type="button" onClick={onRemove} aria-label={`Remove ${file.name}`}>Remove</button>}
        </div>
      )}
      {status === 'sending' && <i className="cu-row__bar" style={{ transform: `scaleX(${percent / 100})` }} />}
    </li>
  );
}

function Message({ title, body, action }) {
  return (
    <div className="cu-card cu-enter">
      <h1 className="cu-title">{title}</h1>
      <p className="cu-lead">{body}</p>
      {action && <button type="button" className="site-btn site-btn--primary" onClick={action.onClick}>{action.label}</button>}
    </div>
  );
}
