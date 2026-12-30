# Kineto Design System

Kineto is a fast local file and media tool. The look is black and white, flat, and
quiet. Colour is used in three places only: the one accent, status, and nothing else.
The same tokens dress the Android app and the PC page.

## 1. Principles

- **Flat layers.** One canvas, flat cards on top, hairlines inside cards. No shadows,
  no glass, no gradients, no outlines around every stacked card.
- **One accent.** Copper marks the one primary action on a screen, focus rings, active
  text and the selected segment.
- **Status is rare.** Done, failed and waiting are the only status colours. Each shows
  a dot and a word, never a filled pill.
- **Type does the work.** Size and weight set hierarchy. Numerals use tabular figures.
- **Calm motion.** Short springs, press squash, no endless decoration. Reduce motion
  is honoured on both apps.

## 2. Colour Tokens

Every colour in the Android theme (`ui/theme/Color.kt`) and the PC sheet
(`assets/app.css`) comes from these tokens.

### Dark (OLED)

| Role | Token | Value |
| --- | --- | --- |
| Canvas | `DarkCanvas` / `--canvas` | `#000000` |
| Card surface | `DarkSurface` / `--surface` | `#0E0E0E` |
| Raised / control | `DarkRaised` / `--raised` | `#161616` |
| Pressed / hover | `DarkPressed` / `--pressed` | `#1F1F1F` |
| Hairline | `DarkHairline` / `--hairline` | `#262626` |
| Ink primary | `DarkInk` / `--ink` | `#FFFFFF` |
| Ink secondary | `DarkInkSecondary` / `--ink-2` | `#A3A3A3` |
| Ink muted | `DarkInkMuted` / `--ink-3` | `#6B6B6B` |

### Light

| Role | Token | Value |
| --- | --- | --- |
| Canvas | `LightCanvas` / `--canvas` | `#FFFFFF` |
| Card surface | `LightSurface` / `--surface` | `#F5F5F5` |
| Raised / control | `LightRaised` / `--raised` | `#EBEBEB` |
| Pressed / hover | `LightPressed` / `--pressed` | `#DEDEDE` |
| Hairline | `LightHairline` / `--hairline` | `#E3E3E3` |
| Ink primary | `LightInk` / `--ink` | `#000000` |
| Ink secondary | `LightInkSecondary` / `--ink-2` | `#5C5C5C` |
| Ink muted | `LightInkMuted` / `--ink-3` | `#9A9A9A` |

### Accent — Copper

| Role | Dark | Light |
| --- | --- | --- |
| Accent | `#E07A5F` | `#B4532F` |
| Ink on accent | `#1A0D08` | `#FFFFFF` |
| Focus ring | `#E07A5F` | `#B4532F` |

Use the accent for primary buttons, toggles in the on state, selected segments, active
row borders, focus rings and progress. Never use it as a page or card background.

### Status

| Status | Dark | Light | Use |
| --- | --- | --- | --- |
| Done | `#4ADE80` | `#15803D` | Saved, sent, connected, server on |
| Failed | `#F87171` | `#B91C1C` | Errors, cancelled by failure |
| Waiting | `#FBBF24` | `#B45309` | Queued, sending, buffering |

Show status as a small dot plus a short label. No filled status pills.

One non-status use of the waiting tone: the one-line HTTP warning above the PIN field
on the PC page. It is flat text on a surface with a hairline border.

## 3. Theme Choice

- Both apps default to **System** (follow `prefers-color-scheme` / phone setting).
- Android: Settings → Theme has System, Light, Dark. Saved in `AppPreferences` under
  `theme_mode` (`system`, `light`, `dark`) and applied at startup, including overlays
  and the NFC tap screen.
- PC page: Settings → Interface & Behavior has System, Light, Dark. Saved in
  `localStorage` as `kineto_theme`; an early head script applies it before first paint.
  With no saved value, the page follows the system setting live.

## 4. Layout & Shape

- Page gutter: 16 dp.
- Card padding: 18 dp. Row padding: 18 dp horizontal, 14 dp vertical.
- Gap between cards and sections: 12 dp.
- Corner radius: cards 20 dp (16–20 dp range), rows and buttons 12–16 dp, toggles and
  status marks full pill.
- One flat card holds its rows. Separate rows with a 0.5 dp hairline (`Hairline()`),
  not a border around each row. Lists on the PC page use flat rows with transparent
  borders; the active row gets an accent hairline.

## 5. Type

| Style | Size | Use |
| --- | --- | --- |
| Screen title | 26–28 sp, bold | One title per screen |
| Section title | 15–17 sp, semibold | Group headings and card headers |
| Body | 15 sp | Rows, descriptions, dialogs |
| Label | 11–15 sp, semibold | Buttons, eyebrow labels |
| Mono | 11–15 sp, tabular | IPs, ports, PIN, sizes, speeds, percentages |

Use `FontFamily.Monospace` (Android) and `.mono` / `.tabular` (PC) for all numbers and
addresses.

## 6. Controls & Touch

- Every tap target is at least 44 dp (Android) or 44 px (PC): icon buttons, row
  actions, small pills and queue remove buttons included.
- Primary action: one accent pill per screen. Secondary action: tonal pill or accent
  text action. Destructive text action: failed red.
- Switches: accent track when on, raised track with hairline when off; thumb uses the
  on-accent ink when on.
- Empty states: one short line and one primary action. No dashed borders.
- Text fields use the canvas colour inside cards with a hairline; focus uses the accent.

## 7. Logo & Icons

- Mark: paper-plane with a negative-space "K" on the 108 unit grid.
- On dark: white mark (`#FFFFFF`). On light: black mark (`#000000`). The PC mark uses
  `--mark-tile` / `--mark-ink` so it flips with the theme.
- Launcher: pure black adaptive background, white foreground, white monochrome mask
  (the launcher tints the mask). Status bar and notification icon: white mask.
- File glyphs: flat raised tile in the card-soft token with the mark in the ink token.
  No gradient tiles.

## 8. Motion

- Press feedback: scale 0.92–0.97 with a short spring.
- Entrances: fade and 6–10 dp rise, 180–320 ms.
- Transfer animations use the same monochrome plus copper tokens; status glow uses the
  done colour.
- `prefers-reduced-motion` and the in-app Reduce motion switch remove transform and
  slide motion on both apps.
