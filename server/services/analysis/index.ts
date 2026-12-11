// The shared analysis tools: fixed, read-only look-ups that work out answers from CRM data, always as the person asking
// (their lead scope, feature switches and permissions). Used by the Claude connector (server/mcp) and open to the in-app
// assistant. Nothing here writes, and no tool takes SQL, a URL or a command from the model.
import type { ReadTool } from '../aiExec/toolBase.ts';
import { CAMPAIGN_TOOLS } from './campaigns.ts';
import { DAILY_TOOLS } from './daily.ts';
import { OTHER_TOOLS } from './other.ts';

const byName = new Map([...DAILY_TOOLS, ...CAMPAIGN_TOOLS, ...OTHER_TOOLS].map((t) => [t.name, t]));
const ORDER = [
  'crm_daily_update', 'campaign_results', 'campaign_cost', 'funnel', 'telecaller_scorecard', 'speed_to_lead', 'paid_leads_not_called',
  'lost_reasons', 'period_compare', 'duplicates_overview', 'inventory_vs_demand',
] as const;

export const ANALYSIS_TOOLS: ReadTool[] = ORDER.map((n) => byName.get(n)!);

export const analysisToolByName = (name: string) => byName.get(name);

export { spendBook } from './campaigns.ts';
