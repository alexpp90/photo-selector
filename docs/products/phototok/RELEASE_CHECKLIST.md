# Jackpix (`:phototok`) — Release & Compliance Checklist

This checklist is the **single source of truth** for Google Play release readiness, DSGVO/GDPR privacy compliance, German DDG/Impressum compliance, and EU Digital Services Act (DSA) status for **Jackpix** (`com.phototok`).

---

## 1. Architecture & Privacy Invariants (Repo-Side)

- [x] **100% Local On-Device SAF Architecture:** Jackpix accesses user photos exclusively via Android Storage Access Framework (`Intent.ACTION_OPEN_DOCUMENT_TREE`). No cloud backend, no Google Drive OAuth, and no WebView Picker are used.
- [x] **Zero Runtime Permissions & Zero Package Queries:** `products/android/phototok/AndroidManifest.xml` declares zero `<uses-permission>` and zero `<queries>` entries (no `INTERNET`, no `READ_MEDIA_IMAGES`, no `READ_EXTERNAL_STORAGE`). System Share / Open With (`Intent.createChooser`) and Android 11+ `MediaStore` favourite/trash/delete requests (`createFavoriteRequest`, `createTrashRequest`, `createDeleteRequest`) run through system-mediated `IntentSender` requests without storage permissions (favourite requests are granted by MediaProvider without a dialog; trash requests show the system confirmation, one per batch of at most 500 — finalised phone-storage deletes, Android 11+; `createDeleteRequest` is not used).
- [x] **Cloud Auto-Backup Hardened:** `AndroidManifest.xml` configures `android:allowBackup="false"`, `android:dataExtractionRules="@xml/data_extraction_rules"`, and `android:fullBackupContent="@xml/backup_rules"` so persisted SAF URI grants, local favourites/pending-delete journals, seen-photo fingerprints (`seen_photos.log`), and local culling statistics in app-private storage are never silently uploaded to cloud backup. The real guard is `allowBackup="false"`: the two rule files exclude only `datastore`, so if backup is ever enabled they must first list every file store under `files/` (`favourites_store.json`, `seen_photos.log`, `culling_stats.json`, `card_transfer_journal.tsv`).
- [x] **Target & Compile SDK:** `targetSdk = 36` (meets Google Play August 31, 2026 API 36 requirement) and `compileSdk = 37` in `products/android/phototok/build.gradle.kts`.
- [x] **Hosted Legal Documents Present in Repo:**
  - `docs/products/phototok/privacy-policy.html` (bilingual EN/DE GDPR/DSGVO Art. 13 policy)
  - `docs/products/phototok/impressum.html` (bilingual DE/EN § 5 DDG legal notice)
- [x] **In-App Legal Links Wired:** `products/android/phototok/src/com/phototok/domain/LegalLinks.kt` defines `PRIVACY_POLICY`, `IMPRESSUM`, and `SOURCE_CODE`, surfaced in the Settings sheet ("About" section).

---

## 2. Google Play Data Safety Form Answers

Because Jackpix requests zero permissions, has no network access, and processes all photos locally on-device:

| Play Console Question | Answer | Rationale |
|---|---|---|
| **Does your app collect or share any of the required user data types?** | **No** | All photo viewing, EXIF reading, seen-photo fingerprinting, culling statistics, `MediaStore` favourite/trash updates, and file operations (Copy/Move/Delete) happen strictly locally on the user's device. Explicit user-initiated sharing via the Android system share sheet (`Intent.createChooser`) does not constitute developer data collection or sharing under Play policy. |
| **Is all of the user data collected by your app encrypted in transit?** | **N/A** (No data collected) | No network transmission occurs. |
| **Do you provide a way for users to request that their data is deleted?** | **N/A** (No data collected) | Users control all local files directly and can clear app preferences or uninstall the app at any time. |
| **Advertising ID declaration** | **No** | App does not use Advertising ID and includes no ad SDKs. |

---

## 3. EU Digital Services Act (DSA) & German Legal Status

- [x] **Non-Trader Declaration:** Jackpix is free, open-source (MIT), ad-free, and has no in-app purchases or monetization. Declared as **Non-Trader** in Google Play Console (private physical address is not publicly displayed on the store listing).
- [ ] **Human Review Before Public Store Launch:** If personal contact details in `docs/products/phototok/impressum.html` need to be customized beyond the GitHub contact address prior to public production release in Germany (§ 5 DDG), update `impressum.html` and verify GitHub Pages serving at the URLs in `LegalLinks.kt` (`https://alexpp90.github.io/photo-selector/products/phototok/privacy-policy.html` and `…/impressum.html`; GitHub Pages must serve `main:/docs`).

---

## 4. Play Console Manual Steps (Human-Only)

- [x] Personal developer account registered (2026-07).
- [x] **Create the app** (done: the release workflow has been uploading to the internal track). Check in the store listing: name per §5, default language English (United States), *App*, *Free*, category **Photography**. Add the German (de-DE) listing as a translation.
- [x] Verify GitHub Pages is enabled and serves `privacy-policy.html` and `impressum.html` with HTTP 200 (both answered 200 on 2026-11-12, byte-identical to the tracked files).
- [ ] Paste the Privacy Policy URL into **Play Console → Monitor and improve → Policy and programs → App content → Privacy policy**.
- [ ] Submit the Data Safety form using the table in §2 above.
- [x] First signed `.aab` uploaded; GitHub Actions publishes to the **Internal testing** track via `PHOTOTOK_GP_SERVICE_ACCOUNT_JSON`.
- [ ] **App content → Content rating:** complete the IARC questionnaire (utility app, no user-generated content, no violence/nudity). **Target audience:** 13+, not directed at children.
- [ ] **Closed testing gate (mandatory for this account):** personal accounts created after 13 Nov 2023 must run a closed test with **at least 12 testers opted in for the last 14 days without a break** before they can apply for production access (re-checked 2026-12-23). The internal track does not count, and a tester who opts out and back in starts again at day 0. Create a *Closed testing* track, upload the CI-built AAB, add the testers by e-mail list and send them the opt-in link; keep them opted in for the full 14 days while iterating.
- [ ] After the 14 days: **Dashboard → Apply for production**. The form asks how you found the testers, whether they used the app like real users would, what feedback came in and what you changed: keep notes during the test. Google can ask for a longer test when testers were barely active.
- [ ] **Trader declaration (due 2027-02-01):** Play Console → *Account details → About you*. As a non-trader only the e-mail address and the country are shown.
- [ ] **Android developer verification (regional enforcement since 2026-09-30, global in 2027):** in Play Console → Home, check that the package `com.phototok` is registered (Play accounts are registered automatically for Play distribution; the deadline for the first regions has passed, so check now).
- [ ] **Off-Play APKs:** the GitHub Releases and Obtainium APKs are signed with the **upload key**, which is not the Play app-signing key. Register the upload-key certificate for `com.phototok` as an off-Play key in Play Console before the 2027 global rollout, or certified devices will install those APKs only through the advanced flow or ADB.

> Tester counts and the gate are Google policy and change — re-check
> [App testing requirements for new personal developer accounts](https://support.google.com/googleplay/android-developer/answer/14151465)
> before starting the closed test.

---

## 5. Store Listing (draft)

Store text promises behaviour, so every line must be true for the build being released. Before pasting, fact-check each feature line against the current code and remove anything that is no longer true.

- **Title rule:** always the name with a descriptive subtitle. Play limit: **30 characters**.
- **No freed-storage or duplicate claims** (decision 2026-11-12): the title names what people search for ("photo cleaner"), but no line promises freed space, a storage figure or duplicate detection — Jackpix has none. The short description carries what the other cleaners lack: RAW + JPEG, SD card, offline, no permissions.
- **Written for a new install.** The app starts with Pro mode off, so the feature list describes that state; everything Pro mode adds is in its own line. Neither listing says "Casual": the app has no such label.
- **Not in the listing:** cloud services by name, RAW types without a test sample, and what other gallery apps do with favourites. None of these is verified on a device.

### English (United States) — en-US

**App name** (≤ 30): `Jackpix – Swipe Photo Cleaner` (29)

**Short description** (≤ 80):
> Swipe to keep or delete photos. RAW + JPEG, SD card. Offline, no permissions.

**Full description** (≤ 4000):
```text
Jackpix turns sorting photos into a feed you flick through. Open the photos on your phone, an SD card or a USB card reader and swipe:

• Swipe up or down to browse, newest first.
• Swipe right to keep. A photo on your phone becomes a favourite. A photo on an SD card or USB drive is copied to your phone.
• Swipe left to delete. Undo brings back your latest deletes while you keep swiping in the same folder.

Where deleted photos go: on Android 11 and later, photos on your phone go to the system Trash. Files on SD cards, USB drives and in cloud folders are deleted permanently, and so are phone photos on Android 8 to 10. Jackpix asks before it deletes.

Features
• Quick start: tap "Phone photos", allow access to the camera folder once, and swipe.
• RAW + JPEG: both files of a shot show as one photo, and every swipe takes both.
• RAW files from Sony, Canon, Nikon, Fujifilm, Panasonic, OM System/Olympus, Pentax and Samsung cameras, plus DNG.
• Pinch or double-tap to zoom and check focus.
• Pick up where you left off, and reopen recent folders with one tap.
• "Surprise me" shuffles the photos on your phone and shows the ones you haven't seen first.
• Photos only: videos are not shown and stay untouched.

Pro mode, one switch
• Camera info: shutter speed, aperture, ISO, focal length and lens.
• Set the right swipe (favourite, copy or move), the left swipe (delete, copy or move) and the folders they use.
• Feed order and file type filters, set separately for phone, SD card and camera.

Private by design
• No permissions, no internet access, no account.
• No ads, no analytics, no tracking. Jackpix never uploads your photos.
• Open source (MIT). In English and German.
```

### German (Germany) — de-DE

**App-Name** (≤ 30): `Jackpix – Swipe Photo Cleaner` (29; same as English for now)

**Kurzbeschreibung** (≤ 80):
> Fotos per Wisch sortieren. RAW + JPEG, SD-Karte. Offline, ohne Berechtigungen.

**Vollständige Beschreibung** (≤ 4000):
```text
Mit Jackpix sortierst du Fotos in einem Feed, durch den du wischst. Öffne die Fotos auf deinem Handy, einer SD-Karte oder einem USB-Kartenleser und wische:

• Nach oben oder unten: blättern, neueste zuerst.
• Nach rechts: behalten. Ein Foto auf dem Handy wird zum Favoriten. Ein Foto von SD-Karte oder USB-Laufwerk wird aufs Handy kopiert.
• Nach links: löschen. „Rückgängig“ holt die zuletzt gelöschten Fotos zurück, solange du im selben Ordner weiterwischst.

Wohin gelöschte Fotos kommen: Ab Android 11 landen Fotos auf dem Handy im System-Papierkorb. Dateien auf SD-Karten, USB-Laufwerken und in Cloud-Ordnern werden endgültig gelöscht, ebenso Handyfotos unter Android 8 bis 10. Jackpix fragt vor dem Löschen nach.

Funktionen
• Schnell startklar: „Handyfotos“ antippen, einmal den Zugriff auf den Kamera-Ordner erlauben, loswischen.
• RAW + JPEG: Beide Dateien einer Aufnahme erscheinen als ein Foto, und jedes Wischen gilt für beide.
• RAW-Dateien von Sony, Canon, Nikon, Fujifilm, Panasonic, OM System/Olympus, Pentax und Samsung, dazu DNG.
• Mit zwei Fingern oder Doppeltipp zoomen und die Schärfe prüfen.
• Weitermachen, wo du aufgehört hast, und zuletzt geöffnete Ordner mit einem Tipp öffnen.
• „Überrasch mich“ mischt die Fotos auf dem Handy und zeigt zuerst, was du noch nicht gesehen hast.
• Nur Fotos: Videos werden nicht gezeigt und bleiben unberührt.

Profi-Modus, ein Schalter
• Kamera-Info: Belichtungszeit, Blende, ISO, Brennweite und Objektiv.
• Stelle ein, was Wischen nach rechts (Favorit, kopieren, verschieben) und nach links tut (löschen, kopieren, verschieben) und in welche Ordner.
• Reihenfolge und Dateitypen, getrennt einstellbar für Handy, SD-Karte und Kamera.

Privat
• Keine Berechtigungen, kein Internetzugriff, kein Konto.
• Keine Werbung, keine Analyse, kein Tracking. Jackpix lädt deine Fotos nirgendwo hoch.
• Open Source (MIT). Auf Deutsch und Englisch.
```

> The German text quotes the labels of `res/values-de/strings.xml` („Handyfotos“, „Rückgängig“, „Überrasch mich“, „Profi-Modus“). Keep it in step with that file.

---

## 6. Store Graphics & Screenshots

- [x] **App icon:** 512 × 512 px, 32-bit PNG (`assets/brand/jackpix/jackpix-play-512.png`).
- [ ] **Feature graphic:** 1024 × 500 px, JPEG or 24-bit PNG (no alpha).
- [ ] **Phone screenshots:** 2–8, PNG/JPEG, sides between 320 and 3840 px, the long side **at most twice** the short side. Full-screen 1080 × 2400 device captures (20:9) exceed 2:1 — crop or render to 1080 × 1920 (9:16). At least 4 screenshots of ≥ 1080 px are needed to be eligible for featuring.
- [ ] Screenshots show the **current** UI of the release build (no removed features such as a cloud source), contain **no people** (sample photos included), and avoid neon cyan/magenta styling or music-note iconography.

> Asset specs are Google policy and change — re-check
> [Add preview assets to showcase your app](https://support.google.com/googleplay/android-developer/answer/9866151) before producing them.

---

## 6a. Usability Panel (before each release, on demand)

- [ ] Run the persona usability panel on the release build on a USB phone and read the
  report's trade-offs before tagging (`scripts/lab/README.md`, "Usability panel"). Not a CI
  gate: it records opinions for the maintainer to decide on, not a pass/fail result.

---

## 7. Ongoing Obligations (after launch)

- Keep the privacy policy, the Data Safety answers (§2) and the store listing (§5) in sync with app behaviour — any new permission, endpoint or SDK changes all three in the same change.
- **Target API:** Play requires staying within one year of the latest Android release; re-check `targetSdk` when a new Android version ships.
- **Monetisation** (ads, in-app purchases, paid tier) ends the non-trader status (§3) and invalidates the "no internet, no permissions" claims — review the legal consequences before the first line of code.
