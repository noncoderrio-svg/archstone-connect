// Notification sounds in the browser. Built-in sounds are made here with the Web Audio API (no files),
// uploaded sounds are fetched once with the person's session and kept ready. At most one sound plays
// every two seconds, the most important alert wins, and quiet hours are respected.
import { SOUND_PRIORITY, SOUND_TYPES } from '../../../shared/sounds.ts';
import { api, liveUpdates } from './api.ts';
import { soundOn } from './alerts.ts';

export interface SoundConfig {
  types: readonly { key: string; label: string; builtin: string }[];
  uploads: { id: number; name: string; size: number; duration_ms: number | null }[];
  company: { choices: Record<string, string>; volume: number; respect_quiet: boolean; staff_can_change: boolean };
  mine: { enabled: boolean; volume: number | null; choices: Record<string, string> };
  effective: { enabled: boolean; volume: number; choices: Record<string, string> };
  quiet: { active: boolean; start: number; end: number };
  can_manage: boolean;
  limits: { bytes: number; seconds: number; uploads: number };
}

// ---------- The built-in sounds ----------
interface Note { f: number; at: number; dur: number; to?: number; type?: OscillatorType; gain?: number; partials?: [number, number][] }

// Short (under two seconds), soft attack, smooth fade. Sine and triangle waves only, so nothing is harsh.
const SYNTH: Record<string, Note[]> = {
  chime: [{ f: 784, at: 0, dur: 0.5, partials: [[2, 0.25]] }, { f: 1175, at: 0.14, dur: 0.7, partials: [[2, 0.2]] }],
  pop: [{ f: 420, to: 760, at: 0, dur: 0.14, gain: 0.9 }, { f: 1100, at: 0.07, dur: 0.1, gain: 0.25 }],
  bell: [{ f: 880, at: 0, dur: 1.1, partials: [[2.76, 0.3], [5.4, 0.12]] }, { f: 880, at: 0.45, dur: 0.9, gain: 0.7, partials: [[2.76, 0.3]] }],
  visit: [{ f: 523, at: 0, dur: 0.35, type: 'triangle' }, { f: 659, at: 0.14, dur: 0.35, type: 'triangle' }, { f: 784, at: 0.28, dur: 0.6, type: 'triangle' }],
  knock: [{ f: 190, to: 95, at: 0, dur: 0.14, gain: 1.2 }, { f: 190, to: 95, at: 0.17, dur: 0.14, gain: 1.2 }],
  success: [{ f: 523, at: 0, dur: 0.3 }, { f: 659, at: 0.09, dur: 0.3 }, { f: 784, at: 0.18, dur: 0.3 }, { f: 1047, at: 0.27, dur: 0.9, partials: [[2, 0.2]] }],
  ping: [{ f: 988, at: 0, dur: 0.45, gain: 0.8, partials: [[2, 0.15]] }],
  glow: [{ f: 659, at: 0, dur: 0.4, type: 'triangle' }, { f: 523, at: 0.16, dur: 0.4, type: 'triangle' }, { f: 784, at: 0.32, dur: 0.7, type: 'triangle' }],
};

let context: AudioContext | null = null;
let tapped = false;
/** Browsers only allow sound after the person has tapped or typed on the page. */
const hasTapped = () => tapped || !!(navigator as any).userActivation?.hasBeenActive;
const audioContext = () => {
  if (!context) {
    if (!hasTapped()) return null; // Never create the audio engine before a tap, so the browser logs no warning.
    const Ctor = window.AudioContext ?? (window as any).webkitAudioContext;
    if (!Ctor) return null;
    context = new Ctor() as AudioContext;
  }
  return context;
};

function synth(key: string, volume: number) {
  const ctx = audioContext();
  const notes = SYNTH[key];
  if (!ctx || !notes) return false;
  const start = ctx.currentTime + 0.02;
  const master = ctx.createGain();
  master.gain.value = Math.max(0, Math.min(1, volume)) * 0.5;
  master.connect(ctx.destination);
  for (const n of notes) {
    for (const [ratio, level] of [[1, 1] as [number, number], ...(n.partials ?? [])]) {
      const tone = ctx.createOscillator();
      const env = ctx.createGain();
      const t0 = start + n.at;
      tone.type = n.type ?? 'sine';
      tone.frequency.setValueAtTime(n.f * ratio, t0);
      if (n.to) tone.frequency.exponentialRampToValueAtTime(n.to * ratio, t0 + n.dur);
      env.gain.setValueAtTime(0.0001, t0);
      env.gain.exponentialRampToValueAtTime(0.5 * (n.gain ?? 1) * level, t0 + 0.012);
      env.gain.exponentialRampToValueAtTime(0.0001, t0 + n.dur);
      tone.connect(env).connect(master);
      tone.start(t0);
      tone.stop(t0 + n.dur + 0.05);
    }
  }
  setTimeout(() => master.disconnect(), 2500);
  return true;
}

// ---------- Uploaded sounds, fetched once and kept ----------
const cache = new Map<number, Promise<HTMLAudioElement>>();
function uploaded(id: number) {
  let ready = cache.get(id);
  if (!ready) {
    ready = fetch(`/api/sounds/files/${id}`, { credentials: 'same-origin' })
      .then((r) => { if (!r.ok) throw new Error('missing'); return r.blob(); })
      .then((blob) => { const el = new Audio(URL.createObjectURL(blob)); el.preload = 'auto'; return el; });
    ready.catch(() => cache.delete(id));
    cache.set(id, ready);
  }
  return ready;
}
/** Forgets a sound that was deleted, and frees the memory its file used. */
function forget(id: number) {
  const ready = cache.get(id);
  cache.delete(id);
  void ready?.then((el) => { const url = el.src; el.pause(); el.removeAttribute('src'); el.load(); URL.revokeObjectURL(url); }).catch(() => undefined);
}
export const preloadUpload = (id: number) => { void uploaded(id).catch(() => undefined); };

// ---------- Playing ----------
const hint = new EventTarget();
export const soundHint = hint;
const HINT_KEY = 'archstone-sound-hint';
let blockedNow = false;

function noteBlocked() {
  blockedNow = true;
  if (sessionStorage.getItem(HINT_KEY)) return;
  sessionStorage.setItem(HINT_KEY, '1');
  hint.dispatchEvent(new Event('show'));
}

/** Plays one choice ("builtin:chime", "upload:3"). Returns false when the browser has not allowed sound yet. */
export async function playChoice(choice: string, volumePercent: number) {
  if (!choice || choice === 'none') return true;
  const volume = Math.max(0, Math.min(100, volumePercent)) / 100;
  try {
    if (choice.startsWith('upload:')) {
      const el = await uploaded(Number(choice.slice(7)));
      el.currentTime = 0;
      el.volume = volume;
      await el.play();
      return true;
    }
    const ctx = audioContext();
    if (ctx && ctx.state !== 'running') await ctx.resume().catch(() => undefined);
    if (!ctx || (ctx.state as string) !== 'running') return false;
    return synth(choice.slice(8), volume);
  } catch (e) {
    return (e as Error).name === 'NotAllowedError' ? false : true; // A missing file is not a reason to ask for a tap.
  }
}

/** The first tap or key press lets the browser play sound. */
export function unlockSound() {
  tapped = true;
  blockedNow = false;
  const ctx = audioContext();
  if (ctx && ctx.state !== 'running') void ctx.resume().catch(() => undefined);
  hint.dispatchEvent(new Event('hide'));
}

// ---------- The company and personal settings ----------
let config: SoundConfig | null = null;
export const soundConfig = () => config;

export async function loadSounds() {
  try {
    config = await api.get<SoundConfig>('/sounds');
    const live = new Set(config.uploads.map((u) => u.id));
    for (const id of [...cache.keys()]) if (!live.has(id)) forget(id);
    for (const choice of Object.values(config.effective.choices)) if (choice.startsWith('upload:')) preloadUpload(Number(choice.slice(7)));
  } catch { /* Sounds are a bonus. The visual alert never depends on them. */ }
  return config;
}

/** Quiet hours may run past midnight, such as 9 pm to 8 am, in India time like the server. */
function quietNow(q: SoundConfig['quiet']) {
  if (!q.active || q.start === q.end) return false;
  const hour = new Date(Date.now() + 5.5 * 3600000).getUTCHours();
  return q.start < q.end ? hour >= q.start && hour < q.end : hour >= q.start || hour < q.end;
}

let lastPlayed = 0;
const MIN_GAP_MS = 2000;

/** Called when new alerts arrive live. Plays at most one sound: the most important type, no more than once every two seconds. */
export function alertSounds(types: string[]) {
  if (!config || !types.length || !config.effective.enabled || !soundOn() || quietNow(config.quiet)) return;
  const best = SOUND_PRIORITY.find((t) => types.includes(t)) ?? 'other';
  const choice = config.effective.choices[best];
  if (!choice || choice === 'none') return;
  const now = Date.now();
  if (now - lastPlayed < MIN_GAP_MS) return;
  lastPlayed = now;
  void playChoice(choice, config.effective.volume).then((ok) => { if (!ok) noteBlocked(); });
}

/** Plays each alert's sound once, a moment apart, so a person can hear their whole set. */
export async function testAllSounds(choices: Record<string, string>, volume: number, onStep?: (typeKey: string | null) => void) {
  for (const t of SOUND_TYPES) {
    onStep?.(t.key);
    if (!(await playChoice(choices[t.key] ?? `builtin:${t.builtin}`, volume))) { noteBlocked(); break; }
    await new Promise((r) => setTimeout(r, 1500));
  }
  onStep?.(null);
}

/** Starts listening for settings changes and the first tap. Returns the clean-up. */
export function startSounds() {
  void loadSounds();
  const unlock = () => unlockSound();
  const events = ['pointerdown', 'keydown', 'touchstart'] as const;
  for (const e of events) window.addEventListener(e, unlock, { once: true, passive: true });
  const changed = (e: Event) => { if ((e as CustomEvent).detail === 'sounds') void loadSounds(); };
  const refresh = () => void loadSounds();
  liveUpdates.addEventListener('change', changed);
  window.addEventListener('sounds-changed', refresh);
  return () => {
    for (const e of events) window.removeEventListener(e, unlock);
    liveUpdates.removeEventListener('change', changed);
    window.removeEventListener('sounds-changed', refresh);
  };
}

/** After the person saves their own choices, so the player uses them straight away. */
export const soundsChanged = () => window.dispatchEvent(new Event('sounds-changed'));
export const soundsBlocked = () => blockedNow;
