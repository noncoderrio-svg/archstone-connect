/** What one person wrote down about the customer on their own part. */
export interface PersonDetails {
  notes?: string | null; email?: string | null; configuration?: string | null; budget_lakhs?: number | null; preferred_location?: string | null; timeline?: string | null;
  profile?: Record<string, unknown> | string | null;
}
/** What the server sends about the people on a shared lead (GET /leads/:id/people). Admins, and managers for their own people. */
export interface PersonCard {
  user_id: number; name: string; role: string; main?: boolean; status: 'active' | 'closed' | string; closed_reason: string; closed_at: string | null; added_at: string;
  project: { id: number; name: string } | null; stage: string; lost_reason: string; temperature: string; score: number; labels: string[];
  last_result: string; first_response_minutes: number | null;
  calls: number; connected: number; talk_seconds: number; last_call_at: string | null; recordings: number;
  visits: number; next_visit_at: string | null; next_follow_up: { id: number; type: string; due_at: string } | null;
  details?: PersonDetails | null;
}
export interface PeoplePage {
  lead: { id: number; name: string; stage: string; stopped: boolean; main_user_id?: number | null };
  shared?: boolean; can_edit: boolean; sharing_on?: boolean; max_people?: number;
  safety?: { gap_minutes: number; daily_limit: number; calls_today: number; last_call_at: string | null; last_caller: string | null; next_free_at: string | null };
  people: PersonCard[];
  earlier: { user_id: number; name: string; calls: number; talk_seconds: number; last_at: string | null }[];
}
/** Someone an admin can put on a lead (GET /shared-leads/people-options). */
export interface PersonOption {
  id: number; name: string; role: string; on_duty: boolean; open_leads: number; projects: { id: number; name: string }[]; default_project_id: number | null; on_lead: boolean;
}
export interface PeopleOptions { max_people: number; on_duty_count: number; people: PersonOption[] }
export interface SharedRules { enabled: boolean; max_people: number; gap_minutes: number; daily_limit: number }

/** One person to choose from when an action needs to know whose part it changes. */
export interface PartChoice { user_id: number; name: string; status: string; stage: string; project?: { id: number; name: string } | null; labels?: string[]; temperature?: string }
/** The answer: whose part. Empty on a lead with one owner, so the request is the same as ever. */
export interface Who { person_id?: number; part?: PartChoice }
export const whoBody = (who?: Who | null) => (who?.person_id ? { person_id: who.person_id } : {});
