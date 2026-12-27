# Changelog

What changed in each LR Reader release, newest first. The GitHub Releases
carry the same notes in English and Chinese, with the APK.

This file is generated from `fastlane/metadata/android/en-US/changelogs/` by
`scripts/changelog.py`; edit those files, not this one. Releases before 1.12.1
have no entry.

## 2.11.0

New:

- Resume unfinished books on My shelf. Organize reading queues separately for each server.
- Customize reading settings per book.
- Edit tags in batches, save searches as dynamic categories and check tankoubons for missing chapters.
- Check downloads and repair damaged pages.

Improved:

- Tag suggestions are faster. Page previews reuse local files and a disk cache. Finished downloads remember their size.

New backups require 2.11 or later. Older backups still import.

## 2.10.0

New:

- Explore your library by tag category in Statistics & analysis. Tap a tag to search the current server.

Fixed:

- Tag searches match exactly, including when using suggestions or several filters.
- Lists no longer go blank after sorting. Next archive respects Hide completed.
- Page turns need fewer redraws. Scrolling back in long strips and resuming after unlock keep your place.
- Backup and restore failures are reported more reliably.

## 2.9.0

Wide scans read well in portrait.

New:

- Split wide pages in portrait: one half at a time (off by default).
- Sideways spreads are straightened; rotate any page from its menu.
- Tankoubon contents show your page in the current volume.
- Clear search history from the search bar.
- Settings show the space downloads use.

Fixed:

- Downloads keep their order and label after a restart.
- Lower memory use on some high-colour pages.

## 2.8.0

Teal Ink theme, tighter cards, steadier reading.

New:

- Teal Ink look for Light and Dark; Black theme removed.
- Tighter gallery, history and download cards.
- Theme switch in the drawer.
- Tag translation suggestions can be turned off.
- Lock pattern works with TalkBack.

Fixed:

- Reading resumes at the exact spot in a long page.
- Tankoubon cards: real speed, steady page count.
- Tankoubon tags are its own.
- Long-strip covers show at once on restart.
- Search text centred.

## 2.7.0

Way back after a jump, drag-select, sharper strips.

New:

- After a jump in the reader, a button takes you back.
- Drag to select more items while in multi-select.

Fixed:

- Tall strips stay sharp in fit mode and after a fit change.
- Decimal episodes (12.5) sort by value; re-sort old tankoubons.
- Slow starts no longer open the server setup.
- Deleting a server also clears its cached images.
- A backup restore survives leaving the screen.

## 2.6.0

App language, tankoubon progress, reader fixes.

New:

- Set the app language in Android's settings.
- Screen readers describe pages, covers and ratings.

Fixed:

- Tankoubons reopen at your last page; offline progress syncs later.
- With fullscreen off, pages no longer sit under the status bar.
- Changing the app language no longer reports a crash.
- Editing a server hides the saved API key.
- Notification permission is asked on first download.
- Safer update checks and backup restores.

## 2.5.0

Tidier tankoubons and proper long-strip covers.

New:

- Creating a tankoubon puts members in episode order and suggests a name from their titles; tankoubons with a similar name are listed first.
- Adding to a tankoubon already in title order slots the new archive into place.
- Long-strip (webtoon) archives get a real cover cut from the page; "Set as cover" keeps the part on screen.

Fixed: a duplicated or missing row after merging into a tankoubon.

## 2.4.2

Instant unlock and steadier screens.

- Pattern unlock answers at once (the first unlock after updating takes a moment).
- Removed tagging with server plugins: the server offers no way to configure them from the app.

Fixed: tag filter, download filter/sort and multi-select lost on rotation; old data overwriting new on start; download failure reasons lost after restart; pages failing silently now offer retry.

## 2.4.1

Two-page reading and chapters.

- Two-page reading (Settings, off by default): side-by-side pages, cover alone, shift pairing.
- Chapter list in the reader to jump between chapters, kept for offline reading.
- Tag archives with the server's metadata plugins, with a preview.

Fixed: large download lists, mixed-up details across servers, end-of-book panel turning pages, tankoubon delete leftovers, hidden buttons.

## 2.4.0

Tankoubons are easier to browse and manage.

- Tankoubons page works like the library: grid/list, search, sort, long-press to batch download, sort members or delete.
- Adding to a tankoubon opens a searchable sheet: recent ones first, "2/3 already in it" marks, create from the typed name.
- New cover loader; the old cover cache is cleared once.

Fixed: vertical reading not resuming where you left off; a detail page that could keep loading forever.

## 2.3.0

A clearer reader and smoother navigation.

- Reader: tap the middle of the page for the menu, now with a top bar (title, page, direction, rotation, settings). Upper taps no longer open settings.
- Swipe back to preview where you go. No more "press back again to exit".
- Teal accent in the light theme; tag groups stand out.
- Loading lists and covers show placeholders; light haptics.

Fixed: clock under the status bar, FAB hiding the last row, Downloads pager clipped at large font.

## 2.2.0

Self-signed HTTPS and calmer downloads.

New: HTTPS servers with a self-signed certificate - check the fingerprint and trust it, or import your own CA under Settings > Privacy.

Downloads waiting for the network no longer keep the phone awake; interrupted downloads resume in their original order. Long download lists switch labels without stutter.

Fixed: leaving the server screen mid-connect no longer loses the result.

Updating straight from 1.x: re-enter your API keys and app lock.

## 2.1.0

Faster and steadier.

New: when the selected archives share no common name, a new tankoubon is pre-named after the first one.

Faster cold start. Long strip pages use far less graphics memory. Detail-page thumbnails no longer wait behind pages you scrolled past.

Switching servers no longer stops downloads, and every download stopped by the system can be retried.

Fixed: toolbar and buttons hidden behind the system bars on Android 15+; safer upload and download-list import.

## 2.0.0

Safer, steadier, Android 16 ready.

New: backup and restore of servers, history, favourites and progress; Share diagnostics (crash reports stay on your phone); predictive back; fingerprint unlock bound to your pattern.

Downloads retry server errors, repair damaged pages and pause when storage is full.

The reader uses less memory and keeps your page on rotation.

API keys move to a new encrypted store on first launch.

Many stability and security fixes.

## 1.27.1

Fixes for downloads and tags.

Downloads cut off by the system killing the app now come back as a "downloads were interrupted" prompt with a one-tap Resume.

Starting a download no longer strips tag namespaces (artist, language...), which skewed Reading statistics.

The Downloads page search now finds archives by tag (artist:name or just a value, comma-separated), keeps its results while downloads update, and shows the right count.

## 1.27.0

Reliability and security release from a full code audit (62 fixes).

App lock: can no longer be bypassed via Back, process restore, widgets or shortcuts; titles are hidden while locked; shake-to-reset is removed.

Downloads: cleanup and path-cache tools no longer delete or orphan downloads; same-titled archives get separate folders.

Tags and ratings are no longer corrupted on save; tankoubons resume at server progress.

Faster cold start, long lists and search suggestions.

## 1.26.0

Tankoubon detail page: a tankoubon now opens like a single archive (cover, rating, category, tags, members strip, page previews); member management moved to its sub-page.

Tankoubon tags are kept as the union of member tags and follow membership changes; static categories follow members into the tankoubon.

Batch/detail "add to tankoubon" merges rows into the tankoubon with an animation; long-press then slide to multi-select; set a tankoubon cover from any page.

## 1.25.0

Tankoubon members now read from and fill their own download directory while downloading, like standalone archives; offline, a partial member shows missing pages as errors. Member management gains "Sort by title" (episode-aware: 第N话/Vol/Ch, ranges, 上/中/下, 番外 last), "Reverse order", long-press "Auto-sort members" with Undo, and multi-select reordering (top/bottom/position/insert before/reverse/remove/cover) plus a drag handle. Batch add-to-tankoubon can create one.

## 1.24.1

A downloaded tankoubon is now one download unit: the progress notification carries the tankoubon name and whole-tank progress, the Downloads card counts every member from the first page, and "Download finished" fires once for the whole tankoubon instead of once per member.

## 1.24.0

Tankoubons now behave like one book. A downloaded tankoubon follows the server's membership: members added later fold into its card, missing ones show as "Incomplete" with a start control. The card has the same progress bar, start/stop and multi-select actions as any download. Members have no separate detail page: tapping one opens the whole tankoubon at that member, and their history rows merge into one. In the drawer, tap a tankoubon to read it; long-press for download, members and delete.

## 1.23.0

New: read an archive while it is still downloading. The reader uses the pages the download has already saved and fetches only the missing ones, writing them into the download folder so no page is downloaded twice; pages are now downloaded in reading order. New: download folders are named by the archive title only, without the ID prefix; existing folders are renamed once on the first launch after updating.

## 1.22.1

Fixed: tag translations (Chinese) now actually work with LANraragi tags. Artist, series/parody, category, language and namespace-less tags show their translated names on the detail page, in the list tag popup and in search suggestions. Translation data now comes from an actively maintained source and refreshes automatically. Requires a Chinese system language with "Show tag translations" enabled.

## 1.22.0

Fixes false "threat" warnings from some Chinese OEM security scanners (e.g. vivo): the app's internal identity has changed and the package no longer carries traces of the upstream project.

Note: after updating, re-add any pinned home-screen icon, the Continue Reading widget and pinned shortcuts once; history, downloads and server settings are kept.

Cleaned up legacy dead code.

## 1.21.1

Fixed:

- Category quick searches lost their name the next time the drawer opened (always, on non-Chinese locales); already-blanked entries now show the category name
- Pressing Enter on a hardware keyboard no longer sends the search twice

## 1.21.0

Category browsing improvements:

- Opening a category shows its name in the search bar instead of an internal id
- Type inside a category to search within it; the title reads "Category · keyword"
- Dynamic categories open the same way
- Saved category quick searches upgrade automatically; names fill in after the next visit to the categories page

## 1.20.1

Maintenance release: 12 small fixes from the 2026-08-04 audit.

- Auto-page-turn now honors the configured interval (was 2x)
- Reader: stale page decodes after exit are dropped, not cached
- Download completion notification no longer mixes counts across sessions
- Rating sync no longer overwrites other archive fields
- Fewer main-thread and disk-cache overheads on startup and lists
- Crash guards for settings return and download notifications

## 1.20.0

Tankoubon overhaul:

- Seamless whole-tank reading: a tankoubon opens as ONE book — global page numbers, page turns cross members in both directions with zero interruption, position resumes from history, shortcut and widget
- Whole-tank download: one tap downloads every member, shown as a single card in the downloads list; tap the card to read the whole tank offline. Already-downloaded members merge in without re-downloading

## 1.19.1

Tankoubon fixes:

- Overflow menu on the tankoubon detail page rendered as a blank white box; the entries are readable again
- Tankoubons built inside the app now get a cover automatically (first member's cover)
- Tankoubons whose cover was never generated server-side now show the first member's cover instead of the placeholder, and the app nudges the server to generate the real one
- Server-side cover changes now show up after reopening the tankoubon screens

## 1.19.0

Big performance & reliability release, ~29% smaller APK.

- Faster cold start; tag updates now check at most daily
- Smoother lists: no more rebind storms or thumbnail restarts
- Reader: fixed stuck spinners, leaks and resume races
- Fixed: "Reset reading progress" now actually works
- Fixed: app-lock could be bypassed from notifications
- Android 15: downloads pause gracefully at the 6h limit
- Removed: local archive import (entries are cleaned up)

## 1.18.4

Drawer refresh: brand header with app version and the active server (name · host:port), plus a theme-aware footer row for the theme toggle that renders correctly in Light/Dark/Black and no longer overflows small screens.

Language switching fixed: no more second restart interrupting you — the app returns straight to the settings screen with the new language applied.

Cleanup: ~40 unused legacy resources removed; fingerprint icon redrawn as a vector.

## 1.18.3

Cleanup release:

- Removed avatar / drawer background / display name customization — the drawer header is now a simple solid-color block. This also removes the crash when trying to change the avatar or background image.
- Dropped the image-cropper dependency; smaller APK
- Leftover customization data from older versions is cleaned up automatically

## 1.18.2

Performance release:

- Thumbnails now decode at view size and cache properly - much less memory and disk churn while scrolling
- Smoother download list: JSON parsing moved off the main thread, list refreshes rebind only changed rows
- Faster page loads in the reader and lower battery use (removed per-page disk flush)
- Faster bulk download/remove operations (single database transaction)
- Less per-request crypto and URL parsing overhead on all server calls

## 1.18.1

Fixed:

- Already-downloaded archives are no longer re-downloaded or wrongly marked as failed when the same server is set up with multiple connection profiles
- Locale-aware number formatting on the reading statistics page

Changed:

- App size reduced by about 14% (1.1 MB)
- First-run tutorial overlays removed
- Drawer header now uses a flat theme color

## 1.18.0

Added:

- Hide finished archives while browsing (Settings, LANraragi 0.9.8+)
- Per-server search history with delete and clear
- "Continue reading" launcher shortcut back to your last page
- Reading statistics page with tag preferences

Fixed:

- Download launcher shortcuts missing on some installs

## 1.17.5

Fixed:

- Hardened plain-HTTP protection: adding, editing and first-run server setup now ask for explicit consent before using cleartext HTTP, and API keys can no longer be sent to non-LAN hosts over HTTP
- Connection tests no longer disturb the active server configuration
- Server list colors now follow the in-app theme with readable contrast in every mode
- Duplicate prompts after switching apps and batch-result dialog glitches

Improved:

- Faster app startup

## 1.17.4

- Fixed: on the download list, a long gallery title no longer overlaps the page-progress counter (x/y) while it is downloading.

## 1.17.3

- Fixed: the tag editor now shows a delete (✕) button on every tag and category, so a single tap removes it — deleting no longer needs a hard-to-find long-press.

## 1.17.2

- New: the download progress bar now advances smoothly, byte by byte.
- Accessibility: the auto page-turn button now works with TalkBack, and small buttons in downloads, the reader and details meet the 48dp touch target.
- Fixed: an occasional details-page crash, a crash on failed list loads, wrong pages when resuming some archives, and stale text after a language change.
- Fixed: leaving the reader or stopping a download now cancels ongoing network requests right away.

## 1.17.1

- Improved: the multi-select batch action bar is now a cleaner, better-looking floating card.
- Improved: after a batch download you now see "Queued" instead of an ambiguous success dialog; a details list appears only when some items fail.

## 1.17.0

- New: Tankoubon support - browse, read, create and manage bound volumes (LANraragi 0.9.8+), with reading progress synced across volumes.
- New: finishing an archive offers the next one in your list, with optional swipe-through.
- New: long-press multi-select with batch download, category, tankoubon and delete actions.
- New: page stamps in the reader - bookmark pages with notes and jump between them.
- Improved: various stability fixes.

## 1.16.2

- Fixed: crashes when importing download records or local archives.
- Fixed: notification permission is now requested on Android 13+, with a sound when a download completes.
- Fixed: tag edits and ratings on cross-server archives no longer hit the wrong server.
- Fixed: dark theme following the system, and clipped layouts at large font sizes.
- Improved: friendlier network error messages, plus performance and stability fixes.

## 1.16.1

- Fixed: reading a downloaded archive is smooth again — no more stray loading screens between page turns.
- Fixed: the reader no longer jumps back to the start after you turn pages, and resumes on the right page.
- Fixed: partially-downloaded archives open correctly, and archives from another server read and sync as expected.

## 1.16.0

- New: uploading an archive now shows live progress, and archives already on the server are detected and skipped before the upload starts.
- New: delete an archive directly from its long-press menu.
- Fixed: search no longer crashes on some servers; manga page thumbnails were off by one; clearer messages when an upload or the server fails.

## 1.15.2

- Fixed: the app could crash on launch right after updating to 1.15.1. This hotfix resolves it.
- If your app keeps crashing after the 1.15.1 update, reinstall this version manually (in-app update can't recover a crash-on-launch).

## 1.15.1

- Fixed: HEIC/HEIF pages now load and download (they failed before).
- Fixed: auto page-turn now pauses when the app is backgrounded, instead of turning pages off-screen.
- Fixed: stopping or deleting a download no longer leaves it "failed" or revives a deleted one.
- Fixed: Delete and category edits now act on the archive's own server, not the active one.
- Fixed: gallery list no longer shows duplicate/skipped items; fixed a possible crash in detail view.

## 1.15.0

- New: when the network drops mid-download, the download now pauses and waits instead of failing, then resumes automatically — skipping pages already downloaded — once you're back online.
- New: "Network wait timeout" setting (Download settings) — how long a paused download waits before giving up (1/5/15/30 min, or never; default 5).
- New: downloads keep running with the screen off, and a banner on return flags any paused or timed-out downloads with one-tap retry.

## 1.14.2

- Fixed: the page-thumbnail preview grid on a gallery's detail page flickered while scrolling — already-loaded thumbnails would disappear and reload. They now stay put as you scroll.
- Under the hood: page thumbnails decode in RGB_565 and the preview cache is sized to the grid's scroll working set, so its LRU no longer evicts tiles that are still on screen.

## 1.14.1

- "Ignore this version" button in the update dialog: skip a release so auto-check stays silent for it. Manual "Check for updates" still re-surfaces it.
- Fix: the auto-check toggle now shows ON on a fresh install (it was rendering OFF while still running).
- Localization: HTTP error messages are now translated; plural forms fixed for ja/ko/zh/es/fr; outdated strings removed.
- Under the hood: androidx-ktx modernization + dead-code cleanup (lint baseline 1801 → 1157).

## 1.14.0

- In-app update checks: Settings → About → Check for updates queries GitHub Releases and shows release notes in a dialog.
- Auto-check toggle (default on). On cold start, newer releases surface as a Snackbar with "View" — no obtrusive popup.
- Tap "Update" to download the APK in-dialog (progress + cancel) before the system installer takes over. Canceling deletes the partial file.
- If "Install unknown apps" is off, opens Settings; auto-resumes install when you return.

## 1.13.0

- New: Page thumbnail grid on the archive detail page. See every page at a glance, tap any tile to jump into the reader, or use "Go to…" to skip to a specific page.
- Settings → Page thumbnail size now lets you pick Small / Middle / Large to fit your screen and content style.
- Tiles share a uniform 2:3 shape with smart crop (landscape scans letterbox instead of losing heads and feet), fade in as they load, and use a calmer palette so artwork stays the focus.

## 1.12.8

- Fix: cross-server archive's source-server badge used to flip to the active profile after a refresh, and the next refresh then routed to the wrong server, leaving the page stuck on a stale error. Source attribution and routing now stay correct.
- Smarter "source unavailable" message: when the source server is stopped (or its proxy responds 4xx on its behalf), the banner now reads "unreachable" instead of falsely claiming the archive was deleted.

## 1.12.7

- Cross-server downloads: tapping a cover from a server that isn't the active one used to fail with HTTP 400. The detail page now routes to the originating server automatically.
- Detail page renders local cache instantly so it never goes blank while live data loads.
- Friendlier messages when the source server is offline / has deleted the archive / has been removed, with a Retry button.
- New source-server badge in the detail header for cross-server items.

## 1.12.6

- Security: the pattern / fingerprint lock now re-prompts whenever the app returns from background. Previously, after one unlock the app stayed open until the process was killed.
- After unlock, the reader resumes on the same page you were on.
- Reader: the thin seam line between tiles in vertical-continuous mode is gone.

## 1.12.5

- Multi-server downloads share one list, with a badge marking each archive's source. Resume auto-routes to the right server.
- Changing the download folder no longer orphans existing archives. The reader still finds local files at their original path.
- Fixes: download list no longer blanks after a server switch; opening an unreachable archive shows an error instead of crashing.
- Database upgrade (schema v26, auto-migrates on first launch) and stability improvements.

## 1.12.4

- The 3-second cooldown on the Delete button is now optional — toggle "Delete confirmation countdown" in Settings → Privacy.
- After deleting an archive, the tile vanishes from the list with a smooth animation. No more manual pull-to-refresh, no more tapping back into a now-404 detail page.
- Long-strip scroll position now persists for downloaded archives. User-supplied avatar/background images are sample-decoded to prevent OOM crashes.
- API hardening + stability improvements.

## 1.12.3

- Long-strip / webtoon mode remembers your scroll position within a page — reopen a half-read long image right where you stopped, not at the top.
- Faster reader open: the first page decodes in the background the moment you tap, shrinking the loading placeholder. Parallel page decoding.
- Removed the black band between pages in long-strip mode for a seamless read. "Show page interval" now applies only to page-flip mode.
- Internal cleanup and stability improvements.

## 1.12.2

- Rating and favorite buttons on the gallery detail page now respond instantly, with automatic rollback if the server rejects the change.
- Database upgraded to schema v24 (downloads / history / favorites unified into one table). Migration runs automatically on first launch and preserves all data.
- Internal cleanup and stability improvements.

## 1.12.1

- Fixed a download speed regression. On networks where pages complete quickly, system notification throttling could silently throttle downloads to roughly half speed. Notification updates are now properly rate-limited and downloads run at full speed again.
- Internal cleanup and stability improvements.
