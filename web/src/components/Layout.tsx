import {
  Check, Palette, Activity, AlarmClock, Award, BadgeCheck, Bell, Building2, CalendarCheck, CalendarDays, ChartColumn, FolderOpen, Handshake, Landmark, LayoutDashboard, LogOut, Megaphone, Menu, MessageCircle, Moon, PanelLeftClose, PanelLeftOpen, Phone, PhoneCall, ReceiptIndianRupee, Route, Search, Settings, Sparkles, Sun, Users, UserCog, Wallet, WifiOff, X,
  CalendarClock, Ellipsis, UserPlus, ArrowDown, ArrowUp, GripVertical, Pin, PinOff, ShieldAlert, BrainCircuit, ListChecks, Flame, ListOrdered, ScrollText,
} from 'lucide-react';
import { useCallback, useEffect, useRef, useState, type FocusEvent, type FormEvent, type MouseEvent, type ReactNode } from 'react';
import { Link, NavLink, Outlet, useLocation, useNavigate } from 'react-router-dom';
import { BOOKING_ROLES, CLOSING_ROLES, LEAD_ROLES, ROLE_LABELS, type Action, type FeatureKey } from '../../../shared/domain.ts';
import { POPUP_KINDS } from '../lib/alerts.ts';
import { alertSounds, startSounds } from '../lib/sounds.ts';
import { speakAlerts } from '../lib/spokenAlerts.ts';
import { SoundHint } from './SoundHint.tsx';
import { api, connectLiveUpdates, useApi } from '../lib/api.ts';
import { useAuth } from '../lib/auth.tsx';
import { initials, isToday, timeAgo } from '../lib/format.ts';
import { appRingsAlert, inAndroidApp, keepDeviceRegistered, safeLink, takeNotificationLink } from '../lib/device.ts';
import { enableWebPush, webPushMissing } from '../lib/install.ts';
import { useConnection } from '../lib/offline.ts';
import { COLOR_THEMES, useColorTheme } from '../lib/theme.ts';
import { Assistant, openAssistant } from './Assistant.tsx';
import { BulletinBar } from './Bulletin.tsx';
import { CommandPalette } from './Palette.tsx';
import { MAX_PINS } from '../../../shared/pins.ts';
import { Button, Card, ContextMenu, Empty, IconButton, Input, Logo, Skyline, cx, useToast } from './ui.tsx';

type NavGroup = 'Daily work' | 'Sales' | 'Growth' | 'Admin';
/** `feature`: the Settings → Features switch this page belongs to. While it is off the page is hidden everywhere. */
interface NavItem { to: string; label: string; icon: ReactNode; group: NavGroup; need?: Action; mobile?: boolean; roles?: string[]; feature?: FeatureKey; show?: (s: { can: (a: Action) => boolean; on: (f: FeatureKey) => boolean }) => boolean }

const NAV: NavItem[] = [
  { to: '/', label: 'Dashboard', icon: <LayoutDashboard size={19} />, group: 'Daily work', mobile: true },
  { to: '/assistant', label: 'Ask AI', icon: <Sparkles size={19} />, group: 'Daily work', need: 'ai.use', feature: 'ai' },
  { to: '/queue', label: 'My work queue', icon: <ListChecks size={19} />, group: 'Daily work', mobile: true, roles: ['admin', ...LEAD_ROLES] },
  { to: '/hot', label: 'Hot leads', icon: <Flame size={19} />, group: 'Daily work', mobile: true, roles: ['admin', 'site_head', ...LEAD_ROLES] },
  { to: '/dial', label: 'Calling', icon: <Phone size={19} />, group: 'Daily work', mobile: true, roles: ['admin', ...LEAD_ROLES], feature: 'dialer' },
  { to: '/leads', label: 'Leads', icon: <Users size={19} />, group: 'Daily work', mobile: true },
  { to: '/campaign-leads', label: 'Campaign leads', icon: <ListOrdered size={19} />, group: 'Daily work', roles: ['admin', ...LEAD_ROLES], feature: 'dialer' },
  { to: '/inbox', label: 'WhatsApp Inbox', icon: <MessageCircle size={19} />, group: 'Daily work', mobile: true },
  { to: '/followups', label: 'Follow-ups', icon: <AlarmClock size={19} />, group: 'Daily work', roles: ['admin', ...LEAD_ROLES] },
  { to: '/performance', label: 'Performance', icon: <Award size={19} />, group: 'Daily work', roles: ['admin', ...LEAD_ROLES], feature: 'performance' },
  { to: '/visits', label: 'Site Visits', icon: <CalendarCheck size={19} />, group: 'Sales', mobile: true, feature: 'visits' },
  { to: '/calendar', label: 'Calendar', icon: <CalendarDays size={19} />, group: 'Sales', feature: 'calendar' },
  { to: '/projects', label: 'Projects & Units', icon: <Building2 size={19} />, group: 'Sales', feature: 'projects' },
  { to: '/files', label: 'Property Files', icon: <FolderOpen size={19} />, group: 'Sales', feature: 'files' },
  { to: '/approvals', label: 'Approvals', icon: <BadgeCheck size={19} />, group: 'Sales', roles: ['admin', ...CLOSING_ROLES], feature: 'approvals' },
  { to: '/bookings', label: 'Bookings', icon: <ReceiptIndianRupee size={19} />, group: 'Sales', roles: [...BOOKING_ROLES], feature: 'bookings' },
  { to: '/payments', label: 'Payment Follow-up', icon: <Wallet size={19} />, group: 'Sales', need: 'payment.followup', feature: 'payments' },
  { to: '/routing', label: 'Lead Routing', icon: <Route size={19} />, group: 'Growth', need: 'settings.manage', feature: 'routing' },
  { to: '/marketing', label: 'Marketing AI', icon: <Sparkles size={19} />, group: 'Growth', feature: 'marketing', show: ({ can }) => can('marketing.use') },
  { to: '/campaigns', label: 'Broadcasts', icon: <Megaphone size={19} />, group: 'Growth', need: 'campaign.create', feature: 'campaigns' },
  { to: '/partners', label: 'Channel Partners', icon: <Handshake size={19} />, group: 'Growth', need: 'partner.manage', feature: 'partners' },
  { to: '/redevelopment', label: 'Redevelopment', icon: <Landmark size={19} />, group: 'Growth', need: 'redevelopment.manage', feature: 'redevelopment' },
  { to: '/reports', label: 'Reports', icon: <ChartColumn size={19} />, group: 'Admin', need: 'reports.view', feature: 'reports' },
  { to: '/monitor', label: 'Monitor', icon: <Activity size={19} />, group: 'Admin', need: 'whatsapp.monitor', feature: 'monitor' },
  { to: '/calls', label: 'Calls', icon: <PhoneCall size={19} />, group: 'Admin', feature: 'calls', show: ({ can }) => can('calls.monitor') || can('recording.manage') },
  { to: '/team', label: 'Team', icon: <UserCog size={19} />, group: 'Admin', need: 'user.manage' },
  { to: '/workplace', label: 'Duty & Bulletin', icon: <CalendarClock size={19} />, group: 'Admin', show: ({ can, on }) => (on('duty') && can('duty.manage')) || (on('bulletin') && can('bulletin.manage')) },
  { to: '/ai-center', label: 'AI Command Center', icon: <BrainCircuit size={19} />, group: 'Admin', need: 'settings.manage', feature: 'ai' },
  { to: '/ai-audit', label: 'AI Audit', icon: <ScrollText size={19} />, group: 'Admin', need: 'settings.manage', feature: 'ai' },
  { to: '/security', label: 'Security alerts', icon: <ShieldAlert size={19} />, group: 'Admin', roles: ['admin'] },
  { to: '/settings', label: 'Settings', icon: <Settings size={19} />, group: 'Admin', need: 'settings.manage' },
];
const GROUPS: NavGroup[] = ['Daily work', 'Sales', 'Growth', 'Admin'];

type Access = { can: (a: Action) => boolean; on: (f: FeatureKey) => boolean; role: string };
const allowed = (i: NavItem, { can, on, role }: Access) => (!i.feature || on(i.feature)) && (!i.need || can(i.need)) && (!i.roles || i.roles.includes(role)) && (!i.show || i.show({ can, on }));

/** The switch a page belongs to, from its first path segment, such as /payments. */
const featureOfPath = (path: string) => NAV.find((i) => i.to !== '/' && i.to === `/${path.split(/[?#]/)[0].split('/')[1] ?? ''}`)?.feature;

/** Shown instead of a page whose part of the CRM an admin has switched off. Nothing is deleted; switching it on brings it back. */
export function SwitchedOff() {
  const { user } = useAuth();
  return (
    <Page>
      <Card className="mx-auto mt-6 max-w-lg">
        <Empty title="This part of the CRM is switched off" art="calendar"
          action={user?.role === 'admin' ? { label: 'Open Settings, Features', to: '/settings?tab=Features' } : undefined}>
          <p>An admin can switch it on in Settings, Features. Nothing has been deleted.</p>
        </Empty>
      </Card>
    </Page>
  );
}

/** Shows the page only while its switch is on. Used for pages outside the menu, such as the cost sheet and receipts. */
export function FeatureGuard({ feature, children }: { feature: FeatureKey; children: ReactNode }) {
  const { on } = useAuth();
  return on(feature) ? <>{children}</> : <SwitchedOff />;
}

/** Tells whether this person's menu has the page a link points to. Use it before showing a link to a screen some roles cannot open. */
export function useCanOpen(): (path: string) => boolean {
  const { can, on, user } = useAuth();
  const role = user?.role ?? '';
  return useCallback((path: string) => {
    const segment = `/${path.split(/[?#]/)[0].split('/')[1] ?? ''}`;
    if (segment === '/' || segment === '/account') return true;
    const item = NAV.find((i) => i.to === segment);
    return !item || allowed(item, { can, on, role });
  }, [can, on, role]);
}

/** Counts shown on the menu and the phone tab bar. Any field can be missing. */
type Counts = { overdue?: number; unread?: number; approvals?: number; visits_today?: number; security_flags?: number } | null;

/** Closes a small floating panel when Esc is pressed. */
function useEscape(open: boolean, close: () => void) {
  useEffect(() => {
    if (!open) return;
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') close(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [open, close]);
}

const PAGE_TITLES: [RegExp, string][] = [[/^\/account/, 'My Account'], [/^\/leads\/duplicates/, 'Duplicates'], [/^\/leads\/\d+/, 'Lead'], [/^\/inbox\/\d+/, 'Chat']];
const pageTitle = (path: string) => PAGE_TITLES.find(([re]) => re.test(path))?.[1] ?? NAV.find((i) => i.to === `/${path.split('/')[1]}`)?.label ?? 'Archstone';

/** Desktop sidebar width choice, remembered per browser. Ctrl+B (Cmd+B on Mac) toggles it. */
function useSidebarCollapsed() {
  const [collapsed, setCollapsed] = useState(() => localStorage.getItem('sidebar-collapsed') === '1');
  useEffect(() => { localStorage.setItem('sidebar-collapsed', collapsed ? '1' : '0'); }, [collapsed]);
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && !e.shiftKey && !e.altKey && e.key.toLowerCase() === 'b') {
        e.preventDefault();
        setCollapsed((c) => !c);
      }
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);
  return { collapsed, toggle: () => setCollapsed((c) => !c) };
}

/** Colour theme picker in the top bar. Each theme changes only the brand and menu colours, and is saved on this device. */
function ThemePicker({ theme, onPick }: { theme: string; onPick: (t: any) => void }) {
  const [open, setOpen] = useState(false);
  useEscape(open, useCallback(() => setOpen(false), []));
  return (
    <div className="relative">
      <IconButton label="Colour theme" onClick={() => setOpen((o) => !o)} aria-expanded={open}><Palette size={19} /></IconButton>
      {open && (
        <>
          <div className="fixed inset-0 z-30" onClick={() => setOpen(false)} />
          <div className="pop absolute right-0 z-40 mt-1 w-52 rounded-2xl border border-line bg-surface p-1.5 shadow-[var(--shadow-pop)]" role="menu" aria-label="Colour theme">
            {COLOR_THEMES.map((t) => (
              <button key={t.key} type="button" role="menuitemradio" aria-checked={theme === t.key} onClick={() => { onPick(t.key); setOpen(false); }}
                className={cx('flex min-h-10 w-full items-center gap-2.5 rounded-xl px-2.5 py-2 text-left text-sm hover:bg-surface-2', theme === t.key && 'bg-surface-2 font-medium text-ink')}>
                <span className="size-5 shrink-0 rounded-full ring-2 ring-white/70 dark:ring-black/30" style={{ background: t.swatch }} />
                <span className="flex-1">{t.label}</span>
                {theme === t.key && <Check size={15} className="text-brand-ink" />}
              </button>
            ))}
          </div>
        </>
      )}
    </div>
  );
}

/** Label that floats beside an icon in the collapsed sidebar. Fixed position so the scrolling nav cannot clip it. */
function useRailTip(enabled: boolean) {
  const [tip, setTip] = useState<{ text: string; top: number; left: number } | null>(null);
  useEffect(() => { if (!enabled) setTip(null); }, [enabled]);
  const bind = (text: string) => enabled ? {
    onMouseEnter: (e: MouseEvent<HTMLElement>) => { const r = e.currentTarget.getBoundingClientRect(); setTip({ text, top: r.top + r.height / 2, left: r.right + 10 }); },
    onMouseLeave: () => setTip(null),
    onFocus: (e: FocusEvent<HTMLElement>) => { const r = e.currentTarget.getBoundingClientRect(); setTip({ text, top: r.top + r.height / 2, left: r.right + 10 }); },
    onBlur: () => setTip(null),
  } : {};
  const node = tip && (
    <span role="tooltip" className="pointer-events-none fixed z-50 -translate-y-1/2 rounded-md bg-slate-900 px-2.5 py-1 text-xs font-medium whitespace-nowrap text-white shadow-lg ring-1 ring-white/10" style={{ top: tip.top, left: tip.left }}>
      {tip.text}
    </span>
  );
  return { bind, node };
}

/** What the menu needs to show and change this person's pinned pages. */
interface PinsApi {
  pinned: NavItem[]; ids: Set<string>; fresh: string; tip: boolean; dismissTip: () => void;
  pin: (i: NavItem) => void; unpin: (i: NavItem) => void; move: (i: NavItem, by: -1 | 1) => void; reorder: (from: NavItem, to: NavItem) => void;
}

/**
 * The pages this person pinned, kept on the server so they follow the person to every device. `items` is what they can open right now:
 * a pinned page they cannot open (a permission or a switch) is hidden but stays in the saved list, so it comes back when allowed again.
 */
function usePins(items: NavItem[]): PinsApi {
  const toast = useToast();
  const [stored, setStored] = useState<string[] | null>(null);
  const live = useRef<string[] | null>(null);
  const [fresh, setFresh] = useState('');
  const [tipSeen, setTipSeen] = useState(() => localStorage.getItem('pins-tip-seen') === '1');
  const apply = (next: string[] | null) => { live.current = next; setStored(next); };
  const load = useCallback(() => { api.get('/account/pins').then((r) => apply(r.pins)).catch(() => undefined); }, []);
  useEffect(() => {
    load();
    // The administrator's "reset everyone" button asks this screen to read the pins again.
    window.addEventListener('pins-changed', load);
    return () => window.removeEventListener('pins-changed', load);
  }, [load]);
  const dismissTip = useCallback(() => { localStorage.setItem('pins-tip-seen', '1'); setTipSeen(true); }, []);

  /** Shows the new list at once, saves it, and puts the old one back if the save fails. */
  const commit = (next: string[]) => {
    const before = live.current;
    apply(next);
    api.put('/account/pins', { pins: next }).catch((e: Error) => { apply(before); toast(e.message, true); });
  };
  const show = (to: string) => items.some((i) => i.to === to);
  const pin = (item: NavItem) => {
    const list = live.current;
    if (!list) return toast('Pins are not ready yet. Try again in a moment.', true);
    if (list.includes(item.to)) return;
    if (list.length >= MAX_PINS) return toast(`You can pin up to ${MAX_PINS} pages. Unpin one first.`, true);
    commit([...list, item.to]);
    dismissTip();
    setFresh(item.to);
    window.setTimeout(() => setFresh(''), 600);
    toast(`${item.label} pinned`, { action: { label: 'Undo', onClick: () => live.current && commit(live.current.filter((p) => p !== item.to)) } });
  };
  const unpin = (item: NavItem) => {
    const list = live.current;
    const at = list?.indexOf(item.to) ?? -1;
    if (!list || at < 0) return;
    commit(list.filter((p) => p !== item.to));
    toast(`${item.label} unpinned`, { action: { label: 'Undo', onClick: () => { const now = live.current; if (now && !now.includes(item.to)) commit([...now.slice(0, at), item.to, ...now.slice(at)]); } } });
  };
  const reorder = (from: NavItem, to: NavItem) => {
    const list = live.current;
    if (!list || from.to === to.to) return;
    const rest = list.filter((p) => p !== from.to);
    rest.splice(list.indexOf(to.to), 0, from.to);
    commit(rest);
  };
  const move = (item: NavItem, by: -1 | 1) => {
    const list = live.current;
    if (!list) return;
    // Skip over pins that are hidden for this person, so every press moves the page one step on screen.
    let at = list.indexOf(item.to) + by;
    while (at >= 0 && at < list.length && !show(list[at])) at += by;
    if (at < 0 || at >= list.length) return;
    const next = list.filter((p) => p !== item.to);
    next.splice(at, 0, item.to);
    commit(next);
  };

  const pinned = (stored ?? []).map((to) => items.find((i) => i.to === to)).filter((i): i is NavItem => Boolean(i));
  return { pinned, ids: new Set(stored ?? []), fresh, tip: stored !== null && !pinned.length && !tipSeen, dismissTip, pin, unpin, move, reorder };
}

function Sidebar({ items, counts, pins, onNavigate, collapsed = false, onToggle }: { items: NavItem[]; counts: Counts; pins: PinsApi; onNavigate?: () => void; collapsed?: boolean; onToggle?: () => void }) {
  const { user, logout, can } = useAuth();
  const { bind, node: tipNode } = useRailTip(collapsed);
  const overdue = counts?.overdue ?? 0;
  // One count per menu item. A missing or zero number shows no badge.
  const badges: Record<string, { n: number; cls: string; activeCls?: string; what: string }> = {
    '/followups': { n: overdue, cls: 'bg-danger-solid text-white', what: 'overdue' },
    '/inbox': { n: counts?.unread ?? 0, cls: 'bg-wa text-white', what: 'unread' },
    '/approvals': { n: can('approval.review') ? counts?.approvals ?? 0 : 0, cls: 'bg-warn-soft text-warn-ink', what: 'waiting' },
    '/visits': { n: counts?.visits_today ?? 0, cls: 'bg-white/15 text-white', what: 'today' },
    '/security': { n: counts?.security_flags ?? 0, cls: 'bg-danger-solid text-white', what: 'open' },
  };
  const groups = GROUPS.map((g) => [g, items.filter((i) => i.group === g)] as const).filter(([, list]) => list.length);
  const { pathname } = useLocation();
  const [menu, setMenu] = useState<{ item: NavItem; anchor: HTMLElement } | null>(null);
  // Touch-friendly reordering of the Pinned section: `dy` is how far the grabbed row has moved, `step` is the distance between two rows.
  const [drag, setDrag] = useState<{ id: string; from: number; dy: number; step: number } | null>(null);
  const dragStart = useRef<{ y: number; pointer: number } | null>(null);
  const dragTarget = (d: { from: number; dy: number; step: number }) => Math.max(0, Math.min(pins.pinned.length - 1, d.from + Math.round(d.dy / d.step)));
  const endDrag = (commitIt: boolean) => {
    const d = drag;
    dragStart.current = null;
    setDrag(null);
    if (!commitIt || !d) return;
    const to = dragTarget(d);
    if (to !== d.from) pins.reorder(pins.pinned[d.from], pins.pinned[to]);
  };
  const hold = useRef<{ timer?: number; fired: boolean }>({ fired: false });
  const stopHold = () => { window.clearTimeout(hold.current.timer); };
  /** One menu entry. In the Pinned section it has a drag handle (mouse, pen or finger) and keyboard arrows to move it; everywhere it has a pin button, a right-click menu and a long-press menu. */
  const row = (item: NavItem, inPinned: boolean) => {
    const badge = badges[item.to]?.n ? badges[item.to] : null;
    const pinned = pins.ids.has(item.to);
    const current = item.to === '/' ? pathname === '/' : pathname === item.to || pathname.startsWith(`${item.to}/`);
    const openMenu = (anchor: HTMLElement) => setMenu({ item, anchor });
    const at = inPinned ? pins.pinned.findIndex((p) => p.to === item.to) : -1;
    const canDrag = inPinned && !collapsed && pins.pinned.length > 1;
    // Only transform moves: the grabbed row follows the pointer, the rows it passes slide one step out of the way.
    let shift = 0;
    if (drag && at >= 0) {
      const to = dragTarget(drag);
      if (at === drag.from) shift = drag.dy;
      else if (drag.from < to && at > drag.from && at <= to) shift = -drag.step;
      else if (to < drag.from && at >= to && at < drag.from) shift = drag.step;
    }
    const grabbed = drag?.id === item.to;
    return (
      <div
        key={item.to}
        data-pin-row={inPinned ? '' : undefined}
        className={cx('group/row relative select-none [-webkit-touch-callout:none]', inPinned && pins.fresh === item.to && 'pin-in', drag && inPinned && !grabbed && 'transition-transform duration-150 motion-reduce:transition-none', grabbed && 'relative z-10 rounded-xl bg-[var(--nav-ring)] shadow-lg ring-1 ring-white/30')}
        style={shift ? { transform: `translate3d(0, ${shift}px, 0)` } : undefined}
        onContextMenu={(e) => { e.preventDefault(); openMenu(e.currentTarget); }}
        onTouchStart={(e) => {
          if (e.touches.length !== 1) return;
          const anchor = e.currentTarget;
          hold.current.fired = false;
          stopHold();
          hold.current.timer = window.setTimeout(() => { hold.current.fired = true; openMenu(anchor); }, 450);
        }}
        onTouchMove={stopHold}
        onTouchEnd={stopHold}
        onTouchCancel={stopHold}
        // The tap that ends a long press must not also open the page.
        onClickCapture={(e) => { if (hold.current.fired) { hold.current.fired = false; e.preventDefault(); e.stopPropagation(); } }}
      >
        <NavLink
          to={item.to}
          end={item.to === '/'}
          draggable={false}
          onClick={onNavigate}
          aria-label={collapsed ? item.label : undefined}
          {...bind(item.label + (badge ? ` · ${badge.n} ${badge.what}` : ''))}
          className={({ isActive }) =>
            cx(
              'group relative flex h-10 items-center rounded-xl text-sm transition-colors duration-150',
              collapsed ? 'justify-center' : 'gap-3 px-3',
              canDrag && 'pr-10 lg:pr-20',
              isActive ? 'nav-active font-semibold' : 'hover:bg-white/8 hover:text-white',
            )
          }
        >
          {({ isActive }) => (
            <>
              {isActive && <span className="nav-bar" aria-hidden="true" />}
              <span className="nav-icon relative shrink-0">
                {item.icon}
                {collapsed && badge && (item.to === '/followups' || item.to === '/inbox') && (
                  <span className={cx('absolute -top-1 -right-1.5 size-2.5 rounded-full ring-2 ring-[var(--nav-ring)]', item.to === '/inbox' ? 'bg-wa' : 'bg-danger-solid')} aria-hidden="true" />
                )}
              </span>
              {!collapsed && <span className="truncate">{item.label}</span>}
              {!collapsed && badge && (
                <span className={cx('nav-count ml-auto transition-opacity lg:group-focus-within/row:opacity-0 lg:group-hover/row:opacity-0', (isActive && badge.activeCls) || badge.cls)} title={`${badge.n} ${badge.what}`}>{badge.n > 99 ? '99+' : badge.n}</span>
              )}
            </>
          )}
        </NavLink>
        {canDrag && (
          <button
            type="button"
            aria-label={`Move ${item.label}. Drag, or press the up and down arrow keys.`}
            title="Drag to reorder"
            // The handle owns the touch, so the menu does not scroll or open a long-press menu while it is held.
            style={{ touchAction: 'none' }}
            onTouchStart={(e) => e.stopPropagation()}
            onContextMenu={(e) => { e.preventDefault(); e.stopPropagation(); }}
            onClick={(e) => e.preventDefault()}
            onPointerDown={(e) => {
              if (e.button !== 0 && e.pointerType === 'mouse') return;
              const rows = e.currentTarget.closest('[data-pin-row]')?.parentElement?.querySelectorAll<HTMLElement>('[data-pin-row]');
              if (!rows || rows.length < 2) return;
              const step = rows[1].getBoundingClientRect().top - rows[0].getBoundingClientRect().top;
              if (step <= 0) return;
              e.preventDefault();
              e.currentTarget.setPointerCapture(e.pointerId);
              dragStart.current = { y: e.clientY, pointer: e.pointerId };
              setDrag({ id: item.to, from: at, dy: 0, step });
            }}
            onPointerMove={(e) => {
              const s = dragStart.current;
              if (!s || s.pointer !== e.pointerId || !drag) return;
              const last = pins.pinned.length - 1;
              // Keep the row inside the Pinned list.
              const dy = Math.max(-drag.from * drag.step, Math.min((last - drag.from) * drag.step, e.clientY - s.y));
              setDrag({ ...drag, dy });
            }}
            onPointerUp={(e) => { if (dragStart.current?.pointer === e.pointerId) endDrag(true); }}
            onPointerCancel={() => endDrag(false)}
            onLostPointerCapture={() => { if (dragStart.current) endDrag(false); }}
            onKeyDown={(e) => {
              if (e.key !== 'ArrowUp' && e.key !== 'ArrowDown') return;
              e.preventDefault();
              pins.move(item, e.key === 'ArrowUp' ? -1 : 1);
              // The row is redrawn in its new place; give the handle back its focus.
              window.setTimeout(() => (document.querySelector(`[data-pin-handle="${CSS.escape(item.to)}"]`) as HTMLElement | null)?.focus(), 0);
            }}
            data-pin-handle={item.to}
            className={cx(
              'absolute top-0 right-0 flex size-10 touch-none items-center justify-center rounded-xl text-nav-muted hover:bg-white/10 hover:text-white focus-visible:ring-2 focus-visible:ring-white/70 focus-visible:outline-none lg:right-10 lg:opacity-0 lg:group-hover/row:opacity-100 lg:focus-visible:opacity-100',
              grabbed ? 'cursor-grabbing lg:opacity-100' : 'cursor-grab',
            )}
          >
            <GripVertical size={16} aria-hidden="true" />
          </button>
        )}
        {!collapsed && (
          <button
            type="button"
            onClick={() => (pinned ? pins.unpin(item) : pins.pin(item))}
            aria-label={`${pinned ? 'Unpin' : 'Pin'} ${item.label}`}
            title={pinned ? 'Unpin' : 'Pin to top'}
            className={cx(
              'absolute top-0 right-0 flex size-10 items-center justify-center rounded-xl opacity-0 transition-opacity focus-visible:opacity-100 focus-visible:ring-2 focus-visible:ring-white/70 focus-visible:outline-none max-lg:hidden group-hover/row:opacity-100',
              current ? 'text-nav-ink hover:bg-white/10 hover:text-white' : 'text-nav-muted hover:bg-white/10 hover:text-white',
            )}
          >
            {pinned ? <PinOff size={15} /> : <Pin size={15} />}
          </button>
        )}
      </div>
    );
  };
  return (
    <div className="sidebar flex h-full flex-col overflow-hidden text-nav-ink lg:rounded-3xl lg:shadow-[0_18px_40px_-18px_rgb(0_0_0/0.55)] lg:ring-1 lg:ring-white/5">
      <div className={cx('flex items-start', collapsed ? 'flex-col items-center gap-2 px-2 pt-4 pb-3' : 'justify-between px-5 pt-5 pb-4')}>
        <Link to="/" onClick={onNavigate} className="block min-w-0" aria-label="Archstone Connect home" {...bind('Dashboard')}>
          {collapsed
            ? <img src="/mark.svg" alt="Archstone" className="size-10 rounded-xl ring-1 ring-white/15" />
            : (
              <>
                <Logo variant="light" className="w-36" />
                <span className="mt-2 block text-[10px] font-medium tracking-[0.2em] whitespace-nowrap text-nav-muted uppercase">Connect · Mandate CRM</span>
              </>
            )}
        </Link>
        {onToggle && (
          <button
            type="button"
            onClick={onToggle}
            aria-label={collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
            aria-expanded={!collapsed}
            title={`${collapsed ? 'Expand' : 'Collapse'} sidebar (Ctrl+B)`}
            className={cx('flex size-8 shrink-0 items-center justify-center rounded-lg text-nav-muted transition-colors hover:bg-white/10 hover:text-white focus-visible:ring-2 focus-visible:ring-white/70 focus-visible:outline-none', !collapsed && '-mr-2')}
          >
            {collapsed ? <PanelLeftOpen size={18} /> : <PanelLeftClose size={18} />}
          </button>
        )}
      </div>
      <nav className={cx('scroll-thin flex-1 overflow-x-hidden overflow-y-auto py-1', collapsed ? 'px-2' : 'px-2.5')} aria-label="Main">
        {pins.tip && !collapsed && (
          <div className="mx-0.5 mb-3 rounded-xl bg-white/8 px-3 py-2 text-[12.5px] leading-snug">
            <p className="flex items-start gap-2"><Pin size={14} className="mt-0.5 shrink-0" aria-hidden="true" /><span>Tip: pin the pages you use most. Point at a page and tap the pin, or press and hold it.</span></p>
            <button type="button" onClick={pins.dismissTip} className="mt-1 -mb-1 -ml-1 min-h-10 rounded-lg px-2 text-[12.5px] font-semibold text-white hover:bg-white/10">Got it</button>
          </div>
        )}
        {pins.pinned.length > 0 && (
          <div className={cx('mb-3', !collapsed && 'nav-tray p-1')}>
            {!collapsed && <p className="flex items-center gap-1.5 px-2.5 pt-1 pb-1.5 text-[10.5px] font-semibold tracking-[0.18em] text-nav-muted uppercase"><Pin size={11} className="text-nav-accent" aria-hidden="true" />Pinned</p>}
            <div className="space-y-0.5">{pins.pinned.map((item) => row(item, true))}</div>
            {collapsed && <div className="mx-auto mt-3 h-px w-8 bg-white/10" aria-hidden="true" />}
          </div>
        )}
        {groups.map(([group, list], gi) => (
          <div key={group} className={cx(gi > 0 && 'mt-3')}>
            {collapsed
              ? gi > 0 && <div className="mx-auto mb-3 h-px w-8 bg-white/10" aria-hidden="true" />
              : <p className="nav-sec px-3 pb-1.5 text-[10.5px] font-semibold tracking-[0.18em] text-nav-muted uppercase">{group}</p>}
            <div className="space-y-0.5">{list.map((item) => row(item, false))}</div>
          </div>
        ))}
      </nav>
      {menu && (
        <ContextMenu label={menu.item.label} anchor={menu.anchor} onClose={() => setMenu(null)}
          items={(() => {
            const at = pins.pinned.findIndex((p) => p.to === menu.item.to);
            if (at < 0) return [{ label: 'Pin to top', icon: <Pin size={16} />, onClick: () => pins.pin(menu.item) }];
            return [
              { label: 'Move up', icon: <ArrowUp size={16} />, disabled: at === 0, onClick: () => pins.move(menu.item, -1) },
              { label: 'Move down', icon: <ArrowDown size={16} />, disabled: at === pins.pinned.length - 1, onClick: () => pins.move(menu.item, 1) },
              { label: 'Unpin', icon: <PinOff size={16} />, onClick: () => pins.unpin(menu.item) },
            ];
          })()} />
      )}
      {!collapsed && <Skyline variant="light" sun={false} className="nav-skyline" />}
      <div className={cx('flex items-center border-t border-white/10 py-3', collapsed ? 'flex-col gap-2 px-2' : 'gap-2.5 px-3.5')}>
        <Link to="/account" onClick={onNavigate} className={cx('flex min-w-0 items-center gap-2.5 rounded-lg hover:opacity-85', !collapsed && 'flex-1')} aria-label="My Account" {...bind(`${user?.name ?? 'My Account'}${user ? ` · ${ROLE_LABELS[user.role]}` : ''}`)}>
          <span className="brand-grad flex size-9 shrink-0 items-center justify-center rounded-full text-[13px] font-semibold text-white ring-2 ring-white/15 shadow-[0_6px_16px_-8px_var(--nav-glow)] dark:text-slate-950">{initials(user?.name ?? '')}</span>
          {!collapsed && (
            <span className="min-w-0">
              <span className="block truncate text-sm font-medium text-white">{user?.name}</span>
              <span className="block truncate text-xs text-nav-muted">{user && ROLE_LABELS[user.role]}</span>
            </span>
          )}
        </Link>
        <span {...bind('Sign out')}><IconButton label="Sign out" onClick={logout} className="text-nav-ink hover:bg-white/10 hover:text-white"><LogOut size={18} /></IconButton></span>
      </div>
      {tipNode}
    </div>
  );
}

const KIND_ICONS: Record<string, ReactNode> = {
  new_lead: <UserPlus size={15} />, followup: <AlarmClock size={15} />, overdue: <AlarmClock size={15} />, team: <Users size={15} />, message: <MessageCircle size={15} />,
};
const kindTone = (kind: string) => (kind === 'overdue' ? 'bg-danger-soft text-danger-ink' : kind === 'message' ? 'bg-wa-soft text-ok-ink' : kind === 'new_lead' ? 'bg-accent-soft text-accent-ink' : 'bg-brand-soft text-brand-ink');

const KIND_TABS: [string, string, string[]][] = [
  ['all', 'All', []], ['leads', 'Leads', ['new_lead']], ['followups', 'Follow-ups', ['followup', 'overdue', 'team']], ['messages', 'Messages', ['message']],
];

/** Interrupts for things that need action now, then moves itself out of the way. */
function LiveAlerts({ alerts, onClose, onOpen }: { alerts: any[]; onClose: (id: number) => void; onOpen: (alert: any) => void }) {
  if (!alerts.length) return null;
  return (
    <div className="fixed top-16 right-3 z-50 w-80 max-w-[calc(100vw-1.5rem)] space-y-2">
      {alerts.map((a) => (
        <div key={a.id} role="alert" className={cx('pop rounded-xl border-l-4 bg-surface p-3 shadow-xl ring-1 ring-line', a.kind === 'overdue' ? 'border-danger' : a.kind === 'new_lead' ? 'border-accent' : 'border-brand')}>
          <p className="text-sm font-semibold text-ink">{a.title}</p>
          {a.body && <p className="truncate text-[13px] text-muted">{a.body}</p>}
          <div className="mt-2 flex justify-end gap-1.5">
            <Button size="sm" variant="ghost" onClick={() => onClose(a.id)}>Dismiss</Button>
            <Button size="sm" variant="primary" onClick={() => onOpen(a)}>Open</Button>
          </div>
        </div>
      ))}
    </div>
  );
}

/** Installing the app does not turn notifications on, so remind people on any device that can get them but is not registered. */
function NotificationsReminder() {
  const [show, setShow] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  useEffect(() => {
    if (inAndroidApp() || sessionStorage.getItem('push-reminder-hidden')) return;
    void webPushMissing().then(setShow).catch(() => undefined);
  }, []);
  if (!show) return null;
  const turnOn = async () => {
    setBusy(true);
    setError('');
    try {
      const { push_key } = await api.get('/account');
      await enableWebPush(push_key, (sub) => api.post('/account/push', sub));
      setShow(false);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className="flex flex-wrap items-center justify-center gap-x-3 gap-y-1 bg-brand-soft px-4 py-1.5 text-[13px] text-brand-ink">
      <span className="flex items-center gap-1.5"><Bell size={14} />{error || 'Notifications are off on this device. Turn them on to hear about new leads and follow-ups.'}</span>
      <Button size="sm" variant="primary" busy={busy} onClick={() => void turnOn()}>Turn on</Button>
      <button type="button" className="underline-offset-2 hover:underline" onClick={() => { sessionStorage.setItem('push-reminder-hidden', '1'); setShow(false); }}>Not now</button>
    </div>
  );
}

function Notifications() {
  const [open, setOpen] = useState(false);
  const nav = useNavigate();
  const { data, reload } = useApi('/notifications', ['notifications']);
  const [tab, setTab] = useState('all');
  const [live, setLive] = useState<any[]>([]);
  const seen = useRef<number | null>(null);
  const dismiss = (id: number) => setLive((l) => l.filter((a) => a.id !== id));
  useEscape(open, useCallback(() => setOpen(false), []));

  useEffect(() => {
    if (!data) return;
    const newest = data.notifications[0]?.id ?? 0;
    if (seen.current === null) { seen.current = newest; return; } // Old alerts must not pop up after a refresh.
    const arrived = data.notifications.filter((n: any) => n.id > seen.current!);
    const fresh = arrived.filter((n: any) => POPUP_KINDS.includes(n.kind));
    seen.current = newest;
    // The Android app 1.6+ rings new leads and due follow-ups itself (alarm sound, ring screen): no second sound here.
    alertSounds(arrived.filter((n: any) => !appRingsAlert(n.kind)).map((n: any) => n.sound)); // New alerts only, never the old ones loading on page open. The player picks the most important and limits the pace.
    speakAlerts(arrived, data.spoken); // A short fixed sentence, only when the server says this person may hear it now.
    if (!fresh.length) return;
    setLive((l) => [...fresh, ...l].slice(0, 3));
    for (const n of fresh) setTimeout(() => dismiss(n.id), 25000);
  }, [data]);

  const shown = data?.notifications.filter((n: any) => {
    const kinds = KIND_TABS.find(([key]) => key === tab)![2];
    return !kinds.length || kinds.includes(n.kind);
  }) ?? [];
  const toggle = async () => {
    setOpen((o) => !o);
    if (!open && data?.unread) {
      await api.post('/notifications/read');
      void reload();
    }
  };
  return (
    <div className="relative">
      <IconButton label={`Notifications${data?.unread ? `, ${data.unread} unread` : ''}`} onClick={toggle} aria-expanded={open}>
        <Bell size={19} />
        {!!data?.unread && <span className="absolute top-1.5 right-1.5 flex h-4 min-w-4 items-center justify-center rounded-full bg-danger-solid px-1 text-[10px] font-semibold text-white ring-2 ring-surface">{data.unread}</span>}
      </IconButton>
      {open && (
        <>
          <div className="fixed inset-0 z-30" onClick={() => setOpen(false)} />
          <div className="pop scroll-thin absolute right-0 z-40 mt-1 max-h-[min(26rem,calc(100dvh-6rem))] w-80 max-w-[calc(100vw-1.5rem)] overflow-y-auto rounded-2xl border border-line bg-surface shadow-[var(--shadow-pop)]">
            <p className="px-4 pt-2.5 text-sm font-semibold text-ink">Notifications</p>
            <div className="flex gap-1 border-b border-line px-3 py-1.5" role="tablist" aria-label="Notification type">
              {KIND_TABS.map(([key, label]) => (
                <button key={key} type="button" role="tab" aria-selected={tab === key} onClick={() => setTab(key)} className={cx('min-h-8 rounded-lg px-2.5 py-1 text-xs max-sm:min-h-10', tab === key ? 'bg-brand-soft font-medium text-brand-ink' : 'text-muted hover:bg-surface-2')}>{label}</button>
              ))}
            </div>
            {!shown.length && <p className="px-4 py-6 text-center text-sm text-muted">You are all caught up.</p>}
            {shown.map((n: any, i: number) => {
              const today = isToday(n.created_at);
              const header = i === 0 || isToday(shown[i - 1].created_at) !== today ? (today ? 'Today' : 'Earlier') : null;
              return (
                <div key={n.id}>
                  {header && <p className="bg-surface-2/70 px-4 py-1 text-[11px] font-semibold tracking-wide text-muted uppercase">{header}</p>}
                  <button
                    type="button"
                    onClick={() => { setOpen(false); if (n.link) nav(n.link); }}
                    className="flex w-full items-start gap-2.5 border-b border-line px-4 py-2.5 text-left hover:bg-surface-2"
                  >
                    <span className={cx('mt-0.5 grid size-7 shrink-0 place-items-center rounded-full', kindTone(n.kind))} aria-hidden="true">{KIND_ICONS[n.kind] ?? <Bell size={15} />}</span>
                    <span className="min-w-0 flex-1">
                      <span className="flex justify-between gap-2 text-sm font-medium text-ink"><span>{n.title}</span><span className="shrink-0 text-xs font-normal text-muted">{timeAgo(n.created_at)}</span></span>
                      {n.body && <span className="block truncate text-[13px] text-muted">{n.body}</span>}
                    </span>
                  </button>
                </div>
              );
            })}
          </div>
        </>
      )}
      <LiveAlerts alerts={live} onClose={dismiss} onOpen={(a) => { dismiss(a.id); if (a.link) nav(a.link); }} />
    </div>
  );
}

export function Layout() {
  const { can, on, user, demoMode, whatsappLive } = useAuth();
  const { theme, setTheme, dark, toggleDark: toggle } = useColorTheme();
  const sidebar = useSidebarCollapsed();
  const [menuOpen, setMenuOpen] = useState(false);
  const [query, setQuery] = useState('');
  const { online, pending } = useConnection();
  const location = useLocation();
  const nav = useNavigate();
  const search = (e: FormEvent) => {
    e.preventDefault();
    nav(`/leads?q=${encodeURIComponent(query.trim())}`);
    setQuery('');
  };
  const items = NAV.filter((i) => allowed(i, { can, on, role: user!.role }));
  // A page whose switch is off shows a friendly note instead, even from an old link or bookmark.
  const pathFeature = featureOfPath(location.pathname);
  const offFeature = pathFeature && !on(pathFeature) ? pathFeature : null;
  // One fetch for the counts on the menu and the phone tab bar.
  const { data: counts } = useApi('/followups/summary', ['leads', 'notifications', 'inbox', 'approvals', 'visits', 'security']);
  const segment = `/${location.pathname.split('/')[1]}`;
  const pins = usePins(items);
  // Phone tab bar: the first four pins, then More. With no pins, four everyday pages for this role. A page this person cannot open is left out.
  const tabs = pins.pinned.length
    ? pins.pinned.slice(0, 4)
    : (user!.role === 'telecaller' ? ['/', '/dial', '/followups', '/inbox'] : ['/', '/leads', '/inbox', '/visits'])
      .map((to) => items.find((i) => i.to === to)).filter((i): i is NavItem => Boolean(i));
  const tabIndex = tabs.findIndex((t) => t.to === segment);
  const tabDot: Record<string, number> = { '/followups': counts?.overdue ?? 0, '/inbox': counts?.unread ?? 0 };

  useEffect(() => connectLiveUpdates(), []);
  useEffect(() => startSounds(), []);
  useEffect(() => keepDeviceRegistered(), []);
  useEffect(() => {
    window.archstoneOpen = (link) => { if (safeLink(link)) nav(link); };
    const link = takeNotificationLink();
    if (link) nav(link);
    return () => { delete window.archstoneOpen; };
  }, [nav]);
  useEffect(() => setMenuOpen(false), [location.pathname]);
  // The command palette asks for the dark switch by name, so there is only one copy of the theme state.
  useEffect(() => {
    window.addEventListener('theme-toggle-dark', toggle);
    return () => window.removeEventListener('theme-toggle-dark', toggle);
  });
  useEscape(menuOpen, useCallback(() => setMenuOpen(false), []));

  return (
    <div className="flex h-dvh">
      <aside className={cx('hidden shrink-0 py-3 pl-3 transition-[width] duration-200 ease-out lg:block', sidebar.collapsed ? 'w-[84px]' : 'w-64')}>
        <Sidebar items={items} counts={counts} pins={pins} collapsed={sidebar.collapsed} onToggle={sidebar.toggle} />
      </aside>
      {menuOpen && (
        // Above the header (z-40), so the open menu is never covered by it.
        <div className="fixed inset-0 z-50 lg:hidden" role="dialog" aria-modal="true" aria-label="Menu">
          <div className="absolute inset-0 bg-slate-950/55 backdrop-blur-[2px]" onClick={() => setMenuOpen(false)} />
          <div className="dialog relative h-full w-[min(18rem,82vw)] overflow-hidden rounded-r-3xl pt-[env(safe-area-inset-top)] pb-[env(safe-area-inset-bottom)] shadow-2xl"><Sidebar items={items} counts={counts} pins={pins} onNavigate={() => setMenuOpen(false)} /></div>
          <IconButton label="Close menu" className="absolute top-[calc(env(safe-area-inset-top)+0.75rem)] right-3 bg-surface shadow-md" onClick={() => setMenuOpen(false)}><X size={18} /></IconButton>
        </div>
      )}
      <div className="flex min-w-0 flex-1 flex-col">
        {demoMode && !whatsappLive && (
          <p className="bg-warn-soft px-4 py-1 text-center text-[13px] text-warn-ink">Demo mode: sample data, and WhatsApp messages are simulated, not sent.</p>
        )}
        <NotificationsReminder />
        <SoundHint />
        {(!online || pending > 0) && (
          <p className="flex items-center justify-center gap-1.5 bg-slate-800 px-4 py-1 text-[13px] text-white">
            <WifiOff size={14} />
            {online
              ? `${pending} saved update${pending > 1 ? 's' : ''} waiting to send.`
              : `You are offline. Showing saved data.${pending ? ` ${pending} update${pending > 1 ? 's' : ''} will send when you reconnect.` : ''}`}
          </p>
        )}
        <header className="frost topbar relative z-40 flex h-[calc(3.5rem+env(safe-area-inset-top))] shrink-0 items-center gap-1 border-b border-line/70 px-2 pt-[env(safe-area-inset-top)] sm:gap-2 sm:px-3 lg:px-5">
          <IconButton label="Open menu" className="shrink-0 lg:hidden" onClick={() => setMenuOpen(true)}><Menu size={20} /></IconButton>
          <span className="min-w-0 truncate text-[17px] font-bold tracking-[-0.01em] whitespace-nowrap text-ink sm:hidden">{pageTitle(location.pathname)}</span>
          <form onSubmit={search} role="search" className="relative hidden max-w-md flex-1 sm:block">
            <Search size={16} className="absolute top-2.5 left-3 text-muted" />
            <Input aria-label="Search all leads" placeholder="Search leads  (Ctrl+K for everything)" className="h-9 bg-surface-2 pl-9" value={query} onChange={(e) => setQuery(e.target.value)} />
          </form>
          <div className="flex-1" />
          <IconButton label="Search everything" className="shrink-0 sm:hidden" onClick={() => window.dispatchEvent(new Event('palette-open'))}><Search size={19} /></IconButton>
          {on('ai') && can('ai.use') && <IconButton label="Open AI assistant" className="text-brand-ink lg:hidden" onClick={() => openAssistant()}><Sparkles size={19} /></IconButton>}
          <ThemePicker theme={theme} onPick={setTheme} />
          <IconButton label={dark ? 'Use light mode' : 'Use dark mode'} onClick={toggle}>{dark ? <Sun size={19} /> : <Moon size={19} />}</IconButton>
          <Notifications />
        </header>
        <BulletinBar />
        <main className="scroll-thin min-h-0 flex-1 overflow-y-auto"><div key={location.pathname.split('/')[1]} className="page-in h-full">{offFeature ? <SwitchedOff /> : <Outlet />}</div></main>
        {/* A chat needs the whole screen for its messages and reply box. */}
        {!/^\/inbox\/\d+/.test(location.pathname) && (
          <div className="shrink-0 px-3 pt-1 pb-[calc(env(safe-area-inset-bottom)+0.6rem)] lg:hidden">
            <nav className="frost rounded-[1.4rem] p-1.5 shadow-[0_10px_30px_-12px_rgb(0_0_0/0.35)] ring-1 ring-line" aria-label="Quick">
              <div className="relative grid auto-cols-fr grid-flow-col">
                {/* One pill slides between the tabs. It fades out on a page that is not a tab. */}
                <span aria-hidden="true" className="seg-thumb brand-grad absolute inset-y-0 left-0 rounded-2xl shadow-[0_8px_18px_-8px_var(--brand)]"
                  style={{ width: `${100 / (tabs.length + 1)}%`, transform: `translateX(${Math.max(0, tabIndex) * 100}%)`, opacity: tabIndex < 0 ? 0 : 1 }} />
                {tabs.map((i, n) => (
                  <NavLink key={i.to} to={i.to} end={i.to === '/'} className={cx(
                    'relative flex h-12 min-w-0 flex-col items-center justify-center gap-0.5 rounded-2xl px-1 text-[10.5px] transition-colors',
                    n === tabIndex ? 'font-semibold text-white dark:text-slate-950' : 'text-muted hover:text-ink',
                  )}>
                    <span className="relative shrink-0">
                      {i.icon}
                      {tabDot[i.to] > 0 && <span className={cx('absolute -top-1 -right-1.5 size-2.5 rounded-full ring-2 ring-surface', i.to === '/inbox' ? 'bg-wa' : 'bg-danger-solid')} aria-label={`${tabDot[i.to]} waiting`} />}
                    </span>
                    <span className="max-w-full truncate">{i.to === '/' ? 'Home' : i.label.replace('WhatsApp ', '').replace('Site ', '')}</span>
                  </NavLink>
                ))}
                <button type="button" onClick={() => setMenuOpen(true)} aria-haspopup="dialog" aria-expanded={menuOpen}
                  className="relative flex h-12 min-w-0 flex-col items-center justify-center gap-0.5 rounded-2xl px-1 text-[10.5px] text-muted hover:text-ink">
                  <Ellipsis size={19} className="shrink-0" />
                  <span className="max-w-full truncate">More</span>
                </button>
              </div>
            </nav>
          </div>
        )}
      </div>
      {on('ai') && <Assistant />}
      <CommandPalette pages={items.map((i) => ({ to: i.to, label: i.label }))} />
    </div>
  );
}

export const Page = ({ children, className }: { children: ReactNode; className?: string }) => <div className={cx('stagger mx-auto max-w-7xl px-4 py-4 pb-8 lg:px-6 lg:py-5', className)}>{children}</div>;
