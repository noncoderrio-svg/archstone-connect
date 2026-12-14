# Archstone Connect native app: design system

One package, `app/src/main/java/com/archstone/connect/ui/design/`, holds every visual building block of the
native app. It copies the web CRM's look (`web/src/styles.css`, `web/src/components/ui.tsx`) so a screen ported
from a web page looks like that page, then improves on it for phones (48dp+ targets, actions in thumb reach,
haptics on key actions). **Screens use these components only**: no `RoundedCornerShape(...)`, raw
`Surface(border = ...)`, Material `FilterChip`, `TopAppBar` or `MaterialTheme.typography.*` in screen code.

Reference captures of the web's phone layout (412px wide, light and dark, local sandbox with demo data only) are in
`mobile/native/design-ref/`: `<page>-<light|dark>.png` is the first screen, `<page>-<light|dark>-full.png` the
whole page. The capture script lives outside the repo (Playwright, `http://localhost:5173` proxied to the sandbox
API on port 4100). Pages: login, home, leads, lead-detail, followups, dialer, assistant, notifications, hot-leads,
work-queue, campaign-leads, inbox, inbox-conversation, visits, calendar, bookings, payments, projects,
project-detail, performance, team, duplicates, approvals, partners, redevelopment, files, reports, calls, account.

Gallery screenshots of the system itself: `app/screenshots/design_{foundations,components,charts}_{light,dark}.png`
(`DesignSystemTest`, written by `gradlew recordRoborazziDebug`).

## Foundations

| File | What | Web source |
|---|---|---|
| `ui/theme/Color.kt` | `CrmColors` light + dark: bg, surface, surface2, ink, body, muted, line, brand, brandStrong, brandSoft, brandInk, brand2, accent*, ok*, warn*, danger*, dangerSolid, wa*, violet*, gold*, nav*, bannerFrom/To, `chart` (chart-1..4). Read with `Crm.colors`. | `:root` / `.dark` tokens |
| `ui/theme/Theme.kt` | `ArchstoneTheme(dark)`: maps the tokens onto Material 3 so stock widgets (dialogs, date pickers) match. | |
| `ui/theme/Type.kt` | Fonts: Anek Latin 400/500/600/700 (bundled), Playfair Display (display only); the Material type scale. | `--font-sans`, `--font-display` |
| `Tokens.kt` | `Space` (4dp scale, `page` = 16dp, `touch` = 48dp), `Radius` (8/12/16/20/24), `CrmShape` (chip, field, button, bigButton, card, band, iconChip, sheet), `Motion` (motion-out curve, 120/180/260/700ms), `tone(Tone)` -> `TonePair(bg, fg, dot)`, `mix()` (= CSS color-mix), `crmDark()`, `cardBorder()`, `LocalSnackbar`, `LocalClock`, `nowInstant()`. | `--motion-*`, `--dur-*`, `.tone-*` |
| `Typography.kt` | `CrmText`: display (Playfair), hero, pageTitle, barTitle, cardTitle, rowTitle, body, hint, label, overline, chip, badge, button, statValue, heroValue (tabular), count, caption. | ui.tsx sizes, phone breakpoints |
| `Brand.kt` | `BrandMark`, `brandGradient()` (--brand-grad; light in dark mode with dark text), `bannerGradient()`, `heroInk`, `Skyline(light)` (the web's city skyline: towers, lit windows, crane, sun), `blueprintGrid()`. | `.btn-primary`, `.banner`, `Skyline` |
| `CrmIcons.kt` | Lucide names -> Material outlined icons (`CrmIcons.PhoneCall`, `CrmIcons.Flame` ...), `CrmIcons.lucide("Name")` for server-driven menus. | lucide-react |

Tones (`Domain.Tone`): Brand, Accent (info), Ok, Warn, Danger, Violet, Gold, Teal, Wa (WhatsApp), Slate (neutral).
Text on a soft tone always uses that tone's ink (`fg`), never the strong colour.

## Components

| Component | File | Use it for | Web equivalent |
|---|---|---|---|
| `PageBackground { }` | Surfaces | Root of every tab screen: warm bg with faint brand / gold glows. | `body` background |
| `CrmCard(onClick, padding, tone)` | Surfaces | Any card. Hairline brand-tinted border, 16dp corners, warm top wash, soft shadow. `tone` adds the glowing top line + corner wash. | `.card`, `.card-accent` |
| `SectionCard(title, icon, hint, count, action)` | Surfaces | A card with a header and edge-to-edge rows. | `Card` + `CardHeader` |
| `IconChip(icon, t, size, solid)` | Surfaces | The coloured square holding an icon (rows, headers, stats). | `.icon-chip(-solid)` |
| `PageBand(title, subtitle, icon, meta, actions)` | Surfaces | Header band of main pages: brand wash, blueprint grid, skyline. | `PageHeader band` |
| `HeroBanner(shape, padding)` | Surfaces | Home greeting banner, hero stat. White text (`heroInk`). | `.banner` |
| `AuroraBackground`, `GlassCard` | Surfaces | Sign-in backdrop and its frosted card. | `.aurora`, `.glass` |
| `Hairline(inset)` | Surfaces | Divider between rows. | `border-line` |
| `CrmButton(text, onClick, variant, size, icon, loading, haptic)` | Buttons | Every button. Variants: Primary (brand gradient), Secondary, Soft, Ghost, Danger, WhatsApp. Sizes Sm 40 / Md 48 / Lg 56dp. | `Button` |
| `BigButton` | Buttons | The one main action of a screen (Primary, Lg, full width, haptic). | `btn-primary` |
| `SecondaryButton { }`, `GhostButton(text)` | Buttons | Quieter actions; Ghost for text links like "Not now", "Mark all read". | `secondary`, `ghost` |
| `IconAction(icon, label, onClick, t, badge)` | Buttons | 48dp icon button, optional tone fill and count badge. | `IconButton` |
| `CountBadge(n)` | Buttons | Red count on an icon. | nav count |
| `RowScope.ActionTile(label, icon, t)` | Buttons | Equal coloured tiles: Call / WhatsApp / Note / Follow-up, quick actions. | quick actions |
| `Pill(text, t, icon, dot)` | Chips | Status badges, labels, tags. | `Badge` |
| `StageChip`, `TemperatureChip`, `TagRow` | Chips | Lead stage, temperature, labels + warning tags (Enquired again, Possible duplicate, Several callers). | `TempBadge`, `LeadFlags` |
| `CrmChip(text, selected, onClick, icon, count, onRemove)` | Chips | Filter chips (40dp). | `.chip` / `.chip-on` |
| `ChipRow { }` | Chips | Sideways-scrolling row of chips with page padding. | `.snap-row` |
| `CountPill(n, alert)` | Chips | Small grey count beside titles and tabs. | `.num` pill |
| `CrmTextField(value, onValueChange, label, ...)` | Inputs | Text boxes (label floats inside, 12dp corners, brand focus, 16sp so phones never zoom). | `.field`, `TextField` |
| `PasswordField`, `SearchField` | Inputs | Password with eye; list search with clear. | `PasswordInput` |
| `CrmSwitch`, `SwitchRow`, `CheckRow` | Inputs | On/off (brand gradient track), whole-row toggles. | `Switch` |
| `Segmented(options, value, onChange)` | Inputs | 2-4 choices with a sliding pill (Follow-ups views, theme). | `Segmented` |
| `CrmTopBar(title, subtitle, onBack) { actions }` | Navigation | Top bar of pushed screens; handles the status bar inset. | phone header |
| `CrmBottomBar(items, selected, onSelect)` | Navigation | The tab bar: floating card, active tab as a brand-gradient pill, badges, haptic. | phone tab bar |
| `CrmFab(icon, label, onClick)` | Navigation | Floating AI mic. | floating mic |
| `CrmTabs(tabs, selected, onSelect)` | Navigation | Stage tabs as scrolling pills with counts (active = gradient). | phone stage tabs |
| `CrmUnderlineTabs(...)` | Navigation | Sections inside a page (Activity / Follow-ups / Details). | `Tabs` (tab-ink) |
| `CrmBottomSheet(onDismiss, title, subtitle, icon) { }` | Sheets | Every sheet (note, stage, follow-up, call result). | `Modal` on phones |
| `SheetTitle`, `SheetActions`, `ConfirmDialog` | Sheets | Sheet heading, bottom action pair, yes/no dialogs (danger = red yes). | `useConfirm` |
| `CrmToastHost(state)` | Feedback | Toasts in the shell (dark card, optional action such as Undo). Post through `LocalSnackbar`. | `ToastProvider` |
| `EmptyState(icon, title, line, t) { action }` | Feedback | Empty lists, with a friendly line. | `Empty` |
| `ErrorState(message, onRetry)` | Feedback | A whole list failed to load. | `ErrorNote` + retry |
| `ErrorNote`, `Notice`, `SuccessNote`, `InfoNote` | Feedback | Inline notes in danger / warn / ok / accent. | `ErrorNote`, `Notice` |
| `OfflineBanner` | Feedback | "You're offline" strip. | |
| `Skeleton`, `SkeletonCards`, `SkeletonTiles`, `InlineLoader`, `CenteredLoading` | Feedback | Loading placeholders (prefer skeletons). | `.skeleton`, `Spinner`, `InlineLoader` |
| `SectionHeader(title, count, action)` | Lists | Uppercase muted heading between groups, with "See all". | `SectionHeader` |
| `CardHeader(title, icon, hint, count, action)` | Lists | A card's own header. | `CardHeader` |
| `ListRow(title, subtitle, icon / leading, trailing, chevron, onClick)` | Lists | Any list row (64dp+). Group rows in a `CrmCard` with `Hairline`s. | `tile-row` |
| `MoreLink`, `InfoRow`, `Avatar` | Lists | "See all ->", label/value lines, initials avatar. | `Avatar` |
| `StatTile(label, value, t, icon, hint, delta, alert, spark, loading, onClick)` | Stats | KPI tiles: glowing colour bar on the left, corner glow, big tabular number. `statTone(i)` gives the web's rotating colours. | `Stat` / `.stat` |
| `HeroStat` | Stats | The one number that matters, on the banner colours with the skyline. | `stat-hero` |
| `DeltaPill(Delta)`, `ProgressBar`, `Ring` | Stats | Change vs last period, meters, ring progress. | `Delta`, `Progress`, `Ring` |
| `BarChart`, `ColumnChart`, `LineChart`, `DonutChart`, `Sparkline` | Charts | Compose Canvas charts in chart-1..4 colours with the web's sweep / draw motion; each has a plain-words content description. | `Charts.tsx`, `Sparkline` |
| `PulseDot`, `LiveDot`, `LiveBanner` | Live | Who is on a lead right now (red = calling, amber = viewing). | live dot |
| `DateTimePicker`, `FollowUpTimes` | Pickers | Follow-up time choice (quick chips + date & time). | |

## Rules for screens

1. Start a tab screen with `PageBackground`, a pushed screen with `CrmTopBar`.
2. Text: `CrmText.*` styles with `Crm.colors.ink / body / muted`; numbers in stats use `statValue` (tabular).
3. One primary action per screen (`BigButton` or a Primary `CrmButton`), at the bottom where the thumb is; lead
   detail keeps Call / WhatsApp / Note / Follow-up in a sticky bottom bar.
4. Lists: rows in cards, `Hairline` between rows, skeletons while loading, `EmptyState` when empty,
   `ErrorState` when the load failed, toasts for errors after something is on screen.
5. Touch targets 48dp minimum (chips 40dp inside a padded row). Key actions (call, save, done, confirm) use
   `haptic = true` (BigButton and ActionTile do this already).
6. Colours always come in tone triples: soft background + its ink text + strong dot. Never put the strong colour
   behind body text.
7. Dark mode is automatic: never hard-code a colour except white on the banner (`heroInk`).
8. Icons: use the Lucide name from the web page (`CrmIcons.X`) so the two stay in step.

## Phase-1 screens moved onto the system (behaviour unchanged)

Sign in (aurora + glass card, design fields), permission onboarding / App permissions (cards with icon chips,
status pills), Home (banner hero with skyline, stat tiles, action tiles), Leads (search field, pill stage tabs,
filter chips with counts), Lead card, Lead detail (top bar, underline tabs, sticky action bar, icon-chip timeline),
lead sheets (design bottom sheet, chips, fields), call check dialog + call result sheet, Calling session, Follow-ups
(segmented views, ghost Done / Later), Notifications (top bar, icon chips, hairlines), More (grouped cards, segmented
theme, confirm dialog), AI assistant (top bar, chips, switch, bubbles, fields, buttons), in-app web screen top bar,
shell (tab bar, mic FAB, toasts). The old `ui/common` package is gone; its pieces live in `ui/design`.
