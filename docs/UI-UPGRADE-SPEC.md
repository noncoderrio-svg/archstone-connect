# Archstone Connect: UI upgrade spec

Single source of truth for the whole upgrade. Read sections 1, 2 and your own brief in section 4. Line numbers were checked against the code on 2026-11-28.

## 1. Principles

1. Every number is a door. A count, bar, tile or row that names a set of records links to that set, already filtered.
2. Phone first. Staff use cheap Android phones: 44px tap targets, one-thumb actions, nothing that needs hover.
3. Motion explains, it never decorates. Transform and opacity only. Two allowed exceptions: one-time SVG stroke draw on small charts (limits in 2.2), and loading shimmer.
4. Calm surface. Brand colour is for the one primary action, the active nav item and chart marks. Status colours come from tokens only.
5. Additive only. Every existing export, prop, route, permission check, `useApi` path and tag, and URL key keeps working.
6. Plain simple English in all UI text. No new npm packages.
7. One URL write per user action. `setSearchParams` in react-router 7.18.5 builds the next address from the address at render time (checked in `node_modules/react-router`, `useSearchParams`), so two writes in one click handler (for example `clear()` then `set()`, or a tab change plus a filter change) silently drop the first. Always combine them into one call.
8. Never put a link or button inside another link or button. When a row and a part of the row go to different places, the row is a plain container and the two targets are sibling links.

Ownership: one foundation engineer builds sections 2, 3 and 5 first and owns `styles.css`, `ui.tsx`, `Charts.tsx`, `Layout.tsx`, `Dashboard.tsx`, `main.tsx`, `lib/*.ts`, plus the one change to `Filters.tsx` listed in 2.8. Every other engineer edits only their own file and may import only (a) the foundation and (b) exports that exist today in other files. A brief never depends on another page's new code: links to keys that another brief adds (table in 3.2) are plain URLs and are harmless until that brief lands.

## 2. Foundation

### 2.1 `styles.css` tokens

Add to `:root` and `.dark` only (not brand-derived, so the 12 theme blocks stay untouched). Map each colour in `@theme inline` as `--color-<name>`.

| Token | Light | Dark |
|---|---|---|
| `--ok / --ok-soft / --ok-ink` | `#0f9d76 / #e1f5ee / #0b6b51` | `#34d399 / #0f2e25 / #a7f3d0` |
| `--warn / --warn-soft / --warn-ink` | `#b7791f / #fdf3dc / #7a4d0b` | `#fbbf24 / #3a2a0b / #fde68a` |
| `--danger / --danger-soft / --danger-ink` | `#dc2626 / #fdeaea / #991b1b` | `#f87171 / #3b1414 / #fecaca` |
| `--danger-solid` | `#dc2626` | `#dc2626` |
| `--info / --info-soft / --info-ink` | `var(--accent) / var(--accent-soft) / var(--accent-ink)` | same |
| `--wa / --wa-soft` | `#128c4b / #dcf3e5` | `#128c4b / #17452f` |
| `--nav-ink / --nav-muted / --nav-ring` | `#cbd5e1 / #94a3b8 / var(--nav-to)` | same |
| `--chart-1..4` | `var(--brand) / #0f9d76 / var(--accent) / #7c5cd6` | `var(--brand) / #34d399 / var(--accent) / #a78bfa` |
| `--shadow-pop` | `0 2px 4px rgb(27 31 39/6%), 0 22px 44px -20px rgb(27 31 39/34%)` | `0 2px 4px rgb(0 0 0/40%), 0 22px 40px -18px rgb(0 0 0/85%)` |
| `--motion-out` | `cubic-bezier(.16,1,.3,1)` | same |
| `--motion-in-out` | `cubic-bezier(.65,0,.35,1)` | same |
| `--dur-1 / -2 / -3 / --dur-chart` | `120ms / 180ms / 260ms / 700ms` | same |
| `--tabbar-h` | `calc(4.75rem + env(safe-area-inset-bottom))`; `0px` inside `@media (min-width: 1024px)` | same |

Rules of use:

- Do not name the easing tokens `--ease-out` / `--ease-in-out`. Tailwind v4 already owns those names, and redefining them would change every existing `ease-out` class.
- `--ok`, `--warn`, `--danger` are for icons, dots, borders, chart marks and large numbers. Body-size text uses the `-ink` token on a `-soft` or surface background. A filled background with white text uses `--danger-solid` or `--wa` only (the dark `--danger` is too light for white text).
- `--nav-ink`, `--nav-muted`, `--nav-ring` are for anything on the menu gradient (sidebar, assistant header, bulletin bar). That gradient is dark in light mode too, so page tokens such as `text-body` or `text-muted` must never be used there.
- `--chart-2..4` can look close to the brand in some themes (emerald, teal, ocean, indigo). Never tell two series apart by colour alone: see `AreaChart` in 2.5, and always show a text label or legend.

Changes to existing rules: `.stat:nth-child` uses `--chart-2/3/4`; `.stat-alert` uses `--danger`; `.stat` loses `overflow:hidden` and its `::before` becomes `inset: 12px auto 12px 0; border-radius: 0 4px 4px 0` (so a hover shadow is not clipped). Add `tabular-nums` to `main table td`. Nothing else existing changes.

The existing structural rules stay and also hit new markup, so check new components against them on a phone: `main li > span.flex` wraps (line 317), `main li.flex-wrap > .flex-1:first-child` takes a full line (line 322), and `main .grid > .card`, `.card > ul > li`, `.card > ol > li` get the auto rise (lines 403 to 413).

### 2.2 Motion language (named classes)

| Name | Class | Spec | Used for |
|---|---|---|---|
| Rise | `.stagger`, auto card and row rise (existing) | 360 to 420ms | page sections, first 12 rows |
| Page | `.page-in` | `rise`, 220ms `--motion-out`, fill `backwards` | every route change (2.3) |
| Lift | `.tile` | `position: relative`; `::after { content:''; position:absolute; inset:0; border-radius:inherit; box-shadow:var(--shadow-pop); opacity:0; pointer-events:none }` fades to 1 in `--dur-2`; tile moves `translateY(-2px)`; both only inside `@media (hover:hover)` | any clickable card |
| Press | `.tile:not(:disabled):active` | `scale(.985)`, `--dur-1`. The selector needs `:not(:disabled)` so it beats the existing `button:not(:disabled):active` nudge when the tile is a `<button>`. `a.btn:active` gets the same 1px nudge buttons have | tiles, `LinkButton` |
| Go | `.tile-go` | arrow slides 3px (`translateX`) on tile hover | "open" affordance |
| Pop | `.pop` | opacity + `scale(.96)`, 160ms | menus, toasts |
| Sheet / Spring | `.dialog` (existing) | unchanged | modals, phone menus |
| Sweep | `.bar-in`, `.grow-x` (existing) | existing clipped-track `translateX` | bars, `Progress` |
| Scale | `.scale-x` | `scaleX` from 0, 800ms, `transform-origin:left`. Only for square-ended marks 4px tall or less (underlines, hairlines), because scaling squashes rounded ends | thin rules |
| Draw | `.draw` | `pathLength="1"`, `stroke-dasharray:1`, dashoffset 1 to 0, `--dur-chart`, `forwards` | sparkline, area line, tick, skyline, empty art |
| Ring | `.ring-arc` | `pathLength="1"`, dashoffset 1 to `calc(1 - var(--v))`, `forwards` | `Ring`, `Donut` |
| Thumb | `.seg-thumb`, `.tab-ink` | `transform` in `--dur-2` | `Segmented`, `Tabs`, phone tab bar |
| Leave | `.row-out` | `translateX(-24px)` + fade, 200ms, `forwards`; declared as `.row-out.row-out { animation: … !important }` so it beats the auto rise rule on `.card > ul > li` | row done or approved |
| Tick | `CountUp` | rAF, default 800ms (unchanged), ease-out; tweens from the previous value when `value` changes | every KPI number |
| Dots | `.dots > span` | 3 dots, opacity only, loops while loading | AI typing |
| Gate | `.reveal:not(.in-view) :is(.bar-in,.grow-x,.draw,.ring-arc,.scale-x)` | `animation-play-state: paused` | charts start when seen |

Other classes: `.num` (tabular numbers), `.chip` / `.chip-on`, `.seg`, `.action-bar` (sticky inside `main`, `bottom:0`, frosted, slides up with `translateY`), `.snap-row` (horizontal scroll-snap).

Rules:

- No animation on keyboard actions (palette, arrow keys). No new infinite loops except loading states. No confetti.
- Draw limits: at most 3 `.draw` paths per SVG, each runs once, never longer than `--dur-chart`. Nothing else may animate a stroke, a `clip-path`, a filter or a colour.
- Leave: the row plays `.row-out` for 200ms and is then no longer rendered. Rows below jump up; do not animate height.
- Gate safety: `Reveal` sets `in-view` at once when `IntersectionObserver` is missing or reduced motion is on, and `@media print { .reveal * { animation: none !important } }`, so a chart can never stay stuck at its start frame.
- Reduced motion: the global kill switch at `styles.css:450` stays. It shortens every animation to 0.001ms rather than removing it, so `.draw`, `.ring-arc`, `.scale-x`, `.row-out` must use fill modes that land on the final state. Add `::view-transition-group(*), ::view-transition-old(*), ::view-transition-new(*) { animation: none !important }` inside the reduced-motion block. `CountUp` and the Thumb measurements already skip motion through `prefersReducedMotion()`.

### 2.3 Page transitions

Baseline, always shipped: `Layout.tsx:391` keeps the keyed wrapper (`key` = first path segment) and changes its class from `fade-in` to `page-in`. Page engineers do nothing for transitions.

Optional upgrade, shipped only if every check below passes. `react@19.3.1` exports `ViewTransition` (checked). `react-router` 7.18.5 with `BrowserRouter` ignores the `viewTransition` link prop, so do not use it. `BrowserRouter` wraps every navigation, including every `useFilters` write, in `React.startTransition` (checked), so a careless `<ViewTransition>` would cross-fade the whole page on each filter change and each search keystroke.

- Wrap the keyed element like this, with the `key` moved onto the wrapper: `<ViewTransition key={segment} enter="page-enter" exit="page-exit" update="none" share="none"><div className="page-in h-full"><Outlet /></div></ViewTransition>`. `update="none"` is required.
- On mount, add class `vt` to `<html>` only when `document.startViewTransition` exists and reduced motion is off. CSS: `html.vt .page-in { animation: none }`; `::view-transition-old(root), ::view-transition-new(root) { animation: none }` (the shell stays still); `::view-transition-old(.page-exit) { animation: fade-out var(--dur-1) both }`; `::view-transition-new(.page-enter) { animation: rise var(--dur-2) var(--motion-out) both }`.
- Checks, in Chrome on desktop and in the Android app (WebView) on a low-end phone: (1) changing a filter, typing in a search box and switching a tab cause no fade and no dropped keystroke; (2) a route change animates once, not twice; (3) a lazy page shows its skeleton without a white flash; (4) modals, the phone drawer and toasts open and close as before; (5) Back and a push-notification deep link (`archstoneOpen`) land correctly; (6) taps are not blocked for longer than 200ms.
- If any check fails or cannot be run, remove `<ViewTransition>` and the `vt` class and ship the baseline. Record in the hand-over note which of the two was shipped.

### 2.4 `ui.tsx`

Every current export keeps its props and its behaviour for existing call sites; all new props are optional. Components with a `to` prop render a react-router `<Link>`. These run outside the router, so they must never use `to`, `Link`, `useNavigate`, `useSearchParams`, `useTabParam` or `useCanOpen`: `Login` and `ChangePassword` (`Login.tsx`), `BuyerPortal.tsx`, and `TwoFactorSetup` (exported from `Account.tsx`, also shown by `ForcedTwoFactor` in `main.tsx`). `BuyerPortal` also has no `ToastProvider` and no `AuthProvider`.

`Sparkline`, `Ring` and `Progress` live in `ui.tsx` (because `Stat` uses them and `Charts.tsx` already imports `ui.tsx`). `Charts.tsx` re-exports `Sparkline`. `ui.tsx` never imports `Charts.tsx` or `Layout.tsx`.

Extended:

```ts
Card({ className?, children, id?, to? })                       // with `to`: <Link class="card tile …">
CardHeader({ title, hint?, action?, icon?: ReactNode, count?: number, more?: { to: string; label: string } })
PageHeader({ title, subtitle?, actions?, back?: { to: string; label: string }, meta?: ReactNode })  // meta sits beside the title (badges)
CountUp({ value, duration?, format?: (n: number) => string })  // tweens from previous value on change
Stat({ label, value, hint?, tone?: 'alert', to?, onClick?, active?: boolean, icon?: ReactNode,
       delta?: { value: number; label?: string; goodWhen?: 'up' | 'down' }, spark?: number[] })
Spinner({ shape?: 'page' | 'list' | 'board' | 'detail' })
Empty({ title, children?, art?: 'done'|'search'|'inbox'|'calendar'|'chart'|'people'|'money',
        action?: { label: string; to?: string; onClick?: () => void } })
ErrorNote({ children, onRetry?: () => void })
Modal({ title, onClose, children, wide?, footer?: ReactNode })  // focus handling below, sticky footer
useToast(): (text: string, opts?: boolean | { bad?: boolean; action?: { label: string; onClick: () => void }; duration?: number }) => void
```

- `Stat` with `to` renders `<Link className="card stat tile">` as the root (never a wrapper), with `onClick` a `<button>`; this keeps the `nth-child` colour rotation. Never pass both. `active` shows a brand ring (for stats that toggle a filter in place). `delta.value` is a signed percent.
- `Spinner` is the first-load placeholder for a whole page. It already carries the page padding, so return it alone, not inside `<Page>`. Shapes: `page` (today's look, the default), `list` (title, filter bar, 8 rows), `board` (title, 4 columns), `detail` (title, action row, 2 columns). `Skeleton` is for one card or section inside a page that is already on screen. `InlineLoader` is for modals and small cards.
- `Empty art` is a small inline SVG line drawing that draws once with `.draw`. `art="done"` uses `SuccessTick`.
- `Modal` and every other overlay (`Menu` sheet, `useConfirm`, `usePromptText`) share one module-level dialog stack. Only the top dialog handles Esc and traps Tab. Today Esc closes every open modal at once; with the stack it closes only the top one, which is the intended fix. On open: if nothing inside the dialog has focus after mount (so `autoFocus` fields keep working), focus the dialog container itself (`tabIndex={-1}`), never the first field (that would pop the phone keyboard). On close: return focus to the element that was focused before.
- `Badge` tones `green/amber/red` and `Button variant="whatsapp"`, `ErrorNote`, `Notice` switch to the new tokens internally. `Button variant="danger"` uses `--danger-solid`. Toast container sits at `bottom: calc(var(--tabbar-h) + .5rem)` and uses `.pop`. A toast with an `action` shows one button and stays for `duration` (default 4000ms).

New:

```ts
LinkButton({ to?, href?, variant?, size?, className?, children, target?, rel?, download?, onClick? })  // exactly one of to / href
SectionHeader({ title, hint?, action? })
Skeleton({ kind: 'line'|'tiles'|'list'|'card'|'chart', rows?: number, className? })
InlineLoader({ label?: string })                                // small; for modals and cards
StatusDot({ tone: 'ok'|'warn'|'danger'|'brand'|'muted', label?: string })
Delta({ value: number, goodWhen?: 'up'|'down', label?: string })
Progress({ value, max?: number /*100*/, tone?: 'brand'|'ok'|'warn'|'danger', size?: 'sm'|'md', label: string })
Ring({ value /*0-100*/, size?: number /*56*/, stroke?: number, tone?, label: string, children? })
Sparkline({ points: number[], width?: number /*96*/, height?: number /*28*/, tone?: 'brand'|'ok'|'danger'|'muted', label: string })
Avatar({ name, size?: 'sm'|'md'|'lg' })
Segmented<T extends string>({ label, value, onChange, options: { value: T; label: string; count?: number; icon?: ReactNode }[] })
Tabs<T extends string>({ label, value, onChange, tabs: { value: T; label: string; count?: number; alert?: boolean }[] })
useTabParam<T extends string>(valid: readonly T[], fallback: T, key?: string /*'tab'*/): [T, (t: T, also?: Record<string, string | null>) => void]
Chip({ children, to?, onClick?, pressed?: boolean, count?: number, icon?, onRemove? })
Switch({ checked, onChange, label, disabled?, busy? })
Menu({ label, icon?, children?, align?: 'left'|'right',
       items: { label: string; icon?: ReactNode; to?: string; href?: string; onClick?: () => void; danger?: boolean; disabled?: boolean }[] })
ActionBar({ count?: number, onClear?: () => void, children })
Stepper({ steps: string[], current: number, onPick?: (i: number) => void, disabled?: (i: number) => boolean })
SuccessTick({ size?: number })
Kbd({ children })
Reveal({ children, className? })                                // adds .in-view once visible
useInView(ref, once?: boolean): boolean
useConfirm(): (o: { title: string; body?: ReactNode; confirmLabel?: string; danger?: boolean }) => Promise<boolean>
usePromptText(): (o: { title: string; label: string; initial?: string; confirmLabel?: string; required?: boolean; multiline?: boolean; maxLength?: number }) => Promise<string | null>
useRowAction<K = number>(): { busyId: K | null; run<T>(id: K, fn: () => Promise<T>, success?: string): Promise<T | undefined> }
useDeferredDone<K = number>(o: { send: (id: K) => Promise<unknown>; doneText: string; onSettled?: () => void; delay?: number /*4000*/ }):
  { start: (ids: K[]) => void; leaving: ReadonlySet<K>; gone: ReadonlySet<K> }
```

- `useTabParam` keeps every other URL param, drops the key when the value is the fallback, uses `replace: true`, ignores unknown values. The setter's `also` argument sets (string) or removes (`null`) other keys in the same single URL write (principle 7). Call the hook above any early return, with the full list of tab values; if the stored value is not allowed for this person, show the first allowed tab.
- `Tabs` has `role="tablist"` and arrow keys. `.tab-ink` is one absolutely placed bar of fixed width 100px, moved with `transform: translateX(<left>px) scaleX(<width / 100>)` and `transform-origin: left`, measured from the active tab on change and on resize. `Segmented` has `role="radiogroup"`, equal-width options (`grid auto-cols-fr grid-flow-col`), and a thumb moved with `translateX(index * 100%)`.
- `Progress` uses the existing clipped track: a `.bar-track` with a full-width fill, `transform: translateX(calc(var(--v) * 1% - 100%))`, `transition: transform var(--dur-3)`, entry with `.grow-x`. Never animate `width`. It carries `role="progressbar"` with `aria-valuenow`, `aria-valuemax` and `aria-label={label}`.
- `Menu` trigger is a 40px button. From 640px the list is a popover rendered with `createPortal` into `document.body`, `position: fixed`, placed from the trigger's `getBoundingClientRect()` and flipped upward when it would leave the screen (so tables with `overflow-x-auto` cannot clip it). Below 640px it is a bottom sheet (`.dialog`). It closes on Esc, outside press, scroll of `main` and item press, and returns focus to its trigger. An item with `to` and no access is the caller's job to leave out.
- `useConfirm` and `usePromptText` dialogs are hosted by `ToastProvider`; outside it they fall back to `window.confirm` / `window.prompt`.
- `useDeferredDone` is the one implementation of "Done with Undo" (used by `Dashboard.tsx` and `FollowUps.tsx`). `start(ids)` adds the ids to `leaving` (the caller puts `.row-out` on those rows), moves them to `gone` after 200ms (the caller stops rendering them), and shows one toast `doneText` with an Undo action for `delay`. Undo removes the ids from both sets and sends nothing. When the toast ends, `send(id)` runs for each id, then `onSettled` (the caller reloads). Ids stay in `gone` until `onSettled` has run, so a live refresh in between cannot bring the row back. A failed send shows an error toast and puts the row back. Pending sends are flushed at once when the component unmounts and when `document.visibilityState` becomes `hidden`, so closing or backgrounding the app never loses a Done.
- No `Tooltip` primitive: use `title`, and never rely on it on touch.

### 2.5 `Charts.tsx`

```ts
BarList({ rows, format?, emptyTitle?, href?: (row) => string | undefined, share?: boolean, tone?: 1|2|3|4 })
Funnel({ rows, href?: (row) => string | undefined, conversion?: boolean })   // conversion: % kept from the previous stage
AreaChart({ series: { label: string; points: number[]; tone?: 1|2|3|4|'muted' }[], labels?: string[], height?: number /*160*/, label: string })
Donut({ segments: { label: string; value: number; tone: 'ok'|'warn'|'danger'|'brand'|'muted'; to?: string }[], size?: number /*120*/, center?: ReactNode, label: string })
StackBar({ parts: { label: string; value: number; tone: 'ok'|'warn'|'danger'|'brand'|'muted'; to?: string }[], legend?: boolean, label: string })
export { Sparkline } from './ui.tsx'
```

Rows with a link render as `<Link>` with a hover state and the `.tile-go` arrow; without one they render as today. Keep the clipped `.bar-track` translateX technique. `AreaChart`: the first series is a filled area that fades in (opacity only) while its line draws with `.draw`; every other series is a line only; a series with tone `'muted'` is a dashed `--muted` line. It always shows a text legend. No clip-path animation. `Donut` and `StackBar` with `to` render each segment and each legend entry as a link; a legend with the label and the number is always shown. All charts are inline SVG or plain divs, carry `role="img"` and `aria-label`, and sit inside `Reveal`. `Charts.tsx` takes links as plain strings; the caller decides (with `useCanOpen`) whether to pass one.

### 2.6 `lib` and `main.tsx`

`format.ts` adds:

- `delta(now, prev): number | null`: signed percent, rounded; null when `prev` is 0.
- `pct(part, whole): number`: rounded percent; 0 when `whole` is 0.
- `prettyDate(s): string`: "12 Dec 2026". A date-only string (`YYYY-MM-DD`) is printed as that calendar day with no time-zone shift (same as the local helper at `Payments.tsx:13`). A timestamp goes through the existing `toDate` and is shown in IST. Empty input returns `''`.
- `dueLabel(dueAt): { text: string; tone: 'danger'|'warn'|'muted' }`. Past: "N min late" under 60 minutes, "Nh late" under 24 hours, else "Nd late"; tone `danger`. Future: "due in N min" up to 60 minutes (tone `warn`); later the same IST day "Today 4:30 pm"; the next IST day "Tomorrow 10:00 am"; otherwise "12 Dec, 10:00 am" (tone `muted`). Times use the existing `timeOnly`.
- `timeUntil(at): { text: string; tone: 'danger'|'warn'|'muted' }` for events such as visits: "in N min" (`warn`), "in Nh", "N min ago" / "Nh ago" (`muted`); same day and date rules as `dueLabel`.
- `visitLate(status, scheduledAt): boolean` and `visitToConfirm(status, scheduledAt): boolean`: exact copies of `isLate` and `needsConfirming` at `Visits.tsx:31-33` (late: status Scheduled or Confirmed and more than 30 minutes past; to confirm: status Scheduled, within 48 hours, not late). `Visits.tsx` keeps its own.

`main.tsx`: add an error boundary (a small class component) around `<Routes>`, inside `BrowserRouter`, with a plain "Something went wrong" card and a Reload button (`location.reload()`); `Lazy` fallback keeps `Spinner`. Keep `lazyPage`, `pageLoadSettled`, print routes outside `Layout`, buyer route outside auth.

### 2.7 `Layout.tsx`

- Exports: `Page({ children, className? })` (exists today; only `className` is new) and new `useCanOpen(): (path: string) => boolean`. `useCanOpen` takes the first path segment of `path` (query and hash ignored), finds the `NAV` item with that `to`, and returns whether that item passes the same filter as `items` at line 339. `/`, `/account` and segments that are not in `NAV` return true.
- Events (contract by name, no imports): Layout dispatches `window` event `palette-open`, and `Palette.tsx` listens for it. `Palette.tsx` dispatches `theme-toggle-dark`, and Layout listens and calls its own `toggle` (the palette must not call `useColorTheme` itself: a second copy of that state goes stale).
- Counts: fetch `/followups/summary` once in `Layout` (move the call out of `Sidebar`) with tags `['leads', 'notifications', 'inbox', 'approvals', 'visits']` and pass the result to the sidebar and the tab bar. This widened tag list is the one allowed change to an existing `useApi` call.
- Phone top bar: current page title (from `NAV`, "My Account" for `/account`, "Lead" for `/leads/:id`, "Chat" for `/inbox/:id`) instead of "Archstone"; a search icon that fires `palette-open`.
- Phone tab bar: 4 tabs plus **More** (a button that opens the existing drawer). Telecaller: Home, Calling, Follow-ups, Inbox. Everyone else: Home, Leads, Inbox, Visits. Each tab is taken from the permission-filtered `items`, so a tab the person cannot open is left out. Count dots on Follow-ups (`overdue`) and Inbox (`unread`). The active pill is one element moved with `translateX(index * 100%)` over 5 equal columns; when the current route is none of the tabs it fades out (opacity). Still hidden on `/inbox/:id`.
- Sidebar: count badges from the summary: Follow-ups `overdue` (exists, `--danger-solid`), Inbox `unread` (`--wa`), Approvals `approvals` (`--warn-soft` with `--warn-ink`, only when `can('approval.review')`), Site Visits `visits_today` (neutral, `bg-white/15`). A missing or zero field shows no badge. Replace `text-slate-300` with `--nav-ink`, `text-slate-400` with `--nav-muted`, and `ring-[#1B1F27]` with `--nav-ring`; the active item keeps `bg-white text-slate-900`. Keep collapse, Ctrl+B, rail tips, the width transition (existing, desktop only).
- Theme picker and notifications: Esc closes, `.pop`; notification rows get a kind icon and Today / Earlier headers. Keep the mark-all-read call as is.
- Must not change: `window.archstoneOpen`, `takeNotificationLink`, `connectLiveUpdates`, `keepDeviceRegistered`, drawer `z-50` over header `z-40`, safe-area insets, demo / push / offline banners, the `pages` prop passed to `CommandPalette`.

### 2.8 `Filters.tsx`: one foundation change, shipped first

`useFilters().clear` gets an optional argument: `clear(opts?: { keep?: K[] })`. Keys in `keep` are left in the address; `sort` is still always kept. Existing calls with no argument, and `onClear={clear}` (which passes a click event), behave exactly as today: treat anything without a `keep` array as no options. Everything else in the `Filters.tsx` brief (section 4) belongs to the Sales engineer, who must not change this signature.

## 3. Dashboard (`Dashboard.tsx`)

Data, all existing calls kept with the same paths and tags:

- `/dashboard`, `/brief`, `/performance` (managers), `/projects`, `/directory`.
- Added: `/followups/summary` (`['leads','notifications']`); `/bookings` (`['bookings']`) when `canOpen('/bookings')`; `/payments/dashboard` (`['bookings']`) only when `user.role === 'payment_followup'` and `can('payment.followup')`; `/marketing/team` (`['marketing']`) when `canOpen('/marketing')`.
- New optional fields from section 5: `summary.unread / approvals / visits_today`, `brief.links`, `data.trend`. Every card must render when they are absent.

The banner renders as soon as `/dashboard` answers; every other card has its own `Skeleton` and never blocks another; `ErrorNote onRetry={reload}`. "worker" means telecaller (as today, line 175).

### 3.1 Layout

Desktop (from 1024px) is a 12-column grid. Cards keep the order of the table below in the DOM and on screen (no `grid-flow-dense`, which would break keyboard order). Spans come from one pure helper in `Dashboard.tsx`: walk the visible cards in order with a running row total; when the next card does not fit in what is left of the row, add the leftover columns to the card before it and start a new row; after the last card, add the leftover to it. With base spans of 4, 6, 8 and 12 the result is always 4, 6, 8 or 12, so map spans through a fixed lookup (`{4:'lg:col-span-4', 6:'lg:col-span-6', 8:'lg:col-span-8', 12:'lg:col-span-12'}`). Rows 3 and 4 are single 12-wide items with their own inner grid. Phones are one column in the same order (KPIs 2x2, attention tiles 2 per row, leaderboard as cards, no wide table).

| # | Card | Shown when | Span |
|---|---|---|---|
| 1 | Hero banner (details below) | all | 12 |
| 2 | Filter bar (existing 3 pills) | manager | 12 |
| 3 | Needs you now (details below) | all | 12 |
| 4 | KPI row (details below) | all | 12 (inner `grid-cols-2 lg:grid-cols-4`) |
| 5 | My follow-ups: `dueLabel` chip, WhatsApp link, Done (through `useDeferredDone`, calling `POST /tasks/:id/complete`), Snooze `Menu` (same choices as `FollowUps.tsx`, `POST /tasks/:id/snooze`) | all | worker 8, else 4 |
| 6 | This month: one `Ring` for `brief.progress.score` (left out when null) + one `Progress` per goal with `target > 0`, streak badge | `brief.progress.goals.length` | 4 |
| 7 | Call queue (telecaller) / Priority leads (closing_manager; the server already sends it) | worker, or `queue.length` | 8 |
| 8 | Sales funnel with conversion % | not worker | 8 |
| 9 | Today's site visits with `timeUntil` chip | all | 4 |
| 10 | Last 14 days: `AreaChart`, series "New leads" (`trend.leads`, tone 1) and "Calls" (`trend.calls`, tone `'muted'`) | `data.trend` exists | 8 |
| 11 | Money, from `/bookings` rows with `status === 'active'`: count; collected % = sum `collected_lakhs` / sum `amount_lakhs` as `Progress`; count with `overdue > 0`. The list is the newest 200 bookings (server limit) | `canOpen('/bookings')` and the list has rows | 4 |
| 12 | Where leads come from: `Tabs` Channels (`data.channels`) / Sources (`data.bySource`); the tab is local state, not a URL key | `channels.length` or `bySource.length` | 8 |
| 13 | Call outcomes | has rows | 4 |
| 14 | Team follow-ups: `Donut` of `performance.totals.on_time`, `late`, `missed` (center: `on_time_rate`%, or "—" when null) + top 3 agents by `missed` | manager and `performance` loaded | 8 |
| 15 | Team leaderboard: `Avatar` rows | `leaderboard.length` | 8 |
| 16 | Top telecallers / Latest bookings (erase unchanged) | each when non-null | 6 each |

Hero banner (row 1): date and role; greeting; a skyline SVG of at most 3 paths that draws once; a score `Ring` when `brief.progress.score != null`; the day numbers; quick actions. The day numbers are today's `dayNumbers` list, minus any whose label is also a KPI label for this role (compare labels exactly). The primary quick action for lead roles is "Start calling", shown as "Start calling · N waiting" when `data.stats.awaitingResponse > 0` (N is that number). The other quick actions are exactly today's, with today's conditions: Add lead (opens the modal), Follow-ups, Payment follow-up, Partners, Plan my day.

Needs you now (row 3): tiles in the order below, only when the count is above zero and the "shown to" test passes, skipping a tile whose label is also a KPI label for this role, at most 6. Each tile is a link (3.2) with its count, label and reason line. Below the tiles, "Suggested next steps" lists `brief.items` as rows; row `i` is a link when `brief.links?.[i]` is a string that starts with `/` and `canOpen` allows it, otherwise plain text. "Ask AI" stays in the header (existing button, existing `ai.use` rule). When no tile shows: `SuccessTick` + "You are all caught up" above the suggestions.

| Tile label | Count | Shown to | Reason line |
|---|---|---|---|
| Overdue follow-ups | `stats.overdueTasks` | all | Past their time. Clear these first. |
| Due today | `summary.today` | all | Still to do before the day ends. |
| Awaiting first call (telecaller) / Awaiting first response (others) | `stats.awaitingResponse` | all but `payment_followup` | New leads nobody has called yet. |
| Unread WhatsApp | `stats.unread` | all | Customers waiting for a reply. |
| Unassigned leads | `stats.unassigned` | `can('lead.reassign')` | No owner yet. Assign them. |
| Visits to confirm today | `visitsToday` rows passing `visitToConfirm` | all | The customer has not confirmed yet. |
| Visits running late | `visitsToday` rows passing `visitLate` | all | The customer has not arrived. |
| Approvals waiting | `stats.pendingApprovals` | `can('approval.review')` | Bookings and discounts waiting for your decision. |
| Ad approvals | `marketing.pending` | `canOpen('/marketing')` | Ads waiting for your go-ahead. |
| Team missed follow-ups | `performance.totals.missed` | manager | Missed by your team in this period. |

KPI row (row 4): the 4 entries of the existing `STATS` map for the role, as link `Stat`s (3.2). `payment_followup` has 2 entries today; when `/payments/dashboard` has loaded, add "Overdue payments" (`lakhs(summary.overdue_lakhs)`, alert when above 0) and "Due in 7 days" (`lakhs(summary.due_week_lakhs)`); the hint is the project name when `projects.length > 1`. Sparkline and delta, only when `data.trend` exists and only for these labels: "New leads today" uses `trend.leads`, "Calls today" uses `trend.calls`; `spark` is the 14 points, `delta` is `delta(last, secondLast)` with label "vs yesterday" (left out when null). "Booked this month" gets `spark = trend.bookings` and no delta. No other KPI gets either.

Remove the unused imports `ConfirmErase` and `timeAgo`.

### 3.2 Drill-down table (definitive)

`+scope` means: append the dashboard's own `project` and `owner` (ids, read at `Dashboard.tsx:153`), and also its `date`, `from`, `to` unless the URL already sets `date`. Every link goes through `useCanOpen`; when the role cannot open the page the element renders as plain text or the stated fallback. Where a row lists two targets, they are sibling links (principle 8). "Reads today" cites where the destination reads the key. "Close match" means the list can differ slightly from the number (the cause is noted); that is accepted.

| Element | URL | Reads today? |
|---|---|---|
| Date line | `/calendar` | n/a |
| Start calling, queue header | `/dial?start=1` | No. Dialer brief adds `start`, `list` (harmless until then) |
| Score ring, goal rows | `/performance` (plus `?owner=<me>` only when the user is a manager and `isLeadRole(user.role)`; an admin is not an agent, so `owner=<admin>` would show nobody) | Yes, `Performance.tsx:51` |
| Overdue follow-ups (tile, KPI, banner number) | `/followups` (plus `?owner=<id>` when the dashboard has an owner filter) | Yes, `FollowUps.tsx:51` (default view; close match: the number counts tasks on leads in scope) |
| Due today | `/followups?view=today` | Yes, `FollowUps.tsx:51` |
| Awaiting first call / response | `/leads?waiting=1&stage=Not%20Contacted` +scope | `stage` yes (`Leads.tsx:162`); `waiting` no. Leads brief adds it (server ready, `filters.ts:88`) |
| Unread WhatsApp (tile, KPI) | `/inbox?view=unread` | No (`Inbox.tsx:217` is local state). Inbox brief adds `view` |
| Unassigned leads | `/leads?owner=none` | Yes, `Leads.tsx:162`, `filters.ts` owner `none` |
| Visits to confirm today | `/visits?view=list&date=today&attention=confirm` | Yes, `Visits.tsx:186,201` |
| Visits running late | `/visits?view=list&date=today&attention=late` | Yes, `Visits.tsx:201` |
| Site visits today (banner number), Visits "View all" | `/visits?view=list&date=today` | Yes, `Visits.tsx:186` |
| Approvals waiting (tile, KPI) | `/approvals?status=pending` | Yes, `Approvals.tsx:16,22` |
| Ad approvals | `/marketing?tab=approvals` | Yes, `Marketing.tsx:373` |
| Team missed follow-ups, Donut "Missed" | `/performance?sort=missed` +scope | Yes, `Performance.tsx:51,66` (same keys as the dashboard filters) |
| Donut "On time" / "Late", Team follow-ups header | `/performance?sort=on_time` +scope / `/performance` +scope | Yes, `Performance.tsx:66` |
| Agent with missed follow-ups | `/followups?owner=<id>` | Yes (linked today) |
| Suggested next step `i` | `brief.links[i]`; plain text when null or absent | New additive field, section 5 |
| New leads today (KPI, banner number) | `/leads?date=today` +scope | Yes, `Leads.tsx:162` |
| Total / My / Project leads | `/leads` +scope | Yes |
| Buyers (payment role) | `/payments`; fallback `/bookings` | Yes |
| Hot leads | `/leads?temperature=Hot&sort=score` +scope | Yes (close match: the number leaves out Booked, Lost, Unqualified) |
| Calls today (KPI, banner number) | non-manager `/dial`; manager `/performance?date=today&sort=calls` | Yes, `Performance.tsx:51` |
| Booked this month | `/bookings?date=this_month&status=active`; fallback `/leads?stage=Booked` | Yes, `Bookings.tsx:194` (close match: the number counts leads moved to Booked) |
| Revenue this month | `/bookings?date=this_month&status=active&sort=value` | Yes, `Bookings.tsx:194,203` |
| Overdue payments (₹) | `/payments?state=Overdue&project=<p>` | Yes, `Payments.tsx:70,82`. `<p>` is `project_id` from the `/payments/dashboard` answer |
| Due in 7 days (₹) | `/payments?state=Due%20in%207%20days&project=<p>` | Yes, `Payments.tsx:70,82` |
| Money: header / active bookings | `/bookings` / `/bookings?status=active` | Yes, `Bookings.tsx:194` |
| Money: with overdue payments | `/bookings?payment=overdue` | Yes, `Bookings.tsx:201` |
| Money: collected % | `/bookings?status=active&sort=balance` | Yes, `Bookings.tsx:204` |
| Funnel stage | `/leads?stage=<stage>` +scope | Yes |
| Source bar | `/leads?source=<label>` +scope | Yes |
| Channel tile, single source ("Sheets" is `Sheet Upload`; every other label that is not a group is its own source name) | `/leads?source=<source>` +scope; the "N today" chip is a sibling link that adds `&date=today` | Yes |
| Channel tile, grouped ("Portals" = 99acres, MagicBricks, Housing.com; "Manual and referrals" = Manual, Walk-in, Referral, Channel Partner) | opens a `Menu` of its member sources, each `/leads?source=<source>` +scope (the list filters one source at a time) | Yes |
| Call outcome bar | `/leads?disposition=<label>`, only when `<label>` is one of `DISPOSITIONS` from `shared/domain.ts`; other labels stay plain | Yes (close match: the list filters by each lead's latest result) |
| Leaderboard or top telecaller name | `/performance?owner=<id>` | Yes |
| Leaderboard Leads / Booked cell | `/leads?owner=<id>` / `/leads?owner=<id>&stage=Booked` | Yes (Booked is a close match: the number is this month only) |
| Leaderboard Calls today cell | `/performance?owner=<id>&date=today` | Yes, `Performance.tsx:51` |
| Leaderboard Visits cell | `/visits?view=list&host=<name>&date=this_month` | Yes, `Visits.tsx:196` (name match; close match: the number counts only checked-in and completed visits) |
| Top telecaller numbers (booked, visits, qualified, calls) | plain text; the name is the link | n/a |
| Visit row / its status badge | `/leads/<lead_id>` / `/visits?view=list&date=today&q=<lead_name>` | Yes |
| Follow-up row / WhatsApp icon | `/leads/<lead_id>` / `/inbox/<lead_id>` | Yes |
| Follow-ups "View all" | `/followups` | Yes |
| Queue row / "All leads" | `/leads/<id>` / `/leads?owner=<me>` | Yes |
| Latest booking name / amount / "All bookings" | `/leads/<lead_id>` / `/bookings?open=<id>` / `/bookings` | Name yes; `open` no. Bookings brief adds it |
| Area chart header "Reports" | `/reports`; no link when the role cannot open it | n/a |
| Quick actions | Follow-ups `/followups`, Payment follow-up `/payments`, Partners `/partners` (as today) | Yes |

## 4. Per-file briefs

Shared rules, cited as R1 to R15:

- R1 First load of a page: return `<Spinner shape="…" />` alone. Errors: `<Page><ErrorNote onRetry={reload}>`. A card that loads on its own uses `Skeleton`; a modal uses `InlineLoader`. Refetches keep old data on screen.
- R2 Replace native `confirm()`, `prompt()`, `alert()` with `useConfirm`, `usePromptText`, toasts. Keep the wording.
- R3 Replace `<a><Button>` and `<Link><Button>` with `LinkButton`.
- R4 Replace hand-rolled tab bars with `Tabs` + `useTabParam` (called above any early return).
- R5 Per-row busy with `useRowAction`; a toast on every save.
- R6 Replace hex and raw emerald / amber / red classes with tokens (`ok`, `warn`, `danger`, `wa`, `brand`), following the rules of use in 2.1.
- R7 Replace `width` animations with `Progress`.
- R8 Replace hand-rolled number tiles with `Stat`; a stat that maps to a filter is a link or toggles that filter in place (`onClick` + `active`).
- R9 Keep every `useApi` path and tag array, permission and feature check, export, hook order and request payload exactly.
- R10 New URL keys are optional, ignore unknown values, and are read with `useFilters` or `useSearchParams`, above any early return.
- R11 More than 3 header or row actions: keep the main ones, move the rest into `Menu` (each keeps its own permission check; an item the person may not use is left out, not disabled).
- R12 `Empty` gets `art` and, where a next step exists, an `action`. Say "No … match" when filters are on.
- R13 A link to a screen that some roles cannot open (anything except `/`, `/leads`, `/inbox`, `/visits`, `/calendar`, `/projects`, `/files`, `/account`) goes through `useCanOpen`; when it returns false, show plain text.
- R14 One URL write per user action (principle 7): a tab change plus a filter change uses the `also` argument of `useTabParam`; a reset that keeps a key uses `clear({ keep: [...] })`.
- R15 No link or button inside another link or button (principle 8).

### Sales

| File | Changes | New URL keys | Do not break |
|---|---|---|---|
| `Leads.tsx` | Quick `Chip` row, each chip toggles one filter in place: My leads (`owner=<me>`, shown only when `isLeadRole(user.role)`), Hot (`temperature=Hot`), Overdue follow-up (`overdue=1`), New today (`date=today`), Unassigned (`owner=none`, count from `data.unassigned`), Unread (`unread=1`), Waiting (`waiting=1`). "Next follow-up" column and phone line from `next_task_at` with `dueLabel`. Stage as `Badge`. `Segmented` view toggle. Saved views named with `usePromptText`. Bulk bar becomes `ActionBar`. First-run `Empty` with Add / Import when `data.total === 0` and no filter is on. Header: keep Add lead, Import and Auto distribute as buttons; Excel, CSV and Duplicates go into a "More" `Menu`. R1 R2 R3 R11 R12 | Add `unread`, `waiting` to `FILTER_KEYS` (the server already reads both, so list and exports stay in step). In a separate reader that is never sent to the server or exports: `view` (`table` / `board`; the URL wins, else today's `localStorage` value; the toggle writes both, and removes the key for `table`), `page` (written with `replace`; removed when 1; reset when a filter changes but not on first render, so a shared link opens on its page), `new=1` (opens `AddLeadModal` when `canAdd`, then the key is removed) | `filterQuery` exports, board `board=1`, masking, `inTeam`, `['leads']` tag, pill cascade, `AddLeadModal` export, all 5 permission checks |
| `LeadDetail.tsx` | `PageHeader` with `back` and `meta` (the score and temperature badges). Stage `Stepper` over `BOARD_STAGES` (a `.snap-row` on phones), calling the same request `StageSelect` uses; the existing `StageSelect` stays beside it for every other stage and for the Lost reason. Key-facts strip from loaded data: last activity (`lead.last_activity_at`), next follow-up (earliest open task), visits (count), calls (count), days in stage (since the newest `timeline` item of type `stage`, else `lead.created_at`). 4 primary actions (Call, WhatsApp, Log call, Follow-up) + `Menu` for the rest; `LabelButton` stays its own button; the 4 primary actions sit in an `ActionBar` on phones. Timeline day headers, first 20 + "Show more". Add button inside Follow-ups card. AI card is one line when AI is off. Erase data in its own "Danger zone" block. Visit rows link to `/visits?view=list&q=<name>`; Requests header links to `/approvals`; "View booking" goes to `/bookings?open=<booking.id>`. R1 R2 R5 R13 | `activity=<kind>` for the timeline filter | Every role and permission check and each action's own show / hide condition, `postOrQueue`, `placeCall` then call modal, all hooks above the early return (about line 449), tags, hard reload after erase |
| `FollowUps.tsx` | `dueLabel` chip on every tab (fixes `late` at line 69). Done through `useDeferredDone` (2.4). Snooze through `Menu`. Morning (before 12), Afternoon (12 to 5), Evening groups on Today, by IST. Bulk select with `ActionBar` (Done, Tomorrow 10 am). `min` and past check on custom time. Reset keeps `view` with `clear({ keep: ['view'] })`. R5 R12 R14 | none | Snooze `due_at` format, 5 to 43200 minutes, `t.masked`, `placeCall`, tags |
| `Dialer.tsx` | Session HUD (`Ring` value = `calls_today / (calls_today + remaining)`). Outcome buttons with tone and icon; keys 1 to 9 pick the first 9 outcomes on desktop, ignored while focus is in an input, textarea or select and while a modal is open. `.page-in` between leads (keyed by lead id). Recap with `SuccessTick` when the queue is clear. List cards: percent `Progress`, finished badge, clickable title. Explain a disabled Call. `InlineLoader` in modals. Flag only: save is not offline-queued; do not change it | `start=1`, `list=<id>`: read in the `useState` initialiser of `active` (so the session opens on first render), then both keys are removed from the address in one `replace` write | Open-call enforcement (line 244), `NEEDS_FOLLOW_UP`, permission checks, `touch()`, evening-slot rule |
| `Visits.tsx` | Summary becomes `Stat`s that toggle `attention` / `date` / `stage` in place; add a Late tile. `timeUntil` chips. `Segmented` toggle. Busy on inline Confirm. Hidden compact actions in `Menu`. Reset keeps `view` with `clear({ keep: ['view'] })`. R1 R5 R8 R14 | none | `works`, check-in permission, OTP override, geolocation fallback, `CloseModal` rules, `isLate` / `needsConfirming` / `noNextStep`, hook order |
| `Calendar.tsx` | `Skeleton`. Below 640px an agenda list grouped by day; grid from 640px. Day cell and "+N more" open a day sheet (`Modal`). Chips and sheet rows keep linking to the lead; in the sheet each visit also has an "Open in Site Visits" link to `/visits?view=list&q=<lead>&date=custom&from=<d>&to=<d>`. Legend, per-day count, fix today-circle contrast in dark | `month=YYYY-MM` | Monday start, 42 cells, `from`/`to` format, tags |
| `Filters.tsx` | Arrow keys and Enter in list panels; roving focus on `CountTabs`. Phone sheet: scrim, close button, `bottom` from `--tabbar-h`. Result count visible on phones. Apply / Clear use `Button`. The `clear({ keep })` option is already there (2.8): do not change it | n/a | Every exported name and prop, `dateBounds` IST maths, `filter-pill` / `filter-bar` classes, z-order |
| `CallHistory.tsx` | Header totals (calls, connected, talk time), `StatusDot` per outcome, latest 5 + "Show all" | n/a | Recording permission checks, `preload="none"`, no public link |
| `CustomerSearch.tsx` | Floating result list, arrow keys and Enter, stage `Badge`, `prettyPhone`, `useId` | n/a | `GET /leads` shape, `live` race guard |

### Comms

| File | Changes | New URL keys | Do not break |
|---|---|---|---|
| `Inbox.tsx` | `Segmented` All / Unread / Waiting with counts. Search debounced 250ms. Date dividers. Optimistic bubble on send. Thread `Skeleton` instead of full `Spinner`. Window badge visible on phones. "More filters" opens itself when filters are active. R6 R12 | `view` (`unread`, `awaiting`), `q`, `label`: these replace today's local state and are kept when a chat is opened (line 287 already carries the query string) | 24-hour window logic, template fallback, `key={activeId}`, auto-scroll, exports `Tick` / `Attachment`, composer permission checks, the `number` key |
| `Campaigns.tsx` | KPI strip (sent, read %, replied %, bookings). Approver banner that sets `status=pending_approval`. `StackBar` funnel per card, Failed in danger. Plain-word template status. Show the Templates error. Null-safe `buttons` parse. Phone-safe grids. R4 R6 | `tab` (`broadcasts`, `templates`; opens `templates` when any `t_` key is present) | Direct / approve / template permission checks, RERA notice, preview debounce, `localToUtc`, tags |
| `Marketing.tsx` | `Tabs` (switching keeps other params and drops `brief`, in one write: `setTab(t, { brief: null })`). Pipeline `Stat`s link to `/leads?temperature=Hot&task=none`, `/followups`, `/leads?owner=none`, `/leads?waiting=1&stage=Not%20Contacted`, `/visits?view=list&date=next_7`. Results as cards on phones with client sort; `Select` primitive. Errors visible without hover. R2 R5 R13 R14 | `days` (`1`, `7`, `30`) | The exact "Meta starts spending money" confirmation wording (now in `useConfirm`, `danger`), `can_approve`, Simulated badges, two-step `NewBrief`, tags, the `tab` and `brief` keys |
| `Media.tsx` | Picker: search, kind filter, size warning (video over 16 MB, image over 5 MB), error state. Preview `Modal`. Clipboard fallback. `FilterBar total`. Remove the unused ref. R2 R7 | none | `MediaPicker` props and `onPick`, upload URL, size limits, `media.manage` check |
| `Partners.tsx` | `Stat` links: Contact today toggles `due=1`; leads to `/leads?source=Channel%20Partner&date=last_7`; visits to `/visits?view=list&source=Channel%20Partner&date=last_7`; bookings to `/bookings?date=this_month`. New Commission due `Stat` sets `commission=pending`. Rows: Call, WhatsApp, `Menu`. Rename the column to "Commission due". R1 R3 R11 R13 | `due=1` | `can_move`, admin checks, erase flow, attribution message, tags |
| `LeadRouting.tsx` | Conversion `Progress` per campaign. Waiting links to `/leads?owner=none&campaign=<name>`. Copy webhook button. Toast on turn on / off. Feedback tab: error state and target meters (`Progress`). R1 R2 R5 R12 | `tab` (`campaigns`, `rules`, `meta`, `feedback`) | Write-only tokens, privacy checkboxes, save guard, Campaigns panel always mounted |

### Money

| File | Changes | New URL keys | Do not break |
|---|---|---|---|
| `Projects.tsx` | Availability `StackBar` on each card; segments link to `/projects/<id>?u_status=…`. Legend chips toggle `u_status`. Per-tower available counts. Value `Stat`s. R1 R3 R6 R11 | `unit=<id>` opens `UnitModal`; closing removes it | Hold / book rules, `canManage` / `canEdit`, bulk delete uses the filtered ids, `u_` prefix, tags |
| `Bookings.tsx` | `Stat`s toggle `status`, `payment`, `sort` in place, with a "% collected" hint. Row `Progress`. Handover chip strip sets `handover`. Toast on handover change. `prettyDate`. Stacked schedule editor on phones with a total mismatch warning. R1 | `open=<id>` opens `BookingModal`; closing removes it. Read above the early return at line 195; an id that is not in the list still opens the modal (it loads by id) | Permission checks, `Receipt` export and its white print page, schedule excludes paid items, cancel wording, tag |
| `Payments.tsx` | `Stat`s toggle `state`. Stages collapsed with a "Next: label · date · amount" line and `Progress`; matching stages highlighted. `tel:` and WhatsApp only when the phone is not masked. "Create schedule" links to `/bookings?open=<id>`. Use `prettyDate` from `format.ts`. Reset uses `clear({ keep: ['project'] })`: today's two writes at line 128 (`clear()` then `set()`) cancel each other, see principle 7. R14 | `state=none` (no schedule), `sort` (`overdue`, `pending`, `promised`) | Permission checks, stale-data guard (line 75), Reset keeps `project`, promised-date rule, tag |
| `CostSheet.tsx` | Friendly note and no request when `unit` is missing. On-screen discount input (`print:hidden`) that updates `discount`. Per sq ft row. Back link (`print:hidden`) | none | White print page outside `Layout`, disclaimer, no theme, no motion |
| `BuyerPortal.tsx` | Next-payment hero (danger when overdue). `Progress`, `Stepper`, `Skeleton`, `prettyDate`. Add the robots tag once | none | Public, no auth hooks, no router (2.4), noindex, light mode, private-link text |
| `Redevelopment.tsx` | Richer cards (location, area, tenements, last update). "Next stage" button. Snap columns on phones. `tel:` link. Toasts. R1 R12 | `stage`, `open=<id>` | Stage order, hide-Dropped rule, owner kept on edit |
| `Approvals.tsx` | `Segmented` on `status` with counts. Waiting-age chip (`ago(created_at)`). Row facts on one line. Approve with `.row-out`. Title-case status. Reject asks for an optional reason with `usePromptText` (`maxLength` 300). The review endpoint accepts `note` (checked, `server/routes/sales.ts:304`) but it replaces the requester's note, so send `note` only when a reason was typed, as `"Rejected: <reason>"` followed by `" · Request note: <old note>"` when there was one, cut to 300 characters. R1 R5 | none | Self-approval rule (line 53), admin erase, route, delete wording, the `{ approve }` payload for Approve |

### People

| File | Changes | New URL keys | Do not break |
|---|---|---|---|
| `Team.tsx` | Summary chips (active, paused, never signed in, no manager). `Avatar`. Row press opens Edit; the rest in `Menu`. `Progress` on targets. Fix: Targets list refreshes after save. Links to `/performance?owner=` and `/followups?owner=`. R1 R2 R4 R12 | `tab` (`people`, `structure`, `permissions`, `targets`) | Self and admin guards, manager loop filter, one-time password handling |
| `Permissions.tsx` | Sticky first column. Per-role "N on" counts. Search. Optimistic toggle with a per-cell pending state and a serial save queue. Keyed fragment. `Select` primitive. Highlight overrides | n/a | Admin excluded, payload shape, exports `RolePermissions` / `UserPermissions` |
| `Performance.tsx` | Score `Ring`. On time / late / missed `StackBar`. Sortable headers call `set({ sort })`. Cells link to `/leads?owner=`, `/followups?owner=`, `/visits?view=list&host=<name>`. Top-3 strip. R3 R8 | none | `team_view` logic, CSV injection guard |
| `Workplace.tsx` | Duty counter `Stat`s toggle `state`. `StatusDot`. Bulletin preview and 280 counter. `prettyDate`. R2 R4 | `tab` (`duty`, `bulletin`; opens `bulletin` when any of `bq`, `bstatus`, `bkind`, `brole` is present). The fallback is the first tab this person may see | Feature + permission checks, absent wording and result screen, IST helpers |
| `Monitor.tsx` | Live `Stat`s switch to Chats with `chat_status` (one write: `setTab('chats', { chat_status: … })`). Staff rows set `chat_staff` the same way. Sent / limit `Progress`. `view()` keeps other params and sets `chat_number` and the tab in one write. R3 R4 R6 R14 | `tab` (`chats`, `live`, `numbers`) | Audit note, reply permission, token handling, internal scroll, the `open` and `chat_` keys |
| `Reports.tsx` | KPI strip (leads, booked, conversion, spend). `Funnel href`. Rows link to `/leads?source=`, `/performance?owner=`. Conversion columns. AI suggestion chips. 1-column `Stat`s on phones. Remove dead `days` state (line 34). R3 R12 R13 | none | `canSeeSpend`, AI permission, export query |
| `Settings.tsx` | Tabs grouped (General / Alerts and automation / Data and security); `Select` on phones. One `Switch` everywhere. Sticky `ActionBar` "Unsaved changes" on Rules, Alerts, Features. Integrations "N of M connected". R2 R4 R7 R12 | `tab` (`features`, `app`, `rules`, `alerts`, `workflows`, `labels`, `reports`, `integrations`, `automations`, `deleted`, `audit`; opens `audit` / `deleted` when `audit_` / `del_` keys are present). `useTabParam` sits above the loading return with all 11 values; `features` and `app` fall back to the first allowed tab for non-admins | Admin-only tabs, `refresh()`, backup flow, secret handling, full settings object on PUT |
| `Account.tsx` | Header with `Avatar`. Setup `Ring`. Section ids (`two-factor`, `notifications`, `google`, `password`). Separate busy per section | `google=connected` (sent by the server today) shows a toast, then is removed | Push branches, `TwoFactorSetup` export and `onDone`, one-time codes. `TwoFactorSetup` stays free of router hooks and links (2.4) |
| `Login.tsx` | `border-brand` instead of hex. Back on the code step. Live password-match hint. Skyline layers rise once | none | No router, `remember`, `needs_code`, Sign out must not submit |

### Shell components

| File | Changes | Do not break |
|---|---|---|
| `Palette.tsx` | Listen for `palette-open`. Groups: Actions (Add lead to `/leads?new=1` when `can('lead.create')`; Start calling to `/dial?start=1` when `/dial` is in `pages`; Plan my day through `openAssistant` when `can('ai.use')`; Dark mode by dispatching `theme-toggle-dark`), Screens, Leads, Recent (last 5 opened, kept in `sessionStorage` under `palette-recent`, so customer names do not stay on a shared device). `Kbd` footer. Full-height sheet on phones. Opens with no animation (drop `fade-in`) | Screens only from the `pages` prop; Ctrl+K and Esc |
| `Assistant.tsx` | Header from `--nav-from/--nav-to` with `--nav-ink` text. `.dots` while thinking. Copy and Clear. Esc closes. Suggestion chips by route: on `/leads/:id` and `/inbox/:id` "Summarise this customer", "What should I say next?", "Write a follow-up message"; elsewhere today's 3. FAB sits above the toast area (`bottom: calc(var(--tabbar-h) + 4rem)`) | `ai.use` check, `aiEnabled` notice, `openAssistant`, `leadId` detection |
| `Bulletin.tsx` | Tokens instead of hex: bar `--nav-from` with white text, the "Bulletin" block `--banner-from` with white text, kind chip `bg-white/15`. Icon per kind | Double gating, pause on hover and focus, reduced-motion rule |
| `Labels.tsx` | Check icon, search above 8 labels, `Empty` | `/leads/:id/labels` contract, exports |
| `Erase.tsx` | `InlineLoader` while loading; nothing else | Typed word, reason, audit note |

## 5. Server changes (all additive, built by the foundation engineer)

| # | Endpoint | Change | File |
|---|---|---|---|
| S1 | `GET /api/followups/summary` | Keep `overdue`, `today`, `upcoming` as they are. Add three counts using `leadScope(req.user)` (not `followUpScope`, whose `t.` conditions do not fit): `unread` = leads in scope with `unread_count > 0`; `approvals` = the same query as `pendingApprovals` in `/dashboard`; `visits_today` = site visits on leads in scope with status Scheduled or Confirmed and `date(v.scheduled_at) = date(now)` (the same day test as `visitsToday` in `/dashboard`) | `server/routes/crm.ts` |
| S2 | `GET /api/brief` | Add `links: (string \| null)[]`, the same length and order as `items`. Build both from one internal list of `{ text, link }`; `briefItems()` keeps returning the strings (it also feeds `/ai/brief`). Links: team first response `/leads?waiting=1&stage=Not%20Contacted`; approvals `/approvals?status=pending`; team WhatsApp and own WhatsApp `/inbox?view=unread`; own overdue `/followups` (managers: `/followups?owner=<id>`); own first response `/leads?waiting=1&stage=Not%20Contacted&owner=<id>`; visits `/visits?view=list&date=today`; hot leads `/leads?temperature=Hot&owner=<id>&sort=score`; caught up `null` | `server/routes/insights.ts` |
| S3 | `GET /api/dashboard` | Add `trend: { leads: number[]; calls: number[]; visits: number[]; bookings: number[] }`: 14 daily counts, oldest first, last entry is today, days cut the same way as `dayStart()` (UTC date), missing days filled with 0. One grouped query per series (4 queries, not 56), each inside the same `scope` the stats use. `leads`: by `l.created_at` (so the last entry equals `newToday`). `calls`: call activities, with the same own-calls-only rule as `callsToday` for non-managers. `visits`: site visits by `v.scheduled_at`, status not Cancelled. `bookings`: bookings with status active by `b.created_at` | `server/routes/admin.ts` |

No schema change, no changed or removed field, no new endpoint. The UI must work when any of these fields is absent (no badge, plain text, no sparkline). Add one test per new field; existing tests stay green.

## 6. Acceptance checklist

- [ ] `npm test` and `npm run check` pass; no new dependency in `package.json`.
- [ ] Every row of table 3.2 opens the stated screen with the filter applied, for each of the 6 roles; no role lands on a page it cannot open.
- [ ] Leads reads `waiting`, `unread`, `new`, `view`, `page`; Inbox reads `view`; Bookings reads `open`; Dialer reads `start`, `list`; every tabbed page reads `tab`.
- [ ] No click handler writes the URL twice (principle 7). Reset on Follow-ups, Visits and Payments clears the filters and keeps `view` / `project`.
- [ ] No link or button nested inside another (principle 8).
- [ ] All 6 themes in light and dark: no hard-coded hex left in page files (print pages `CostSheet` and `Receipt` are exempt); text contrast holds, including on the sidebar, the bulletin bar and filled badges.
- [ ] At 360px wide: no sideways page scroll, tap targets 44px, tab bar and toasts do not overlap content.
- [ ] Reduced motion: no movement anywhere, charts and numbers show final values, no chart is left blank.
- [ ] No `width`, `height`, `top` or `left` animation added; no `clip-path`, filter or colour animation; scrolling stays smooth on a low-end Android phone.
- [ ] Filtering, typing in a search box and switching a tab cause no page fade; the hand-over note says whether the baseline or the `ViewTransition` version of 2.3 was shipped.
- [ ] Done with Undo: Undo sends nothing; leaving the page or backgrounding the app inside the 4 seconds still completes the follow-up; a live refresh does not bring the row back.
- [ ] Esc closes only the top dialog; a confirm over a modal leaves the modal open.
- [ ] No native `confirm`, `prompt` or `alert` left, except the fallbacks inside `ui.tsx`.
- [ ] Every existing permission check, feature switch, `useApi` tag, export and route still present (diff review per file). The only widened tag list is `/followups/summary` in `Layout.tsx`.
- [ ] Sign-in, forced password change, forced two-factor setup and the buyer page still load (they run outside the router).
- [ ] Print pages (cost sheet, receipt) and the buyer page look the same as before apart from their briefs.
- [ ] Android app: deep links (`archstoneOpen`), push reminder, offline banner and offline queue still work.

## 7. Online references (added 29 Nov 2026, owner asked for online inspiration)

Use these as the visual bar for every screen, together with the owner's Elite HRMS (warm skyline, orange-lit windows, crane, orange gradient buttons):
- **Attio** (reporting and "Atlas" cards): colourful tinted cards, big confident numbers, soft charts. Model the dashboard and report tiles on this.
- **Twenty** (open-source CRM): calm Notion-like tables and kanban pipelines. Model the Leads list and board on this.
- **folk**: minimal, list-first records with a clean person header. Model the lead page header on this.
- **Pipedrive**: a clear pipeline board with stage columns and deal cards.
- **Close**: activity-first, with rep leaderboards. Model Performance and the team leaderboard on this.
- **Real-estate CRM concepts (2026)**: property cards with a cover image or illustration, a price chip and a status pill; a mobile-first layout for field staff.

Takeaways for this CRM:
1. Every section gets its own soft accent colour and icon chip.
2. Numbers are big and bold, with a small trend or sparkline.
3. Cards are tinted rather than plain white.
4. Tables are calm, with tinted sticky headers.
5. Project and unit cards look like property cards.
6. Leaderboards show avatars and rank badges.

## 8. Animation and motion graphics (owner asked again, 29 Nov 2026)

The owner wants the CRM to feel alive. Use CSS and inline SVG only, with no libraries. Animate only transform and opacity (SVG stroke-dashoffset is also fine). Everything stops under prefers-reduced-motion. Keep it smooth on cheap phones: at most one looping animation visible per screen area, and pause loops when the tab is hidden.

- **Skyline banner (dashboard and page headers):**
  - Building windows light up one by one in warm orange, as in the HRMS.
  - The crane arm swings slowly.
  - The sun glows and pulses gently.
  - Stars twinkle in dark mode.
  - Plays on load, then settles into a slow loop.
- **Numbers:**
  - Count up on first view.
  - A tiny bounce when a value changes live.
  - Up and down trend arrows slide in.
- **Charts:**
  - Lines draw in.
  - Bars grow one after another.
  - Donuts sweep round.
  - The funnel fills stage by stage.
- **Cards and lists:**
  - Stagger up on page load.
  - Lift slightly on hover, with a subtle 3D tilt on desktop only.
  - Press down on tap.
- **Page changes:** a quick fade and slide; tab switches move an underline.
- **Live signals:**
  - A soft pulse on unread or overdue badges.
  - The ringing phone icon jiggles during a call.
  - "Online" dots breathe.
- **Success moments:**
  - A drawn tick when something saves.
  - A small burst of confetti for a booking or a won deal, once, under a second, in brand colours.
- **Empty states:** illustrations move gently. A crane lifts a block, a key turns, a calendar page flips.
- **Loading:**
  - Shimmer skeletons in the shape of the real content.
  - The AI assistant's typing dots.
- **Sidebar:**
  - The active item's glow slides between items.
  - A pinned item slides into Pinned.
