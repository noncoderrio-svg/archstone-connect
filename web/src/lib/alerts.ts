const KEY = 'archstone-alert-sound';

/** A device can still be muted by the old per-device switch. Everything else about sound is in sounds.ts. */
export const soundOn = () => localStorage.getItem(KEY) !== 'off';
export const setSound = (on: boolean) => localStorage.setItem(KEY, on ? 'on' : 'off');

/** Kinds that interrupt with a pop-up. Everything else waits quietly in the bell. */
export const POPUP_KINDS = ['new_lead', 'followup', 'overdue', 'message'];
