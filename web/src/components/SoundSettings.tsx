// Notification sounds screens: the company settings (Settings, Sounds) and each person's own (Account).
import { Play, Trash2, Upload, Volume2 } from 'lucide-react';
import { type ReactNode, useRef, useState } from 'react';
import { BUILTIN_SOUNDS } from '../../../shared/sounds.ts';
import { api, uploadWithProgress, useApi } from '../lib/api.ts';
import { setSound, soundOn } from '../lib/alerts.ts';
import { type SoundConfig, playChoice, preloadUpload, soundsChanged, testAllSounds, unlockSound } from '../lib/sounds.ts';
import { Button, Card, Empty, ErrorNote, IconChip, Notice, Select, Spinner, Switch, TextField, useAction, useConfirm, useToast } from './ui.tsx';

const hourLabel = (hour: number) => `${hour % 12 || 12} ${hour % 24 < 12 ? 'am' : 'pm'}`;
const seconds = (ms: number | null) => (ms === null ? '' : `${(ms / 1000).toFixed(1)} s · `);

/** Plays a choice so the person can hear it. A tap is allowed to start sound, so this also unlocks the browser. */
function usePlay() {
  const toast = useToast();
  return async (choice: string, volume: number) => {
    unlockSound();
    if (choice === 'none') { toast('That alert is set to No sound.'); return; }
    if (!(await playChoice(choice, volume))) toast('Your browser is not allowing sound yet. Tap anywhere on the page, then try again.', true);
  };
}

function Choices({ uploads, withDefault }: { uploads: SoundConfig['uploads']; withDefault?: string }) {
  return (
    <>
      {withDefault && <option value="">{withDefault}</option>}
      <optgroup label="Built-in sounds">{BUILTIN_SOUNDS.map((s) => <option key={s.key} value={`builtin:${s.key}`}>{s.label}</option>)}</optgroup>
      {uploads.length > 0 && <optgroup label="Uploaded sounds">{uploads.map((u) => <option key={u.id} value={`upload:${u.id}`}>{u.name}</option>)}</optgroup>}
      <option value="none">No sound</option>
    </>
  );
}

function Volume({ value, onChange, label }: { value: number; onChange: (v: number) => void; label: string }) {
  return (
    <label className="flex items-center gap-3 text-sm">
      <Volume2 size={18} className="shrink-0 text-muted" aria-hidden />
      <input type="range" min={0} max={100} step={5} value={value} aria-label={label} onChange={(e) => onChange(Number(e.target.value))} className="h-10 min-w-0 flex-1 accent-[var(--brand)]" />
      <span className="w-10 text-right tabular-nums">{value}%</span>
    </label>
  );
}

// ---------- Settings, Sounds (administrators) ----------
export function AdminSounds() {
  const { data, error, reload } = useApi<SoundConfig>('/sounds', ['sounds']);
  if (error) return <ErrorNote>{error}</ErrorNote>;
  if (!data) return <Spinner />;
  const c = data.company;
  return <AdminForm key={JSON.stringify([c, data.uploads.map((u) => u.id)])} cfg={data} reload={reload} />;
}

function AdminForm({ cfg, reload }: { cfg: SoundConfig; reload: () => void }) {
  const [choices, setChoices] = useState<Record<string, string>>(cfg.company.choices);
  const [volume, setVolume] = useState(cfg.company.volume);
  const [quiet, setQuiet] = useState(cfg.company.respect_quiet);
  const [lock, setLock] = useState(cfg.company.staff_can_change);
  const { busy, run } = useAction();
  const play = usePlay();
  const confirm = useConfirm();
  const manage = cfg.can_manage;
  const dirty = JSON.stringify([choices, volume, quiet, lock]) !== JSON.stringify([cfg.company.choices, cfg.company.volume, cfg.company.respect_quiet, cfg.company.staff_can_change]);

  const save = () => run(async () => {
    await api.put('/sounds/company', { choices, volume, respect_quiet: quiet, staff_can_change: lock });
    soundsChanged();
    reload();
  }, 'Sound settings saved');

  const remove = async (u: SoundConfig['uploads'][number]) => {
    const used = cfg.types.filter((t) => choices[t.key] === `upload:${u.id}`).length;
    const ok = await confirm({
      title: `Delete "${u.name}"?`, danger: true, confirmLabel: 'Delete sound',
      body: used ? `${used} alert${used > 1 ? 's use' : ' uses'} it. They will go back to their default sound.` : 'This cannot be undone.',
    });
    if (!ok) return;
    await run(async () => { await api.del(`/sounds/files/${u.id}`); soundsChanged(); reload(); }, 'Sound deleted');
  };

  return (
    <div className="max-w-3xl space-y-3">
      {!manage && <Notice>Only an administrator can change the company sounds. You can listen to them here.</Notice>}
      <Card className="space-y-3 p-4">
        <div>
          <h2 className="text-[15px] font-semibold">Sound for each alert</h2>
          <p className="text-sm text-muted">Pick what plays when each kind of alert arrives. Sound never replaces the pop-up and the bell, it only adds to them.</p>
        </div>
        <ul className="divide-y divide-line">
          {cfg.types.map((t) => (
            <li key={t.key} className="flex flex-wrap items-center gap-2 py-2">
              <span className="min-w-0 flex-1 basis-56 text-sm font-medium">{t.label}</span>
              <Select aria-label={`Sound for ${t.label}`} className="w-56 max-w-full" disabled={!manage} value={choices[t.key] ?? `builtin:${t.builtin}`} onChange={(e) => setChoices({ ...choices, [t.key]: e.target.value })}>
                <Choices uploads={cfg.uploads} />
              </Select>
              <Button size="sm" aria-label={`Play sound for ${t.label}`} onClick={() => play(choices[t.key] ?? `builtin:${t.builtin}`, volume)}><Play size={14} />Play</Button>
            </li>
          ))}
        </ul>
      </Card>

      <Card className="space-y-4 p-4">
        <h2 className="text-[15px] font-semibold">Volume, quiet hours and staff choice</h2>
        <Volume label="Company volume" value={volume} onChange={setVolume} />
        <label className="flex items-start gap-2 text-sm">
          <input type="checkbox" className="mt-1 accent-[var(--brand)]" disabled={!manage} checked={quiet} onChange={(e) => setQuiet(e.target.checked)} />
          <span>No sounds during quiet hours
            <span className="block text-[13px] text-muted">{cfg.quiet.start === cfg.quiet.end ? 'Quiet hours are not set.' : `Uses the quiet hours in the Alerts tab: ${hourLabel(cfg.quiet.start)} to ${hourLabel(cfg.quiet.end)}.`}{cfg.company.respect_quiet && !cfg.quiet.active ? ' Quiet hours are switched off there, so sounds can play at any time.' : ''}</span>
          </span>
        </label>
        <div className="flex items-center gap-3">
          <Switch label="Staff may change their own sounds" checked={lock} disabled={!manage} onChange={setLock} />
          <span className="text-sm">Staff may change their own sounds
            <span className="block text-[13px] text-muted">When this is off, everyone hears the company sounds. People can still turn sound off or change the volume.</span>
          </span>
        </div>
        {manage && <Button variant="primary" busy={busy} disabled={!dirty} onClick={save}>Save sound settings</Button>}
      </Card>

      <UploadCard cfg={cfg} manage={manage} reload={reload} onUse={(type, id) => setChoices({ ...choices, [type]: `upload:${id}` })} remove={remove} play={(id) => play(`upload:${id}`, volume)} />
    </div>
  );
}

function UploadCard({ cfg, manage, reload, onUse, remove, play }: {
  cfg: SoundConfig; manage: boolean; reload: () => void; onUse: (type: string, id: number) => void;
  remove: (u: SoundConfig['uploads'][number]) => void; play: (id: number) => void;
}) {
  const toast = useToast();
  const input = useRef<HTMLInputElement>(null);
  const [name, setName] = useState('');
  const [file, setFile] = useState<File | null>(null);
  const [progress, setProgress] = useState<number | null>(null);
  const [problem, setProblem] = useState('');
  const { bytes, seconds: maxSeconds } = cfg.limits;

  /** Checks size and length in the browser first, so a wrong file is turned away before it is sent. */
  const pick = async (f: File | null) => {
    setProblem('');
    setFile(null);
    if (!f) return;
    if (f.size > bytes) return setProblem('That file is over 1 MB. Use a shorter or smaller sound.');
    const length = await new Promise<number | null>((resolve) => {
      const url = URL.createObjectURL(f);
      const probe = new Audio();
      probe.preload = 'metadata';
      probe.onloadedmetadata = () => { URL.revokeObjectURL(url); resolve(Number.isFinite(probe.duration) ? probe.duration : null); };
      probe.onerror = () => { URL.revokeObjectURL(url); resolve(null); };
      probe.src = url;
    });
    if (length !== null && length > maxSeconds + 0.25) return setProblem(`That sound is ${length.toFixed(1)} seconds long. Sounds can be at most ${maxSeconds} seconds.`);
    setFile(f);
    if (!name) setName(f.name.replace(/\.[^.]+$/, '').slice(0, 60));
  };

  const send = async () => {
    if (!file || !name.trim()) return;
    setProgress(0);
    setProblem('');
    try {
      const saved = await uploadWithProgress<{ id: number }>(`/sounds/upload?name=${encodeURIComponent(name.trim())}`, file, setProgress);
      preloadUpload(saved.id);
      toast('Sound uploaded');
      setFile(null);
      setName('');
      if (input.current) input.current.value = '';
      soundsChanged();
      reload();
    } catch (e) {
      setProblem((e as Error).message);
    } finally {
      setProgress(null);
    }
  };

  return (
    <Card className="space-y-3 p-4">
      <div>
        <h2 className="text-[15px] font-semibold">Your own sounds</h2>
        <p className="text-sm text-muted">MP3, WAV, OGG or M4A, up to 1 MB and {maxSeconds} seconds. Files are checked, kept privately and only played to signed-in staff.</p>
      </div>
      {manage && (
        <div className="space-y-2 rounded-xl border border-line p-3">
          <input ref={input} type="file" accept=".mp3,.wav,.ogg,.oga,.m4a,audio/*" aria-label="Choose a sound file" className="block w-full text-sm file:mr-3 file:min-h-10 file:rounded-lg file:border-0 file:bg-brand-soft file:px-3 file:text-brand-ink" onChange={(e) => void pick(e.target.files?.[0] ?? null)} />
          {file && <TextField label="Name" maxLength={60} value={name} onChange={(e) => setName(e.target.value)} />}
          {problem && <p role="alert" className="text-sm text-danger-ink">{problem}</p>}
          {progress !== null && <div role="progressbar" aria-valuenow={progress} aria-valuemin={0} aria-valuemax={100} className="h-2 overflow-hidden rounded-full bg-line"><div className="brand-grad h-full transition-[width]" style={{ width: `${progress}%` }} /></div>}
          {file && <Button variant="primary" busy={progress !== null} disabled={!name.trim()} onClick={() => void send()}><Upload size={15} />{progress !== null ? `Uploading ${progress}%` : 'Upload sound'}</Button>}
        </div>
      )}
      {!cfg.uploads.length ? <Empty title="No uploaded sounds yet">The built-in sounds are in use. Upload your own to use it for any alert.</Empty> : (
        <ul className="divide-y divide-line">
          {cfg.uploads.map((u) => (
            <li key={u.id} className="flex flex-wrap items-center gap-2 py-2">
              <div className="min-w-0 flex-1 basis-40">
                <p className="truncate text-sm font-medium">{u.name}</p>
                <p className="text-[13px] text-muted">{seconds(u.duration_ms)}{Math.max(1, Math.round(u.size / 1024))} KB</p>
              </div>
              <Button size="sm" aria-label={`Play ${u.name}`} onClick={() => play(u.id)}><Play size={14} />Play</Button>
              {manage && (
                <>
                  <Select aria-label={`Use ${u.name} for`} className="w-44" value="" onChange={(e) => { if (e.target.value) onUse(e.target.value, u.id); }}>
                    <option value="">Use for…</option>
                    {cfg.types.map((t) => <option key={t.key} value={t.key}>{t.label}</option>)}
                  </Select>
                  <Button size="sm" variant="danger" aria-label={`Delete ${u.name}`} onClick={() => remove(u)}><Trash2 size={14} />Delete</Button>
                </>
              )}
            </li>
          ))}
        </ul>
      )}
      {manage && cfg.uploads.length > 0 && <p className="text-[13px] text-muted">"Use for…" fills in the choice above. Press Save sound settings to keep it.</p>}
    </Card>
  );
}

// ---------- Account, Notifications (everyone) ----------
export function MySounds() {
  const { data, error, reload } = useApi<SoundConfig>('/sounds', ['sounds']);
  if (error) return <ErrorNote>{error}</ErrorNote>;
  if (!data) return null;
  return <SoundSection><MineForm key={JSON.stringify([data.mine, data.company.staff_can_change, data.uploads.map((u) => u.id)])} cfg={data} reload={reload} /></SoundSection>;
}

/** The card chrome used by the Account page sections. */
export function SoundSection({ children }: { children: ReactNode }) {
  return (
    <Card id="sounds" tone="info" className="scroll-mt-20 p-4">
      <div className="flex items-start gap-3">
        <IconChip icon={<Volume2 size={20} />} tone="info" />
        <div className="min-w-0 flex-1">
          <h2 className="text-[15px] font-semibold">Alert sounds</h2>
          <p className="text-sm text-muted">A short sound plays on this device when a new alert arrives while Archstone Connect is open. The pop-up and the bell always show too.</p>
          <div className="mt-3">{children}</div>
        </div>
      </div>
    </Card>
  );
}

function MineForm({ cfg, reload }: { cfg: SoundConfig; reload: () => void }) {
  const [on, setOn] = useState(cfg.mine.enabled && soundOn());
  const [custom, setCustom] = useState(cfg.mine.volume !== null);
  const [volume, setVolume] = useState(cfg.mine.volume ?? cfg.company.volume);
  const [choices, setChoices] = useState<Record<string, string>>(cfg.mine.choices);
  const [testing, setTesting] = useState<string | null>(null);
  const { busy, run } = useAction();
  const play = usePlay();
  const can = cfg.company.staff_can_change;
  const shown = (key: string) => choices[key] ?? cfg.company.choices[key];
  const label = (choice: string) => choice === 'none' ? 'No sound' : choice.startsWith('upload:') ? cfg.uploads.find((u) => `upload:${u.id}` === choice)?.name ?? 'Company sound' : BUILTIN_SOUNDS.find((s) => `builtin:${s.key}` === choice)?.label ?? 'Company sound';

  const save = () => run(async () => {
    setSound(on);
    await api.put('/sounds/mine', { enabled: on, volume: custom ? volume : null, ...(can ? { choices } : {}) });
    soundsChanged();
    reload();
  }, 'Sound choices saved');
  const reset = () => run(async () => { await api.post('/sounds/mine/reset'); soundsChanged(); reload(); }, 'Back to the company sounds');
  const test = async () => {
    unlockSound();
    const effective = Object.fromEntries(cfg.types.map((t) => [t.key, shown(t.key) ?? `builtin:${t.builtin}`]));
    await testAllSounds(effective, custom ? volume : cfg.company.volume, setTesting);
  };

  return (
    <div className="space-y-3">
      <div className="flex items-center gap-3">
        <Switch label="Play alert sounds" checked={on} onChange={setOn} />
        <span className="text-sm">Play alert sounds</span>
      </div>
      {cfg.quiet.active && <p className="text-[13px] text-muted">No sounds during quiet hours ({hourLabel(cfg.quiet.start)} to {hourLabel(cfg.quiet.end)}).</p>}
      <div className="space-y-1">
        <label className="flex items-center gap-2 text-sm"><input type="checkbox" className="accent-[var(--brand)]" checked={!custom} onChange={(e) => { setCustom(!e.target.checked); if (e.target.checked) setVolume(cfg.company.volume); }} />Use the company volume ({cfg.company.volume}%)</label>
        {custom && <Volume label="My volume" value={volume} onChange={setVolume} />}
      </div>
      {!can && <p className="text-[13px] text-muted">Your administrator has set the sound for each alert. You can still turn sound on or off and change the volume.</p>}
      <ul className="divide-y divide-line">
        {cfg.types.map((t) => (
          <li key={t.key} className="flex flex-wrap items-center gap-2 py-2">
            <span className="min-w-0 flex-1 basis-52 text-sm">{t.label}{testing === t.key && <span className="ml-2 text-[13px] text-brand-ink">Playing…</span>}</span>
            {can
              ? <Select aria-label={`My sound for ${t.label}`} className="w-52 max-w-full" value={choices[t.key] ?? ''} onChange={(e) => { const next = { ...choices }; if (e.target.value) next[t.key] = e.target.value; else delete next[t.key]; setChoices(next); }}>
                  <Choices uploads={cfg.uploads} withDefault={`Company default: ${label(cfg.company.choices[t.key])}`} />
                </Select>
              : <span className="text-sm text-muted">{label(cfg.company.choices[t.key])}</span>}
            <Button size="sm" aria-label={`Play sound for ${t.label}`} onClick={() => play(shown(t.key), custom ? volume : cfg.company.volume)}><Play size={14} />Play</Button>
          </li>
        ))}
      </ul>
      <div className="flex flex-wrap gap-2">
        <Button variant="primary" busy={busy} onClick={save}>Save</Button>
        <Button onClick={() => void test()} disabled={testing !== null}><Play size={14} />Test all sounds</Button>
        {can && <Button busy={busy} onClick={reset}>Use company default</Button>}
      </div>
    </div>
  );
}
