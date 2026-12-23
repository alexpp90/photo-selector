# 📱 Jackpix (Android Phone)

Formerly Photo-Tok.

<div align="center">
  <img src="../../../assets/brand/jackpix/jackpix.svg" alt="Jackpix icon" width="120" />

  **A lightweight, gesture-first, portrait photo curation app for Android phones, built so you can start swiping as soon as a folder opens.**

  [![Android: 8.0+](https://img.shields.io/badge/Android-8.0%2B%20(API%2026--36)-3DDC84?logo=android&logoColor=white)](https://developer.android.com/)
  [![Kotlin](https://img.shields.io/badge/Kotlin-2.0%2B-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
  [![Jetpack Compose](https://img.shields.io/badge/Compose-BOM%202024%2B-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
  [![Target](https://img.shields.io/badge/Form%20Factor-Phones%2C%20every%20size-blue)](#-product-overview)
  [![Privacy](https://img.shields.io/badge/Privacy-100%25%20Offline%20%7C%20SAF%20Only-green)](#-privacy--zero-cloud-guarantee)
  [![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](../../../LICENSE)
</div>

---

## 🌟 Visual Showcase

| 1. Start Screen & Pro Mode | 2. Viewer & Swipe Hints |
| :---: | :---: |
| <img src="../../../assets/phototok_01_landing.png" alt="Jackpix Landing Screen" width="320" style="border-radius: 12px; box-shadow: 0 4px 15px rgba(0,0,0,0.3);" /> | <img src="../../../assets/phototok_02_viewer.png" alt="Jackpix Culling Viewer" width="320" style="border-radius: 12px; box-shadow: 0 4px 15px rgba(0,0,0,0.3);" /> |
| *The three sources, each with a small glyph for what swipe right does there (★ or copy to the phone), and the Pro mode switch.* | *Full-screen photo, the idle swipe hints (★ right, delete left), Surprise me in the top bar, the page counter and the icon-only bar.* |

| 3. Controls Guide | 4. Settings (Pro mode) |
| :---: | :---: |
| <img src="../../../assets/phototok_03_tutorial.png" alt="Jackpix Coach Mark Tutorial" width="320" style="border-radius: 12px; box-shadow: 0 4px 15px rgba(0,0,0,0.3);" /> | <img src="../../../assets/phototok_04_settings.png" alt="Jackpix Settings Sheet" width="320" style="border-radius: 12px; box-shadow: 0 4px 15px rgba(0,0,0,0.3);" /> |
| *The first-run guide: the swipes and Help, each named in one or two words. Help itself names every button.* | *Confirm delete, camera info, which file of a RAW + JPEG shot to show, and the swipe actions.* |

Captured on a Pixel 4a (Android 13, English, font scale 1.0) on 2026-12-23 from a release-like build of the current code. The photos are public-domain (CC0) samples from [raw.pixls.us](https://raw.pixls.us/), cropped to portrait.

---

## 🚀 Product Overview

**Jackpix** (`products/android/phototok/`, package `com.phototok`) is the phone-first photo culling application in this repository. It turns a familiar, effortless full-screen vertical swipe feed into a photography triage workflow.

While the desktop and tablet products emphasize multi-up comparative culling and computational quality scores (OpenCV / Accelerate), **Jackpix deliberately omits heavy analysis libraries to optimize for a single metric: time-to-first-swipe.** A folder is read progressively: the first 24 photos can be swiped while the rest of a folder of thousands is still being found.

---

## 🎯 Key Features & Gestures

### 1. Vertical Pager Feed & Progressive Loading
*   **Compose Native `VerticalPager`:** Smooth, fluid scrolling between photos powered by `androidx.compose.foundation.pager.VerticalPager`.
*   **Predictive Coil Prefetching:** Pre-fetches the photos ahead in the direction you scroll: 4 ahead and 1 behind (2 and 0 for cloud folders), turning round with you, so paging does not stutter.
*   **Progressive SAF Enumeration:** Emits a first batch after 24 photos, subsequent batches every 250 photos, rendering a live `${index + 1} / ${total}+` indicator while folder discovery streams in the background.

### 2. Casual and Pro Mode
*   **Casual (default):** made for swiping fast, with nothing to configure beyond allowing each folder once in the system picker. Swipe right marks a ★ favourite on the phone and in cloud folders; on an SD card, USB drive or camera it copies the photo into the phone's camera folder, subfolder `Jackpix` (the first time, the system picker asks for access to `DCIM/Camera`, unless you already opened Phone photos). RAW + JPEG pairs show as one photo and always travel together; no camera info; Settings shows only the basics (source folder, reload, reset, clear cache, delete confirmation, milestones, tips, legal).
*   **Pro:** the **Pro mode** switch below the three sources on the start screen (its help button lists what it adds) and at the top of Settings. The first switch-on turns camera info on and shows 5 recent folders; Settings then also shows source profiles (Phone + cloud / SD card / Camera), feed order, format filter, RAW + JPEG linking, swipe actions and folders, the Selection folder and its location (shown as a path — the chosen folder's, or "In source folder · …" — with a warning and Re-select when a chosen folder's access was lost), RAW/JPEG subfolders and recent folders. Switching Pro off pauses these settings without erasing them — switching it back on restores them exactly. The message says what the swipes of the folder you were using do now ("Pro off: left deletes", "Pro off: right ★", "Pro off: right → phone"), with **Undo**; when a moving or copying left swipe becomes a delete, the next delete asks once even with "Don't ask" saved.
*   **Updates keep your setup:** settings are migrated at startup (schema 3). An existing install that had customised a Pro setting, used camera info or used an SD card starts in Pro, so nothing changes after the update.

### 3. Tactile Culling Gestures
*   **Swipe-Right to File (`★` / `COPY` / `MOVE`):** In Casual see above; in Pro, ★ marks a favourite in place and Copy/Move files the photo into the user's `Selection/` folder — by default a `Selection/` subfolder of the source folder (Pro: the name set under Settings → Selection folder), never the source folder itself ("RAW / JPEG subfolders" adds `RAW/` and `JPEG/` inside it, for every source, and is off by default). A source uses its own Selection and left-swipe folders, or its own source folder when it has none; opening another source never carries them over. A favourite follows its photo into the Selection folder, and a copy of a favourite is a favourite too. Accompanied by a glowing lime action badge and a flash of the action's own icon.
*   **Swipe-Left to Discard or Route (`DELETE` / `COPY` / `MOVE`):** Deletes; in Pro it can copy or move instead. A copy or move goes into a `Jackpix_LeftSwipe/` subfolder of the source folder or of the chosen custom folder. Deletions show a progressive pulsing red trash icon, card tilt ($2^\circ$), and the direct-delete confirmation dialog (on by default in both modes; its "Don't ask" checkbox or the Settings row turns it off for that source — SD card, camera or phone + cloud — and Undo still restores until the deletions are committed). Where the deletions go depends on the source: on Android 11 and later a photo in the phone's storage goes to the system Trash (restorable from your gallery app for about 30 days) — the dialog says "Move to Trash?", and when you leave the folder Android asks once for the whole batch; declining keeps the photos ("N not deleted", **Retry**). Everything else is deleted permanently, and the dialog says "Delete permanently?": SD card, USB, camera and cloud folders, every photo on Android 8 to 10, and phone files Android has not indexed.
*   **Persistent Revert:** Deletions remain undoable across vertical scrolls via the **Undo** action of the "Photo deleted" snackbar and the viewer bottom bar's **Undo delete** button (`Undo` arrow; the bar is icon-only — every control has a spoken name and a long-press tooltip — alongside the folder, **Selection** and **Share** buttons) until you leave or switch the folder, reload, re-order the feed (Surprise me included), open the Favourites / Selection viewer, choose Delete rejects, or close the app. The last 50 deletions can be undone. After Revert the viewer shows the restored photo.
*   **Non-Blocking Optimistic Execution:** Feed updates immediately upon gesture completion; file transfers run on the injected `@ApplicationScope`. Any failed mutation is cleanly re-inserted into the feed at its original slot.

### 4. Inspection & Tap Controls
*   **Single-Tap HUD Toggle:** Shows or hides what lies on the photo: the camera EXIF panel (Pro mode), page counter, badges and swipe hints. The icon-only bars stay.
*   **Double-Tap Zoom to 2.5×:** Instant zoom centered on the tapped coordinate; double-tapping again resets to fit-screen.
*   **Pinch-to-Zoom & Pan:** Smooth two-finger zoom up to $4\times$ with single-finger panning when zoomed; paging and culling swipes are automatically disabled while inspecting fine details.

### 5. Smart Ingestion & Guidance
*   **Newest Photo First:** Every source — phone, cloud, SD card and camera — starts newest first, so the newest photo is `1/N`, whether you have seen it or not. Pro mode adds **Feed order** (per source): newest first, oldest first (the "By filename" option: by file date, then name), shuffle, or landscape first. In Casual, a phone or cloud folder offers **Surprise me** (the shuffle icon in the top bar, between Reload and Help): one tap deals the folder once, the photos you have not seen yet first; tap again, open the folder again or Reload, and it is newest first. SD cards and cameras never shuffle.
*   **Preloading Follows Your Scroll Direction:** the photos ahead of you in the direction you are scrolling are loaded in advance (4 on the phone or a card, 2 from the cloud); turn round and the preloading turns with you.
*   **Reload Goes to the Latest Photo; New Photos Prompt on Reopen:** The Reload button (`Sync`; top bar, landscape panel and Settings) rescans the folder and takes you to its latest photo, new photos or not, with no dialog and no snackbar. In newest-first order that is position 1 (`1/N`), even when you have already seen it. Reopening a folder resumes at the photo you left off; if newer photos arrived since then, a short dialog ("3 new photos", `FolderResumeDialog`) offers **Show new** or **Stay**.
*   **Cull Without Swiping:** The long-press menu also has **Copy** and, except in cloud folders, **Move**, named with their folder ("Copy · Selection"; "Copy · Jackpix" for a card in Casual, which copies to the phone), and with TalkBack the configured swipe right and swipe left are custom actions on the photo ("Copy to Selection", "Delete photo"); a delete still asks first when the confirmation is on.
*   **Share While Scrolling:** An icon-only **Share** button (`Share`) in the viewer bottom bar (and the landscape left panel) shares the current photo, the same chooser as the long-press menu.
*   **Done with this card:** the top bar of an SD card or USB drive (in portrait) opens a sheet with **Keep all** (default), **Delete rejects** (the queued left-swipes) and **Delete all (N)**. N counts every file that goes: all photo files, hidden RAW companions included, and `.xmp` sidecars. Videos and other files stay on the card. The button waits until the card has been read completely; while Delete all runs, a sheet shows how far it is ("120 / 2000") with **Cancel**, which stops before the next file ("120 deleted · 1880 left"; Delete all then offers the rest); if some files cannot be deleted they stay in the feed and the message says how many went. The sheet's first line, "N copied", counts the photos of this card that are safe on another volume (copied or moved to the phone, or to another drive); a copy into the card's own `Selection` folder stays on the card and does not count, and with nothing copied it shows "0 copied" with a warning sign. The count survives the app being closed.
*   **Reset Seen Photos:** Settings forgets which photos of the open folder you have seen with one tap; **Reset all seen** clears every folder at once and asks first ("Reset all seen?").
*   **Selection Viewer:** The Selection button opens the open folder's Favourites (★, `Star`) and its Selection folder (`Folder`), each with its photo count ("Favourites 3", "Selection 12"). It opens on the list your swipe right fills (★ Favourite → Favourites, Copy/Move → Selection). The two tabs appear only when both lists have photos; with one, a plain title replaces them. The ★ Favourite chip on a photo opens the Favourites list too.
*   **Favourites in Other Apps (Android 11+):** A favourite (swipe right set to ★, or **Favourite** / **Remove favourite** in the long-press menu) also sets Android's own favourite flag (`MediaStore` `IS_FAVORITE`) for photos on the phone's storage and on an SD card the system has indexed, RAW+JPEG companions included. Jackpix sends the changes in batches when you leave the feed, switch folders, open the Selection viewer, or after 25 changes, through the system's favourite request; Android 11 and later grant it without a dialog. It also reads the flag back: a favourite set in another app shows here. The badge under the top bar tells the two apart: a filled star is a favourite the system has too, an outlined star one that is only in Jackpix for now (not sent yet, a camera/USB or cloud source, or Android 10 and older). Which galleries show the flag is up to them; the system photo picker lists such photos in its Favourites album.
*   **Short, Action-First Copy:** Dialogs, hint cards and snackbars keep to a few words. A count replaces a sentence, buttons name their outcome, and hints offer a **SETTINGS** button rather than telling you where to look (rules in [`DESIGN.md` § 8](DESIGN.md#8-copy--messaging)).
*   **In-Place Coach Marks Tutorial (`GestureTutorialOverlay`):** Contextual guide whose callouts are placed from the measured positions of the real bar buttons (under the top bar, above the bottom bar, beside the side panels in landscape), so each label points at its control on every phone and font size, without scrolling. Each callout is one or two words (no description lines); the swipe captions name the configured action and folder. Triggers automatically on first run, after 7+ days of inactivity, or on demand via the Help icon. The first-run tutorial teaches the swipes and points only at Help; Help shows every bar control. System Back closes the guide and nothing else.
*   **Minimal Text, English & German:** Bars and toolbars are icon-only with a long-press tooltip; buttons, hints and snackbars are a few words (`docs/shared/UI_TEXT.md`). Every string is a resource in English and German (`res/values/strings.xml`, `res/values-de/strings.xml`); the budgets and the translation are checked in CI and by the `TextLoadScreenshotTest` renderings at font scale 2.0.
*   **RAW+JPEG Sibling Pairing:** A pair shows as one card without asking, in both modes. In Pro, once **Show** is set to something else, a centered dialog detects companion RAW and JPEG files and offers **One card** (the pair shows as one card, the JPEG, and every swipe acts on both files), **Swipe both** (both files stay cards, a swipe on one also acts on the other) or one format only. In Pro Settings the same choice is **Show** (One card / Both files / RAW only / JPEG only) with **Swipe both files** directly below it; while Show is One card that switch is locked on, and under RAW only / JPEG only it decides whether the hidden twin goes along. A pair stays one card even when its two files are found in different passes of a large folder. With linking on, a swipe-left delete takes the whole bundle (shown file and its siblings) out of the feed together (a derivative card such as `IMG_1-Edit.tif` is the exception: it deletes only itself and its own sidecars, the original goes when you swipe the original), **Revert** brings all of it back in place, and a delete the file system refuses is reported by name and the photo returns to the feed. A move whose copy succeeded but whose original could not be removed keeps the photo in the feed and says so ("Copied to …, original not removed").
*   **Photos, not videos:** videos are never shown and stay untouched; a folder with videos but no photos says how many it hides.
*   **What swipe right does, before you swipe:** each source on the start screen (Phone photos, SD card / USB, Folder or cloud) and each recent folder carries a small glyph: ★ favourite, a download arrow where swipe right copies to the phone (a card in Casual), a folder in Pro. The first card opened in Casual says once that the photos are saved on this phone. The start screen also shows your totals and, back from a folder, that session's photos reviewed, kept and space freed (off with Milestones).
*   **Supported Formats:** JPEG, HEIF/HEIC, PNG, TIFF and WebP, plus camera RAW — Sony ARW, Canon CR2 and CR3, Nikon NEF and NRW, Fujifilm RAF, Panasonic RW2, OM System/Olympus ORF, Pentax PEF, DNG and Samsung SRW, with further RAW extensions (3FR, IIQ, RWL, SR2, MRW, X3F, ERF, MEF, …) recognised for discovery and pairing. Extensions match case-insensitively. RAWs are shown from the camera's embedded JPEG preview (no full RAW decode, so swiping stays fast); a RAW whose preview is smaller than 1024 px (phone DNGs) falls back to the platform decoder. The contract is `testdata/formats/manifest.json` ([docs/shared/SUPPORTED_FORMATS.md](../../shared/SUPPORTED_FORMATS.md)).
*   **Orientation-Aware Sorting & Shuffle:** In Pro, Feed order can put landscape photos first or shuffle the feed.

---

## 🔒 Privacy & Zero-Cloud Guarantee

*   **100% Offline Processing:** `android.permission.INTERNET` is strictly absent from `AndroidManifest.xml`. Jackpix never uploads your photos; they leave the device only when you share one or copy it into a cloud folder yourself.
*   **Zero Storage Permissions / Pure SAF:** Reads and writes files through Android's Storage Access Framework (`ACTION_OPEN_DOCUMENT_TREE` / `DocumentsContract`); favourites and the system Trash go through `MediaStore` requests that Android itself grants.
*   **No Proprietary Cloud SDKs:** No Google Sign-In, no Drive REST client, and no OAuth scopes. Cloud storage (such as Google Drive) is accessed solely via system document providers, eliminating CASA / OAuth verification risks.
*   **Compliance with § 5 DDG & GDPR:** Settings exposes direct legal links to Privacy Policy and Legal Notice (Impressum) matching `com.phototok.domain.LegalLinks`.

---

## 🏗️ Architecture & Specifications

| Property | Value |
| :--- | :--- |
| **Code Location** | `products/android/phototok/` |
| **Gradle Module** | `:phototok` |
| **Package Name** | `com.phototok` |
| **Application ID** | `com.phototok` |
| **minSdk / targetSdk / compileSdk** | 26 (Android 8.0, 64-bit devices) / 36 (Android 16) / 37 |
| **Target Device Class** | Phones of every size, compact and large flagship phones alike; portrait first, landscape supported |
| **Shared Code** | `:core` (`products/android/core/`, EXIF model and readers) and `:saf` (`products/android/saf/`, SAF copy/move engine and folder access), shared with Frameduel |
| **Output Artifacts** | `jackpix-android-release.apk` / `.aab` |

### Architectural Layering
*   **`data/`**: SAF implementations (`LocalImageSourceImpl`), DataStore persistence (`SettingsRepository`, `RecentPathCodec`), and URI scheme resolution.
*   **`domain/`**: Pure Kotlin business logic free of Android SDK dependencies (`PhoneFeedOrdering`, `PendingDeleteLogic`, `OptimisticFeed`, `RelatedFiles`, `SwipeLabels`, `LegalLinks`).
*   **`ui/`**: Jetpack Compose screens (`PhoneModeLanding`, `PhoneModeViewer`, `GestureTutorialOverlay`, `SettingsScreen`) adhering to the neutral-grey dark theme with a lime accent.
*   **`viewmodel/`**: `PhoneModeViewModel`, `SettingsViewModel`, `SelectionViewerViewModel`. `PhoneModeViewModel` owns the one `PhoneModeUiState` (`PhoneModeUiState.kt`), the system favourites and the hints, and delegates to three plain state holders that write that same state: `FeedDiscoveryHolder` (folder selection, discovery, ordering, navigation, Reload), `TransferUndoHolder` (copy/move, delete with undo, finalisation, the card-done sheet) and `SourceSettingsHolder` (per-source settings, destinations, Pro mode). New feed logic goes into the holder it belongs to, not into the view model.

---

## 🛠️ Build, Test & Verification

From `products/android`:

```bash
# Run JVM unit test suite
./gradlew :phototok:testDebugUnitTest

# Assemble debug APK
./gradlew :phototok:assembleDebug

# Assemble release APK and AAB bundle
./gradlew :phototok:assembleRelease
./gradlew :phototok:bundleRelease
```

Or from the repository root using the CI mirror:

```bash
# Verify all Android gates
./scripts/run_tests.sh --android

# Run full repository CI suite
./scripts/run_tests.sh
```

---

## 📚 Documentation Index

*   `REQUIREMENTS.md` (maintainer-private) — Authoritative behavioral requirements and architecture contracts.
*   [`RELEASE_CHECKLIST.md`](RELEASE_CHECKLIST.md) — Authoritative release checklist covering CI gates, local reproducible builds, and Play Console / F-Droid submission.
*   `LEGAL_COMPLIANCE.md` (maintainer-private) — German § 5 DDG Impressum, EU DSA Non-Trader, and GDPR compliance documentation.
*   [`ARCHITECTURE.md`](ARCHITECTURE.md) — Structural architecture, themes, and DataStore key specifications.
*   [`DESIGN.md`](DESIGN.md) — Visual design, M3 color tokens, component metrics, and gesture animations.
*   `UX_INVESTIGATION_REPORT.md` (maintainer-private) — Heuristic usability audit and persona evaluations.
*   [`../../shared/FEATURE_PARITY.md`](../../shared/FEATURE_PARITY.md) — Cross-product feature mapping across all 5 products.
