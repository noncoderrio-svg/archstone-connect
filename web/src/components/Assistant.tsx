import { ArrowUp, AudioLines, Check, Copy, History, Languages, Mic, MicOff, RotateCcw, Search, Sparkles, Square, Volume2, VolumeX, X } from 'lucide-react';
import { useEffect, useMemo, useReducer, useRef, useState, type FormEvent, type KeyboardEvent } from 'react';
import { useLocation } from 'react-router-dom';
import { LANG_NAMES, speakable, type VoiceLang } from '../../../shared/voiceText.ts';
import { ApiError, api } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { inAndroidApp } from '../lib/device.ts';
import { VoiceError, listenBrowser, recordClip, speak, stopSpeaking, unlockSpeech, voiceSupport, type Listening } from '../lib/voice.ts';
import { RichText, plainText } from './RichText.tsx';
import { IconButton, Skyline, cx } from './ui.tsx';

interface Used { name: string; label: string; ok: boolean }
interface Line { role: 'user' | 'assistant'; text: string; failed?: boolean; note?: boolean; tools?: Used[] }
interface Past { id: number; title: string; updated_at: string }

type Engine = 'gemini' | 'browser';
type Mode = 'push' | 'continuous';
type Phase = 'idle' | 'listening' | 'processing' | 'speaking' | 'failed';
interface VoiceConfig {
  enabled: boolean; assistant_name: string; welcome_message: string; personality: string; stt_engine: Engine;
  languages: VoiceLang[]; default_language: VoiceLang; mode: Mode; speak_replies: boolean; rate: number; voice_hint: string;
  speak_names: boolean; silence_seconds: number; max_clip_seconds: number; continuous_idle_seconds: number; gemini_ready: boolean;
}
/** Choices kept on this device only. `null` means "use the admin's default". */
interface Prefs { mode: Mode | null; muted: boolean | null; lang: VoiceLang | null; engine: Engine | null }

const SUGGESTIONS = ['What should I do first today?', 'Show my hot leads with overdue follow-ups', 'How many site visits are booked this week?', 'How do I answer "the price is too high"?'];
const NOT_CAUGHT: Record<VoiceLang, string> = { en: "I didn't catch that.", hi: 'मैं ठीक से सुन नहीं पाया।', mr: 'मला नीट ऐकू आलं नाही.' };

const stored = (key: string) => { try { return localStorage.getItem(key); } catch { return null; } };
const keep = (key: string, value: string) => { try { localStorage.setItem(key, value); } catch { /* Private mode: the choice lasts this visit. */ } };
const readPrefs = (): Prefs => {
  const mode = stored('ai-voice-mode');
  const muted = stored('ai-voice-muted');
  const lang = stored('ai-voice-lang');
  return {
    mode: mode === 'push' || mode === 'continuous' ? mode : null,
    muted: muted === '1' ? true : muted === '0' ? false : null,
    lang: lang === 'en' || lang === 'hi' || lang === 'mr' ? lang : null,
    engine: null,
  };
};
/** A Stop (ours) ends the request; it is not an error to show. */
const isCancel = (e: unknown) => e instanceof ApiError && e.status === 0 && e.message === 'Cancelled.';
/** True when a transcript has real words: not empty, not only noise tags like "[inaudible]" or "(music)", not only dots. */
const heardWords = (t: string) => /[\p{L}\p{N}]/u.test(t.replace(/\[[^\]]*\]|\([^)]*\)/g, ' '));
const plainError = (e: unknown) => (e instanceof TypeError ? 'Could not reach the server. Check your connection and try again.' : (e as Error)?.message || 'Something went wrong. Please try again.');

/**
 * Opens the assistant from anywhere: with a question ready (a string), or straight into listening ({ voice: true }).
 * Call the voice form inside a tap, so the device allows speech.
 */
export const openAssistant = (prompt?: string | { voice: true }) => window.dispatchEvent(new CustomEvent('assistant-open', { detail: prompt }));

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
  // The conversation lives on the server; the browser only keeps its number.
  const [conversationId, setConversationId] = useState<number | null>(null);
  const [past, setPast] = useState<Past[] | null>(null);
  // Bumped whenever the chat on screen changes, so a late answer never lands in another chat.
  const chat = useRef(0);
  const end = useRef<HTMLDivElement>(null);
  const box = useRef<HTMLTextAreaElement>(null);
  const leadId = Number(location.pathname.match(/^\/(?:leads|inbox)\/(\d+)/)?.[1]) || null;

  // Voice turns run across several awaits, so they read the latest values from refs, not from a stale render.
  const conv = useRef<number | null>(null);
  const lead = useRef(leadId);
  lead.current = leadId;
  const linesNow = useRef(lines);
  linesNow.current = lines;
  const asking = useRef(false);
  const request = useRef<AbortController | null>(null); // The question or clip in flight; Stop aborts it.

  const support = useMemo(() => voiceSupport(), []);
  const cfg = useRef<VoiceConfig | null>(null);
  const prefs = useRef<Prefs | null>(null);
  if (!prefs.current) prefs.current = readPrefs();
  const [, rerender] = useReducer((n: number) => n + 1, 0);
  const [session, setSession] = useState(false);
  const [phase, setPhase] = useState<Phase>('idle');
  const [status, setStatus] = useState('');
  const [notice, setNotice] = useState('');
  const inSession = useRef(false);
  const sid = useRef(0); // Bumped when a voice session starts or ends; work from an older session stops quietly.
  const listening = useRef<Listening<unknown> | null>(null);
  const speechGen = useRef(0);
  const stopSpeech = useRef<(() => void) | null>(null);
  const idleSince = useRef(0);
  const noVoiceShown = useRef(false);
  const forVoice = useRef(false);
  const orb = useRef<HTMLButtonElement>(null);
  const panel = useRef<HTMLElement>(null);
  const micBtn = useRef<HTMLButtonElement>(null);
  const startRef = useRef<() => void>(() => undefined);

  const setConv = (id: number | null) => { conv.current = id; setConversationId(id); };

  const usable = (c: VoiceConfig, e: Engine) => (e === 'gemini' ? c.gemini_ready && support.recorder : support.browserStt);
  /** The voice choices in force now: this device's choices over the admin's defaults. */
  const voiceNow = () => {
    const c = cfg.current;
    const p = prefs.current!;
    const mode: Mode = p.mode ?? c?.mode ?? 'push';
    const muted = p.muted ?? (c ? !c.speak_replies : false);
    const lang: VoiceLang = c ? (p.lang && c.languages.includes(p.lang) ? p.lang : c.default_language) : 'en';
    let engine: Engine | null = null;
    if (c) {
      const first = p.engine ?? c.stt_engine;
      const other: Engine = first === 'gemini' ? 'browser' : 'gemini';
      engine = usable(c, first) ? first : usable(c, other) ? other : null;
    }
    return { c, mode, muted, lang, engine, on: Boolean(c?.enabled && engine && !inAndroidApp() && aiEnabled) };
  };
  const setPref = (patch: Partial<Prefs>) => {
    Object.assign(prefs.current!, patch);
    if (patch.mode) keep('ai-voice-mode', patch.mode);
    if (patch.muted !== undefined && patch.muted !== null) keep('ai-voice-muted', patch.muted ? '1' : '0');
    if (patch.lang) keep('ai-voice-lang', patch.lang);
    rerender();
  };
  const loadVoice = async () => {
    try { cfg.current = await api.get<VoiceConfig>('/ai/voice/config'); } catch { /* Keep what we had; voice stays hidden if nothing loaded. */ }
    rerender();
    return cfg.current;
  };
  const setLevel = (level: number) => orb.current?.style.setProperty('--lvl', level.toFixed(3));

  const endVoice = () => {
    sid.current++;
    speechGen.current++;
    inSession.current = false;
    listening.current?.cancel();
    listening.current = null;
    stopSpeech.current?.();
    stopSpeech.current = null;
    stopSpeaking();
    request.current?.abort();
    setSession(false);
    setPhase('idle');
    setStatus('');
  };
  const endRef = useRef(endVoice);
  endRef.current = endVoice;
  const closePanel = () => { if (inSession.current) endVoice(); setOpen(false); };
  const closeRef = useRef(closePanel);
  closeRef.current = closePanel;

  useEffect(() => {
    const onOpen = (e: Event) => {
      const detail = (e as CustomEvent).detail;
      if (detail && typeof detail === 'object' && detail.voice) { startRef.current(); return; }
      setOpen(true);
      if (typeof detail === 'string' && detail) setText(detail);
    };
    window.addEventListener('assistant-open', onOpen);
    return () => window.removeEventListener('assistant-open', onOpen);
  }, []);
  // Voice settings decide whether the mic buttons show; refreshed each time the panel opens.
  useEffect(() => {
    if (!can('ai.use') || inAndroidApp() || !(support.recorder || support.browserStt)) return;
    void loadVoice();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);
  // Braces matter: newer browsers return a Promise from scrollIntoView, and React treats a returned value as a clean-up.
  useEffect(() => { end.current?.scrollIntoView({ block: 'end' }); }, [lines, busy]);
  // The message box grows with the text, up to a few lines, like chat apps.
  useEffect(() => {
    const el = box.current;
    if (!el) return;
    el.style.height = 'auto';
    el.style.height = `${Math.min(el.scrollHeight, 140)}px`;
  }, [text, open, session]);
  useEffect(() => {
    // Opening for voice does not focus the box, so a phone keyboard does not cover the orb.
    if (open && !forVoice.current) box.current?.focus({ preventScroll: true });
    forVoice.current = false;
  }, [open]);
  // Keyboard focus follows the voice session: the orb when it starts; the composer when it ends (the mic on touch screens, so no keyboard pops up).
  const hadSession = useRef(false);
  useEffect(() => {
    if (session) orb.current?.focus({ preventScroll: true });
    else if (hadSession.current && open) {
      const mic = micBtn.current;
      if (mic && !mic.disabled && !window.matchMedia('(pointer: fine)').matches) mic.focus({ preventScroll: true });
      else box.current?.focus({ preventScroll: true });
    }
    hadSession.current = session;
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [session]);
  // Esc stops voice if it is on, otherwise closes the panel. Only when pressed inside the panel, so an Esc meant for a dialog or menu leaves it alone.
  useEffect(() => {
    if (!open) return;
    const onKey = (e: globalThis.KeyboardEvent) => {
      if (e.key !== 'Escape' || e.defaultPrevented) return;
      const t = e.target as Node;
      // Focus on the page itself (a click on plain text) counts as here, unless a dialog is open.
      if (!panel.current?.contains(t) && !(t === document.body && !document.querySelector('[aria-modal="true"]'))) return;
      if (inSession.current) endRef.current(); else closeRef.current();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open]);
  // No listening in the background: leaving the tab or the page ends voice.
  useEffect(() => {
    const onHide = () => { if (document.hidden && inSession.current) endRef.current(); };
    document.addEventListener('visibilitychange', onHide);
    return () => { document.removeEventListener('visibilitychange', onHide); if (inSession.current) endRef.current(); };
  }, []);

  if (!can('ai.use')) return null;

  const ask = async (question: string, voice?: { lang: VoiceLang }): Promise<{ text: string; failed: boolean } | null> => {
    const q = question.trim();
    if (!q || asking.current) return null;
    setLines((l) => [...l, { role: 'user', text: q }]);
    if (!voice) setText('');
    setPast(null);
    asking.current = true;
    setBusy(true);
    const mine = chat.current;
    const ctl = new AbortController();
    request.current = ctl;
    const id = conv.current;
    const leadNow = lead.current;
    try {
      const r = await api.post('/ai/converse', {
        message: q, ...(leadNow ? { lead_id: leadNow } : {}), ...(id ? { conversation_id: id } : {}), ...(voice ? { voice: true, lang: voice.lang } : {}),
      }, ctl.signal);
      if (mine !== chat.current) return null;
      setConv(r.conversation_id);
      setLines((l) => [...l, { role: 'assistant', text: r.text, tools: r.tools }]);
      return { text: r.text, failed: false };
    } catch (err) {
      if (mine !== chat.current) return null;
      if (isCancel(err)) {
        setLines((l) => [...l, { role: 'assistant', text: 'Stopped. This question was not answered.', note: true }]);
        return null;
      }
      // The chat was cleared on the server (kept for a set number of days): the next question starts a new one.
      const gone = err instanceof ApiError && err.status === 404 && id !== null && !leadNow;
      if (gone) setConv(null);
      const message = gone ? 'That earlier chat is no longer kept. Ask again and I will start a new chat.' : plainError(err);
      setLines((l) => [...l, { role: 'assistant', text: message, failed: true }]);
      return { text: message, failed: true };
    } finally {
      if (request.current === ctl) request.current = null;
      if (mine === chat.current) { asking.current = false; setBusy(false); }
    }
  };
  const stopAsk = () => request.current?.abort();
  const leaveChat = () => {
    chat.current++;
    request.current?.abort();
    if (inSession.current) endVoice();
    asking.current = false;
    setBusy(false);
  };
  const newChat = () => { leaveChat(); setLines([]); setConv(null); setPast(null); };
  const showPast = async () => {
    if (past) { setPast(null); return; }
    try { setPast((await api.get('/ai/conversations')).conversations); } catch { setPast([]); }
  };
  const openPast = async (id: number) => {
    leaveChat();
    const mine = chat.current;
    try {
      const c = await api.get(`/ai/conversations/${id}`);
      if (mine !== chat.current) return;
      setLines(c.lines.map((l: { role: 'user' | 'assistant'; text: string }) => ({ role: l.role, text: l.text })));
      setConv(c.id);
    } catch (err) {
      setLines([{ role: 'assistant', text: (err as Error).message, failed: true }]);
    }
    setPast(null);
  };
  const onKey = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    // Enter sends; Shift+Enter starts a new line. Phones keep Enter for new lines and use the send button.
    if (e.key === 'Enter' && !e.shiftKey && !e.nativeEvent.isComposing && window.matchMedia('(pointer: fine)').matches) {
      e.preventDefault();
      void ask(text);
    }
  };

  // ---------- Voice ----------
  const alive = (s: number) => s === sid.current;
  const fail = (s: number, message: string) => {
    if (!alive(s)) return;
    setPhase('failed');
    setStatus(message);
  };
  /** Reads words aloud unless muted, then carries on. The mic is off while speaking, so the device does not hear itself. */
  const sayThen = (s: number, words: string, after: () => void) => {
    const v = voiceNow();
    if (v.muted || !words.trim()) { after(); return; }
    const g = ++speechGen.current;
    setPhase('speaking');
    stopSpeech.current = speak(words, {
      lang: v.lang, rate: v.c?.rate ?? 1, voiceHint: v.c?.voice_hint || undefined,
      onError: (e) => {
        // Only a missing voice (or no speech on this device at all) gets the "no voice" notice, once a session; any other failure is said as it is.
        const noVoice = e instanceof VoiceError && e.code === 'no-voice';
        if (!noVoice) setNotice('The answer could not be read aloud; it is shown as text.');
        else if (!noVoiceShown.current) {
          noVoiceShown.current = true;
          setNotice(`No ${LANG_NAMES[v.lang]} voice on this device; answers are shown as text.`);
        }
      },
      onEnd: () => {
        if (g !== speechGen.current || !alive(s)) return;
        stopSpeech.current = null;
        after();
      },
    });
  };
  const afterReply = (s: number) => {
    if (!alive(s)) return;
    if (voiceNow().mode === 'continuous') { idleSince.current = Date.now(); void listenTurn(s); } else setPhase('idle');
  };
  const quietEnd = () => { endVoice(); setNotice('Voice ended because nobody spoke for a while.'); };
  const notCaught = (s: number) => {
    const v = voiceNow();
    setStatus(NOT_CAUGHT[v.lang]);
    setLevel(0);
    sayThen(s, NOT_CAUGHT[v.lang], () => {
      if (!alive(s)) return;
      if (v.mode !== 'continuous') { setPhase('idle'); return; }
      if (Date.now() - idleSince.current >= (v.c?.continuous_idle_seconds ?? 60) * 1000) quietEnd();
      else void listenTurn(s);
    });
  };

  /** One turn: listen, turn speech into words, ask, show and read the answer. */
  const listenTurn = async (s: number): Promise<void> => {
    if (!alive(s)) return;
    const v = voiceNow();
    const c = v.c;
    if (!c || !v.on || !v.engine) { fail(s, 'Voice is not available right now.'); return; }
    const continuous = v.mode === 'continuous';
    const idleLeft = Math.max(2, c.continuous_idle_seconds - (Date.now() - idleSince.current) / 1000);
    setPhase('listening');
    setStatus('Listening…');
    setLevel(0);
    let words: string | null = null;
    try {
      if (v.engine === 'gemini') {
        const rec = recordClip({ maxSeconds: c.max_clip_seconds, silenceSeconds: c.silence_seconds, noSpeechSeconds: continuous ? idleLeft : 8, onLevel: setLevel });
        listening.current = rec;
        const clip = await rec.done;
        if (listening.current === rec) listening.current = null;
        if (!alive(s)) return;
        setLevel(0);
        if (!clip) { if (continuous) quietEnd(); else notCaught(s); return; }
        setPhase('processing');
        setStatus('Working out what you said…');
        const ctl = new AbortController();
        request.current = ctl;
        try {
          words = (await api.sendAudio<{ text: string }>(`/ai/voice/transcribe?lang=${v.lang}`, clip, ctl.signal)).text;
        } finally {
          if (request.current === ctl) request.current = null;
        }
      } else {
        const rec = listenBrowser({ lang: v.lang, onInterim: (t) => { if (alive(s)) setStatus(t); } });
        listening.current = rec;
        words = await rec.done;
        if (listening.current === rec) listening.current = null;
        if (!alive(s)) return;
        // The browser gives up after a few quiet seconds; in continuous mode keep waiting until the idle time is used up.
        if (!words?.trim() && continuous) {
          if (Date.now() - idleSince.current < c.continuous_idle_seconds * 1000) { void listenTurn(s); return; }
          quietEnd();
          return;
        }
      }
    } catch (e) {
      if (!alive(s) || isCancel(e)) return;
      setLevel(0);
      const message = plainError(e);
      // A problem with the speech service (not the mic, the clip or a limit): the next turn tries the other way, if this device has it.
      const other: Engine = v.engine === 'gemini' ? 'browser' : 'gemini';
      const micProblem = e instanceof VoiceError && (e.code === 'denied' || e.code === 'no-mic');
      const ownLimit = e instanceof ApiError && [400, 403, 413, 422, 429].includes(e.status);
      if (!micProblem && !ownLimit && usable(c, other)) {
        setPref({ engine: other });
        fail(s, `${message} Tap the orb to try again with ${other === 'browser' ? 'browser speech' : 'speech to text on the server'}.`);
      } else fail(s, message);
      return;
    }
    if (!alive(s)) return;
    const question = (words ?? '').trim();
    // An unclear or empty transcript (or only noise tags) is never sent as a question.
    if (!heardWords(question)) { notCaught(s); return; }
    idleSince.current = Date.now();
    setPhase('processing');
    setStatus('Thinking…');
    const reply = await ask(question, { lang: v.lang });
    if (!alive(s) || !reply) return;
    if (reply.failed) { fail(s, reply.text); return; }
    const spoken = speakable(reply.text, { lang: v.lang, names: c.speak_names });
    setStatus(spoken || 'The answer is on screen.');
    sayThen(s, spoken, () => afterReply(s));
  };

  /** Starts a voice session. Called from a tap: speech is unlocked before anything is awaited. */
  const startVoice = async () => {
    unlockSpeech();
    if (inSession.current) return;
    // Already open: the [open] effect will not run, so do not leave the flag set for the next open.
    forVoice.current = !open;
    setOpen(true);
    // A switch to the other engine after a failure lasts only for that session; a new one starts with the admin's choice.
    if (prefs.current!.engine) setPref({ engine: null });
    setPast(null);
    setNotice('');
    noVoiceShown.current = false;
    const c = cfg.current ?? await loadVoice();
    const v = voiceNow();
    if (!c || !v.on) {
      setNotice(inAndroidApp() || !(support.recorder || support.browserStt) ? (support.reason ?? 'Voice is not available on this device.')
        : !c ? 'Voice could not be loaded. Please try again.'
        : !c.enabled ? 'Voice is switched off. An admin can turn it on in the AI Command Center.'
        : 'Voice is not available on this device.');
      return;
    }
    if (asking.current) { setNotice('Wait for the answer, or stop it, before speaking.'); return; }
    const s = ++sid.current;
    inSession.current = true;
    setSession(true);
    idleSince.current = Date.now();
    if (c.welcome_message && !linesNow.current.length) {
      setLines([{ role: 'assistant', text: c.welcome_message }]);
      setPhase('speaking');
      setStatus(c.welcome_message);
      sayThen(s, speakable(c.welcome_message, { lang: v.lang, names: c.speak_names }), () => { idleSince.current = Date.now(); void listenTurn(s); });
      return;
    }
    void listenTurn(s);
  };
  startRef.current = () => void startVoice();

  const orbTap = () => {
    const s = sid.current;
    if (phase === 'listening') { listening.current?.stop(); return; }
    if (phase === 'processing') return;
    if (phase === 'speaking') {
      speechGen.current++;
      stopSpeech.current?.();
      stopSpeech.current = null;
      if (voiceNow().mode !== 'continuous') { setPhase('idle'); return; }
    } else unlockSpeech();
    setNotice('');
    idleSince.current = Date.now();
    void listenTurn(s);
  };
  const toggleMute = () => {
    const next = !voiceNow().muted;
    setPref({ muted: next });
    // Muting mid-answer stops the voice; the session carries on as if it had finished.
    if (next) stopSpeech.current?.();
  };
  const v = voiceNow();
  const c = cfg.current;
  const voiceOn = v.on;
  const nextLang = c && c.languages.length > 1 ? c.languages[(c.languages.indexOf(v.lang) + 1) % c.languages.length] : null;
  const orbLabel = phase === 'listening' ? 'Finish speaking' : phase === 'speaking' ? 'Stop reading the answer' : phase === 'processing' ? 'Working' : 'Start speaking';
  const firstName = user?.name?.split(' ')[0] ?? '';
  const phoneMic = voiceOn && !/^\/inbox\/\d+/.test(location.pathname);

  return (
    <>
      {!open && (
        <>
          <button aria-label="Open AI assistant" onClick={() => setOpen(true)}
            className="press brand-grad fixed right-4 bottom-5 z-30 hidden size-12 items-center justify-center rounded-full text-white shadow-lg hover:-translate-y-0.5 lg:flex dark:text-slate-950">
            <Sparkles size={21} />
          </button>
          {voiceOn && (
            <button aria-label="Ask the assistant by voice" title="Ask by voice" onClick={() => void startVoice()}
              className="assistant-mic press fixed right-[4.75rem] bottom-5 z-30 hidden size-12 items-center justify-center rounded-full border border-line bg-surface text-brand-ink shadow-lg hover:-translate-y-0.5 lg:flex">
              <Mic size={20} />
            </button>
          )}
          {phoneMic && (
            <button aria-label="Ask the assistant by voice" onClick={() => void startVoice()}
              className="assistant-mic assistant-mic-phone press brand-grad fixed right-4 bottom-[calc(var(--tabbar-h)+0.75rem)] z-30 flex size-12 items-center justify-center rounded-full text-white shadow-lg lg:hidden dark:text-slate-950">
              <Mic size={21} />
            </button>
          )}
        </>
      )}
      {open && (
        <aside ref={panel} aria-label="AI assistant" className="fade-in fixed inset-x-0 bottom-0 z-50 flex h-[90dvh] flex-col overflow-hidden rounded-t-3xl border border-line bg-surface shadow-2xl sm:right-4 sm:bottom-4 sm:left-auto sm:h-[78dvh] sm:w-[440px] sm:rounded-3xl">
          <header className="relative flex items-center gap-2.5 overflow-hidden px-4 py-3" style={{ background: 'linear-gradient(135deg, var(--nav-from), var(--nav-to))', color: 'var(--nav-ink)' }}>
            <Skyline variant="light" className="pointer-events-none absolute inset-x-0 bottom-0 h-10 w-full opacity-30" />
            <span className="brand-grad relative flex size-9 items-center justify-center rounded-xl text-white shadow-md dark:text-slate-950"><Sparkles size={17} /></span>
            <div className="relative min-w-0 flex-1">
              <p className="truncate text-[15px] font-bold">{c?.assistant_name || 'Archstone Assistant'}</p>
              <p className="truncate text-xs" style={{ color: 'var(--nav-muted)' }}>{leadId ? 'Knows this lead' : 'Looks up your leads, follow-ups and reports'}</p>
            </div>
            <IconButton label="Past chats" onClick={() => void showPast()} className="relative !text-[color:var(--nav-ink)]"><History size={17} /></IconButton>
            {lines.length > 0 && <IconButton label="New chat" onClick={newChat} className="relative !text-[color:var(--nav-ink)]"><RotateCcw size={17} /></IconButton>}
            <IconButton label="Close assistant" onClick={closePanel} className="relative !text-[color:var(--nav-ink)]"><X size={19} /></IconButton>
          </header>

          <div className="scroll-thin flex-1 overflow-y-auto px-4 py-4" aria-live="polite">
            {!aiEnabled && <p className="mb-3 rounded-xl bg-amber-50 px-3 py-2 text-[13px] text-amber-900 dark:bg-amber-950/40 dark:text-amber-200">AI is off until your admin adds a Claude or Gemini key in Settings, Integrations.</p>}

            {past && (
              <div className="mb-4 rounded-2xl border border-line p-2">
                <p className="px-2 pb-1 text-xs font-bold text-muted">Past chats</p>
                {!past.length && <p className="px-2 py-1 text-[13px] text-muted">No past chats yet.</p>}
                {past.map((p) => (
                  <button key={p.id} type="button" onClick={() => void openPast(p.id)} className="block w-full truncate rounded-xl px-2 py-2 text-left text-[13px] text-body hover:bg-surface-2">{p.title || 'Chat'}</button>
                ))}
              </div>
            )}

            {!lines.length && !past && aiEnabled && !session && (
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
              ) : l.note ? (
                <p key={i} className="text-center text-[12.5px] text-muted">{l.text}</p>
              ) : (
                <div key={i} className="flex gap-2.5">
                  <span className={cx('mt-0.5 flex size-7 shrink-0 items-center justify-center rounded-full', l.failed ? 'bg-red-50 text-red-700 dark:bg-red-950/50 dark:text-red-300' : 'bg-brand-soft text-brand-ink')}><Sparkles size={14} /></span>
                  <div className="min-w-0 flex-1">
                    <RichText text={l.text} className={cx('text-[15px] leading-relaxed', l.failed ? 'text-red-700 dark:text-red-300' : 'text-ink')} />
                    {!!l.tools?.length && (
                      <p className="mt-1.5 flex flex-wrap items-center gap-1 text-[11.5px] text-muted">
                        <Search size={12} aria-hidden />Looked up: {[...new Set(l.tools.map((t) => t.label))].join(', ')}
                      </p>
                    )}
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

          {notice && (
            <div className="mx-3 mb-1 flex items-start gap-2 rounded-xl bg-amber-50 px-3 py-2 text-[12.5px] text-amber-900 dark:bg-amber-950/40 dark:text-amber-200" role="status">
              <p className="flex-1">{notice}</p>
              <button type="button" aria-label="Dismiss" onClick={() => setNotice('')} className="-m-1 rounded-md p-1 hover:bg-amber-100 dark:hover:bg-amber-900/40"><X size={14} /></button>
            </div>
          )}

          {session ? (
            <div className="border-t border-line/60 px-3 pt-3 pb-3" aria-label="Voice">
              <div className="flex flex-col items-center gap-2">
                <button ref={orb} type="button" onClick={orbTap} aria-label={orbLabel} title={orbLabel} aria-disabled={phase === 'processing' || undefined} data-state={phase} className="voice-orb">
                  <span className="voice-orb-ring" aria-hidden="true" />
                  <span className="voice-orb-core" aria-hidden="true">
                    {phase === 'speaking' ? <Volume2 size={26} /> : phase === 'processing' ? <AudioLines size={26} /> : phase === 'failed' ? <MicOff size={26} /> : <Mic size={26} />}
                  </span>
                </button>
                <p role="status" aria-live="polite" className={cx('line-clamp-3 min-h-[1.5rem] max-w-full px-2 text-center text-[14px] break-words', phase === 'failed' ? 'text-red-700 dark:text-red-300' : 'text-body')}>
                  {status || (phase === 'idle' ? 'Tap the mic to speak.' : '')}
                </p>
              </div>
              <div className="mt-2 flex flex-wrap items-center justify-center gap-1.5">
                {phase === 'listening' && (
                  <button type="button" onClick={() => listening.current?.stop()} className="press inline-flex h-9 items-center gap-1.5 rounded-full bg-brand px-3.5 text-[13px] font-semibold text-white dark:text-slate-950">
                    <ArrowUp size={15} />Send
                  </button>
                )}
                <button type="button" onClick={endVoice} className="press inline-flex h-9 items-center gap-1.5 rounded-full border border-line bg-surface px-3.5 text-[13px] font-semibold text-ink hover:bg-surface-2">
                  <Square size={12} fill="currentColor" />Stop
                </button>
                <IconButton label={v.muted ? 'Read answers aloud' : 'Mute answers'} onClick={toggleMute} className="size-9 rounded-full">
                  {v.muted ? <VolumeX size={17} /> : <Volume2 size={17} />}
                </IconButton>
                <button type="button" aria-label={`Mode: ${v.mode === 'push' ? 'push to talk' : 'continuous'}. Tap to change.`} onClick={() => setPref({ mode: v.mode === 'push' ? 'continuous' : 'push' })}
                  className="inline-flex h-9 items-center gap-1.5 rounded-full px-3 text-[12.5px] text-body hover:bg-surface-2">
                  <AudioLines size={15} />{v.mode === 'push' ? 'Push to talk' : 'Continuous'}
                </button>
                {nextLang && (
                  <button type="button" aria-label={`Language: ${LANG_NAMES[v.lang]}. Tap for ${LANG_NAMES[nextLang]}.`} onClick={() => setPref({ lang: nextLang })}
                    className="inline-flex h-9 items-center gap-1.5 rounded-full border border-line px-3 text-[12.5px] text-body hover:bg-surface-2">
                    <Languages size={15} />{LANG_NAMES[v.lang]}
                  </button>
                )}
              </div>
            </div>
          ) : (
            <form onSubmit={(e: FormEvent) => { e.preventDefault(); void ask(text); }} className="px-3 pt-1 pb-3">
              <div className="flex items-end gap-2 rounded-3xl border border-line bg-surface px-3 py-2 shadow-sm focus-within:border-brand/60">
                <textarea ref={box} rows={1} aria-label="Ask the assistant" placeholder="Ask anything" value={text} maxLength={4000}
                  onChange={(e) => setText(e.target.value)} onKeyDown={onKey}
                  className="max-h-36 min-h-[28px] flex-1 resize-none bg-transparent py-1 text-[15px] text-ink placeholder:text-muted focus:outline-none focus-visible:outline-none" />
                {voiceOn && (
                  <button ref={micBtn} type="button" aria-label="Speak your question" title="Speak" onClick={() => void startVoice()} disabled={busy}
                    className="flex size-9 shrink-0 items-center justify-center rounded-full text-brand-ink hover:bg-brand-soft disabled:opacity-30">
                    <Mic size={18} />
                  </button>
                )}
                {busy ? (
                  <button key="stop" type="button" aria-label="Stop" title="Stop" onClick={stopAsk}
                    className="flex size-9 shrink-0 items-center justify-center rounded-full bg-ink text-surface hover:opacity-90">
                    <Square size={13} fill="currentColor" />
                  </button>
                ) : (
                  <button key="send" type="submit" aria-label="Send" disabled={!text.trim()}
                    className="flex size-9 shrink-0 items-center justify-center rounded-full bg-brand text-white transition-opacity hover:bg-brand-strong disabled:opacity-30 dark:text-slate-950">
                    <ArrowUp size={18} />
                  </button>
                )}
              </div>
              <p className="mt-1.5 text-center text-[11px] text-muted">AI can make mistakes. Check prices and dates before sending.</p>
            </form>
          )}
        </aside>
      )}
    </>
  );
}
