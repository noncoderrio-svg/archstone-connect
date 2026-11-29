// Notification sounds: company settings (admins), each person's own choices, and the uploaded sound files.
import { basename } from 'node:path';
import { Router } from 'express';
import { z } from 'zod';
import { BUILTIN_KEYS, CHOICE_PATTERN, SOUND_LIMITS, SOUND_TYPE_KEYS, type SoundType } from '../../shared/sounds.ts';
import { HttpError, requirePermission } from '../auth.ts';
import { all, run, setSetting, tx } from '../db.ts';
import { audit, broadcast } from '../services/core.ts';
import { companySounds, readSoundFile, removeSoundFile, saveSoundFile, saveUserSounds, soundConfigFor, uploadedSounds, userSounds } from '../services/sounds.ts';

export const sounds = Router();

const choiceText = z.string().regex(CHOICE_PATTERN, 'Choose a built-in sound, an uploaded sound or No sound.');
const choices = z.record(z.string(), choiceText).superRefine((value, ctx) => {
  for (const key of Object.keys(value)) if (!(SOUND_TYPE_KEYS as string[]).includes(key)) ctx.addIssue({ code: 'custom', message: 'Unknown alert type.' });
});

/** Every choice must point at a built-in sound or a sound that is really uploaded. */
function assertReal(picked: Record<string, string>) {
  const ids = new Set(uploadedSounds().map((u) => u.id));
  for (const choice of Object.values(picked)) {
    if (choice.startsWith('builtin:') && !BUILTIN_KEYS.includes(choice.slice(8))) throw new HttpError(400, 'That built-in sound does not exist.');
    if (choice.startsWith('upload:') && !ids.has(Number(choice.slice(7)))) throw new HttpError(400, 'That uploaded sound no longer exists. Refresh and choose again.');
  }
}

/** The settings and choices for the signed-in person, and what each alert type plays for them. */
sounds.get('/sounds', (req, res) => {
  res.json({ ...soundConfigFor(req.user.id), can_manage: req.user.permissions.includes('settings.manage'), limits: SOUND_LIMITS });
});

sounds.put('/sounds/company', requirePermission('settings.manage'), (req, res) => {
  const b = z.object({
    choices,
    volume: z.number().int().min(0).max(100),
    respect_quiet: z.boolean(),
    staff_can_change: z.boolean(),
  }).parse(req.body);
  assertReal(b.choices);
  const before = companySounds();
  setSetting('notification_sounds', b);
  const changed = [
    ...SOUND_TYPE_KEYS.filter((t) => (before.choices[t] ?? '') !== (b.choices[t] ?? '')).map((t) => `${t}: ${b.choices[t] ?? 'default'}`),
    ...(before.volume !== b.volume ? [`volume ${b.volume}%`] : []),
    ...(before.respect_quiet !== b.respect_quiet ? [`quiet hours ${b.respect_quiet ? 'on' : 'off'}`] : []),
    ...(before.staff_can_change !== b.staff_can_change ? [`staff may change ${b.staff_can_change ? 'on' : 'off'}`] : []),
  ];
  audit(req, 'sounds.settings', 'sounds', '', changed.join('; ') || 'saved, nothing changed');
  broadcast('sounds');
  res.json({ ok: true });
});

/** A person's own choices. Sound on or off and volume are always theirs; the choice per alert needs the admin's permission. */
sounds.put('/sounds/mine', (req, res) => {
  const b = z.object({ enabled: z.boolean().optional(), volume: z.number().int().min(0).max(100).nullable().optional(), choices: choices.optional() }).parse(req.body);
  const company = companySounds();
  if (b.choices && Object.keys(b.choices).length && !company.staff_can_change) throw new HttpError(403, 'Your administrator has locked the alert sounds. You can still turn sound on or off and change the volume.');
  if (b.choices) assertReal(b.choices);
  const mine = userSounds(req.user.id);
  saveUserSounds(req.user.id, {
    enabled: b.enabled ?? mine.enabled,
    volume: b.volume === undefined ? mine.volume : b.volume,
    choices: b.choices ? (b.choices as Partial<Record<SoundType, string>>) : mine.choices,
  });
  res.json(soundConfigFor(req.user.id));
});

sounds.post('/sounds/mine/reset', (req, res) => {
  const mine = userSounds(req.user.id);
  saveUserSounds(req.user.id, { enabled: mine.enabled, volume: null, choices: {} });
  res.json(soundConfigFor(req.user.id));
});

sounds.post('/sounds/upload', requirePermission('settings.manage'), async (req, res) => {
  const q = z.object({ name: z.string().trim().min(1, 'Give the sound a name.').max(60) }).parse(req.query);
  const refuse = (error: HttpError) => {
    res.setHeader('Connection', 'close');
    throw error;
  };
  if ((Number(req.headers['content-length']) || 0) > SOUND_LIMITS.bytes) refuse(new HttpError(413, 'That sound is over 1 MB. Use a shorter or smaller file.'));
  const parts: Buffer[] = [];
  let size = 0;
  for await (const chunk of req) {
    size += (chunk as Buffer).length;
    if (size > SOUND_LIMITS.bytes) refuse(new HttpError(413, 'That sound is over 1 MB. Use a shorter or smaller file.'));
    parts.push(chunk as Buffer);
  }
  const name = basename(q.name).replace(/[^\w.\- ]+/g, '_');
  const saved = saveSoundFile(Buffer.concat(parts), name, req.user.id, SOUND_LIMITS);
  audit(req, 'sounds.upload', 'sound', saved.id, name);
  broadcast('sounds');
  res.status(201).json(saved);
});

/** The file itself, only to a signed-in person. There is no public link. */
sounds.get('/sounds/files/:id', (req, res) => {
  const file = readSoundFile(Number(req.params.id));
  res.setHeader('Cache-Control', 'private, max-age=3600');
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.type(file.mime).send(file.data);
});

sounds.delete('/sounds/files/:id', requirePermission('settings.manage'), (req, res) => {
  const id = Number(req.params.id);
  const name = tx(() => {
    const removed = removeSoundFile(id);
    // Any alert type that used this sound goes back to its built-in default.
    const company = companySounds();
    const choices = Object.fromEntries(Object.entries(company.choices).filter(([, v]) => v !== `upload:${id}`));
    setSetting('notification_sounds', { ...company, choices });
    for (const u of all<{ id: number; sound_prefs: string }>(`SELECT id, sound_prefs FROM users WHERE sound_prefs LIKE ?`, `%upload:${id}"%`)) {
      const prefs = userSounds(u.id);
      run('UPDATE users SET sound_prefs = ? WHERE id = ?', JSON.stringify({ ...prefs, choices: Object.fromEntries(Object.entries(prefs.choices).filter(([, v]) => v !== `upload:${id}`)) }), u.id);
    }
    return removed;
  });
  audit(req, 'sounds.delete', 'sound', id, name);
  broadcast('sounds');
  res.json({ ok: true });
});
