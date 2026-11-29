import { ArrowUp, Check, Copy, RotateCcw, Sparkles, X } from 'lucide-react';
import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent } from 'react';
import { useLocation } from 'react-router-dom';
import { api } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { RichText, plainText } from './RichText.tsx';
import { IconButton, Skyline, cx } from './ui.tsx';

interface Line { role: 'user' | 'assistant'; text: string; failed?: boolean }

const SUGGESTIONS = ['What should I do first today?', 'Write a follow-up for a customer who went quiet', 'How do I answer "the price is too high"?'];

/** Opens the assistant from anywhere, optionally with a question ready. */
export const openAssistant = (prompt?: string) => window.dispatchEvent(new CustomEvent('assistant-open', { detail: prompt }));

function CopyButton({ text }: { text: string }) {
  const [done, setDone] = useState(false);
  const copy = async () => {
    try { await navigator.clipboard.writeText(plainText(text)); setDone(true); setTimeout(() => setDone(false), 1500); } catch { /* the browser refused; nothing to do */ }
  };
  return (
    <button type="button" onClick={() => void copy()} aria-label={done ? 'Copied' : 'Copy answer'} title={done ? 'Copied' : 'Copy'}
      className="inline-flex h-8 items-center gap-1 rounded-lg px-2 text-xs text-muted hover:bg-surface-2 hover:text-ink">
      {done ? <Check size={14} /> : <Copy size={14} />}{done ? 'Copied' : 'Copy'}
    </button>
  );
}

export function Assistant() {
  const { can, aiEnabled, user } = useAuth();
  const location = useLocation();
  const [open, setOpen] = useState(false);
  const [lines, setLines] = useState<Line[]>([]);
  const [text, setText] = useState('');
  const [busy, setBusy] = useState(false);
  const end = useRef<HTMLDivElement>(null);
  const box = useRef<HTMLTextAreaElement>(null);
  const leadId = Number(location.pathname.match(/^\/(?:leads|inbox)\/(\d+)/)?.[1]) || null;

  useEffect(() => {
    const onOpen = (e: Event) => {
      setOpen(true);
      const prompt = (e as CustomEvent).detail;
      if (prompt) setText(prompt);
    };
    window.addEventListener('assistant-open', onOpen);
    return () => window.removeEventListener('assistant-open', onOpen);
  }, []);
  // Braces matter: newer browsers return a Promise from scrollIntoView, and React treats a returned value as a clean-up.
  useEffect(() => { end.current?.scrollIntoView({ block: 'end' }); }, [lines, busy]);
  // The message box grows with the text, up to a few lines, like chat apps.
  useEffect(() => {
    const el = box.current;
    if (!el) return;
    el.style.height = 'auto';
    el.style.height = `${Math.min(el.scrollHeight, 140)}px`;
  }, [text, open]);
  useEffect(() => { if (open) box.current?.focus({ preventScroll: true }); }, [open]);

  if (!can('ai.use')) return null;

  const ask = async (question: string) => {
    if (!question.trim() || busy) return;
    const history = lines.filter((l) => !l.failed).slice(-8).map((l) => ({ role: l.role, text: l.text.slice(0, 1500) }));
    setLines((l) => [...l, { role: 'user', text: question.trim() }]);
    setText('');
    setBusy(true);
    try {
      const r = await api.post('/ai/assistant', { question: question.trim(), lead_id: leadId, history });
      setLines((l) => [...l, { role: 'assistant', text: r.text }]);
    } catch (err) {
      setLines((l) => [...l, { role: 'assistant', text: (err as Error).message, failed: true }]);
    } finally {
      setBusy(false);
    }
  };
  const onKey = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    // Enter sends; Shift+Enter starts a new line. Phones keep Enter for new lines and use the send button.
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing && window.matchMedia('(pointer: fine)').matches) {
      e.preventDefault();
      void ask(text);
    }
  };
  const firstName = user?.name?.split(' ')[0] ?? '';

  return (
    <>
      {!open && (
        <button aria-label="Open AI assistant" onClick={() => setOpen(true)}
          className="press brand-grad fixed right-4 bottom-5 z-30 hidden size-12 items-center justify-center rounded-full text-white shadow-lg hover:-translate-y-0.5 lg:flex dark:text-slate-950">
          <Sparkles size={21} />
        </button>
      )}
      {open && (
        <aside aria-label="AI assistant" className="fade-in fixed inset-x-0 bottom-0 z-50 flex h-[90dvh] flex-col overflow-hidden rounded-t-3xl border border-line bg-surface shadow-2xl sm:right-4 sm:bottom-4 sm:left-auto sm:h-[78dvh] sm:w-[440px] sm:rounded-3xl">
          <header className="relative flex items-center gap-2.5 overflow-hidden px-4 py-3" style={{ background: 'linear-gradient(135deg, var(--nav-from), var(--nav-to))', color: 'var(--nav-ink)' }}>
            <Skyline variant="light" className="pointer-events-none absolute inset-x-0 bottom-0 h-10 w-full opacity-30" />
            <span className="brand-grad relative flex size-9 items-center justify-center rounded-xl text-white shadow-md dark:text-slate-950"><Sparkles size={17} /></span>
            <div className="relative min-w-0 flex-1">
              <p className="text-[15px] font-bold">Archstone Assistant</p>
              <p className="truncate text-xs" style={{ color: 'var(--nav-muted)' }}>{leadId ? 'Knows this lead' : 'Sales, follow-ups and WhatsApp wording'}</p>
            </div>
            {lines.length > 0 && <IconButton label="New chat" onClick={() => setLines([])} className="relative !text-[color:var(--nav-ink)]"><RotateCcw size={17} /></IconButton>}
            <IconButton label="Close assistant" onClick={() => setOpen(false)} className="relative !text-[color:var(--nav-ink)]"><X size={19} /></IconButton>
          </header>

          <div className="scroll-thin flex-1 overflow-y-auto px-4 py-4" aria-live="polite">
            {!aiEnabled && <p className="mb-3 rounded-xl bg-amber-50 px-3 py-2 text-[13px] text-amber-900 dark:bg-amber-950/40 dark:text-amber-200">AI is off until your admin adds a Claude or Gemini key in Settings, Integrations.</p>}

            {!lines.length && aiEnabled && (
              <div className="flex h-full flex-col justify-end pb-2">
                <p className="text-2xl font-bold text-grad">{firstName ? `Hi ${firstName},` : 'Hi,'}</p>
                <p className="mb-4 text-muted">how can I help{leadId ? ' with this lead' : ''}?</p>
                <div className="space-y-2">
                  {SUGGESTIONS.map((s) => (
                    <button key={s} onClick={() => void ask(s)} className="press flex min-h-11 w-full items-center gap-2 rounded-2xl border border-line bg-surface px-3.5 py-2.5 text-left text-[13px] text-body hover:-translate-y-px hover:border-brand/40 hover:bg-brand-soft hover:shadow-sm"><Sparkles size={14} className="shrink-0 text-brand" />{s}</button>
                  ))}
                </div>
              </div>
            )}

            <div className="space-y-5">
              {lines.map((l, i) => l.role === 'user' ? (
                <div key={i} className="flex justify-end">
                  <p className="max-w-[85%] rounded-3xl rounded-br-lg bg-surface-2 px-4 py-2.5 text-[15px] break-words whitespace-pre-line text-ink">{l.text}</p>
                </div>
              ) : (
                <div key={i} className="flex gap-2.5">
                  <span className={cx('mt-0.5 flex size-7 shrink-0 items-center justify-center rounded-full', l.failed ? 'bg-red-50 text-red-700 dark:bg-red-950/50 dark:text-red-300' : 'bg-brand-soft text-brand-ink')}><Sparkles size={14} /></span>
                  <div className="min-w-0 flex-1">
                    <RichText text={l.text} className={cx('text-[15px] leading-relaxed', l.failed ? 'text-red-700 dark:text-red-300' : 'text-ink')} />
                    {!l.failed && <div className="-ml-2 mt-1"><CopyButton text={l.text} /></div>}
                  </div>
                </div>
              ))}
              {busy && (
                <div className="flex items-center gap-2.5" role="status" aria-label="Thinking">
                  <span className="flex size-7 items-center justify-center rounded-full bg-brand-soft text-brand-ink"><Sparkles size={14} /></span>
                  <span className="dots text-muted" aria-hidden="true"><span /><span /><span /></span>
                </div>
              )}
            </div>
            <div ref={end} />
          </div>

          <form onSubmit={(e: FormEvent) => { e.preventDefault(); void ask(text); }} className="px-3 pt-1 pb-3">
            <div className="flex items-end gap-2 rounded-3xl border border-line bg-surface px-3 py-2 shadow-sm focus-within:border-brand/60">
              <textarea ref={box} rows={1} aria-label="Ask the assistant" placeholder="Ask anything" value={text} maxLength={4000}
                onChange={(e) => setText(e.target.value)} onKeyDown={onKey}
                className="max-h-36 min-h-[28px] flex-1 resize-none bg-transparent py-1 text-[15px] text-ink placeholder:text-muted focus:outline-none focus-visible:outline-none" />
              <button type="submit" aria-label="Send" disabled={!text.trim() || busy}
                className="flex size-9 shrink-0 items-center justify-center rounded-full bg-brand text-white transition-opacity hover:bg-brand-strong disabled:opacity-30 dark:text-slate-950">
                <ArrowUp size={18} />
              </button>
            </div>
            <p className="mt-1.5 text-center text-[11px] text-muted">AI can make mistakes. Check prices and dates before sending.</p>
          </form>
        </aside>
      )}
    </>
  );
}
