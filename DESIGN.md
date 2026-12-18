# Design System: Kineto

## 1. Visual Theme & Atmosphere

A crisp, calm utility. Kineto is a tool you open for ten seconds: send a file, copy a
link, close it. The look is flat tonal layering on a midnight navy canvas, the way a
native Pixel utility app feels. No floating glass, no glow, no decoration. Hierarchy
comes from type weight, size and tone shifts between surfaces. One accent colour
(sky `#38BDF8` in dark, deep cobalt `#2563EB` on light and primary buttons) marks the
one thing to press or the one thing that is on.

- Density: daily app balanced (5/10)
- Variance: aligned, left-anchored, predictable (3/10)
- Motion: restrained springs, 120–240 ms, short and interruptible (4/10)

## 2. Color Palette & Roles

### Dark (default, midnight navy)
- **Midnight Canvas** (`#0A1128`) — page background
- **Slate Card** (`#101A33`) — card and section surface (flat, no border)
- **Raised Navy** (`#182443`) — inputs, chips, selected-tab track, hover
- **Hairline** (`#1E2B4A`) — 1px dividers inside a card only
- **Ice White** (`#F8FAFC`) — primary text, icons on accent
- **Cool Slate** (`#93A3BF`) — secondary text, metadata, section labels
- **Muted Slate** (`#64748B`) — disabled text, placeholder
- **Sky Accent** (`#38BDF8`) — active state, focus ring, primary action surface
- **Cobalt Ink** (`#0A1128`) — text on sky accent
- **Cobalt Blue** (`#2563EB`) — secondary accent for marks, progress, links
- **Mint** (`#34D399`) — done / success only
- **Coral** (`#F87171`) — failure / destructive only
- **Amber** (`#FBBF24`) — paused / waiting only

### Light (follows the phone when Dark theme is off)
- **Paper Canvas** (`#F5F7FB`) — page
- **Pure Paper** (`#FFFFFF`) — card
- **Mist** (`#E8EDF5`) — raised surface / track
- **Navy Ink** (`#0A1128`) — primary text
- **Slate Ink** (`#52607A`) — secondary text
- **Accent** (`#0284C7` / `#2563EB`) — active and primary action

Rules:
- Maximum one accent per screen region. Accent is for "on", primary button, focus.
- Never use pure black. Never use neon glows or saturated gradients.
- Never put a visible border around every stacked card. Separate by tone or by a
  hairline divider inside one card.

## 3. Typography Rules

- **Display / screen title:** 26–28 sp, weight 700, tracking −0.4 sp. Left aligned.
- **Section title:** 15–17 sp, weight 600, tracking −0.1 sp.
- **Section eyebrow label:** 11 sp, weight 600, tracking +0.8 sp, uppercase, cool slate.
- **Body:** 15 sp / 21 sp line height. Secondary copy 13 sp, cool slate.
- **Mono:** `FontFamily.Monospace` for IPs, ports (`:8080`), URLs, PIN codes, file
  sizes, speeds and counters. Live numbers use tabular figures.
- **Banned:** centered marketing headers, all-caps for whole sentences, mixed fonts
  inside one label, italic display text.

## 4. Component Stylings

- **Cards:** rounded 16 dp, flat slate surface, 18 dp inner padding, no shadow and no
  outline. One card = one job. Rows inside a card are separated by 1px hairline.
- **Primary button:** solid sky accent, dark ink text, 12 dp radius, 46–50 dp tall.
  Press: scale 0.97 over 120 ms.
- **Secondary / ghost button:** transparent or raised navy fill, ice text, no outline.
  Ghost actions in a card header are text buttons in cool slate.
- **Inputs:** raised navy fill, 12 dp radius, no visible outline at rest. Focus: 1.5 dp
  accent ring. Placeholder in muted slate. Label sits above the field.
- **Toggles (Material Switch):** accent track when on, raised navy when off.
- **Status:** a small dot + short text in the state colour. No badge pills around
  every label. A count is plain mono text, not a capsule.
- **Empty state:** left-aligned or centered block with one short line and one primary
  action. No dashed borders.
- **Dialogs / sheets:** slate card at 20 dp top radius, title 20 sp weight 600.

## 5. Layout Principles

- Page gutter 16 dp, card inner padding 18 dp, gap between cards 12 dp.
- Screen header: title left, actions right. Logo mark sits flat on the canvas, never
  inside a gradient tile.
- Tab control: two equal text tabs with an accent underline indicator.
- No 3-equal-card rows. No centered header stacks. Every element owns its zone.
- Touch targets at least 44 dp. Bottom padding clears the Android navigation bar.

## 6. Motion & Interaction

- Tokens: `FAST_MS = 120`, `NORMAL_MS = 220`, `SLOW_MS = 320`, glide
  `cubic-bezier(0.22, 1, 0.36, 1)` (web `--ease`).
- Springs: settle `dampingRatio 0.86, stiffness 520`; pop `0.6, 560`.
- Collapsible panels: height + fade, 220 ms, no bounce.
- Press: scale 0.97, 120 ms. Lists animate placement only.
- Progress bars animate width linearly. No looping decorative motion except the live
  server heartbeat dot and the NFC portal warp.
- Web: transform/opacity only, `@starting-style` or 200 ms transitions, reduced-motion
  media query turns off movement.

## 7. Anti-Patterns (Banned)

- Stacked grey-bordered cards for every item
- Neon/glow shadows, glass blur panels, saturated gradient text
- Generic centered dashboard header, icon next to every label, pill clutter
- Emojis, "Seamless / Elevate / Unleash" copy, fake numbers
- Pure black `#000000`, pure white page backgrounds
- Generic upward-arrow icon for Kineto; always use the paper-plane "K" mark
- Animations over 300 ms on direct UI except sheets/toasts
