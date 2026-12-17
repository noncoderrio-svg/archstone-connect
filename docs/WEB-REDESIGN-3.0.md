# Archstone Connect Web 3.0: redesign brief (enhanced prompt)

Companion to `mobile/native/REDESIGN-3.0-PROMPT.md`. The web CRM must look and feel like the Android 3.0 app and the
Archstone HRMS: simple, attractive, easy for sales staff, smooth and fast. Done mostly through tokens and shared
components, so every page changes without a page rewrite.

## Goals

1. Same family as the app: dark charcoal ground, coral accent, big rounded tiles, one gradient primary button per view.
2. Easier: fewer words, more icons, one obvious next action per screen (call, follow up, save).
3. Smooth: gentle motion that never blocks the user, and every animation off for people who ask for less motion.
4. Fast: lazy routes, skeletons instead of spinners, no layout shift, one small font file.
5. Accessible: 4.5:1 text contrast, visible focus, screen-reader text for every icon-only tag.

## Tokens (`web/src/styles.css`)

| Token | Dark (default) | Light |
|---|---|---|
| ground `--bg` | #0E1013 | #F3F2EE |
| surface / surface-2 | #171A1F / #1D2027 | #FFFFFF / #F8F7F5 |
| line | #2A2F38 | #E6E3DF |
| ink / muted | #ECEEF1 / #A3A9B4 | #1B1F27 / #6B7079 |
| brand (coral) | #F0643C | #B4561F (accent #D9542E) |
| primary button | gradient #B5561F to #8E5B4C, white text | same |

Radius: cards 20px, tiles 24px, buttons 22px, chips and badges full. Font: Plus Jakarta Sans 200-800, self-hosted in
`web/public/fonts/` (OFL licence beside it), `font-display: swap`, Anek Latin and system fonts as fallback, preloaded.
Other colour themes (teal, indigo and so on) keep working; only the default terracotta theme gets the app gradient.

## Motion rules

- Only `transform` and `opacity` animate. Durations 120-260 ms, easing `--motion-out`.
- Page change: fade and rise (`.page-in`, 220 ms). Lists using `.stagger`: items rise 50 ms apart.
- Cards you can open lift 2 px on hover. Buttons press to scale 0.97. Sidebar active pill slides in.
- Hot flame flickers gently (`.flame-flicker`).
- `@media (prefers-reduced-motion: reduce)` turns all animation and transition off, including hover lifts.

## What changes per area

- **Shell and sidebar:** near-black menu, active page is a coral pill with a glowing bar, icons tint coral.
- **Top bar:** same ground as the page, hairline of coral light under it, large tap targets on phones.
- **Dashboard:** "Next up" and the day's calls first; stats in tiles with icon chips; "On fire" replaces "Hot leads".
- **Leads list:** name, stage, temperature icon and one action; swipe is app-only, web keeps row menu.
- **Lead detail:** header shows flame + heat score; one primary Call button, WhatsApp and note beside it.
- **Dialer:** one big gradient Call button, the lead's heat and last outcome visible, AI tip under it.
- **Forms:** 16px radius fields, coral focus ring, labels always visible, no placeholder-only fields.
- **Tables:** roomy rows, sticky header, hover row tint; on phones rows become cards.
- **Toasts and dialogs:** 24px radius, slide up from the bottom on phones, auto-dismiss, never cover the primary button.

## Icons over words

- **Hot** = flame icon plus the lead's `score` (heat 0-100). No "Hot" text. Screen reader says "Hot lead, heat 92".
- **Warm** = sun icon and the word Warm. **Cold** = snowflake icon and the word Cold.
- Filters and reports may still say Hot, Warm, Cold in words where they pick a value.
- Follow-up due = clock, new = sparkle, visited = map pin (use the same icons as the app).

## Performance

- Every page is a lazy route (`lazyPage`); keep it that way and add no page-level imports to the shell.
- Show a skeleton the same size as the content, so nothing jumps when data arrives.
- Font file is one variable TTF (about 170 KB), preloaded. Images get width and height.
- No new npm packages. Charts and the assistant stay lazy.

## Accessibility

- Text and icons meet 4.5:1 (large text 3:1) in light and dark. White on the primary gradient is at least 4.9:1.
- Colour is never the only signal: temperature, stage and alerts also carry an icon or word.
- Keep visible focus rings, 44 px touch targets on phones, labels on icon-only buttons.

## Not in scope

Server and API changes, the Android app, call sync, new features. Dark is the default theme; light stays one tap away.
