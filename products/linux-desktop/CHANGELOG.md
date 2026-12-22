# Changelog — Blitzlens

Notable changes to Blitzlens, released under the tags `linux-desktop-vX.Y.Z`.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this product adheres to
[Semantic Versioning](https://semver.org/spec/v2.0.0.html). History before per-product releases: the root `CHANGELOG.md`.

## [Unreleased]

### Added
- Ubuntu 24.04 LTS (GNOME 46) joins Debian 13 as an APT suite (`noble` beside `trixie`, the same package): the one-line `setup.sh` chooses by your release's codename. CI runs the tests and installs the package on both releases' own GTK and Libadwaita.
- **Double-click** a photo to zoom to 100 % at the point you clicked, and double-click again to return to Fit. While zoomed, **drag** with the mouse or touchpad to pan; the photos of 2-Up and 3-Up move together and stop at the photo's edge.

### Changed
- The window follows the system light or dark preference; the canvas where photos are judged stays dark in both. The window can no longer be made smaller than 800 x 560.
- The header reads "Photo N of M" with M the number of photos in the folder (it no longer shrinks as you file photos); the bar counts what is "left".
- The info card shows "Highlights 3% · Shadows 12%" with a tooltip, instead of "HL" and "SH". The Copied mark says where the copy went and when.
- The keys **H**, **L** and **B** are retired (the shortcut sheet no longer mentions them): use the arrows or **J**/**K**, and the **S** menu for Lowest sharpness first.
- The memory-cache setting is no longer shown in Preferences; a stored value is still used.
- A photo you copied to the Selection stays decided when you open the folder again: it is marked copied, counted under Selected and not among the photos left. The decision is kept next to the settings, never in the photo; copying it again files nothing twice. Undoing the Copy, or removing the copy from the Selection, makes the photo open again.

### Fixed
- Move, Copy and Trash of a photo whose file has disappeared since the folder was read now say so and change nothing; before, they reported success (and a Copy even remembered the photo as copied). A missing companion file does not stop the photo.
- **Ctrl+Q** waits for the running file operations like closing the window does; before, it could end the program in the middle of a Move.
- A photo that merely has the same name and size as one you copied earlier (a camera counter that started over, a reused card) is no longer shown as already copied: the file's modification time must match too. Copies remembered by an earlier version stay marked only while the copy in the Selection proves it is the same file.
- Undo says which files it could not restore (removed from the Selection meanwhile) instead of reporting everything as restored.
- Undoing a Copy after reopening the folder clears the Copied mark on the photo shown now.
- Changing the sharpness thresholds no longer loses the sharpest-area grid of photos already scored.

## [0.3.0] - 2026-11-13

### Added
- The info card shows an existing star rating (from the sidecar's `xmp:Rating`, the file's XMP or its EXIF rating) as five small stars under the file name; a rejected photo shows an unavailable glyph. Blitzlens only reads it and writes nothing.
- **Shift+Arrows** pan the 1:1 view by a fifth of the viewport, and the panes of 2-Up and 3-Up move together; the view opens on the sharpest area (or the centre) and keeps its place from photo to photo. Click a neighbour to make it the active photo.
- A 3 × 3 sharpness grid: the info card names the sharpest area ("Sharpest area: lower left"), an outline marks it on the photo, and in 2-Up and 3-Up the frame with the sharpest area carries a "Sharpest" pill. The headline score and its thresholds are unchanged.
- A burst cue on the info card: "3 of 10" when neighbours are less than a second apart. Display only.
- Newest first and Oldest first go by the capture time in the file's EXIF (the file time when it has none); the order button and the menu say which. A folder copied without its file times opens in shooting order.
- The order in use is always visible beside "Photo N of M" (Newest, Oldest, Name or Blurry) as a button that opens the order menu; `S` opens it too.
- The first Move or Copy after you open a folder says where the photos went, in full ("Moved to ~/Pictures/Lisbon/Selection/"); later ones keep the short form. The **Selected** counter is now a button that opens the Selection folder in the file manager.
- The start card remembers: the last five folders are listed under **Open Folder…** (a folder that is gone is dimmed and says "Missing"), a folder dropped on the window opens, and the folder dialog starts in the folder you opened last. Settings written by 0.2.0 load unchanged.
- The canvas says where you are. With no photo to show it draws one card per state: **start** ("Drop a folder" and an **Open Folder…** button), **reading** (a spinner and "Reading <folder>" the moment you choose it, instead of "No folder loaded"), **nothing to cull** ("No photos", or "Can't read folder") and **done**. The window announces "Done. 10 selected, 1 trashed." to screen readers.
- **Done** screen after the last decision: how many photos were selected and trashed, the full path of the Selection folder (selectable), **Show in Files** and **Open Folder…**, and **Safe to format** when the photos came from a removable card, the Selection is on another volume and nothing is queued; if the Selection sits on the card itself it says "Selection is on this card" and gives no verdict.
- Preferences > Culling Destination: choose **Working folder** (Selection inside the folder you cull, as before) or a **Custom folder**, and see the full path your photos will go to, updated as you open another folder. A custom folder that is gone or not writable is shown as a warning.
- **Lowest sharpness first** is in the main menu (View order) and on the **B** key, next to the natural order; the menu shows which one is active.

- **Newest first** is the default view order for new installs, with **Oldest first**, **File name** and **Lowest sharpness first** in the main menu (View order). The choice is remembered; an install that already has settings keeps the file-name order it had. While the folder is still being scanned, the photo on screen stays on screen, and an untouched session shows the newest photo so far.
- **Go to photo** (`G`): type a photo's position ("Photo N of M") or part of its file name; the dialog names the target as you type, Enter goes, Escape cancels.
- **Stop at sharpness** (0 = off) is in the order button's panel next to the four orders (it left Preferences > Scoring; the stored value is kept): with lowest sharpness first, the sweep stops at the first photo at or above that score. A spinner turns on the order button while the sweep scores photos.
- A folder dragged over the window outlines the canvas. The first Move or Copy of a folder adds " · on card" when the Selection is on the card you are culling.
- Escape and Ctrl+W close Statistics, Keyboard Shortcuts and Preferences, and the focus returns to the main window. Their scroll areas show a scrollbar, and they are never taller than 90 % of the main window.
- GNOME Software and other software centres show a screenshot of Blitzlens (the README capture).
- A screen reader announces queued, undone and finished operations and finished folder loads, and the Undo button's spoken name says which action it would undo and how many are available.

### Removed
- The Duplicate Finder (`Ctrl+D`, "Find Duplicates" in the menu) and the unused local decision log: neither is part of a cull. Library Statistics stays.

### Changed
- 3-Up: the layout solver sets the split from the window and the photo's shape, and a missing first or last photo draws nothing (no placeholder card). A lone neighbour keeps the usual frame size, centred.
- Move, Copy and Trash confirmations name the companions and the destination: "Moved IMG_0001 +2 · Selection" (a screen reader says "Moved IMG_0001.CR3 and 2 companion files to Selection").
- Statistics has a button in the header bar (left of the main menu). The PREVIOUS and NEXT tiles of 2-Up and 3-Up show arrows instead of words. The lowest-sharpness sweep ends with "Scored N more" in the action bar.
- A copied photo is decided: it is marked with a copy glyph, counted once under Selected, no longer under Remaining, and Move or Copy on it says "Already copied" instead of filing a second `-2` file. The counters have tooltips.
- The Keep button is now **Move to Selection**, with an icon (icon only in the narrowest windows); the shortcut sheet and the key hints say the same.
- The info card says what the score is: the chip reads "Sharpness: 40.0" (its colour still carries the band) and its tooltip, like the bar's, says "Sharpness of the centre of the frame. Compare frames of one burst, not different scenes." The lowest-sharpness sweep starts with "Scoring N photos, centre of frame…".
- One vocabulary on screen: folder, photo, **Sharpness** (was "Focus" on the info card and in Preferences), **Selection** and **Statistics** (was "Library Statistics"). 2-Up and 3-Up name their slots ACTIVE, PREVIOUS and NEXT (2-Up no longer says CHAMPION and CHALLENGER).
- The main menu no longer types its own shortcut hints ("(B)"); GTK draws the accelerators. It gains **Info** and **Go to Photo…** rows.
- A refused Trash reads "Can't use Trash here. Nothing moved." once, in the action bar, with the technical reason in the log only; a failure is no longer repeated as a toast over the photo.
- The second "N queued" pill in the header, the "ACTIVE" pill in 1-Up and the caption's file name and score while the info card (`I`) is on are gone: each fact is shown once.
- The README, the AppStream description and the desktop entry no longer promise "SD-card ingestion" or "two or three side by side", and say what the score measures (the centre of the frame, for comparing frames of one burst).
- Move and Copy in an opened **Selection folder** are refused with a reason ("This is a Selection folder. Open its parent folder to keep photos.") instead of filing into a second `Selection/Selection/` the scan hides. Trash and Undo work as before.
- Keys follow the shared desk-app map (`docs/shared/KEYBOARD.md`): `F` and `F11` toggle full screen (`Escape` leaves zoom first, then full screen), `S` opens the View order menu. `H` and `L` (navigation) and `B` (sharpness sweep) still work for this release and are marked in the `?` sheet as going away; use `K`/`J` and the View order menu.
- `B` returns from lowest sharpness first to the order the folder opens in (newest first by default), not always to file-name order.
- The unused filmstrip and sync-lock handlers are gone. `Tab` stays keyboard focus traversal.
- Settings written by a newer version keep their extra keys when this version saves.
- Move and Copy no longer recreate a custom destination folder that has disappeared (for example an unplugged drive); they report the problem and leave the photo where it is. An existing custom destination is read as the Custom folder choice.
- The empty start screen lost its tagline, and its key hints are generated from the same key table the app uses.
- The action buttons read **Keep**, **Copy**, **Trash** and **Undo**; the keys moved into the tooltips and the `?` shortcut sheet. The tooltip of **Undo** names the action it would undo.
- The view switcher (1-Up, 2-Up, 3-Up) is a toggle group, so a screen reader announces which view is pressed.
- Counters, badges, captions and the info card follow the system text size; before, they stayed the same size at 150 % text.

### Fixed
- The `.deb` builder no longer fails for a packager whose umask is 077 (the control directory is pinned to 0755).
- Holding `M`, `C`, `Delete` or `Backspace` acts once; before, each auto-repeat moved, copied or trashed the next photo too.
- Preferences titles that contain `<` or `&` ("Blurry Threshold (< 35.0)", "Memory & Prefetch") are shown as written; before, GTK parsed them as markup and could show them empty.
- A custom `XDG_DATA_HOME` (Nix, containers) no longer switches Trash from the desktop's Trash (GIO) to the app's own implementation.
- Errors in observers and callbacks that were silently dropped are logged.
- After a Move, Copy or Trash the action bar says what happened: the photo's name (shortened in the middle when long), where it went (Selection or Trash) and how many companion files went along, for example `Moved IMG_…_064000 + 2 to Selection/`. The line no longer shifts the centred buttons.
- The action bar follows the window width without a permanent frame callback, so an idle window no longer redraws every frame.
- The `.deb` is now really reproducible: the package on the GitHub release and the one in the APT repository are the same file (same checksum). Before, two builds of the same version differed in the build time stored in the archive, so the repository and the release carried different bytes.
- Opening another folder cancels the photos still queued for decoding in the folder you left, and a photo that was already decoding no longer fills the new folder's cache.
- When a Move, Copy or Trash leaves files in an unexpected place ("Move interrupted — … stayed in Selection/", "original could not be removed"), the message stays on screen until the next file operation. Before, it was a 3-second toast and a 4-second line in the action bar.
- Tab moves the keyboard focus through the header and the action bar again, and Space presses a focused button, instead of both being swallowed by the photo view.
- Statistics and the shortcut list have a header bar with a close button and close with Escape.
- Closing the folder picker without choosing no longer shows "Open folder cancelled: Dismissed by user". A folder that cannot be opened says "Could not open <folder>" and why.
- A Google Drive (or other cloud mount) connected while Blitzlens is already running now shows real file names; before, its files stayed unreadable until the app was restarted.
- Settings are saved atomically, so a crash while saving can no longer reset them to the defaults. A settings file that cannot be read is logged and a copy is kept as `settings.json.corrupt`.
- A copy to the Selection folder is written under a hidden temporary name and takes its real name only when complete, so a crash or power loss can no longer leave a truncated photo there. A Trash on another drive whose original cannot be removed no longer leaves a stray file in the Trash.
- "Open with Blitzlens" on a photo (or several) opens the photo's folder with that photo selected. Before, one photo showed an empty "Loaded 0 photographs" and several photos failed with a usage error.
- A start-up error is no longer reported as "Core Engine Ready" with exit status 0. It stops with the error and a non-zero status.
- **Lowest sharpness first** now orders the whole folder. Before, only the few photos you had already looked at were sorted and the rest stayed in file order behind them. Choosing the order scores every photo in the background (on a cloud folder: choose it a second time to confirm), keeps the photo on screen where it is while the order settles, and starts at the lowest-scored photo if you have not moved on.
- Statistics works on a cloud or remote folder: the first click offers **Scan anyway**. Before, the confirmation was asked for but nothing could give it, and Statistics opened as an empty window.
- Moving a symlinked photo to the Trash trashes the link, not the file it points at; Undo puts the link back. Before, the original in the other folder was trashed and a dangling link stayed.
- Closing the window while file operations are queued no longer drops them. Press M four times and quit, and all four photos are moved first; the window says "Finishing N file operations…" and closes when the last one is done. Closing a second time quits at once.
- A darktable-style sidecar (`DSC_0001.NEF.xmp`, `IMG_1.JPG.xmp`) now travels with its shot on Move, Copy and Trash whichever file of the shot it belongs to. Before, it stayed behind when a JPG sorted before the RAW (NEF, RAF, RW2, ORF, PEF and others).
- Opening a big folder no longer freezes the window. The scan (including the folder-name look-up on a cloud mount) runs in the background and photos appear as they are found. A folder of 2000 RAW+JPEG pairs took 46 seconds to list, and the window did not respond meanwhile; it now takes about 0.3 seconds.

## [0.2.0] - 2026-10-22

### Changed
- The app is now called **Blitzlens** (formerly Photo Selector Linux): launcher, window title, About dialog, package description and the APT repository pages.
- New application id `app.alpatix.Blitzlens`. After the upgrade the app appears as a new launcher entry and the old launcher entry is removed. Pin or favourite it again if you had done so. Your settings in `~/.config/photo-selector-linux/` are kept.
- Selection and focus colours (active slot border, Copy button, sharpness meter) follow the system accent colour. Large surfaces are neutral grey. The keep, acceptable and cull colours are unchanged. The app stays dark.
- Package and AppStream metadata point at the current project page and issue tracker, and describe the app in plain words.

### Added
- New icon, with a symbolic variant for the shell and dedicated 16 and 24 pixel sizes.
- An About dialog in the main menu.

### Fixed
- White text on the emerald **Move** button and the "sharp" score badge was hard to read (2.3:1); it is now dark on the same green (8:1).
- If Undo of a Move could not put every file back, the error now names the files that stayed; before, they were dropped silently.
- A Trash undo that failed half-way can be tried again: the files already restored are recognised instead of blocking the retry.
- Exposure, ISO, aperture and lens were empty on systems with a newer Pillow (the MakerNote tag was renamed).
- The Debian package is built reproducibly: file dates follow the top `debian/changelog` entry (they said 2025) and the checksum list has a fixed order.
- A Move to a folder on another drive whose original cannot be removed keeps the verified copy, says "Copied to … — original could not be removed" and stays undoable; renames on the same drive no longer need free space.
- A photo moved to the Trash is always recorded (or put back) before an error is shown, and trash folders on memory cards follow the FreeDesktop rules; Undo restores only from the recorded Trash location.
- Undo of a Move that left its original behind deletes the copy it made instead of creating a `-2` duplicate.
- Edited `-Enhanced-NR` versions travel with their shot on Move, Copy and Trash.
- When a name was taken, the message says so: "Moved to Selection/ as IMG_0001-2.JPG"; an undo that had to rename says "Restored as …".
- A Move, Copy or Trash that finishes after you switched folders keeps its undo record.
- Move, Copy and Trash run in the background, so a slow card or network folder no longer freezes the window during a transfer; the outcome shows beside the action buttons without moving them; 3-Up layout and HUD fixes from the device lab.
- When a failed Move or Copy cannot undo its own steps, the files left in the Selection folder are reported and can be undone, instead of the app saying everything was rolled back.
- The package installs one launcher entry and one icon instead of two of each.
- The APT setup script stops with an error instead of hiding a failed download.
- The launcher opens every supported photo format, including more RAW formats, WebP and HEIF.
