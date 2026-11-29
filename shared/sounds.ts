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
