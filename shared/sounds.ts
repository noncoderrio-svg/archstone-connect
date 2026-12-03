// Notification sounds: the alert types, the built-in sounds, and how a notification maps to a type.
// Used by the server (to validate and to label each notification) and by the web app (to show the choices).

export const SOUND_TYPES = [
  { key: 'new_lead', label: 'New lead assigned to me', builtin: 'chime' },
  { key: 'message', label: 'Customer WhatsApp message', builtin: 'pop' },
  { key: 'reminder', label: 'Follow-up due now or overdue', builtin: 'bell' },
  { key: 'visit', label: 'Site visit starting soon or customer arrived', builtin: 'visit' },
  { key: 'approval', label: 'Approval waiting', builtin: 'knock' },
  { key: 'success', label: 'Booking made or payment received', builtin: 'success' },
  { key: 'other', label: 'Anything else', builtin: 'ping' },
] as const;
export type SoundType = (typeof SOUND_TYPES)[number]['key'];
export const SOUND_TYPE_KEYS = SOUND_TYPES.map((t) => t.key) as SoundType[];

/** Sounds the CRM makes itself in the browser, so no sound files are copied from anywhere. */
export const BUILTIN_SOUNDS = [
  { key: 'chime', label: 'New lead chime' },
  { key: 'pop', label: 'Message pop' },
  { key: 'bell', label: 'Reminder bell' },
  { key: 'visit', label: 'Visit tone' },
  { key: 'knock', label: 'Approval knock' },
  { key: 'success', label: 'Success celebration' },
  { key: 'ping', label: 'Soft ping' },
  { key: 'glow', label: 'Gentle glow' },
] as const;
export const BUILTIN_KEYS: string[] = BUILTIN_SOUNDS.map((s) => s.key);

/**
 * How each built-in sound is made: notes with a start, a length, an optional glide and overtones. The browser plays them
 * live (web/src/lib/sounds.ts); scripts/render-sounds.ts renders the same notes into the Android app's sound files.
 */
export interface SoundNote { f: number; at: number; dur: number; to?: number; type?: 'sine' | 'triangle'; gain?: number; partials?: [number, number][] }
export const BUILTIN_NOTES: Record<string, SoundNote[]> = {
  chime: [{ f: 784, at: 0, dur: 0.5, partials: [[2, 0.25]] }, { f: 1175, at: 0.14, dur: 0.7, partials: [[2, 0.2]] }],
  pop: [{ f: 420, to: 760, at: 0, dur: 0.14, gain: 0.9 }, { f: 1100, at: 0.07, dur: 0.1, gain: 0.25 }],
  bell: [{ f: 880, at: 0, dur: 1.1, partials: [[2.76, 0.3], [5.4, 0.12]] }, { f: 880, at: 0.45, dur: 0.9, gain: 0.7, partials: [[2.76, 0.3]] }],
  visit: [{ f: 523, at: 0, dur: 0.35, type: 'triangle' }, { f: 659, at: 0.14, dur: 0.35, type: 'triangle' }, { f: 784, at: 0.28, dur: 0.6, type: 'triangle' }],
  knock: [{ f: 190, to: 95, at: 0, dur: 0.14, gain: 1.2 }, { f: 190, to: 95, at: 0.17, dur: 0.14, gain: 1.2 }],
  success: [{ f: 523, at: 0, dur: 0.3 }, { f: 659, at: 0.09, dur: 0.3 }, { f: 784, at: 0.18, dur: 0.3 }, { f: 1047, at: 0.27, dur: 0.9, partials: [[2, 0.2]] }],
  ping: [{ f: 988, at: 0, dur: 0.45, gain: 0.8, partials: [[2, 0.15]] }],
  glow: [{ f: 659, at: 0, dur: 0.4, type: 'triangle' }, { f: 523, at: 0.16, dur: 0.4, type: 'triangle' }, { f: 784, at: 0.32, dur: 0.7, type: 'triangle' }],
};

/** When several alerts arrive together, the earliest in this list is the one that plays. */
export const SOUND_PRIORITY: SoundType[] = ['new_lead', 'approval', 'visit', 'reminder', 'message', 'success', 'other'];

export const SOUND_LIMITS = { bytes: 1024 * 1024, seconds: 5, uploads: 20 } as const;
export const DEFAULT_SOUND_VOLUME = 70;

/** A choice is "builtin:chime", "upload:12" or "none". */
export const CHOICE_PATTERN = /^(none|builtin:[a-z]+|upload:\d+)$/;
export const defaultChoice = (type: SoundType) => `builtin:${SOUND_TYPES.find((t) => t.key === type)!.builtin}`;

/** Which alert type a stored notification belongs to. */
export function soundTypeFor(kind: string, title: string): SoundType {
  if (/backup/i.test(title)) return 'other';
  if (kind === 'new_lead') return 'new_lead';
  if (kind === 'message') return 'message';
  if (kind === 'followup' || kind === 'overdue' || kind === 'team') return 'reminder';
  if (/needs approval|approval needed|approval waiting/i.test(title)) return 'approval';
  if (/site visit|visit (?:starts|starting|soon)|customer arrived|arrived at/i.test(title)) return 'visit';
  if (/payment (?:received|made)|booking (?:made|confirmed|created)|(?:booking|discount|campaign) approved/i.test(title)) return 'success';
  return 'other';
}
