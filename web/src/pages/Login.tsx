import { ArrowLeft, Check, Download, Share, ShieldCheck, Smartphone } from 'lucide-react';
import { useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { Button, ErrorNote, IconChip, Logo, Skyline, TextField } from '../components/ui.tsx';
import { api } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { useInstallApp } from '../lib/install.ts';

/** Installs the site as a phone/desktop app straight from the browser, so no APK download is needed. */
/** Shown once an admin has uploaded the Android app (or set an iPhone link). */
function DownloadApp() {
  const [info, setInfo] = useState<{ android: { version: string; size: number } | null; ios_url: string } | null>(null);
  useEffect(() => {
    fetch('/public/app-info').then((r) => (r.ok ? r.json() : null)).then(setInfo).catch(() => undefined);
  }, []);
  if (!info?.android && !info?.ios_url) return null;
  return (
    <a href="/app" className="mt-3 flex w-full items-center justify-center gap-2 rounded-lg border border-brand px-3 py-2.5 text-sm font-medium text-brand-ink hover:bg-brand-soft">
      <Smartphone size={16} /> Download the mobile app{info.android ? ` (${(info.android.size / 1048576).toFixed(0)} MB)` : ''}
    </a>
  );
}

function InstallApp() {
  const { canPrompt, iosHint, install } = useInstallApp();
  if (canPrompt) {
    return (
      <Button variant="ghost" className="mt-3 w-full" onClick={() => void install()}>
        <Download size={16} /> Install the Archstone app
      </Button>
    );
  }
  if (iosHint) {
    return (
      <p className="mt-4 flex items-start gap-2 rounded-lg bg-surface-2 px-3 py-2.5 text-[13px] text-muted">
        <Share size={16} className="mt-0.5 shrink-0" />
        <span>To install on iPhone, tap <b className="text-body">Share</b>, then <b className="text-body">Add to Home Screen</b>.</span>
      </p>
    );
  }
  return null;
}

const TAGLINE = 'Your project, our mandate. We market, sell and deliver every unit, from launch to handover.';

/** Sign-in pages: a night skyline with lit windows beside a clean form card, over a slow aurora in the brand colours. */
function Shell({ children }: { children: ReactNode }) {
  return (
    <div className="relative grid min-h-dvh overflow-hidden lg:grid-cols-[1.1fr_1fr]">
      <div className="aurora" aria-hidden="true"><span /><span /><span /></div>
      <div className="pattern-arch relative hidden overflow-hidden bg-[linear-gradient(160deg,rgb(20_14_10/55%),rgb(20_14_10/15%))] p-12 text-white lg:flex lg:flex-col lg:justify-center">
        <div className="stagger relative z-10 max-w-md">
          <Logo variant="light" className="mb-10 w-72" />
          <p className="text-sm tracking-widest text-white/75 uppercase">Real estate mandates</p>
          <p className="mt-4 font-display text-4xl leading-snug">{TAGLINE}</p>
        </div>
        <Skyline variant="light" className="pointer-events-none absolute inset-x-0 bottom-0 h-[46%] w-full" />
      </div>
      <main className="relative flex items-center justify-center p-5 sm:p-8">
        <div className="glass dialog card-accent tone-brand w-full max-w-sm rounded-3xl p-6 shadow-2xl sm:p-8">
          <div className="lg:hidden"><Logo className="mx-auto mb-7 w-60 max-w-full" /></div>
          {children}
        </div>
      </main>
    </div>
  );
}

export function Login() {
  const { refresh, demoMode } = useAuth();
  const [form, setForm] = useState({ email: '', password: '', remember: true });
  const [code, setCode] = useState('');
  const [needsCode, setNeedsCode] = useState(false);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError('');
    try {
      const r = await api.post('/auth/login', needsCode ? { ...form, code } : form);
      if (r.needs_code) setNeedsCode(true);
      else await refresh();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Shell>
      {needsCode && <div className="mb-3 flex justify-center"><IconChip icon={<ShieldCheck size={22} />} tone="brand" size="lg" solid /></div>}
      <h1 className="page-title text-center text-2xl font-bold">{needsCode ? 'Two-step check' : 'Welcome back'}</h1>
      <p className="mt-1 mb-6 text-center text-muted">{needsCode ? 'Enter your two-factor code' : 'Sign in to Archstone Connect'}</p>
      <form onSubmit={submit} className="space-y-4">
        {error && <ErrorNote>{error}</ErrorNote>}
        {needsCode ? (
          <TextField label="6-digit code or recovery code" hint="From your authenticator app." autoComplete="one-time-code" autoFocus required value={code} onChange={(e) => setCode(e.target.value)} />
        ) : (
          <>
            <TextField label="Email or mobile number" type="text" autoComplete="username" required value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })} />
            <TextField label="Password" type="password" autoComplete="current-password" required value={form.password} onChange={(e) => setForm({ ...form, password: e.target.value })} />
            <label className="flex items-start gap-2 text-sm text-body">
              <input type="checkbox" className="mt-0.5 accent-[var(--brand)]" checked={form.remember} onChange={(e) => setForm({ ...form, remember: e.target.checked })} />
              <span>Remember me<span className="block text-[13px] text-muted">Untick this on a shared computer.</span></span>
            </label>
          </>
        )}
        <Button type="submit" variant="primary" busy={busy} className="w-full">{needsCode ? 'Verify' : 'Sign in'}</Button>
        {needsCode && (
          <Button variant="ghost" className="w-full" onClick={() => { setNeedsCode(false); setCode(''); setError(''); }}>
            <ArrowLeft size={15} /> Back
          </Button>
        )}
      </form>
      <DownloadApp />
      <InstallApp />
      <p className="mt-5 text-center text-[13px] text-muted">
        {demoMode ? 'Demo installation.' : ''} Accounts are created by your administrator.
      </p>
    </Shell>
  );
}

export function ChangePassword() {
  const { refresh, logout, user } = useAuth();
  const [form, setForm] = useState({ current: '', next: '', confirm: '' });
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (form.next !== form.confirm) return setError('The two new passwords do not match.');
    setBusy(true);
    setError('');
    try {
      await api.post('/auth/password', { current: form.current, next: form.next });
      await refresh();
    } catch (err) {
      setError((err as Error).message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Shell>
      <h1 className="page-title text-center text-2xl font-bold">Set your password</h1>
      <p className="mt-1 mb-6 text-center text-muted">Welcome, {user?.name}. Choose a private password to continue.</p>
      <form onSubmit={submit} className="space-y-4">
        {error && <ErrorNote>{error}</ErrorNote>}
        <TextField label="Temporary password" type="password" autoComplete="current-password" required value={form.current} onChange={(e) => setForm({ ...form, current: e.target.value })} />
        <TextField label="New password" hint="At least 10 characters." type="password" autoComplete="new-password" required minLength={10} value={form.next} onChange={(e) => setForm({ ...form, next: e.target.value })} />
        <TextField label="Confirm new password" type="password" autoComplete="new-password" required value={form.confirm} onChange={(e) => setForm({ ...form, confirm: e.target.value })} />
        {form.confirm && (
          <p role="status" className={`flex items-center gap-1.5 text-[13px] ${form.next === form.confirm ? 'text-ok' : 'text-danger'}`}>
            {form.next === form.confirm ? <><Check size={14} /> The passwords match.</> : 'The two new passwords do not match yet.'}
          </p>
        )}
        <Button type="submit" variant="primary" busy={busy} className="w-full">Save and continue</Button>
        <Button variant="ghost" className="w-full" onClick={logout}>Sign out</Button>
      </form>
    </Shell>
  );
}
