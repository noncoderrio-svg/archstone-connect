import { getSetting } from '../db.ts';

/**
 * Screenshot protection, switched by an admin in Settings, Security. All three are on until an admin turns them off.
 * block: the Android apps (CRM and Call Sync) black out screenshots and screen recordings.
 * watermark: the website shows the signed-in person's name, phone and the time faintly across every page.
 * alerts: the Android apps report screenshot and screen-recording attempts, and every admin is told.
 */
export interface ScreenProtection { block: boolean; watermark: boolean; alerts: boolean }

export const screenProtection = (): ScreenProtection => ({ block: true, watermark: true, alerts: true, ...getSetting<Partial<ScreenProtection>>('screen_protection', {}) });
