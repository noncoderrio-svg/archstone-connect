// Release D: custom commands. An admin writes a command ("Good morning CRM") as a short list of steps: look-ups the server
// runs with fixed arguments, and AI steps limited to a chosen set of the registered tools. Nothing here creates a tool or
// widens a rule: a command can only use tools from TOOLS, every step is checked again as the person running it is now
// (jobs.ts), and any change still goes through the employee's Yes on a card (actions.ts).
// Matching a message to a command is plain server code (no AI call), so injected text can never start one.
import { z } from 'zod';
import { ROLES, type Role } from '../../../shared/domain.ts';
import { HttpError, type SessionUser } from '../../auth.ts';
import { all, get, nowIso, run } from '../../db.ts';
import { execSettings } from './settings.ts';
import { addDays, istToday, TOOLS, toolByName } from './tools.ts';

export type LookupStep = { kind: 'lookup'; tool: string; args: Record<string, unknown>; label?: string };
export type AiStep = { kind: 'ai'; instructions: string; tools: string[]; label?: string };
export type Step = LookupStep | AiStep;

export const OUTPUTS = ['short', 'bullets', 'report', 'spoken'] as const;
export type Output = (typeof OUTPUTS)[number];

export interface CommandDef {
  name: string;
  /** Normalised phrases (see normalise), 1 to 5. */
  triggers: string[];
  description: string;
  instructions: string;
  /** Empty: everyone who may use the AI. */
  roles: Role[];
  steps: Step[];
  output: Output;
  /** 'admin': every change from this command needs an admin's approval when a non-admin runs it. */
  approval: 'employee' | 'admin';
  /** 'fast': the Command Center's fast model when one is set, else the main one. */
  model: 'main' | 'fast';
  max_tool_calls: number;
  max_changes: number;
  max_minutes: number;
}

/** Release E: the most steps a command may have now (the admin's setting, never more than 40). */
export const stepCap = () => Math.min(40, execSettings().max_workflow_steps);

export const LIMITS = { steps: 10, aiSteps: 4, triggers: 5, name: 60, description: 200, instructions: 2000, label: 60 } as const;

// ---------- Text ----------
// Control characters (not tab or new line) never reach the AI or the screens.
const CONTROL = /[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/g;
const oneLine = (v: unknown) => String(v ?? '').replace(CONTROL, '').replace(/[\r\n\t]+/g, ' ').replace(/\s+/g, ' ').trim();
const multiLine = (v: unknown) => String(v ?? '').replace(/\r\n?/g, '\n').replace(CONTROL, '').trim();

/** How phrases are compared: NFKC, lower case, no punctuation (including । and ॥), single spaces. */
export function normalise(text: string): string {
  return String(text ?? '').normalize('NFKC').toLowerCase().replace(/\p{P}/gu, '').replace(/\s+/g, ' ').trim();
}

// ---------- Date words in look-up arguments ----------
export const DATE_WORDS = ['{{today}}', '{{yesterday}}', '{{tomorrow}}', '{{days_ago:N}}', '{{week_start}}', '{{month_start}}', '{{me}}'];
const WORD = /\{\{([^{}]*)\}\}/g;

function wordValue(raw: string, userId: number, today: string): string | number {
  const w = raw.trim().toLowerCase();
  if (w === 'today') return today;
  if (w === 'yesterday') return addDays(today, -1);
  if (w === 'tomorrow') return addDays(today, 1);
  if (w === 'week_start') {
    const dow = new Date(`${today}T00:00:00Z`).getUTCDay();
    return addDays(today, -((dow + 6) % 7));
  }
  if (w === 'month_start') return `${today.slice(0, 8)}01`;
  if (w === 'me') return userId;
  const ago = /^days_ago:(\d{1,3})$/.exec(w);
  if (ago && Number(ago[1]) <= 365) return addDays(today, -Number(ago[1]));
  throw new HttpError(400, `"{{${oneLine(raw).slice(0, 30)}}}" is not a known word. Use ${DATE_WORDS.join(', ')} (N from 0 to 365).`);
}

/**
 * Fills the date words in look-up arguments (string values only, at any depth). A whole value of {{me}} becomes the
 * runner's user id as a number; dates are India dates, YYYY-MM-DD.
 */
export function resolveTemplates(value: unknown, userId: number, today = istToday()): unknown {
  if (typeof value === 'string') {
    const whole = /^\{\{([^{}]*)\}\}$/.exec(value.trim());
    if (whole) return wordValue(whole[1], userId, today);
    const out = value.replace(WORD, (_m, w: string) => String(wordValue(w, userId, today)));
    if (out.includes('{{') || out.includes('}}')) throw new HttpError(400, 'A {{word}} is not written properly.');
    return out;
  }
  if (Array.isArray(value)) return value.map((v) => resolveTemplates(v, userId, today));
  if (value && typeof value === 'object') return Object.fromEntries(Object.entries(value).map(([k, v]) => [k, resolveTemplates(v, userId, today)]));
  return value;
}

// ---------- Validation ----------
const rawStep = z.object({
  kind: z.enum(['lookup', 'ai']),
  tool: z.string().max(60).optional(),
  args: z.record(z.string(), z.unknown()).optional(),
  instructions: z.string().max(10000).optional(),
  tools: z.array(z.string().max(60)).max(40).optional(),
  label: z.string().max(300).optional(),
});
const rawDef = z.object({
  name: z.string().max(300),
  triggers: z.array(z.string().max(400)).max(20),
  description: z.string().max(2000).default(''),
  instructions: z.string().max(20000).default(''),
  roles: z.array(z.string().max(40)).max(20).default([]),
  steps: z.array(rawStep).max(40),
  output: z.enum(OUTPUTS).default('short'),
  approval: z.enum(['employee', 'admin']).default('employee'),
  model: z.enum(['main', 'fast']).default('main'),
  max_tool_calls: z.number().int().min(1).max(20).default(6),
  max_changes: z.number().int().min(0).max(3).default(0),
  max_minutes: z.number().int().min(1).max(30).default(5),
});

const FIELD: Record<string, string> = {
  name: 'the name', triggers: 'the phrases', description: 'the description', instructions: 'the general instructions', roles: 'the roles',
  steps: 'the steps', output: 'the answer format', approval: 'who approves changes', model: 'the model',
  max_tool_calls: 'look-ups per AI step (1 to 20)', max_changes: 'changes per run (0 to 3)', max_minutes: 'the time limit (1 to 30 minutes)',
};

const toolLabel = (name: string) => toolByName(name)?.label ?? name;

/** Triggers already taken by other commands that are not switched off, from both their draft and their live version. */
function takenPhrases(selfId: number | null) {
  const taken = new Map<string, string>();
  for (const row of all<{ id: number; name: string; draft: string; published: string | null }>(`SELECT id, name, draft, published FROM ai_commands WHERE status != 'disabled'`)) {
    if (row.id === selfId) continue;
    for (const text of [row.draft, row.published]) {
      const def = parseStoredDef(text);
      for (const t of def?.triggers ?? []) if (!taken.has(normalise(t))) taken.set(normalise(t), row.name);
    }
  }
  return taken;
}

/**
 * Checks and cleans a command written by an admin. Throws HttpError(400) with plain words on the first problem.
 * The admin's own tool permissions are not checked here: permissions apply when the command runs.
 */
export function validateDef(raw: unknown, opts: { selfId?: number | null; userId?: number } = {}): CommandDef {
  const parsed = rawDef.safeParse(raw);
  if (!parsed.success) {
    const issue = parsed.error.issues[0];
    const [root, index] = issue.path;
    if (root === 'steps' && typeof index === 'number') throw new HttpError(400, `Check step ${index + 1}.`);
    throw new HttpError(400, `Check ${FIELD[String(root)] ?? 'the command'}.`);
  }
  const d = parsed.data;
  const name = oneLine(d.name);
  if (name.length < 2 || name.length > LIMITS.name) throw new HttpError(400, `Give the command a name of 2 to ${LIMITS.name} characters.`);

  const triggers: string[] = [];
  for (const t of d.triggers) {
    const n = normalise(oneLine(t));
    if (!n) continue;
    if (n.length < 3 || n.length > 80) throw new HttpError(400, `The phrase "${n.slice(0, 80)}" must be 3 to 80 characters long.`);
    if (!triggers.includes(n)) triggers.push(n);
  }
  if (!triggers.length || triggers.length > LIMITS.triggers) throw new HttpError(400, `Add 1 to ${LIMITS.triggers} phrases that start this command.`);

  const description = oneLine(d.description);
  if (description.length > LIMITS.description) throw new HttpError(400, `Keep the description under ${LIMITS.description} characters.`);
  const instructions = multiLine(d.instructions);
  if (instructions.length > LIMITS.instructions) throw new HttpError(400, `Keep the general instructions under ${LIMITS.instructions} characters.`);

  const roles: Role[] = [];
  for (const r of d.roles) {
    if (!(ROLES as readonly string[]).includes(r)) throw new HttpError(400, `"${oneLine(r).slice(0, 40)}" is not a role.`);
    if (!roles.includes(r as Role)) roles.push(r as Role);
  }

  const cap = stepCap();
  if (!d.steps.length || d.steps.length > cap) throw new HttpError(400, `A command can have 1 to ${cap} steps.`);
  if (d.steps.filter((s) => s.kind === 'ai').length > LIMITS.aiSteps) throw new HttpError(400, `A command can have at most ${LIMITS.aiSteps} AI steps.`);
  if (d.steps[d.steps.length - 1].kind !== 'ai') throw new HttpError(400, 'The last step must be an AI step: it writes the answer.');

  const steps: Step[] = d.steps.map((s, i) => {
    const n = i + 1;
    const label = oneLine(s.label ?? '').slice(0, LIMITS.label);
    if (s.kind === 'lookup') {
      const toolName = oneLine(s.tool ?? '');
      const tool = toolByName(toolName);
      if (!tool) throw new HttpError(400, `Step ${n}: choose a look-up.${toolName ? ` There is no tool "${toolName.slice(0, 60)}".` : ''}`);
      if (tool.kind !== 'read') throw new HttpError(400, `Step ${n}: "${tool.label}" makes changes, so it cannot be a look-up step. Use it in an AI step.`);
      const args = s.args ?? {};
      if (JSON.stringify(args).length > 2000) throw new HttpError(400, `Step ${n}: the look-up settings are too long.`);
      let sample: unknown;
      try {
        sample = resolveTemplates(args, opts.userId ?? 1);
      } catch (e) {
        throw new HttpError(400, `Step ${n}: ${e instanceof HttpError ? e.message : 'the look-up settings are not valid.'}`);
      }
      const check = tool.args.safeParse(sample);
      if (!check.success) {
        const why = check.error.issues.slice(0, 3).map((x) => `${x.path.join('.') || 'settings'}: ${x.message}`).join('; ');
        throw new HttpError(400, `Step ${n}: the settings for "${tool.label}" are not valid (${why}).`);
      }
      return { kind: 'lookup', tool: tool.name, args, ...(label ? { label } : {}) };
    }
    const stepText = multiLine(s.instructions ?? '');
    if (stepText.length > LIMITS.instructions) throw new HttpError(400, `Step ${n}: keep the instructions under ${LIMITS.instructions} characters.`);
    const tools: string[] = [];
    for (const raw of s.tools ?? []) {
      const tool = toolByName(oneLine(raw));
      if (!tool) throw new HttpError(400, `Step ${n}: there is no tool "${oneLine(raw).slice(0, 60)}".`);
      if (tool.kind === 'write' && d.max_changes === 0) throw new HttpError(400, `Step ${n}: "${tool.label}" makes changes, so set "changes per run" above 0.`);
      if (!tools.includes(tool.name)) tools.push(tool.name);
    }
    return { kind: 'ai', instructions: stepText, tools, ...(label ? { label } : {}) };
  });

  const taken = takenPhrases(opts.selfId ?? null);
  for (const t of triggers) {
    const owner = taken.get(t);
    if (owner) throw new HttpError(400, `The phrase "${t}" is already used by "${oneLine(owner)}".`);
  }

  return {
    name, triggers, description, instructions, roles, steps, output: d.output, approval: d.approval, model: d.model,
    max_tool_calls: d.max_tool_calls, max_changes: d.max_changes, max_minutes: d.max_minutes,
  };
}

/** A stored definition (already checked when it was saved). Unreadable: null. */
export function parseStoredDef(text: string | null | undefined): CommandDef | null {
  if (!text) return null;
  try {
    const d = JSON.parse(text) as CommandDef;
    return d && typeof d === 'object' && Array.isArray(d.steps) && Array.isArray(d.triggers) ? d : null;
  } catch {
    return null;
  }
}

// ---------- Matching ----------
export interface CommandMatch { id: number; name: string; def: CommandDef; trigger: string; extra: string }

/** Published commands this person may run, with their live definition. */
function runnable(user: SessionUser) {
  if (!user.permissions.includes('ai.use') || !execSettings().commands_enabled) return [];
  return all<{ id: number; name: string; published: string }>(`SELECT id, name, published FROM ai_commands WHERE status = 'published' AND published IS NOT NULL ORDER BY name, id`)
    .map((row) => ({ id: row.id, def: parseStoredDef(row.published) }))
    .filter((c): c is { id: number; def: CommandDef } => Boolean(c.def) && (!c.def!.roles.length || c.def!.roles.includes(user.role)));
}

/**
 * The command a message starts, if any: the whole message is a phrase, or starts with a phrase and a space (the rest is
 * `extra`, the employee's own added words). The longest phrase wins.
 */
export function matchCommand(user: SessionUser, message: string): CommandMatch | null {
  const text = normalise(message);
  if (!text) return null;
  let best: CommandMatch | null = null;
  for (const c of runnable(user)) {
    for (const raw of c.def.triggers) {
      const t = normalise(raw);
      if (!t || (text !== t && !text.startsWith(`${t} `))) continue;
      if (!best || t.length > best.trigger.length) best = { id: c.id, name: c.def.name, def: c.def, trigger: t, extra: text.slice(t.length).trim() };
    }
  }
  return best;
}

/** The commands shown to this person as chips. */
export function commandsFor(user: SessionUser) {
  return runnable(user).map((c) => ({ id: c.id, name: c.def.name, description: c.def.description, triggers: c.def.triggers }));
}

// ---------- Admin: drafts, publishing, switching off ----------
export const commandRow = (id: number) => (Number.isInteger(id) ? get<any>('SELECT * FROM ai_commands WHERE id = ?', id) : undefined);

function mustRow(id: number) {
  const row = commandRow(id);
  if (!row) throw new HttpError(404, 'Command not found.');
  return row;
}

/** What the Command Center sees of one command. */
const overLimit = (def: CommandDef | null) => Boolean(def && def.steps.length > stepCap());

export function commandAdminView(row: any) {
  return {
    id: row.id, name: row.name, status: row.status, version: row.version, published_version: row.published_version ?? null, tested_version: row.tested_version ?? null,
    draft: parseStoredDef(row.draft), published: parseStoredDef(row.published), updated_at: row.updated_at,
    // Release E: the live (or draft) command has more steps than the current limit allows; it will not run.
    over_limit: overLimit(parseStoredDef(row.published) ?? parseStoredDef(row.draft)),
  };
}

export function createCommand(admin: SessionUser, raw: unknown) {
  const def = validateDef(raw, { selfId: null, userId: admin.id });
  const { id } = run('INSERT INTO ai_commands(name, draft, version, status, created_by, updated_by) VALUES(?, ?, 1, ?, ?, ?)', def.name, JSON.stringify(def), 'draft', admin.id, admin.id);
  return mustRow(id);
}

/** Saves the draft. A real change bumps the version, so it must be tested again; a live command keeps running its published copy. */
export function saveCommandDraft(admin: SessionUser, id: number, raw: unknown) {
  const row = mustRow(id);
  const def = validateDef(raw, { selfId: row.id, userId: admin.id });
  const text = JSON.stringify(def);
  if (text !== row.draft) {
    run(`UPDATE ai_commands SET draft = ?, name = ?, version = version + 1, updated_by = ?, updated_at = ? WHERE id = ?`, text, def.name, admin.id, nowIso(), row.id);
  }
  return mustRow(id);
}

export function publishCommand(admin: SessionUser, id: number) {
  const row = mustRow(id);
  if (row.tested_version !== row.version) throw new HttpError(409, 'Test this version first.');
  // Checked again: a tool may have gone, or another command may have taken a phrase since the test.
  const def = validateDef(parseStoredDef(row.draft), { selfId: row.id, userId: admin.id });
  run(`UPDATE ai_commands SET published = ?, published_version = version, status = 'published', name = ?, updated_by = ?, updated_at = ? WHERE id = ?`,
    JSON.stringify(def), def.name, admin.id, nowIso(), row.id);
  return mustRow(id);
}

/** Switched off: it no longer matches, and running jobs of it stop at their next step. */
export function disableCommand(admin: SessionUser, id: number) {
  const row = mustRow(id);
  run(`UPDATE ai_commands SET status = 'disabled', updated_by = ?, updated_at = ? WHERE id = ?`, admin.id, nowIso(), row.id);
  return mustRow(id);
}

export function enableCommand(admin: SessionUser, id: number) {
  const row = mustRow(id);
  if (row.status !== 'disabled') return row;
  // Its phrases may have been taken while it was off.
  const taken = takenPhrases(row.id);
  for (const def of [parseStoredDef(row.draft), parseStoredDef(row.published)]) {
    for (const t of def?.triggers ?? []) {
      const owner = taken.get(normalise(t));
      if (owner) throw new HttpError(409, `The phrase "${normalise(t)}" is now used by "${oneLine(owner)}". Change it first.`);
    }
  }
  run(`UPDATE ai_commands SET status = ?, updated_by = ?, updated_at = ? WHERE id = ?`, row.published ? 'published' : 'draft', admin.id, nowIso(), row.id);
  return mustRow(id);
}

/** Only a command that never went live can be deleted; a live one has a history and is switched off instead. */
export function deleteCommand(id: number) {
  const row = mustRow(id);
  if (row.published || row.published_version !== null) throw new HttpError(409, 'Switch it off instead; it has a history.');
  run('DELETE FROM ai_commands WHERE id = ?', row.id);
}

/** The tools an admin can put in a command (the same list the Command Center shows). */
export const commandTools = () => TOOLS.map((t) => ({ name: t.name, label: t.label, description: t.description, kind: t.kind, permission: t.permission ?? null, feature: t.feature ?? null, fixed_roles: t.roles ?? null }));
