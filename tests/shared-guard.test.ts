// Guards for shared leads, read from the source: nobody goes around the two filters, no lead column is left unsorted,
// and only sharedLeads.ts writes to a person's part.
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { join, relative } from 'node:path';
import { after, before, test } from 'node:test';
import { prepareEnv, startHarness, type Harness } from './helpers/harness.ts';

/**
 * Files not converted to leadView / viewLead / workLead yet. They are safe (shared leads are simply missing there for everyone but an
 * admin) but unfinished. Take a file out once it is converted. The list must be empty before the switch may be used.
 */
const NOT_CONVERTED = new Set<string>([
]);

const root = join(import.meta.dirname, '..', 'server');
const files = (readdirSync(root, { recursive: true, withFileTypes: true }) as any[])
  .filter((f) => f.isFile() && f.name.endsWith('.ts'))
  .map((f) => join(f.parentPath, f.name))
  .map((path) => ({ name: relative(root, path).replace(/\\/g, '/'), text: readFileSync(path, 'utf8') }));
/** The code without comments, so words in an explanation do not count. */
const code = (text: string) => text.replace(/\/\*[\s\S]*?\*\//g, '').replace(/(^|\s)\/\/.*$/gm, '$1');

const dir = prepareEnv('shared-guard');
let h: Harness;
before(async () => { h = await startHarness(dir); });
after(() => h.stop());

test('leadScope, visibleLead and workableLead are used only in core.ts and the files still waiting', () => {
  const users = files.filter((f) => f.name !== 'services/core.ts' && /\b(leadScope|visibleLead|workableLead)\(/.test(code(f.text))).map((f) => f.name);
  assert.deepEqual(users.filter((f) => !NOT_CONVERTED.has(f)), [], 'use leadView, viewLead or workLead from services/sharedLeads.ts');
  assert.deepEqual(files.filter((f) => !['services/core.ts', 'services/sharedView.ts'].includes(f.name) && /\brawLeadScope\(/.test(code(f.text))).map((f) => f.name), []);
});

test('every file has been converted', () => {
  assert.equal(NOT_CONVERTED.size, 0);
  const left = files.filter((f) => NOT_CONVERTED.has(f.name) && /\b(leadScope|visibleLead|workableLead)\(/.test(code(f.text))).map((f) => f.name);
  assert.deepEqual(left, []);
});

test('only sharedLeads.ts writes to lead_members', () => {
  const writers = files.filter((f) => /(UPDATE|INSERT|DELETE|REPLACE)[^`';]{0,40}\blead_members\b/.test(code(f.text))).map((f) => f.name);
  assert.deepEqual(writers, ['services/sharedLeads.ts']);
});

test('every column of leads is sorted into exactly one group, and a part has every column it is asked for', async () => {
  const { CHAT_COLUMNS, PART_COLUMNS, SAME_COLUMNS, WORKED_COLUMNS } = await import('../server/services/sharedLeads.ts');
  const sorted = [...PART_COLUMNS, ...SAME_COLUMNS, ...Object.keys(WORKED_COLUMNS), ...Object.keys(CHAT_COLUMNS)].sort();
  const columns = (table: string) => h.db.all(`PRAGMA table_info(${table})`).map((c: any) => c.name).sort();
  assert.equal(new Set(sorted).size, sorted.length, 'no column is in two groups');
  assert.deepEqual(columns('leads'), sorted, 'a new column of leads must be sorted in services/sharedView.ts');
  const part = columns('lead_members');
  assert.deepEqual(PART_COLUMNS.filter((c) => !part.includes(c)), []);
});
