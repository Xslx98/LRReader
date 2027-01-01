# LR Reader

[简体中文](README.md) | **English**

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-9%2B-brightgreen.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.3.21-purple.svg)](https://kotlinlang.org)

LR Reader is an Android client for [LANraragi](https://github.com/Difegue/LANraragi) that lets you browse, read and download the comics on your own server from your phone. The reader is built on EhViewer's GL rendering framework, with on-demand decoding and smart page preloading.

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="200" alt="Library list"/>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="200" alt="Library grid"/>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" width="200" alt="Reader menu"/>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="200" alt="Switch server"/>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="200" alt="Settings"/>
</p>

## 📥 Download

Get the latest APK from [GitHub Releases](https://github.com/Xslx98/LRReader/releases). It is built for arm64-v8a only and needs Android 9 or later. Once installed, the app checks for updates and installs them itself.

To make sure an APK hasn't been tampered with, check its signing certificate with `apksigner` from the Android SDK build-tools:

```
apksigner verify --print-certs LRReader-vX.Y.Z-arm64.apk
```

The SHA-256 digest it prints should match this one (it prints lower case, without colons):

`FA:C9:3B:C9:78:5A:35:B4:6D:33:96:87:29:93:34:81:AB:EC:50:E0:32:84:30:74:91:E8:C0:ED:11:D7:21:A8`

> **Upgrading from 1.x?** If you go straight from 1.x to 2.2 or later, the API keys and pattern lock saved by the old version can't be read anymore: the app asks you to enter the key for each server again and to set a new pattern. Updating to 2.0 or 2.1 first avoids this.

## 🚀 Get started in three steps

LR Reader talks to your own LANraragi server, so on first launch it needs two things: where the server is, and the key to get in. It takes a minute or two.

### 1. Enter the server address

The first launch opens a setup page. Type your LANraragi address and port into the server URL field, for example `192.168.1.100:3000`.

You can leave out `http://` or `https://`. The app tries encrypted HTTPS first; if that fails for a LAN address, it switches to plain HTTP without asking and marks the server "Unencrypted (HTTP)". If you want encryption only, type `https://` explicitly: the app then reports an error instead of falling back to plain HTTP.

To reach your server from outside your home, put LANraragi behind a reverse proxy that serves HTTPS.

### 2. Set up an API key

The API key is what lets the app into your server. You set it in the LANraragi web interface:

1. Open LANraragi in a browser and sign in with **Admin Login** at the top right. The default admin password is `kamimamita`; change it as soon as you're in.
2. Go to **Settings**, choose **Security** on the left and tick **Enable Password**. The API Key field only appears once this is on.
3. Type a string of your own choosing into **API Key** (it isn't your login password, and it can't be empty), then click **Save Settings**.
4. Enter the same string in the app's **API Key** field.

> If your server has no password turned on, you can leave the key empty in the app. With **No-Fun Mode** on, even browsing needs a password, so the key is required.

### 3. Test and save

Tap **Test**. If you see the server name and version, you're connected; tap **Save & Connect**.

To add more LANraragi servers later, open **Switch Server** in the side drawer. Each server's key is encrypted and stored separately.

## ✨ Features

Works with any reasonably recent LANraragi. Features new in 0.9.8, such as page stamps, tankoubons and hide finished, degrade gracefully on older servers.

### Browsing and search

- Use the search results overflow menu or long-press a quick search to save a dynamic category on the selected server. Review the name, raw expression and pin before saving. Local quick searches are preserved.
- **Search**: keywords, category filters, several sort orders and a random pick. Search history is kept per server, and you can delete entries one by one or, while the search field is empty, clear them all with the button on its right.
- **Hide finished**: filter archives you've finished out of the library (LANraragi 0.9.8+).
- **Long-strip covers**: when the server's thumbnail is a thin strip, the app downloads the original page and crops a card-shaped cover from it (from the top by default). Long-press in the reader and choose **Set as cover** to keep the part that was on screen. Works for archives and tankoubons. Oversized originals fall back to the server thumbnail.
- **Page previews**: tap a thumbnail in the adjustable detail grid to jump to that page. Very long previews are downsampled. Thumbnails over the memory budget are skipped. Reader resolution is unchanged. Tap a cover in Downloads to open details, including offline previews of downloaded pages. Tap the row to read. Advanced settings control the private preview cache (128 MiB by default, subject to available quota). Switching servers keeps isolated previews. Clearing previews or deleting the profile removes them.
- **Ratings**: tag-based emoji star ratings.
- **Tag translation**: tags are translated automatically when the app runs in Chinese (data from EhTagDatabase). Search can also suggest E-Hentai tags from the dataset; turn that off in **Display** settings to keep only server tags and your history.

### Reading

- **Automatic direction**. In Settings → Read → Reading direction, choose separate modes for standard manga, long strips and unknown books. Fresh installs enable this by default. Upgrades retain the previous direction. Book pins and manual types take priority, followed by reliable page dimensions, category rules and tags. Extra checks use unmetered networks by default and can be disabled. Direction stays fixed while reading. Opening the toolbar manually can show an undoable suggestion. Mute suggestions for one book or all books.
- Reading settings apply to the current archive or whole tank. Each option can follow the global default or pin a value. Open Global settings to edit the defaults.
- **A fast reader**: GL rendering, on-demand decoding and smart preloading.
- **Two-page reading**: show two pages side by side in the left-to-right and right-to-left page modes (set **Two-page reading** to Off, Landscape only or Always; off by default). Right-to-left puts the first page on the right, wide spreads take the full screen, and both pages zoom and pan together. You can keep the first page on its own, and fix off-by-one pairs with **Shift pairing by one** in the top bar; the app remembers that per archive (once for a whole tankoubon), so the book reopens with the same pairs.
- **Split wide pages in portrait**: with **Split wide pages in portrait** on (off by default), a two-page scan read in portrait in the page modes shows as two full-screen halves, right half first for right-to-left reading (left half first otherwise), and the top bar reads "Page 105 / 200 · 1/2". Long-press a page for **Show whole page** or **Split page**; the choice is kept with the archive. Landscape, the long strip and two-page spreads show such pages whole.
  - **Straighten sideways spreads**: while splitting is on, **Straighten sideways spreads** (on by default) turns a two-page spread that was stored turned by 90° (it looks like a tall page with the two pages lying on their side, one above the other) counter-clockwise, then splits it as above. It is recognised by size: the page is a landscape spread of the same book with width and height swapped, and the book has more such landscape spreads than portrait pages of that size, so ordinary pages, covers and spines are left alone. If a page turns the wrong way or should not turn, long-press it for **Rotate clockwise** or **Rotate counter-clockwise**, a quarter turn from how it shows now. The choice is kept with the archive, so a page set inside a tankoubon shows the same when the archive is read on its own.
- **Reader continuation**: at the last page, carry straight on to the next archive without going back to the list.
- **Continue reading**: a launcher shortcut takes you back to the archive and page you were last on.
- **Chapter list**: open the contents from the reader's top bar and tap a chapter to jump to it (chapters come from the server, LANraragi 0.9.70+). A tankoubon lists its members with their chapters nested underneath, and you can jump between members even when there are no chapters. The member you are reading shows your page inside it (for example 12 / 30). Downloads keep their chapter list offline.
- **Back after a jump**: after jumping from the contents, the page slider or the stamp list, a small button appears above the slider; tap it to return to the page you left (or the same scroll position in vertical mode). The slider marks that page too. The button goes away once you turn a page.
- **Page stamps**: view, place and edit page stamps in the reader (LANraragi 0.9.8+). The stamp list shows a preview of each page’s first stamp as it loads.
- **Progress sync**: reading progress syncs both ways with the server, so you can pick up on another device. Local progress is kept per server, and progress made offline is sent once you're back online.
- **Statistics**: reading totals, a per-server breakdown and the tags you prefer; the tags of your library by category, with a filter, where a tap on a tag searches it, and a list of the archives without content tags.

### My shelf

- **Continue reading** sorts books by your last page turn or scroll. Search, show only offline books or switch to a grid. A whole tankoubon is one book. Finished books leave the shelf and reappear on rereading. Dismissing a book keeps its position. Removing history also dismisses those books. Clearing history leaves queues intact.
- **Reading queues** belong to one server. Add books from the library, tankoubons, details, history, downloads or shelf. Select downloads from one server at a time. Create lists, drag to reorder, copy or move a selection, or download an entire queue. You can clear the built-in Later queue.
- Resume skips finished books. Replay starts from the beginning. Turn past the end of a book to continue or return to the queue. Retry or skip a book if it is unavailable.

### Tankoubons

> Tankoubons need LANraragi 0.9.8+.

- **Browse them like the library**: **Tankoubons** in the drawer is the library list in tankoubon mode, with the same cards, grid and list views, local search, and sorting by name, member count or recently read. Long-press to select several for batch download, member reordering (undoable) or deletion.
- Choose **Check for missing chapters** in the detail menu to find gaps and possible duplicates from marked titles, even offline. Online, tap a gap to search the same server. Review covers, numbers and matching artists, then select candidates and press **Add** to change membership.
- **Read them like one book**: each tankoubon has its own detail page with cover, rating, categories, tags, a member strip and page previews. When you read, pages are numbered across the whole book, page turns flow across member boundaries in both directions, and your position is remembered. Any page can become the cover.
- **Tags and categories**: a tankoubon's tags are its own; members' tags are never merged into it, and they are shown separately for reference. Static categories its members belong to are added to the tankoubon along with them.
- **Sensible defaults**: creating a tankoubon sorts its members by episode and suggests a name from their shared title text (keeping a circle or artist most members share). Existing tankoubons with similar names are pinned to the top of the picker, and new members added to a title-sorted tankoubon slot into place automatically.
- **Member management**: multi-select reordering, a drag handle, and an undoable **Sort by title** that understands episode, volume and chapter numbers (Vol/Ch, ranges, decimals like 24.5 and 上/中/下 part markers included), with extras placed last.
- **Whole-book downloads**: download a whole tankoubon in one tap. It shows as a single card in the download list and opens as one offline book. Random reading in Downloads gives each card an equal chance and opens the whole book if it picks a tankoubon. Members you've already downloaded are reused, never downloaded twice.

### Downloads and offline reading

- **Check downloads** scans all or selected books, including individual members of a tankoubon. Quick checks page numbers and file headers. Deep also tries decoding. Resume interrupted checks from the Downloads menu. Open the latest results to confirm repairs of missing or damaged pages. Older downloads without a record of the original page order can be checked, but cannot be safely repaired in place.

- **Download cleanup** lets you review individual folders in Download settings. Unverified folders start unchecked. Folders with unreadable markers are skipped. Ownership is checked again before deletion.

- **Offline downloads**: whole archives download in the background and resume where they left off. After a network drop the app waits for the connection to come back and carries on, without holding a wake lock while it waits. Failure reasons show on the card and in the notification; the whole queue pauses when storage runs out; and downloads step aside while you're reading.
- **Read while downloading**: open an archive (or a tankoubon member) that's still downloading. Pages already on disk open instantly, and pages the reader fetches itself are saved to the download folder so the downloader doesn't fetch them again. Offline, pages that haven't arrived yet show as errors rather than cutting the book short.
- **Storage used**: **Settings → Download** shows how much space the archives in your download list take (unfinished ones included) and how many there are, in a unit that fits the size. Finished downloads retain their measurements. Tank cards sum their members. Unmeasured items are counted separately and sort last in either direction. Tap **Recalculate storage usage** to rescan, or cancel during the scan.

### Batch selection

- Choose More → Edit Tags to preview additions, removals or replacements. Tank edits affect the tank itself. In Manage members, only selected archives change. Conflicts are skipped and failed items can be reviewed again.
- **Slide to select**: long-press a row and keep sliding to select a run of rows. While selecting, long-press any row or swipe sideways on one to slide-select again; starting on a row that's already selected clears the run instead. Hold your finger near the top or bottom edge of the list to auto-scroll.
- **Batch actions**: download, add to a category, add to a tankoubon, clear NEW marks or delete. **Add to Tankoubon** opens a searchable bottom sheet: recently used tankoubons come first, each shows how much of the selection it already holds ("x/y already in it"), and you can create a new one straight from the name you type. Archives that are already members are skipped, and a short animation shows them merging in.

### Servers and data

- **Multiple servers**: add several LANraragi servers and switch between them at any time; open and download archives across servers.
- **Categories**: browse, create and edit LANraragi categories.
- **Upload**: upload archives from your phone, or have the server download one from a URL, with live progress.
- **Remote delete**: delete archives on the server, with an optional 3-second countdown to prevent accidental deletion.
- **Backup and restore**: export your server list (without API keys), history, favorites, reading progress, shelf, reading queues and settings to a file. Exports run one at a time and need temporary space for the backup. Both export and restore have a 128 MiB limit. If an export fails, discard the empty or incomplete file. Restoring merges with what's already on the device and re-links downloads whose files are still there. Newer shelf activity, queue edits and explicit removals survive repeated restores. Imports support v1, v2 and v3. New v3 exports include manual types, rules and mute settings. Older builds cannot import them. Detection caches stay on the device. Tankoubons with the same ID on different servers keep separate groups and can reuse downloaded files.

### Security and privacy

- **Encrypted keys**: API keys are encrypted with the Android Keystore and only ever sent to the server they belong to.
- **App lock**: a pattern lock of at least 4 dots, confirmed twice when you set it, with optional fingerprint unlock.
- **Connection safety**: plain-HTTP servers are labeled "Unencrypted (HTTP)". For HTTPS servers with self-signed certificates, trust the certificate by its fingerprint or import your own CA (used only for servers you add).
- **Diagnostics**: crash reports stay on your phone. When you need to report a problem, one tap builds a redacted diagnostics zip, and you decide who gets it.
- **In-app updates**: the app checks GitHub Releases and verifies each download's size, SHA-256 and signing certificate before installing it.

### Appearance and languages

- **Dark mode**: two color dots at the bottom of the side drawer switch between Light and Dark with one tap, and the new theme spreads out in a circle from where you tapped; tap the left side to open **Display** settings. Turn on **Follow system dark mode** there to switch automatically with the system.
- **10 languages**: English, Simplified Chinese, Traditional Chinese, Cantonese, Japanese, Korean, French, German, Spanish and Thai.

## 🛠️ Building from source

### Requirements

| Tool | Version |
|---|---|
| Android Studio | Any version that supports AGP 8.13 |
| JDK | 21+ |
| Android SDK | API 36 (compileSdk / targetSdk) |
| Kotlin | 2.3.21 (KSP 2.3.16) |
| Minimum Android version | 9.0 (API 28) |

### Quick start

```bash
git clone https://github.com/Xslx98/LRReader.git
cd LRReader

# Debug APK (no signing setup needed)
./gradlew :app:assembleAppReleaseDebug

# Run every CI check locally
bash scripts/ci-check.sh
```

The debug APK lands in `app/build/outputs/apk/appRelease/debug/`. A signed release build needs your own key, configured in `local.properties` (`RELEASE_STORE_FILE` and three more entries); you don't need it to contribute.

> See [CONTRIBUTING.md](CONTRIBUTING.md) for code conventions, tests and commit rules, and [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) for the code of conduct. Please report security problems privately as described in [SECURITY.md](SECURITY.md). What changed in each version is in [CHANGELOG.md](CHANGELOG.md).

## 🏗️ Tech stack

| Layer | Technology |
|---|---|
| **Language** | Kotlin (all app code, including the reader's GL rendering framework) |
| **Network** | OkHttp 4.12 + Kotlin coroutines |
| **Serialization** | kotlinx-serialization (all JSON) |
| **Database** | Room 2.8 + KSP (schema v38, composite keys for per-server state) |
| **Image loading** | Coil 3 for covers and thumbnails; reader pages use the platform ImageDecoder with target-size sampling, plus a tiny JNI helper |
| **Security** | Android Keystore + AES-GCM (API keys, pattern lock) |
| **Build** | Gradle + R8 |
| **Quality gates** | Unit tests (JUnit + Robolectric), Android Lint, detekt, JaCoCo coverage floors, Room schema drift check, release smoke test on an emulator |
| **ABI** | Release: arm64-v8a; Debug: arm64-v8a + x86_64 |

## 📂 Project structure

```
LRReader/
├── app/src/main/
│   ├── java/com/lanraragi/reader/      # App code (Kotlin)
│   │   ├── client/api/                 # LANraragi REST client (LRRArchiveApi, LRRTankoubonApi, …)
│   │   ├── server/                     # Server profiles, connection choice, auth and cleartext interceptors
│   │   ├── dao/                        # Room database (AppDatabase.kt, schema v38)
│   │   ├── domain/                     # Domain models (Archive, …)
│   │   ├── download/                   # Download subsystem (DownloadManager facade, worker)
│   │   ├── reading/                    # Reader page sources (streaming / local folder / hybrid / tankoubon)
│   │   ├── tankoubon/                  # Tankoubon rules: member order, category sync, name suggestions
│   │   ├── backup/                     # Backup export and restore (JSON, merge)
│   │   ├── diagnostics/                # Local crash reports and the diagnostics zip
│   │   ├── settings/                   # Settings split by module (Privacy, Network, Reading, …)
│   │   ├── stats/                      # Reading statistics, daily totals and library tags
│   │   ├── ui/                         # Activities, scenes, ViewModels
│   │   └── ServiceRegistry.kt          # Module registry (network / data / coroutines …)
│   ├── res/                            # Resources (10 languages)
│   └── assets/                         # Open-source license page
├── framework/src/main/
│   ├── java/com/lanraragi/framework/   # Reader GL view system, scene stack, widgets (Kotlin, from EhViewer)
│   ├── cpp/                            # Minimal JNI helper (GL texture upload)
│   └── res/                            # Resources the framework itself uses
├── benchmark/                          # Macrobenchmarks and baseline-profile generator (run locally)
├── config/                             # detekt config, architecture rules (verifyArchitecture)
├── fastlane/metadata/android/          # Store metadata and per-release changelogs (source of CHANGELOG.md)
├── scripts/                            # ci-check.sh and the CI check scripts
├── .github/                            # Workflows, issue / PR templates, Dependabot
├── CHANGELOG.md                        # Release notes, generated by scripts/changelog.py
├── CONTRIBUTING.md                     # Contributing guide
├── CODE_OF_CONDUCT.md                  # Contributor Covenant
├── SECURITY.md                         # Security policy (private reporting)
├── PRIVACY_POLICY.md                   # Privacy policy
├── NOTICE                              # Upstream credits
└── LICENSE                             # GPLv3
```

## 🙏 Acknowledgments

LR Reader is built on these open-source projects:

| Project | Author | License |
|---|---|---|
| [EhViewer](https://github.com/seven332/EhViewer) | Hippo Seven | Apache 2.0 |
| [EhViewer_CN_SXJ](https://github.com/xiaojieonly/Ehviewer_CN_SXJ) | xiaojieonly (SXJ_LonelyDog) | GPLv3 |

### Libraries

- [AndroidX](https://developer.android.com/jetpack/androidx) (AppCompat, Room, RecyclerView, Biometric): Android support libraries
- [OkHttp](https://github.com/square/okhttp): HTTP client
- [Coil](https://github.com/coil-kt/coil): cover and thumbnail loading
- [kotlinx-serialization](https://github.com/Kotlin/kotlinx.serialization): JSON serialization
- [kotlinx-coroutines](https://github.com/Kotlin/kotlinx.coroutines): asynchronous programming

Full license details are in the app under **Settings → About → License**.

## 📜 License

LR Reader is released under the [GNU General Public License v3.0](LICENSE). The original EhViewer code is under the [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0); see [NOTICE](NOTICE).
