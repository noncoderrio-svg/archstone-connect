// Pure helpers for the assistant panel (Release G). No DOM, no network: they run under node.
// The voice capture rules (speech gate, fragments, engine choice) and lead links live in shared/voiceCapture.ts and
// shared/leadRefs.ts; this file has only what the panel needs on top: the event-stream parser and small words.
import type { VoiceLang } from '../../../shared/voiceText.ts';

// ---------- Server-sent events ----------

export interface SseEvent { event: string; data: string }

/** Splits what has arrived so far into whole events; `rest` is an unfinished event to keep for the next chunk. */
export function parseSse(buffer: string): { events: SseEvent[]; rest: string } {
  const events: SseEvent[] = [];
  const text = buffer.replace(/\r\n?/g, '\n');
  const blocks = text.split('\n\n');
  const rest = blocks.pop() ?? '';
  for (const block of blocks) {
    let event = 'message';
    const data: string[] = [];
    for (const line of block.split('\n')) {
      if (!line || line.startsWith(':')) continue;
      const colon = line.indexOf(':');
      const field = colon < 0 ? line : line.slice(0, colon);
      const value = colon < 0 ? '' : line.slice(colon + 1).replace(/^ /, '');
      if (field === 'event') event = value;
      else if (field === 'data') data.push(value);
    }
    if (data.length || event !== 'message') events.push({ event, data: data.join('\n') });
  }
  return { events, rest };
}

// ---------- Small words for the panel ----------

/** "Claude Sonnet", "Claude Opus", "Gemini": the model family, never the full model id. */
export function modelLabel(provider: string | undefined, model: string | undefined): string {
  const m = (model ?? '').toLowerCase();
  const p = (provider ?? '').toLowerCase();
  if (m.includes('sonnet')) return 'Claude Sonnet';
  if (m.includes('opus')) return 'Claude Opus';
  if (m.includes('haiku')) return 'Claude Haiku';
  if (m.includes('gemini') || p === 'gemini') return 'Gemini';
  if (p === 'claude' || m.includes('claude')) return 'Claude';
  return '';
}

/**
 * The language an answer is written in, to pick the reading voice. Devanagari is Hindi unless Marathi words show up
 * (or the person chose Marathi and nothing says Hindi); anything else is English.
 */
export function answerLang(text: string, chosen: VoiceLang | null): VoiceLang {
  const deva = (text.match(/[ऀ-ॿ]/g) ?? []).length;
  const latin = (text.match(/[A-Za-z]/g) ?? []).length;
  if (!deva || deva < latin / 3) return 'en';
  if (/(आहे|आहेत|नाही|आणि|तुम्ही|तुमच्या|मध्ये|झाले|करा)/.test(text)) return 'mr';
  if (/(है|हैं|नहीं|और|आपके|में|कृपया करें)/.test(text)) return 'hi';
  return chosen === 'mr' ? 'mr' : 'hi';
}

export type RoleGroup = 'admin' | 'manager' | 'sales' | 'presales' | 'telecaller' | 'payments';

export function roleGroup(role: string): RoleGroup {
  if (role === 'admin') return 'admin';
  if (role === 'site_head') return 'manager';
  if (role === 'closing_manager') return 'sales';
  if (role === 'sourcing_manager') return 'presales';
  if (role === 'telecaller') return 'telecaller';
  if (role === 'payment_followup') return 'payments';
  return 'sales';
}

/** Suggested questions by role; a tap asks at once. */
export const SUGGEST: Record<RoleGroup, string[]> = {
  admin: ['What should I look at first today?', 'How many new leads came in today, by source?', 'Which hot leads have overdue follow-ups?', 'Bookings this month by project', 'How is the team doing this week?'],
  manager: ['What should my team do first today?', 'Overdue follow-ups by person', 'Site visits booked this week', 'Hot leads with no call in 3 days', 'Bookings this month'],
  sales: ['What should I do first today?', 'My hot leads with overdue follow-ups', 'My site visits today and tomorrow', 'Who is close to booking?', 'How do I answer "the price is too high"?'],
  presales: ['What should I do first today?', 'New leads I have not called yet', 'My follow-ups due today', 'Site visits I booked this week', 'Write a WhatsApp follow-up for a new lead'],
  telecaller: ['Who should I call first?', 'My follow-ups due today', 'How many calls are left on my list?', 'My hot leads', 'Write a short call opener'],
  payments: ['Which payments are overdue?', 'Bookings this month', 'What should I follow up today?', 'Write a polite payment reminder'],
};
