// Release D: the custom-command editor's working copy, and turning it back into a command to save. No browser code here,
// so the tests can load it.
import type { CommandDef, CommandStep } from './api.ts';

export interface EditLookup { key: number; kind: 'lookup'; tool: string; argsText: string; label: string }
export interface EditAi { key: number; kind: 'ai'; instructions: string; tools: string[]; label: string }
export type EditStep = EditLookup | EditAi;
export interface EditDef extends Omit<CommandDef, 'steps'> { steps: EditStep[] }

let stepKey = 0;
export const lookup = (tool: string, args: Record<string, unknown>, label = ''): EditLookup => ({ key: ++stepKey, kind: 'lookup', tool, argsText: JSON.stringify(args), label });
export const aiStep = (instructions: string, tools: string[] = [], label = ''): EditAi => ({ key: ++stepKey, kind: 'ai', instructions, tools, label });

/**
 * The editor's text back into a command. Returns a plain-words problem instead when a details box is not written correctly.
 * With "Changes per run" at 0, tools that change data are left out of every AI step: their boxes show unticked and cannot
 * be changed, so they must not be saved either. They come back ticked if the number is raised again before saving.
 */
export const fromEdit = (e: EditDef, writeTools: ReadonlySet<string> = new Set()): CommandDef | string => {
  const steps: CommandStep[] = [];
  for (const [i, st] of e.steps.entries()) {
    const label = st.label.trim() || undefined;
    if (st.kind === 'ai') {
      const tools = e.max_changes === 0 ? st.tools.filter((t) => !writeTools.has(t)) : st.tools;
      steps.push({ kind: 'ai', instructions: st.instructions, tools, ...(label ? { label } : {}) });
      continue;
    }
    let args: unknown;
    try { args = st.argsText.trim() ? JSON.parse(st.argsText) : {}; } catch { return `Step ${i + 1}: the details are not written correctly. Use the form {"name": "value"}.`; }
    if (!args || typeof args !== 'object' || Array.isArray(args)) return `Step ${i + 1}: write the details as {"name": "value"}.`;
    steps.push({ kind: 'lookup', tool: st.tool, args: args as Record<string, unknown>, ...(label ? { label } : {}) });
  }
  const { steps: _drop, ...rest } = e;
  return { ...rest, name: rest.name.trim(), description: rest.description.trim(), steps };
};
