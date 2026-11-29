# Jackpix Design Integration Spec

Maps each element from the 4 HTML mockups to the Kotlin files that need to change. This is the implementation guide.

---

## 1. Color System

**File:** `ui/theme/Color.kt`

Palette "Lime Fizz", dark-only. The accent is the lime of the app icon; the surfaces are neutral grey so the UI never tints the photo being judged. Pink is part of the icon only and never appears in the UI.

| Token | Value |
|-------|-------|
| Primary | `#B8EB4F` (lime) |
| On Primary | `#1E2A10` (13.2:1 on `#141414`; 10.8:1 on primary) |
| Primary Container / On Primary Container | `#3E5A00` / `#D4F58C` |
| Inverse Primary | `#4A6800` |
| Surface / Background / Surface Dim | `#131313` |
| Surface Container Lowest / Low / Container / High / Highest | `#0E0E0E` / `#1B1B1B` / `#1F1F1F` / `#2A2A2A` / `#353535` |
| Surface Bright | `#393939` |
| On Surface / Inverse Surface | `#E4E4E4` |
| On Surface Variant | `#C7C7C7` |
| Outline / Outline Variant | `#909090` / `#464646` |
| Secondary / Tertiary | `#C8C8C8` / `#C7C7C7` (neutral) |
| Error / Error Container | `#FFB4AB` / `#93000A` |
| SuccessGreen / WarningAmber | `#22C55E` / `#F59E0B` (semantic, unchanged) |

Every text pair is at least 4.5:1 (`ThemeColorsTest`). Surfaces are checked to be neutral (R = G = B) by the same test.

**Brand mark in the app:** the logo in the top bar, the side panel and the landing screen is `drawable/ic_brand_mark` (glyph only, tintable) tinted with `primary`. The launcher icon is adaptive with a themed (monochrome) layer; all icon files are generated from `assets/brand` and not hand-edited.

**File:** `ui/theme/Theme.kt`

Update `DarkColorScheme` to use these values. `window.statusBarColor` and `window.navigationBarColor` use `SurfaceContainerLowest` (`#0E0E0E`); the window background before the first frame is `#131313` (`res/values/colors.xml`).

**File:** `ui/theme/Type.kt`

The mockups specify Inter font. Add Inter via Google Fonts in `build.gradle` or use system sans-serif (already close enough). The type scale is already M3-aligned — keep it, but bump `headlineMedium.fontWeight` to `FontWeight.Bold` (mockup uses 700 for headlines).

---

## 2. Landing Screen Redesign

**File:** `ui/phonemode/PhoneModeLanding.kt`

### Current → New

The original mockup replaced the vertical column of `FolderPickerCard` rows with a centered hero + 3-column source grid + filter chips + CTA. The shipped landing keeps a centered hero but lists the sources as compact rows, so that all three fit above the fold on a 360×640 dp phone (lab TOK-11a, 2026-10-19; a 3-column grid wraps "SD Card / USB Reader" at 1.3× font and drops the supporting line).

### Layout structure (top to bottom):

1. **Hero section** (centered, sized from the window height via `BoxWithConstraints`):
   - Brand mark (`ic_brand_mark`, tinted `primary`, decorative): 56 dp below a 700 dp window height, 72 dp from 700 dp; 16 dp top padding
   - "Jackpix" headline (`headlineMedium`, `onSurface`); no tagline (REQ-TOK-UX.01)
   - Photo fan (three tilted sample photos, decorative) only from a 760 dp window height

2. **Source selection** (no section label):
   - **Three list rows** in this order: "Phone photos", "SD card / USB", "Folder or cloud" (`title_source_*`); 8 dp apart
     - Each row: full width, `heightIn(min = 64.dp)`, 16/12 dp padding, `surfaceContainer` fill, `outlineVariant` border, `RoundedCornerShape(12.dp)`
     - Leading 24 dp icon in a 40 dp circle (`secondary` at 12 % alpha), title only (`titleSmall`, no description line, REQ-TOK-UX.04), trailing arrow
     - Active state: border → `primaryContainer`, fill → `primaryContainer.copy(alpha=0.1f)`, icon → `primary`
     - One click target (`Role.Button`); the icon is decorative, the row's text names it
   - Must fit without scrolling at 360×640 dp at 1.0× and 1.3× font (`PhoneModeLandingLayoutTest`)
   - **Pro mode row** directly under the three source rows (`ProModeRow`, tags `landing_pro_mode_toggle` / `landing_pro_mode_help`): `Tune` icon · "Pro mode" (DE "Profi-Modus", `titleSmall`) · `Switch`, then a separate 48 dp `HelpOutline` button (spoken and long-press tooltip "What Pro mode does" / "Was der Profi-Modus macht"). Icon, label and Switch are one `toggleable(role = Role.Switch)` target of at least 56 dp (the Switch has `onCheckedChange = null`); the label wraps at font scale 2.0. Off: `surfaceContainerLow` fill, `outlineVariant` border. On: `primary` 8 % fill, 1 dp `primary` 40 % border, icon tinted `primary`; no badge, no red. The row sits below the sources so they stay above the fold; it adds no subtitle (REQ-TOK-UX.04). The help button opens the help dialog (section 8)
   - While the column can scroll further (recents, Resume), a 24 dp bottom fade into `background` sits above the navigation bar (`landing_scroll_fade`, decorative)

3. **Format filter**:
   - Section label: "FORMAT FILTER"
   - **Pill chips** (`RoundedCornerShape(50)`) instead of `FilterChip`:
     - Active: `primaryContainer` fill, `onPrimaryContainer` text
     - Inactive: `surfaceContainer` fill, `onSurfaceVariant` text, `outlineVariant` border
   - Options: "Both" (default), "RAW", "JPG"

4. **CTA button**:
   - Full-width, 56dp height, `primaryContainer` fill, `onPrimaryContainer` text
   - `RoundedCornerShape(12.dp)`
   - Text: "Resume" (the folder name is shown above the button as a value) or "Start"; no icon
   - Shadow: `shadow(8.dp, primaryContainer.copy(alpha=0.1f))`

5. *(removed)* The old "Connect a source to begin your high-velocity curation." subtitle is marketing copy and is not shown.

### Decorative background

Add to the `Box` parent:
```kotlin
// Two large blurred circles behind content
Box(Modifier.fillMaxSize()) {
    Box(
        Modifier
            .offset(x = (-150).dp, y = 200.dp)
            .size(300.dp)
            .background(
                primary.copy(alpha = 0.1f),
                CircleShape
            )
            .blur(60.dp)
    )
    // Second circle bottom-right with tertiary tint
}
```

### Viewer bottom bar (icon-only)

**File:** `ui/components/BottomNavBar.kt` (holds `ViewerBottomBar`; the unused three-tab `BottomNavBar` was removed).

The viewer bottom bar (`ViewerBottomBar`) shows 4 persistent, **icon-only** controls (REQ-TOK-UX.02):

```
[FolderOpen]  [SelectionStack]       [Share]       [Undo]
 Change folder     Selection          Share photo     Undo delete
```

(The names under the icons are the spoken `contentDescription` and the long-press tooltip; they are not drawn.)

- The feed snackbar (`FeedSnackbarHost`) sits 8 dp above the bar's measured height, navigation-bar inset included, so it never covers the 48 dp targets with 3-button navigation; without the bar (landing, landscape) it sits 16 dp above the navigation bar.
- Each control: a 24 dp icon in a 72 × 48 dp target, `contentDescription` from a `cd_` string, and a long-press tooltip (`NameTooltip`, Material3 `TooltipBox` + `PlainTooltip`) with the same name. The tooltip only listens for the long press, so taps are unaffected. Removing the micro-label did not shrink the target. Share (`viewer_share_button`) calls the same path as the long-press menu (`buildCurrentShareIntent`). Four 72 dp buttons need 288 dp, so the bar padding is 8 dp (it fits a 320 dp phone), and the controls guide staggers the four bottom callouts onto two rows when their labels do not fit side by side (`ControlsGuideSolver.planBottom`).
- Container: `surfaceContainerLowest.copy(alpha=0.8f)`, `RoundedCornerShape(topStart=12.dp, topEnd=12.dp)`
- Active item: `primaryContainer` background, `onPrimaryContainer` icon (filled variant)
- Inactive items: `secondary` tint; Revert uses `Undo` (a curved back arrow, `Icons.AutoMirrored.Filled.Undo`; [USER 2026-10-24]: the earlier `RestoreFromTrash` bin read as a second delete in the 2026-10-24 usability panel) so it is visually distinct from the top-bar `Sync` Reload icon and from any delete
- Padding: 8 dp horizontal, 6 dp vertical, plus the navigation-bar inset

### Top app bar

The top app bar shows the Jackpix brand mark (`ic_brand_mark`, tinted `primary`) on the left, and four 48 dp **icon-only** action buttons on the right (`PhoneModeTopBar`): `Sync` (Reload folder), `HelpOutline` (Controls guide), `Info` (EXIF metadata toggle), and `Settings`; an SD/USB source adds `SdCard` (Done with this card) before them. In Casual on a phone or cloud folder, once it has been read completely, `Shuffle` ("Surprise me", an icon-only toggle: outlined off, filled-tonal on, spoken with its state "On"/"Off") sits between Reload and Help, and below Reload in the landscape right panel ([USER 2026-11-12] decision #14). Every button has a spoken name, a long-press tooltip with the same text and a 48 dp target. The status and navigation bars always draw light icons over the dark UI (also after a rotation; system light mode must not flip them). In landscape orientation, the left and right side panels render the same actions as icon-only `SidePanelButton` items (64 × 48 dp, 8 dp apart so Sources, Selection, Share, Revert and Help fit a 360 dp tall phone, `landscape_share_button` for Share) and `TopBarIconButton`s; the micro-labels are withdrawn. In landscape the top bar and the Selection-viewer bar inset horizontally by the safe-drawing insets (3-button navigation bar on the right at rotation 90, on the left at 270; display cutouts), with one shared modifier (`horizontalSafeDrawingPadding`, applied after `statusBarsPadding()` and before the bar's own padding, so portrait does not move); the landing column and the read-only Selection viewer's badges use the same inset. The Selection viewer's Back, Copy and Share buttons are 48 × 48 dp (`selection_back_button`, `selection_copy_favourites_button`, `selection_share_all_button`).

**Add to:** `PhoneModeScreen.kt` — fixed `Row` at `Alignment.TopStart` with statusBarsPadding.

---

## 3. Settings Bottom Sheet Redesign

**File:** `ui/settings/SettingsScreen.kt` + `ui/settings/SettingsItem.kt`

### Structure (from mockup)

The bottom sheet has a drag handle, header row with "Settings" headline + close button, then 3 sections.

**Sheet container** (in `PhoneModeScreen.kt`):
- `surfaceContainerLow` background
- Top corners: `RoundedCornerShape(32.dp)` (currently uses default)
- Drag handle: M3 `BottomSheetDefaults.DragHandle`, a 32 × 4 dp pill in a 48 × 48 dp target (`minimumInteractiveComponentSize`), 22 dp above and below, `onSurfaceVariant` at 50 %; it carries M3's localised "drag handle" name and dismisses the sheet, so it is a control. The settings column has no top padding (16 dp at the bottom) because the handle target already spaces it

**Section headers** (update `SettingsSection`):
- Current: just label text in `Indigo500`
- New: `Row` with Material Symbol icon + label, both in `primary` color
- Icon/label pairs: `database` + "STORAGE", `browse_gallery` + "BROWSING", `info` + "ABOUT"
- Text: `labelLarge`, uppercase, wide tracking

**Section cards** (update `SettingsSection` card):
- Current: `Zinc800` fill, `RoundedCornerShape(16.dp)`
- New: `surfaceContainerHigh` fill, `RoundedCornerShape(12.dp)`, `outlineVariant.copy(alpha=0.3f)` border
- Dividers between items: `outlineVariant.copy(alpha=0.2f)` instead of `Zinc700.copy(alpha=0.5f)`

**Toggle items** (update `SettingsToggleItem`):
- Remove leading icon (mockup shows no icons on individual toggle rows)
- Title: `labelLarge`, `onSurface`
- Description: `labelMedium`, `onSurfaceVariant`
- The M3 `Switch` already maps well — update colors to use new palette

**Click items** (update `SettingsClickItem`):
- Source folder row: show folder icon on right in `primary` tint (not left)
- "Change" trailing button with `primaryContainer` color + chevron

**Subfolder input**:
- `surfaceDim` background on input field
- `outlineVariant` border
- Focus ring: `primary`

**About section**:
- Version row: label/value in same row
- Source code: `primaryContainer` colored link with `open_in_new` icon

**Footer**:
- "Jackpix" + "Professional Curation Engine" centered, 30% opacity

### Pro mode in Settings

The same `ProModeRow` is the first thing in the sheet, in its own card above Storage (tags `settings_pro_mode_toggle` / `settings_pro_mode_help`). Rows are tagged `settings_row_<id>`; each card draws a divider only between visible rows.

| Rows | Casual | Pro |
|---|---|---|
| Pro mode · Source folder · Reload folder · Reset seen photos · Reset all seen · Clear cache · Confirm delete · Milestones · Reset tips · About | shown | shown |
| Selection folder (name) · RAW / JPEG subfolders · Selection location · Source type · Feed order · Camera info · Show (One card / Both files / RAW only / JPEG only) · Swipe both files · Swipe right · Swipe left · Left swipe folder · the whole Recent folders section | hidden (stored values are kept, not acted on) | shown |

The Source type chip for the phone is "Phone + cloud" (DE "Handy + Cloud"): cloud folders follow the phone's settings. A change made in Settings (Pro mode on/off) reports its snackbar from a `SnackbarHost` inside the sheet, because the sheet is its own window and would cover the screen's host. The host belongs to the sheet: closing the sheet drops its message, which never reappears when Settings is opened again (`SettingsSheetMessageTest`). In Casual the viewer has no (i) button, the logo is a plain logo (spoken "Jackpix") and the controls guide has no "Camera info" and no "Info" callout.

### Settings moved from Landing to Settings

The file type filter (RAW/JPG/Both) now appears ONLY on the landing screen as format filter chips. **Remove** the radio button version from `SettingsScreen.kt`. Also remove the "Double-Tap Action" radio buttons from Settings — keep them, but move to the Browsing section as a simpler toggle or keep as-is since the mockup doesn't show them.

---

## 4. Viewer Redesign

**File:** `ui/phonemode/PhoneModeViewer.kt`

### Swipe-to-delete feedback (major visual change)

**Current:** Small growing red circle at `Alignment.CenterEnd` with delete icon, 48-64dp.

**New (from mockup):** Large dramatic trash indicator:
- Positioned at `Alignment.CenterEnd`, right padding 16dp
- Outer glow: 96dp circle, `errorContainer.copy(alpha=0.4f)`, scale 1.25x, pulsing animation, blur
- Inner circle: 80dp, `errorContainer` fill, `onErrorContainer` icon tint
- Icon: `delete` (filled variant), 36dp
- Scale: 1.5x (grows during swipe)
- "DISCARD" label below: `labelLarge`, `error` color, uppercase, wide tracking
- `boxShadow` equivalent: `Modifier.shadow(20.dp, CircleShape, ambientColor = ErrorRed.copy(0.3f))`

**Pulsing animation:**
```kotlin
val pulseAnim = rememberInfiniteTransition()
val pulseScale by pulseAnim.animateFloat(
    initialValue = 1f,
    targetValue = 1.1f,
    animationSpec = infiniteRepeatable(
        animation = tween(2000),
        repeatMode = RepeatMode.Reverse,
    ),
)
```

### Card rotation during swipe

**Current:** Image translates horizontally only.

**New:** Image rotates as it translates:
```kotlin
.graphicsLayer {
    translationX = horizontalDragOffset
    val progress = (abs(horizontalDragOffset) / abs(deleteThreshold)).coerceIn(0f, 1f)
    rotationZ = -2f * progress  // slight counter-clockwise tilt
    alpha = 1f - progress * 0.3f
}
```

### Swipe direction chevrons

Add subtle left-pointing chevrons on the left edge during swipe:
- Two stacked `chevron_left` icons, 30% opacity
- Only visible when `horizontalDragOffset < -40f`

### Gesture hint pill (bottom center)

**New element** — shown briefly on first few images:
- Position: `Alignment.BottomCenter`, above bottom nav, centered
- Container: `surfaceContainerHigh.copy(alpha=0.8f)`, backdrop blur, `outlineVariant.copy(0.3f)` border, `RoundedCornerShape(50)`
- Text: "Swipe left to discard photo" (`labelMedium`, `onSurfaceVariant`)
- Auto-dismiss after 3 seconds or first swipe

### Collection flash (double-tap)

**Current:** 80dp green circle with checkmark.

**New (from mockup):** Larger with glow effect, in the theme's lime (`primary`; `SuccessGreen` was dropped from the swipe cues in the 2026-11-03 review, it is outside the lime/neutral palette):
- Outer glow: `primary.copy(alpha=0.15f)` circle, border `primary.copy(0.3f)`
- Icon: the configured verb's glyph, 72dp, `primary` tint
- Drop shadow: `primary`, 20dp

### Mid-swipe indicators (`SwipeCues.kt`)
- Swipe right: glyph `onPrimary` on a `primary` disc (≥ 4.5:1); swipe left: `onErrorContainer` on `errorContainer` for a delete, `onPrimaryContainer` on `primaryContainer` for copy/move.
- The label (`COPY`, `DELETE`, …) is `primary` / `error` text on an 8 dp-rounded `surfaceContainerLowest` 80 % pill, so it reads ≥ 4.5:1 over a white photo as well as a black one (`SwipeCueColorsTest`).
- Pop-in animation: scale 0.5→1.0 with bounce easing

### EXIF metadata overlay (bottom-left)

**Current:** Simple `Surface` with black alpha, text-only layout.

**New (from mockup):** Glassmorphic card:
- Background: `surfaceContainerLowest.copy(alpha=0.5f)`, backdrop blur (`BlurEffect` if API 31+)
- Border: `outlineVariant.copy(alpha=0.3f)`, `RoundedCornerShape(12.dp)`
- Padding: 16dp
- Layout:
  - Capture date first (EXIF `DateTimeOriginal`, the camera's wall clock in the user's locale: "Aug 15, 2026, 10:36 AM", DE "15.08.2026, 10:36"; `labelLarge`, `onSurface`), omitted when the file has none
  - Filename: `labelLarge`, `onSurface`, as on disk, 70% opacity, wide tracking
  - Camera row: `camera` icon (16dp, `primary`) + EXIF string (`bodyMedium`, `onSurfaceVariant`)
  - Lens row: `lens` icon (16dp, `tertiary`) + lens name (`labelMedium`, `onTertiaryContainer.copy(0.8f)`); up to two lines, so at font scale 2.0 the whole name shows (`ExifCardLensWrapTest`). The file name wraps too and is never shortened (`ExifCardFileNameAndDateTest`, usability panel 2026-10-24); the landscape panel's narrow column keeps it on one line with a middle ellipsis
- Tappable: `active:scale-95` → add `clickable` with `Modifier.animateContentSize()` or toggle visibility

### Page counter (bottom-right)

**Current:** `Surface` with black alpha, "24/150" format.

**New:** Pill badge:
- Background: `surfaceContainerHigh.copy(alpha=0.8f)`, backdrop blur
- Border: `outline.copy(alpha=0.2f)`
- `RoundedCornerShape(50)`
- Text: `labelMedium`, `primary`, `FontWeight.Bold`
- Format: "24 / 150" (spaces around slash)
- Shares one bottom row with the EXIF card (card at the start, `weight(1f, fill = false)`; counter at the end), so the two never overlap at large font scales
- Fades out with the EXIF card while a first-run hint card or the controls guide is shown
- One composable (`PageCounterPill`) for portrait and the landscape right panel, tagged `viewer.counter` on the Surface with the Text as its direct child; in landscape the viewer draws none (`showPageCounter = false`), so the panel's pill is the only one on screen. Both show "24 / 150+" while the folder is still being enumerated

### Gradient vignettes

**New** — add to image overlay for readability:
```kotlin
// Bottom gradient
Box(
    Modifier
        .align(Alignment.BottomCenter)
        .fillMaxWidth()
        .fillMaxHeight(0.33f)
        .background(
            Brush.verticalGradient(
                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))
            )
        )
)
// Top gradient (subtler)
Box(
    Modifier
        .align(Alignment.TopCenter)
        .fillMaxWidth()
        .fillMaxHeight(0.25f)
        .background(
            Brush.verticalGradient(
                colors = listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent)
            )
        )
)
```

### HUD toggle on tap

**New:** Single tap toggles visibility of all overlays (metadata, counter, nav bars):
```kotlin
var hudVisible by remember { mutableStateOf(true) }
// In detectTapGestures:
onTap = { hudVisible = !hudVisible }
```
Use `AnimatedVisibility` with fade for all overlay elements.

### Trash peek animation (idle state)

**New** — subtle hints at both edges when not swiping, each on the side the photo moves toward:
- Swipe left's glyph (delete, or the swipe-left folder) with an arrow pointing left at `Alignment.CenterStart`; swipe right's glyph with an arrow pointing right at `Alignment.CenterEnd` (usability panel 2026-10-24: the bin at the right edge sent people the wrong way). Each on a `surfaceContainerLowest` 80 % pill, at 85 % opacity (40 % on a 40 % disc was too faint, review 2026-11-03)
- Each drifts toward its own edge (translateX oscillating over 16 dp); with animations removed (animator duration scale 0) they stand still
- Only shows on first few images or when idle for >2 seconds

---

## 5. Gesture Tutorial Overlay Redesign

**File:** `ui/phonemode/GestureTutorialOverlay.kt`

### Overlay background

**Current:** `Color.Black.copy(alpha = 0.88f)`
**New:** `Color(0xFF09090B).copy(alpha = 0.88f)` + backdrop blur (close enough, keep as-is)

### Header

**Current:** "How it works" (`headlineSmall`)
**New:** no header at all. The callouts name the controls and the gestures explain themselves; a title only adds text (REQ-TOK-UX.04). "Master the curation flow…" style subtitles are marketing copy and are not shown.

### Gesture cards

**Current:** `GestureRow` — simple Row with 56dp circle + text.

**New:** Glassmorphic cards:
- Container: gradient background (`surfaceContainerHigh.copy(0.5f)` → `surfaceContainerLow.copy(0.8f)` at 135°)
- Border: `outlineVariant.copy(alpha=0.3f)`, `RoundedCornerShape(12.dp)`
- Padding: 24dp
- Active: `Modifier.clickable` with scale-95 animation
- Icon circle: 64dp, `primary.copy(alpha=0.1f)` fill, `primary.copy(0.2f)` border
- Icon: 32dp Material Symbol, `primary` tint (or `error` tint for swipe-left)
- Title: `titleLarge` (22sp, semibold), white
- Description: `bodyMedium`, `onSurfaceVariant`
- Staggered bounce animation delays: 0s, 0.5s, 1.0s per card

### Two steps

The first-run tutorial is step 1: it animates the swipes and labels only Help among the bar
controls. Help opens the full controls guide with every bar callout (usability panel 2026-10-24:
fifteen callouts at once, and nobody kept the swipes). System Back closes either one.

### "Got it" button

**Current:** `Button` with `Indigo500`, `RoundedCornerShape(14.dp)`, 52dp height.

**New:**
- Fixed at bottom with gradient fade-out above (`Color(0xFF09090B)` → transparent)
- `primaryContainer` fill, `onPrimaryContainer` check icon (no text; spoken name "Got it")
- `RoundedCornerShape(12.dp)`, full width, 48 dp high

---

## 6. New Components Needed

### `ui/components/BottomNavBar.kt`

Holds `ViewerBottomBar` (see the viewer bottom bar section above) and `NameTooltip.kt` next to it, the long-press tooltip every icon-only control uses. The three-tab `BottomNavBar` of the first mockup was never wired in and has been removed.

### `ui/components/TopAppBar.kt` (new file or inline)

Shared transparent top bar: "Jackpix" branding left, settings icon right. Can be a simple `Row` composable.

### Navigation architecture change

The mockup implies 3 screens/tabs: Sources (folder_open), Viewer/Cards (style), History (history). The current app has no navigation graph — it's just landing vs viewer in `PhoneModeScreen.kt`.

For now, keep the 2-state approach but add the bottom nav bar visually. The `history` tab can be a placeholder or disabled. The active tab switches automatically: `folder_open` when on landing, `style` when viewing.

---

## 7. Implementation Priority

1. **Color.kt + Theme.kt** — foundation for everything else
2. **BottomNavBar** + **TopAppBar** — shared chrome
3. **PhoneModeLanding.kt** — new source grid + filter chips
4. **PhoneModeViewer.kt** — swipe feedback, metadata card, vignettes
5. **GestureTutorialOverlay.kt** — glassmorphic cards
6. **SettingsScreen.kt + SettingsItem.kt** — section headers, toggle styling
7. Polish: HUD toggle, trash peek animation, gesture hint pill

---

## 8. Copy & messaging

Jackpix is a gesture app: people look at photos, not at text. Every dialog, hint card, snackbar,
bar, chip, settings row and callout follows these rules. They are binding for new UI as well
(REQ-TOK-UX.01–.05). The budgets (words and characters per element, EN and DE) and the review
checklist are in [`docs/shared/UI_TEXT.md`](../../shared/UI_TEXT.md); `scripts/check_ui_text_budget.py`
fails the build on any finding. This section applies them to Jackpix.

### Rules

1. **Icon first.** A control is an icon with no visible text. Bars (bottom bar, top bar, landscape
   side panels) are icon-only: a spoken `contentDescription` (`cd_` string), a long-press tooltip
   with the same name (`NameTooltip`) and a touch target of at least 48 dp. The only visible words
   next to an icon are these exceptions: the three landing source cards (icon above "Phone photos" /
   "SD card / USB" / "Folder or cloud": a first-run choice the icons alone cannot tell apart) and
   the controls guide's callouts, whose job is to name the icons once.
2. **Don't ask when there is nothing to decide.** If one choice is clearly right, take it. For
   example, reopening a folder with no new photos resumes at the saved photo without a dialog.
3. **The title carries the message.** A dialog title states the fact or the question in ≤ 5 words;
   a hint headline states one rule in ≤ 6. Use a number instead of a sentence: "3 new photos".
4. **Body text only for data loss, storage access, first run or an error that needs a decision**,
   then one line ("1 to Trash · 1 permanent"). Settings rows have a title and at most a value
   (folder name) or a data-loss warning; no subtitle explains a row. Landing cards, guide callouts
   and chips have no description line.
5. **Buttons name the outcome** in ≤ 2 words ("Show new", "Stay", "Swipe both", "Don't change"),
   never "Yes"/"OK"; no subline except under the single non-obvious option ("One card": "Swipes act
   on both files").
6. **Point at Settings with an action, not a sentence.** Hint cards for configurable behaviour carry
   a "Settings" action. The direct-delete dialog has no such sentence: a "Don't ask" checkbox row
   (≥ 48 dp, applied with Delete, the same setting as Settings > Confirm delete) replaces it (REQ-TOK-GESTURE.03).
7. **Say only what the user cannot see, once.** No snackbar or hint confirms what the user just
   watched. Swipes, page changes and Undo get no hint: the controls guide shows them once and the
   result is on screen; the copy/move snackbar reports where a file went ("Copied to Selection").
   Hints remain only for effects that are not visible (a tap hid the overlays; how to leave zoom).
8. **Snackbars use ≤ 4 words**; errors ≤ 8 words and never a raw exception message. Milestones
   carry no "!".
9. **One neutral exit.** Multi-choice dialogs have exactly one neutral button ("Don't change",
   "Stay"); back and tap-outside do the same.
10. **Be truthful and consistent.** Never say "trash" for a delete that does not go to a trash. Keep
    the configured verb (copy/move) and the folder name; never write "Keep". One word per action:
    "Undo delete" (not Revert/Restore), "One card" (button, Settings option) / "One card per shot" (snackbar).
11. **No marketing copy**: no tagline, no "engine"/"curation" language.
12. **Resources, EN and DE.** Every string is in `res/values/strings.xml` with an element prefix
    (`action_`, `chip_`, `label_`, `title_`, `dialog_title_`, `dialog_body_`, `snackbar_`, `error_`,
    `empty_`, `hint_title_`, `hint_body_`, `setting_title_`, `setting_summary_`, `guide_`, `cd_`) and
    in `values-de/strings.xml`; counts are `<plurals>`. Domain wording classes return `UiText`
    (resource id + arguments), resolved in Compose (`UiText.asString()`); ViewModels hold no `Context`.
    Sentence case in English; German follows German capitalisation. Layouts must fit EN and DE at
    font scale 2.0 (`TextLoadScreenshotTest`).

### Exceptions: a word next to a control

| Where | Text | Why |
|---|---|---|
| Landing source cards | "Phone photos" (DE "Handyfotos"), "SD card / USB", "Folder or cloud"; "Camera" / "Kamera" means only a camera on USB (recent badge, Settings chip) | Cards, not bar controls; three sources with one icon each need a name once, on the landing page only. |
| Swipe indicators and guide swipe callouts | COPY / MOVE / DELETE (+ the folder name as a value) | The only thing telling a gesture-first user what a swipe does (REQ-TOK-GESTURE.01/.07). |
| Controls-guide callouts | one or two words per control | The guide exists to name the controls; ≤ 2 words, no description. |
| Hint-card action | "Settings", "Show all" | A pointer to Settings is an action, not a sentence. |
| Pro mode row (landing, Settings) | "Pro mode" (DE "Profi-Modus") beside a `Tune` icon and a Switch | A mode switch whose icon alone cannot say what it switches; the one label of the row, no subtitle. |
| Pro mode help dialog | title "Pro mode adds", four icon items "Camera info" · "Swipes & folders" · "RAW + JPEG" · "Card Selection" (`SdCard`; DE "Kartenauswahl"; spoken "In Pro, card keepers stay on the card"), one button "Got it" (DE "Profi-Modus bietet" · "Kamera-Info" · "Wischen & Ordner" · "RAW + JPEG" · "Verstanden") | What a mode adds cannot be shown by a gesture; three icon-led words and no sentence. Centred, `widthIn(max = 460.dp)`, scrolls at large fonts; back and tap-outside dismiss. |
| Delete dialog choice | "Don't ask" (DE "Nicht fragen") beside a checkbox | The only way to turn the prompt off from where it appears; a checkbox is meaningless without its words. |
| Values: folder paths, file names, capture date | a destination path in a Settings summary ("In source folder · Phone › DCIM › Camera"), the file name and date in the info panel | A value is data, not wording: it is exempt from the word budget. The info panel's file name wraps wherever it must and is never shortened; a Settings path keeps one line with a middle ellipsis (volume and last folder stay) and the folder dialog shows it whole (REQ-TOK-FEATURE.07, .23). |

### Reference wording (EN · DE)

| Surface | Title | Body | Actions |
|---|---|---|---|
| Bottom bar | *icons only*; Selection is a stack of photos with a star (`SelectionStackIcon`) | — | spoken/tooltip: "Change folder" · the Selection place ("Favourites" when swipe right marks a favourite, else the Selection folder's name, e.g. "Selection") · "Share photo" · "Undo last delete" (DE "Ordner wechseln" · "Favoriten" / folder name · "Foto teilen" · "Letztes Löschen rückgängig machen") |
| Top bar | *icons only* | — | spoken/tooltip: "Done with this card" · "Reload folder" · "Surprise me" + "On"/"Off" (Casual, phone and cloud; DE "Überrasch mich" + "An"/"Aus") · "Show/Hide controls guide" · "Show or hide camera info" (Pro only) · "Settings"; the logo is "Jackpix, shows or hides camera info" in Pro and a plain "Jackpix" in Casual |
| Controls guide | first run (step 1): the swipes and the "Help" callout only; Help opens the full guide. Callouts ("Camera info" and "Info" only in Pro mode, where those controls exist; "Surprise me" only where that control is): "Camera info" · "Card done" · "Reload" · "Surprise me" · "Help" · "Info" · "Settings" · "Change folder" · the Selection place (the bar button's name: "Favourites" or the folder name) · "Share" · "Undo delete" · "Next" · "Previous" · "Hide overlays" · "Zoom" (DE "Kamera-Info" · "Karte fertig" · "Neu laden" · "Überrasch mich" · "Hilfe" · "Info" · "Einstellungen" · "Ordner" · "Auswahl" · "Teilen" · "Rückgängig" · "Weiter" · "Zurück" · "Anzeigen aus" · "Zoom") | swipe captions: Copy / Move / Delete with the configured folder name beneath (★ Favourites when the source kind favourites) | dismiss: ✓ icon ("Got it" spoken) |
| Selection viewer (`SelectionViewerTabs`) | two tabs when both lists have photos: `Star` "Favourites 3" · `Folder` "Selection 12" (DE "Favoriten 3"; the second is the configured folder name); with one list a single non-clickable title in the same form | — | opens on the list the swipe-right verb fills (★ → Favourites, Copy/Move → Selection); icon actions: Copy favourites · Share all |
| New photos on reopen (`FolderResumeDialog`) | "1 new photo" / "N new photos" (DE "N neue Fotos") | — | **Show new** · Stay (DE **Neue zeigen** · Bleiben) |
| No new photos | *no dialog* | — | explicit Reload goes to the latest photo either way, with no snackbar |
| RAW + JPEG pairs (`RawJpegSuggestionDialog`) | "RAW + JPEG pairs" | — | **One card** (subline "Swipes act on both files") · Swipe both · *Show only*: RAW · JPEG · Don't change (DE **Eine Karte** · Beide wischen · Nur zeigen: RAW · JPEG · Nicht ändern) |
| Direct delete (`DirectDeleteDialog`), per source ([USER 2026-11-12] decision #13) | phone photo MediaStore indexes: `Delete` glyph, "Move to Trash?" (DE "In den Papierkorb?"); no bin (SD card, USB, cloud, unindexed file): `DeleteForever` glyph in the error colour, "Delete permanently?" (DE "Endgültig löschen?"); a phone photo whose companion has no bin: `DeleteForever`, "Delete all N files?" | mixed only: "N to Trash · M permanent" (DE "N Papierkorb · M endgültig"); always the checkbox row "Don't ask" (DE "Nicht fragen"), applied with the confirm button. A dialog without a bin never names one | Cancel · **Trash** (DE **Papierkorb**) / **Delete** (DE **Löschen**); neither has default focus |
| System bin consent (Android 11+, phone photos) | the system's own dialog, once per finalisation (leaving the folder, opening the Selection viewer, closing the app — then shown at the next start) | — | declined: snackbar "N not deleted" (DE "N nicht gelöscht"), action **Retry** (DE **Erneut**), long; the photos stay and return to the feed. Never "Keep" |
| Pro mode (landing, Settings) | row label "Pro mode" (DE "Profi-Modus"); help dialog title "Pro mode adds" (DE "Profi-Modus bietet") | items: Camera info · Swipes & folders · RAW + JPEG | **Got it** (DE **Verstanden**) |
| Source type chip (Settings, Pro) | "Phone + cloud" (DE "Handy + Cloud") · "SD card" · "Camera" | — | — |
| Hint: filter mismatch | "RAW only" / "JPEG only" | "Most photos here are JPEG." | Show all ✕ |
| Hints: tap, zoom | "Tap again to show overlays" · "Double-tap to reset" (DE "Doppeltippen setzt zurück") | — | ✕ |
| Hint: first "surprise me" | "Unseen photos first" (DE "Ungesehenes zuerst"); with every photo seen, the snackbar "All seen" (DE "Alles gesehen") | — | ✕ |
| *No hint* | swipes (the guide shows them once), first page change, first revert: the user just watched the result | — | — |
| SD / USB card done (`showCardDoneSheet`, `CardDoneDialog`) | "Card done" | first line, a value: `PhoneAndroid` glyph + "N copied" (DE "N kopiert"; spoken "N copied off the card") — the photos safe on another volume; "0 copied" with a `Warning` glyph in the error colour | **Keep all** · Delete rejects · Delete all (N) · Cancel |
| Clear whole card confirm | "Delete all N photos?" | "Photos never copied are lost." (DE "Nie kopierte Fotos gehen verloren.") | Cancel · **Delete all** |
| Delete all running (`CardClearProgressSheet`, [USER 2026-11-16] D2) | "Deleting…" (DE "Löschen…") | a determinate bar in the error colour and "N / M"; neither a swipe nor a tap beside the sheet closes it, and the feed under it takes no input. TalkBack: the bar's range, and "Deleting, N of M" (DE "Löschen, N von M") as a polite live region after 10 more files or 2 s, never twice within a second | Cancel (DE Abbrechen; Back does the same) stops between two files; until the file in hand returns it reads "Cancelling…" (DE "Abbrechen…"), disabled. End: "N deleted" (DE "N gelöscht"); after a cancel "N deleted · M left" (DE "N gelöscht · M übrig"), the card is not cleared and Delete all offers the rest; failures "Deleted N of M" |
| Reset all seen confirm (`ResetAllSeenDialog`) | "Reset all seen?" (DE "Alle Gesehenen zurücksetzen?") | — | Cancel (initial focus) · **Reset** (DE Abbrechen · **Zurücksetzen**); "Reset seen photos" for the open folder asks nothing |
| Favourite badge (viewer, under the top bar) | `Star` filled + "Favourite" when the system favourite flag is set too; `StarBorder` outlined + "Favourite" while it is only in Jackpix (not sent yet, camera/USB or cloud source, Android ≤ 10). The star scales with the label's font size. Spoken state: "Also a system favourite" / "Only in Jackpix" (DE "Auch System-Favorit" / "Nur in Jackpix"). In the feed a tap opens the Favourites list (click label "Open Favourites", DE "Favoriten öffnen"; 48 dp target around the unchanged pill) | — | — |
| Long-press menu | — | — | Share · Open with · **Favourite** / **Remove favourite** (`Star` / `StarBorder`; DE "Favorit" / "Favorit entfernen") · **Copy · «folder»** / **Move · «folder»** into the folder the copy writes into — "Selection", or "Jackpix" on the phone for a Casual card (`ContentCopy` / `DriveFileMove`; DE "Kopieren · …" / "Verschieben · …"; spoken "Copy to «folder»"; never "Favourites"; long names wrap; Move is hidden for a cloud folder, which cannot move) · Details |
| TalkBack custom actions (viewer) | — | — | The configured swipe right and swipe left, named like the mid-swipe indicator's spoken text ("Copy to Selection", "Delete photo", `cd_swipe_*`), then Share, Open with, Details, Favourite. A ★ swipe is covered by the Favourite action. No visible control (REQ-TOK-UX.02); not in the read-only Selection viewer |
| System favourites (MediaStore) | *no dialog, no snackbar*: Android 11+ grants favourite requests itself; the request runs as a short system activity at a flush point (leaving the feed, switching folders, opening the Selection viewer, 25 queued changes) | — | — |
| Snackbars | — | "Photo deleted" with the action **Undo** after every delete (DE "Foto gelöscht" · "Rückgängig"; Undo restores like Revert, [USER 2026-10-24]) · "Pro settings paused" · "Pro off: left deletes" · "Pro off: right ★" · "Pro off: right → phone" (these three long, with **Undo**, which turns Pro back on; DE "Profi aus: links löscht" · "Profi aus: rechts ★" · "Profi aus: rechts → Handy") · "Camera info on" · "Pro settings restored" · "Not copied" (DE "Profi-Einstellungen pausiert" · "Kamera-Info an" · "Profi-Einstellungen zurück" · "Nicht kopiert") · "Copied to «folder»" · "Moved to «folder» +K" · "Moved as «name»" · "Favourite removed" (a new favourite has no snackbar: the star flash and the lit badge show it) · "One card per shot" · "Swipes take both files" · "Safe to unplug" · "Rejects deleted" · "N deleted" · "Cloud: copy only" · "Card disconnected" · "50 MB freed" · "100 reviewed" | — |
| Errors | — | "Copy to «folder» failed" · "Moved 2 of 3 to «folder»" · "Copied to «folder», original not removed" · "Couldn't delete «file»" · "Can't open this folder" | — |
| Landing | *no tagline, no section labels* | — | folder name as a value · **Resume** / Start |
| Landing: folder access lost | "Folder access lost" | — | Re-select |
| Landing: empty folder | "«Folder»: no photos" | — | — |
| Landing: filter hides every photo | "12 hidden by filter" (DE "12 durch Filter ausgeblendet") + the filter as a chip ("RAW only") | — | **Show all** (DE **Alle zeigen**) |
| First card or camera in Casual (`FirstRunHint.CARD_IMPORT`, once per install) | "Swipe right copies to Jackpix" | "Saved on this phone" (DE "Auf dem Handy gespeichert") | dismiss ✕ |
| Landing: a folder with no photos but videos | "«Folder»: no photos" + a second line "2 videos hidden" (DE "2 Videos ausgeblendet") | — | — |
| Landing: swipe-right cue per source | a 16 dp trailing glyph on each source card and inside each recent badge, no words: `Star` (favourite), `FileDownload` (copy to the phone: a Casual card), `Folder` (copy) or `DriveFileMove` (move) to the Selection folder in Pro; spoken "Swipe right: favourite" / "… copy to phone" / "… copy to «folder»" | — | — |
| Landing: stats line | between the app name and the sources: `Layers` + reviewed, `Star` + selected, `Storage` + freed ("3.2 GB"), muted `labelMedium`, no words; after the feed, this session's on a tinted card with `TaskAlt`. Hidden with Milestones off or all zero. Spoken "This session: 84 reviewed, 6 selected, 312 MB freed" / "Total: …" | — | — |
| Settings: destination rows (Pro) | "Selection location" · "Left swipe folder" | value: where photos go, as a path in the source badges' words — the chosen folder ("Phone › DCIM › Keepers" / "Handy › DCIM › Keepers"), or "In source folder · Phone › DCIM › Camera" with the open folder's path (DE "Im Quellordner · …"), or "Selection inside the source folder" when no folder of that tab is open; one line with a middle ellipsis, the folder dialog shows the whole path under "Choose folder"; a lost custom folder: "Folder access lost" (DE "Ordnerzugriff verloren") in the error colour with a warning glyph | Reset · Re-select (DE "Neu wählen") when lost |
| Info panel (Pro) | — | capture date first ("Aug 15, 2026, 10:36 AM", DE "15.08.2026, 10:36"), then the file name, the exposure values and the lens | — |
| Settings (first screen) | "Pro mode" (first, own card) · "Source folder" (value: folder name) · "Reload folder" · "Selection folder" · "RAW / JPEG subfolders" · "Selection location" and "Left swipe folder" (value: where photos go, see the destination rows above) · "Reset seen photos" · "Reset all seen" · "Clear cache" · "Confirm delete" (warning "Deletes without asking") · "Milestones" · "Show" with "Swipe both files" directly below it (while Show is "One card" the switch is on, disabled, with a lock on its thumb and the spoken state "On, set by One card" / "An, durch Eine Karte") · "Privacy Policy" · "Legal Notice (Impressum)" (Casual shows only the rows listed in the Pro mode table of section 3) | — | — |

Hint cards auto-dismiss after 7 s. A card with an action stays for 12 s, so there is time to
reach the button. A hint card appears only over the feed it explains, never over the landing, the
loading screen or the Selection viewer, and leaving the feed (Change folder, another folder, an
unplugged card) drops it. A folder whose every photo the format filter hides is explained by the
landing itself ("12 hidden by filter", Show all) on every visit, so no hint card is drawn there. The pure `com.phototok.domain.FirstRunHintText` owns the hint wording,
`FirstRunHintTextTest` enforces the length and no-Settings-sentence rules, and
`StringResourcesTest` keeps EN and DE in step.
