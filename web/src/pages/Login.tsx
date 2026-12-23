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
    <a href="/app" className="mt-3 flex min-h-11 w-full items-center justify-center gap-2 rounded-[22px] px-3 text-sm font-medium text-brand-ink hover:bg-brand-soft">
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
      <p className="mt-4 flex items-start gap-2 rounded-xl bg-surface-2 px-3 py-2.5 text-[13px] text-muted">
        <Share size={16} className="mt-0.5 shrink-0" />
        <span>To install on iPhone, tap <b className="text-body">Share</b>, then <b className="text-body">Add to Home Screen</b>.</span>
      </p>
    );
  }
  return null;
}

const TAGLINE = ['Your project, our mandate.', 'We market, sell and deliver every unit, from launch to handover.'];

/** Sign-in pages: the promise and a lit skyline on the left, one calm form card on the right. The skyline has its own space under the words. */
function Shell({ children }: { children: ReactNode }) {
  return (
    <div className="relative grid min-h-dvh overflow-hidden lg:grid-cols-[1.1fr_1fr]">
      <div className="aurora" aria-hidden="true" />
      <div className="relative hidden min-h-0 flex-col pt-12 text-white lg:flex">
        <div className="stagger shrink-0 px-14 xl:px-20">
          <Logo variant="light" className="w-56" />
          <p className="mt-[clamp(2rem,9vh,6rem)] max-w-lg text-[clamp(2rem,3.2vw,3rem)] leading-[1.12] font-bold tracking-[-0.03em] text-balance">{TAGLINE[0]}</p>
          <p className="mt-5 max-w-md text-lg leading-relaxed text-balance text-white/80">{TAGLINE[1]}</p>
        </div>
        <Skyline variant="light" className="pointer-events-none sky-large mt-8 min-h-0 w-full flex-1" />
      </div>
      <main className="relative flex flex-col items-center justify-center gap-8 p-5 sm:p-8">
        <Logo variant="light" className="w-52 max-w-full lg:hidden" />
        <div className="page-in w-full max-w-[25rem] rounded-3xl bg-surface p-6 shadow-2xl sm:p-9">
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
      {needsCode && <div className="mb-4 flex"><IconChip icon={<ShieldCheck size={22} />} tone="brand" size="lg" solid /></div>}
      <h1 className="page-title text-[28px] leading-tight font-bold">{needsCode ? 'Two-step check' : 'Welcome back'}</h1>
      <p className="mt-1.5 mb-7 text-muted">{needsCode ? 'Enter your two-factor code' : 'Sign in to Archstone Connect'}</p>
      <form onSubmit={submit} className="space-y-4">
        {error && <ErrorNote>{error}</ErrorNote>}
        {needsCode ? (
          <TextField label="6-digit code or recovery code" hint="From your authenticator app." autoComplete="one-time-code" autoFocus required value={code} onChange={(e) => setCode(e.target.value)} />
        ) : (
          <>
            <TextField label="Email or mobile number" type="text" autoComplete="username" required value={form.email} onChange={(e) => setForm({ ...form, email: e.target.value })} />
            <TextField label="Password" type="password" autoComplete="current-password" required value={form.password} onChange={(e) => setForm({ ...form, password: e.target.value })} />
            <label className="flex min-h-11 items-start gap-2.5 text-sm text-body">
              <input type="checkbox" className="mt-0.5 size-4.5 accent-[var(--brand)]" checked={form.remember} onChange={(e) => setForm({ ...form, remember: e.target.checked })} />
              <span>Remember me<span className="block text-[13px] text-muted">Untick this on a shared computer.</span></span>
            </label>
          </>
        )}
        <Button type="submit" variant="primary" busy={busy} className="h-12 w-full text-[15px]">{needsCode ? 'Verify' : 'Sign in'}</Button>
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
      <h1 className="page-title text-[28px] leading-tight font-bold">Set your password</h1>
      <p className="mt-1.5 mb-7 text-muted">Welcome, {user?.name}. Choose a private password to continue.</p>
      <form onSubmit={submit} className="space-y-4">
        {error && <ErrorNote>{error}</ErrorNote>}
        <TextField label="Temporary password" type="password" autoComplete="current-password" required value={form.current} onChange={(e) => setForm({ ...form, current: e.target.value })} />
        <TextField label="New password" hint="At least 10 characters." type="password" autoComplete="new-password" required minLength={10} value={form.next} onChange={(e) => setForm({ ...form, next: e.target.value })} />
        <TextField label="Confirm new password" type="password" autoComplete="new-password" required value={form.confirm} onChange={(e) => setForm({ ...form, confirm: e.target.value })} />
        {form.confirm && (
          <p role="status" className={`flex items-center gap-1.5 text-[13px] ${form.next === form.confirm ? 'text-ok-ink' : 'text-danger-ink'}`}>
            {form.next === form.confirm ? <><Check size={14} /> The passwords match.</> : 'The two new passwords do not match yet.'}
          </p>
        )}
        <Button type="submit" variant="primary" busy={busy} className="h-12 w-full text-[15px]">Save and continue</Button>
        <Button variant="ghost" className="w-full" onClick={logout}>Sign out</Button>
      </form>
    </Shell>
  );
}
