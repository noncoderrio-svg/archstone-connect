import { getSetting } from '../db.ts';

/**
 * Screenshot protection, switched by an admin in Settings, Security. Both are on until an admin turns them off.
 * block: the Android apps (CRM and Call Sync) black out screenshots and screen recordings.
 * watermark: the website shows the signed-in person's name, phone and the time faintly across every page.
 */
export interface ScreenProtection { block: boolean; watermark: boolean }

export const screenProtection = (): ScreenProtection => ({ block: true, watermark: true, ...getSetting<Partial<ScreenProtection>>('screen_protection', {}) });
