// Which AI answers across the CRM: the assistant, summaries, drafts, the marketing team and call analysis.
// An administrator switches it in Settings, Integrations. Turning speech into text always needs Gemini.
import { config } from '../config.ts';
import { getSetting } from '../db.ts';

export const AI_CHOICES = ['auto', 'claude', 'gemini'] as const;
export type AiChoice = (typeof AI_CHOICES)[number];

export function aiChoice(): AiChoice {
  const v = getSetting<string>('ai_provider', 'auto');
  return (AI_CHOICES as readonly string[]).includes(v) ? (v as AiChoice) : 'auto';
}

/**
 * The chosen AI when its key is set; otherwise Claude, then Gemini. Null when no key is set.
 * `force` is a choice made for one feature (call summaries have their own), and wins when its key is set.
 */
export function pickAi(force?: 'claude' | 'gemini'): 'claude' | 'gemini' | null {
  const has = { claude: Boolean(config.anthropic.key), gemini: Boolean(config.gemini.key) };
  if (force && has[force]) return force;
  const choice = aiChoice();
  if (choice !== 'auto' && has[choice]) return choice;
  if (has.claude) return 'claude';
  if (has.gemini) return 'gemini';
  return null;
}
