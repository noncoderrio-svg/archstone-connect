// Release E: spoken alerts. A new notification may be read aloud in the open CRM tab, but only as a FIXED sentence
// from this dictionary: never its title or body, a name, a number, money or message text. Pure (no DOM): the server
// decides which key a notification gets, and the browser looks the words up here.
import type { VoiceLang } from './voiceText.ts';

export const SPOKEN_KEYS = [
  'new_lead', 'followup_due', 'followup_overdue', 'team_overdue', 'staff_message', 'whatsapp', 'security', 'ai_job',
  'approval', 'ai_change', 'hot_lead', 'missed_call', 'payment_overdue', 'response_due', 'site_visit',
] as const;
export type SpokenKey = (typeof SPOKEN_KEYS)[number];

export const SPOKEN_PRIORITIES = ['high', 'normal', 'low'] as const;
export type SpokenPriority = (typeof SPOKEN_PRIORITIES)[number];

/** Rank for comparing priorities: higher is more urgent. */
export const PRIORITY_RANK: Record<SpokenPriority, number> = { high: 3, normal: 2, low: 1 };

export const PRIORITY: Record<SpokenKey, SpokenPriority> = {
  followup_overdue: 'high', team_overdue: 'high', approval: 'high', ai_change: 'high', security: 'high', hot_lead: 'high', missed_call: 'high',
  new_lead: 'normal', followup_due: 'normal', whatsapp: 'normal', staff_message: 'normal', site_visit: 'normal', payment_overdue: 'normal', response_due: 'normal',
  ai_job: 'low',
};

/** Plain names for settings screens (person's own switches). */
export const SPOKEN_LABELS: Record<SpokenKey, string> = {
  new_lead: 'New leads',
  followup_due: 'Follow-ups due',
  followup_overdue: 'Overdue follow-ups',
  team_overdue: "Team's overdue follow-ups",
  staff_message: 'Messages from colleagues',
  whatsapp: 'WhatsApp messages',
  security: 'Security alerts',
  ai_job: 'AI tasks finished',
  approval: 'Approvals waiting',
  ai_change: 'AI changes waiting',
  hot_lead: 'Hot leads',
  missed_call: 'Missed calls',
  payment_overdue: 'Overdue payments',
  response_due: 'Leads waiting for a reply',
  site_visit: 'Site visit requests',
};

export const SPOKEN_PHRASES: Record<SpokenKey, Record<VoiceLang, string>> = {
  new_lead: { en: 'You have a new lead.', hi: 'आपके लिए एक नई लीड आई है।', mr: 'तुमच्यासाठी एक नवीन लीड आली आहे.' },
  followup_due: { en: 'A follow-up is due.', hi: 'एक फॉलो-अप का समय हो गया है।', mr: 'एका फॉलो-अपची वेळ झाली आहे.' },
  followup_overdue: { en: 'A follow-up is overdue.', hi: 'एक फॉलो-अप बाकी रह गया है।', mr: 'एक फॉलो-अप राहून गेला आहे.' },
  team_overdue: { en: 'A team follow-up is overdue.', hi: 'टीम का एक फॉलो-अप बाकी रह गया है।', mr: 'टीमचा एक फॉलो-अप राहून गेला आहे.' },
  staff_message: { en: 'You have a message from a colleague.', hi: 'आपके लिए एक सहकर्मी का संदेश है।', mr: 'तुमच्यासाठी एका सहकाऱ्याचा संदेश आहे.' },
  whatsapp: { en: 'You have a new WhatsApp message.', hi: 'आपके लिए एक नया व्हाट्सऐप संदेश है।', mr: 'तुमच्यासाठी एक नवीन व्हॉट्सॲप संदेश आहे.' },
  security: { en: 'There is a security alert. Please check the screen.', hi: 'एक सुरक्षा चेतावनी है। कृपया स्क्रीन देखें।', mr: 'एक सुरक्षा सूचना आहे. कृपया स्क्रीन पहा.' },
  ai_job: { en: 'Your AI task has finished.', hi: 'आपका एआई काम पूरा हो गया है।', mr: 'तुमचे एआय काम पूर्ण झाले आहे.' },
  approval: { en: 'An approval is waiting for you.', hi: 'एक मंज़ूरी आपका इंतज़ार कर रही है।', mr: 'एक मंजुरी तुमची वाट पाहत आहे.' },
  ai_change: { en: 'An AI change is waiting for your approval.', hi: 'एक एआई बदलाव आपकी मंज़ूरी का इंतज़ार कर रहा है।', mr: 'एक एआय बदल तुमच्या मंजुरीची वाट पाहत आहे.' },
  hot_lead: { en: 'A lead has turned hot.', hi: 'एक लीड हॉट हो गई है।', mr: 'एक लीड हॉट झाली आहे.' },
  missed_call: { en: 'You have a missed call to return.', hi: 'आपको एक छूटी हुई कॉल वापस करनी है।', mr: 'तुम्हाला एक चुकलेला कॉल परत करायचा आहे.' },
  payment_overdue: { en: 'A payment is overdue.', hi: 'एक भुगतान बाकी है।', mr: 'एक पेमेंट थकले आहे.' },
  response_due: { en: 'A lead is waiting for a reply.', hi: 'एक लीड जवाब का इंतज़ार कर रही है।', mr: 'एक लीड उत्तराची वाट पाहत आहे.' },
  site_visit: { en: 'A customer wants a site visit.', hi: 'एक ग्राहक साइट विज़िट करना चाहता है।', mr: 'एका ग्राहकाला साइट भेट हवी आहे.' },
};

/** Fixed titles of notifications written with no kind (see the notify calls in server/). Anything else is not spoken. */
const BY_TITLE: [RegExp, SpokenKey][] = [
  [/^AI change waiting for approval$/i, 'ai_change'],
  [/^(?:Approval needed|Broadcast needs approval)$/i, 'approval'],
  [/^(?:Lead turned hot|Hot lead identified on call)$/i, 'hot_lead'],
  [/^Missed call\b/i, 'missed_call'],
  [/^Payment overdue$/i, 'payment_overdue'],
  [/^(?:Response time missed|New lead is waiting|Fresh lead still not called)$/i, 'response_due'],
  [/^Customer wants a site visit$/i, 'site_visit'],
];

/** Which fixed sentence a stored notification gets, or null when it should not be spoken. */
export function spokenKeyFor(n: { kind: string; title: string }): SpokenKey | null {
  const title = String(n.title ?? '').trim();
  switch (n.kind) {
    case 'new_lead': return 'new_lead';
    case 'followup': return 'followup_due';
    case 'overdue': return 'followup_overdue';
    case 'team':
      if (/^Message from /.test(title)) return 'staff_message';
      if (/^Team follow-up overdue$/i.test(title)) return 'team_overdue';
      return null;
    case 'message': return 'whatsapp';
    case 'security': return 'security';
    case 'ai_job': return 'ai_job';
    case '': {
      for (const [re, key] of BY_TITLE) if (re.test(title)) return key;
      return null;
    }
    default: return null;
  }
}

const SUMMARY: Record<VoiceLang, (n: string) => string> = {
  en: (n) => `And ${n} more ${n === '1' ? 'alert' : 'alerts'}.`,
  hi: (n) => `और ${n} अलर्ट हैं।`,
  mr: (n) => `आणखी ${n} सूचना आहेत.`,
};

/** "And N more alerts." The only phrase with a number in it (a count of alerts, never data). */
export function summaryPhrase(n: number, lang: VoiceLang): string {
  const count = String(Math.max(1, Math.floor(Number(n) || 1)));
  return (SUMMARY[lang] ?? SUMMARY.en)(count);
}
