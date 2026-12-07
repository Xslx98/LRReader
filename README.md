# LR Reader

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-9%2B-brightgreen.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.3.21-purple.svg)](https://kotlinlang.org)

一个基于 EhViewer 阅读框架的 [LANraragi](https://github.com/Difegue/LANraragi) Android 客户端。

An Android client for [LANraragi](https://github.com/Difegue/LANraragi), built upon the EhViewer reading framework.

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="200" alt="Gallery List"/>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="200" alt="Gallery Grid"/>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" width="200" alt="Reader Menu"/>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="200" alt="Switch Server"/>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="200" alt="Settings"/>
</p>

---

## 📥 下载 | Download

| 渠道 / Channel | 链接 / Link |
|---|---|
| GitHub Releases | [最新版本 / Latest](https://github.com/Xslx98/LRReader/releases) |

> Release 仅提供 arm64-v8a APK（Android 9+）。应用内可自动检查并安装更新。
>
> Releases ship an arm64-v8a APK only (Android 9+). The app can check for and install updates itself.
>
> 签名证书 SHA-256 / Signing certificate SHA-256:
> `FA:C9:3B:C9:78:5A:35:B4:6D:33:96:87:29:93:34:81:AB:EC:50:E0:32:84:30:74:91:E8:C0:ED:11:D7:21:A8`
>
> 校验 / Check: `apksigner verify --print-certs LRReader-vX.Y.Z-arm64.apk`（Android SDK build-tools）应显示同一摘要（小写、无冒号）/ should print the same digest (lower case, no colons).
>
> 从 1.x 直接升级到 2.2 及以上版本时，旧版保存的 API Key 和图案应用锁无法再读取：应用会提示为每个服务器重新输入 API Key，并提醒重新设置图案。先升级到 2.0 或 2.1 再升级则不受影响。
>
> Updating straight from 1.x to 2.2 or later: API keys and the pattern lock saved by those versions can no longer be read. The app asks you to re-enter the API key for each server and to set the pattern again. Going through 2.0 or 2.1 first avoids this.

## 🚀 三步开始使用 | Get Started in Three Steps

LR Reader 是你自己 LANraragi 服务器的手机客户端，所以第一次打开需要告诉它服务器在哪、怎么进门。整个过程只要一两分钟。

LR Reader is a phone client for your own LANraragi server, so on first launch it needs to know where the server is and how to get in. It takes a minute or two.

**1. 填服务器地址 / Enter the server address**

打开 App 会看到引导页。在「服务器地址」里填 LANraragi 的地址和端口，比如 `192.168.1.100:3000`。不用写 `http://` 或 `https://`——App 会先试加密的 HTTPS；局域网地址连不上时会自动改用明文 HTTP，不再询问，并把该服务器标为「未加密（HTTP）」。如果想强制加密，就写上 `https://`，这样 App 只用 HTTPS，连不上就报错，绝不退回明文。如果从外网访问，建议把 LANraragi 放在支持 HTTPS 的反向代理后面。

The onboarding page opens on first launch. Put your LANraragi address and port in the server field, e.g. `192.168.1.100:3000`. No need to type `http://` or `https://` — the app tries encrypted HTTPS first and, for a LAN address, switches to plain HTTP automatically without asking, marking the server "Unencrypted (HTTP)". To require encryption, type `https://`: the app then uses HTTPS only and reports an error instead of falling back to plain HTTP. For access from outside your home, put LANraragi behind an HTTPS reverse proxy.

**2. 拿到 API Key / Get an API Key**

API Key 是 App 进入服务器的钥匙，在 LANraragi 网页端设置：

The API Key is what lets the app into your server. Set it in the LANraragi web UI:

1. 在电脑或手机浏览器打开 LANraragi，点右上角 **Admin Login** 登录。管理员密码默认是 `kamimamita`，登录后请尽快改掉。
   Open LANraragi in a browser and log in through **Admin Login**. The default admin password is `kamimamita` — change it once you are in.
2. 点 **Settings**，左侧选 **Security**，勾选 **Enable Password**（不勾的话看不到 API Key 这一栏）。
   Click **Settings**, pick **Security** on the left and tick **Enable Password** (the API Key field only appears when it is on).
3. 在 **API Key** 里填一串你自己想的字符（这不是登录密码，留空无效），点 **Save Settings**。
   Type any string of your choosing into **API Key** (it is not the login password, and an empty key does not work), then **Save Settings**.
4. 把这串字符填进 App 的「API Key」栏。
   Copy that string into the app's API Key field.

> 服务器没有开密码时，App 里的 API Key 可以留空。如果开了 **No-Fun Mode**，连看图都要密码，这时一定要填 Key。
>
> If your server has no password turned on, leave the key empty. With **No-Fun Mode** on, even reading needs a password, so the key is required.

**3. 测试并保存 / Test and save**

点「测试连接」，看到服务器名和版本就说明通了，再点保存。以后想连别的 LANraragi，在侧边抽屉的「切换服务器」里添加即可，每台服务器的 Key 都单独加密保存。

Tap **Test connection**; seeing the server name and version means you are in — then save. To add more LANraragi servers later, use **Switch Server** in the side drawer; each server keeps its own encrypted key.

## ✨ 功能特性 | Features

| 功能 / Feature | 说明 / Description |
|---|---|
| 🔍 **全功能搜索 / Full Search** | 关键词、分类筛选、排序、随机推荐 / Keywords, categories, sorting, random |
| 🕘 **搜索历史 / Search History** | 按服务器记录最近搜索，可逐条删除或一键清空 / Per-server recent searches with per-entry delete and clear-all |
| 🙈 **隐藏已读完 / Hide Finished** | 浏览时可过滤掉已读完的档案 / Optionally filter finished archives out of browsing (LANraragi 0.9.8+) |
| 🖼️ **长条漫封面 / Long-Strip Covers** | 服务器缩略图是细长条时，自动下载原页按卡片比例裁出封面（默认取顶部）；阅读器长按「设为封面」会记住当时屏幕上看到的那一段；档案和合订本都适用 / When the server thumbnail is a thin strip, the app fetches the original page and cuts a card-shaped cover from it (top by default); "Set as cover" in the reader keeps the part that was on screen; works for archives and tankoubons |
| 📖 **高性能阅读 / High-Performance Reader** | GL 渲染管线 + 按需解码 + 智能预加载 / GL rendering pipeline, on-demand decoding and smart preloading |
| 📖 **双页阅读 / Two-Page Reading** | 左右翻页模式下两页并排显示（设置「双页阅读」：关闭 / 仅横屏 / 始终，默认关闭）：从右往左时第一页在右边，跨页大图单独占一屏，两页一起缩放和拖动；可选首页单独显示，顶栏「配对错开一页」修正错位的书（按档案记住，合订本整本记一次），下次打开仍是同样的配对 / Two pages side by side in the left-right page modes (setting "Two-page reading": Off / Landscape only / Always, off by default): right to left puts the first page on the right, wide spreads take the whole screen, and both pages zoom and pan together; the first page can stand alone, and "Shift pairing by one" in the top bar fixes a misaligned book (remembered per archive, once per tankoubon), so it reopens on the same pairs |
| ⏭️ **跨档案续读 / Reader Continuation** | 读到末页自动衔接下一本，无需回列表 / End-of-book panel jumps straight to the next archive |
| ▶️ **继续阅读 / Continue Reading** | 桌面快捷方式一键回到上次阅读的档案与页码 / Launcher shortcut back to your last archive and page |
| 📚 **合订本 / Tankoubon** | 抽屉「合订本」即图库列表的合订本模式：同样的卡片与网格/列表，本地搜索，按名称/成员数/最近阅读排序，长按多选批量下载、整理成员顺序（可撤销）与删除；合订本像一本书：专属详情页（封面、评分、分类、标签、成员条、页面预览）；标签自动保持为成员标签的并集，静态分类随成员一起收录；任意页设为封面；新建时成员按话数排好，名称按标题相似度提取（保留多数成员共有的社团/作者），名称相近的已有合订本在选择列表置顶；加入已按标题排序的合订本时新成员自动插到对应位置；成员管理支持多选整理、拖动手柄与「按标题排序」（识别第N话/回/卷/章、Vol/Ch、范围、小数话数如 24.5、上/中/下，番外殿后，可撤销） / The drawer's Tankoubons is the library list in tank mode: same cards and grid/list, local search, sort by name / archive count / recently read, long-press for batch download, member sort (undoable) and delete; a tankoubon reads like one book: its own detail page (cover, rating, category, tags, member strip, page previews); tags kept as the union of member tags and static categories following members in; cover from any page; on create the members go in episode order and the name is suggested from title similarity (keeping a circle/artist most members share), with existing tanks of a similar name pinned in the picker; new members of a tank already in title order slot into place; member management with multi-select reordering, a drag handle and an undoable episode-aware "Sort by title" (decimal episodes like 24.5 included; LANraragi 0.9.8+) |
| 📕 **整本无缝阅读 / Seamless Tank Reading** | 合订本作为一本书阅读：全局页码、双向无缝跨成员翻页、阅读位置续读 / Read a whole tankoubon as one book: global page numbering, seamless page turns across members in both directions, resumable position (LANraragi 0.9.8+) |
| 📑 **章节目录 / Chapter List** | 阅读器顶栏打开目录，点一下跳到该章（章节来自服务器，LANraragi 0.9.70+）；合订本按成员列出并在成员下展开章节，没有章节的合订本也能按成员跳转；已下载的内容离线也能看目录 / Open the contents from the reader's top bar and jump to a chapter (chapters come from the server, LANraragi 0.9.70+); a tankoubon lists its members with their chapters nested, and jumps between members even without chapters; downloads keep their chapters offline |
| ↩️ **跳转后返回 / Back After a Jump** | 用目录、进度条或印章列表跳页后，进度条上方浮出一个小按钮，点一下回到跳转前的那一页（竖向模式回到原来的滚动位置），进度条上也标出那一页；翻页后按钮自动消失 / After a jump from the contents, the page slider or the stamp list, a small button above the slider takes you back to the page you left (to the same scroll position in vertical mode), and the slider marks that page; the button goes away once you turn a page |
| 📦 **合订本下载 / Tank Download** | 一键下载整个合订本，下载列表聚合为单卡片，点击即离线整本阅读；已下载成员自动并入零重复下载 / One-tap whole-tank download aggregated into a single card that opens the offline whole-tank session; already-downloaded members merge in with zero re-download (LANraragi 0.9.8+) |
| ⏬ **边下边读 / Read While Downloading** | 下载中的档案（含合订本成员）可直接阅读：已落盘页秒开，阅读器取回的页写入下载目录供下载器复用；离线时缺页显示错误页而非截断 / Read an archive (or tankoubon member) while it downloads: landed pages open instantly, pages fetched by the reader are written into the download directory for the worker to reuse; offline, missing pages show as errors instead of ending early |
| 🔖 **页面标注 / Page Stamps** | 阅读器内查看、放置、编辑页面标注 / View, place and edit per-page stamps in the reader (LANraragi 0.9.8+) |
| 🔄 **进度同步 / Progress Sync** | 阅读进度与服务器双向同步，跨设备续读；本地进度按服务器分开保存，离线时的进度联网后自动补发 / Two-way reading-progress sync with the server; local progress is kept per server, and progress made offline is sent once the network is back |
| 📊 **阅读统计 / Reading Stats** | 阅读量、分服务器统计与标签偏好分析 / Reading totals, per-server breakdown and tag-preference analysis |
| 🖼️ **页面预览 / Page Previews** | 详情页全页面缩略图网格，支持跳页与密度调节 / Per-page thumbnail grid on detail page with jump-to-page and configurable density |
| ⬇️ **离线下载 / Offline Download** | 后台下载整本档案，断点续传 + 断网自动等网恢复（等网期间不占用唤醒锁，省电）；失败原因显示在卡片和通知上，存储空间不足时整队暂停；打开阅读器时下载自动让路 / Background archive download with resume and automatic recovery after network loss (no wake lock is held while waiting for the network); failure reasons on the card and notification, the whole queue pauses when storage runs out, and downloads step aside while you read |
| ☑️ **多选批量 / Batch Operations** | 长按后滑动即可连续多选；多选中长按任意一行或在一行上横向滑动即可继续滑选，从已选行开始则连续取消，手指停在列表上下边缘时自动滚动：批量下载、加分类、加入合订本（可搜索的底部弹层：最近使用置顶、「已含 x/y」标记、输入名称直接新建，已在其中的档案自动跳过；带汇入动画）、清 NEW、删除 / Long-press then slide to select a run of rows; while selecting, long-press any row or swipe sideways on one to keep sliding (starting on a checked row clears the run), and the list scrolls when your finger rests at its top or bottom edge: batch download, categorize, add to tankoubon (a searchable bottom sheet: recent tanks first, "x/y already in it" marks, create straight from the typed name, existing members skipped; with a merge animation), clear-new, delete |
| 🏷️ **标签翻译 / Tag Translation** | 中文环境下自动翻译标签；搜索时可推荐数据集里的 E-Hentai 标签（外观设置中可关闭，只保留服务器标签与搜索历史） / Auto-translate tags in Chinese locale (EhTagDatabase); search can also suggest the dataset's E-Hentai tags (switch off in Appearance to keep only server tags and history) |
| ⭐ **档案评分 / Archive Rating** | 基于标签的 emoji 星级评分 / Tag-based emoji star rating |
| 📁 **分类管理 / Category Management** | 浏览、创建、编辑 LANraragi 分类 / Browse, create, edit LANraragi categories |
| 🔐 **安全认证 / Secure Auth** | API Key 用 Android 密钥库加密保存，只发给对应服务器；图案应用锁（至少 4 点、需二次确认，可用指纹）；明文 HTTP 服务器标注「未加密」；自签名 HTTPS 服务器可按指纹信任证书，或导入自己的 CA（只用于已添加的服务器） / API keys encrypted with the Android Keystore and sent only to their own server; pattern app lock (4+ dots, confirmed twice, fingerprint optional); plain-HTTP servers labelled "Unencrypted"; self-signed HTTPS servers can be trusted by certificate fingerprint, or through an imported CA of your own (used only for servers you add) |
| 💾 **备份与恢复 / Backup & Restore** | 把服务器（不含 API Key）、历史、收藏、阅读进度和设置导出为文件，恢复时与本机数据合并；文件仍在的下载会重新关联 / Export servers (without API keys), history, favourites, reading progress and settings to a file; restoring merges into the data on the device and re-links downloads whose files are still there |
| 🩺 **诊断信息 / Diagnostics** | 崩溃报告只存在本机；需要反馈时一键生成脱敏的诊断压缩包，由你决定分享给谁 / Crash reports stay on the device; when you need to report a problem, one tap builds a redacted diagnostics zip that you choose where to share |
| 🖥️ **多服务器 / Multi-Server** | 支持配置和切换多个 LANraragi 实例，跨服务器打开与下载 / Configure and switch between server instances, cross-server detail & download |
| 📤 **上传管理 / Upload** | 从设备上传档案 / 通过 URL 下载到服务器，实时进度 / Upload from device or by URL with live progress |
| 🗑️ **远程删除 / Remote Delete** | 服务器档案删除，带可选 3 秒确认倒计时 / Server-side deletion with optional 3-second confirmation cooldown |
| 🚀 **应用内更新 / In-App Update** | 自动检查 GitHub Releases，下载后校验大小、SHA-256 和签名证书再安装 / Auto-check GitHub Releases; the download is checked for size, SHA-256 and signing certificate before it is installed |
| 🌐 **10 种语言 / 10 Languages** | 中文简繁/粤语、日/韩/英/法/德/西/泰 / CJK + EN/FR/DE/ES/TH |
| 🌙 **深色模式 / Dark Mode** | 跟随系统主题；侧边抽屉底部两个色点一点即换浅色/深色，新主题从点击处圆形展开，点左侧进入「显示」设置 / Follows the system theme; switch Light / Dark from the two dots at the bottom of the drawer, with the new theme spreading out from the tap; tap the left side for Display settings |

> 兼容所有较新的 LANraragi 版本；页面标注、合订本、隐藏已读完等 0.9.8 新能力在旧版服务器上自动降级。
>
> Works with any reasonably recent LANraragi; 0.9.8-only capabilities (stamps, tankoubons, hide-finished) degrade gracefully on older servers.

## 🛠️ 构建 | Build

### 环境要求 | Requirements

| 工具 / Tool | 版本 / Version |
|---|---|
| Android Studio | 支持 AGP 8.13 的版本 / Any version supporting AGP 8.13 |
| JDK | 21+ |
| Android SDK | API 36 (compileSdk / targetSdk) |
| Kotlin | 2.3.21 (KSP 2.3.14) |
| Android 最低版本 / Min SDK | 9.0 (API 28) |

### 快速开始 | Quick Start

```bash
git clone https://github.com/Xslx98/LRReader.git
cd LRReader
```

构建 | Build:

```bash
# Debug APK（无需签名配置 / no signing setup needed）
./gradlew :app:assembleAppReleaseDebug

# 本地跑一遍 CI 的全部检查 / run every CI gate locally
bash scripts/ci-check.sh
```

Debug APK 位于 `app/build/outputs/apk/appRelease/debug/`。签名的 Release 包需要你自己的密钥，写在 `local.properties`（`RELEASE_STORE_FILE` 等四项），贡献代码不需要它。

The Debug APK lands in `app/build/outputs/apk/appRelease/debug/`. A signed release build needs your own key in `local.properties` (`RELEASE_STORE_FILE` and three more entries); you do not need it to contribute.

> 代码约定、测试要求与提交规范见 [CONTRIBUTING.md](CONTRIBUTING.md)，行为准则见 [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md)；安全问题请按 [SECURITY.md](SECURITY.md) 私下报告。各版本的更新内容见 [CHANGELOG.md](CHANGELOG.md)。
>
> See [CONTRIBUTING.md](CONTRIBUTING.md) for code conventions, tests and commit rules, and [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) for the code of conduct; report security problems privately as described in [SECURITY.md](SECURITY.md). What changed in each version is in [CHANGELOG.md](CHANGELOG.md).

## 🏗️ 技术栈 | Tech Stack

| 层 / Layer | 技术 / Technology |
|---|---|
| **语言 / Language** | Kotlin（应用代码 100%，含阅读器 GL 渲染框架）/ Kotlin (all app code, including the reader's GL rendering framework) |
| **网络 / Network** | OkHttp 4.12 + Kotlin Coroutines |
| **API 序列化 / Serialization** | kotlinx-serialization (all JSON) |
| **数据库 / Database** | Room 2.8 + KSP (schema v32, 多服务器复合主键 / composite key for multi-server state) |
| **图像加载 / Image Loading** | 封面与缩略图：Coil 3；阅读器页面：Android ImageDecoder（按目标尺寸采样）+ 轻量 JNI 辅助 / Covers and thumbnails: Coil 3; reader pages: platform ImageDecoder with target-size sampling + minimal JNI helpers |
| **安全 / Security** | Android Keystore + AES-GCM（API Key、图案锁 / API keys, pattern lock） |
| **构建 / Build** | Gradle + R8 |
| **质量门禁 / Quality Gates** | 单元测试（JUnit + Robolectric）、Android Lint、detekt、JaCoCo 覆盖率下限、Room schema 漂移检查、模拟器 Release 冒烟 / Unit tests (JUnit + Robolectric), Android Lint, detekt, JaCoCo coverage floor, Room schema drift check, emulator release smoke |
| **ABI** | Release: arm64-v8a · Debug: arm64-v8a + x86_64 |

## 📂 项目结构 | Project Structure

```
LRReader/
├── app/src/main/
│   ├── java/
│   │   └── com/lanraragi/reader/       # Business code (Kotlin)
│   │       ├── client/api/             # LANraragi REST client (LRRArchiveApi, LRRTankoubonApi, …)
│   │       ├── dao/                    # Room Database (AppDatabase.kt, schema v32)
│   │       ├── domain/                 # Domain models (Archive, …)
│   │       ├── download/               # Download subsystem (DownloadManager facade, worker)
│   │       ├── reading/                # Reader providers (streaming / local dir / hybrid / tankoubon)
│   │       ├── tankoubon/              # Tankoubon rules: member sorting, tag/category sync, retries
│   │       ├── backup/                 # Backup export / restore (JSON, merge)
│   │       ├── diagnostics/            # Local crash reports + share-diagnostics zip
│   │       ├── settings/               # Modular settings (Privacy, Network, Reading, …)
│   │       ├── stats/                  # Reading statistics + daily aggregate
│   │       ├── ui/                     # Activities, Scenes, ViewModels
│   │       └── ServiceRegistry.kt      # Module registry (network / data / coroutine …)
│   ├── res/                            # Resources (10 languages)
│   └── assets/                         # Open-source license page
├── framework/src/main/
│   ├── java/com/lanraragi/framework/   # Reader GL view system, scene stack, widgets (Kotlin, from EhViewer)
│   ├── cpp/                            # Minimal JNI helper (GL texture upload)
│   └── res/                            # Resources the framework itself reads
├── benchmark/                          # Macrobenchmarks + baseline-profile generator (run locally)
├── config/                             # detekt config, architecture rules (verifyArchitecture)
├── fastlane/metadata/android/          # Store metadata + per-release changelogs (source of CHANGELOG.md)
├── scripts/                            # ci-check.sh and the CI gate scripts
├── .github/                            # Workflows, issue / PR templates, Dependabot
├── CHANGELOG.md                        # Release notes, generated by scripts/changelog.py
├── CONTRIBUTING.md                     # Contributing guide
├── CODE_OF_CONDUCT.md                  # Contributor Covenant
├── SECURITY.md                         # Security policy (private reporting)
├── PRIVACY_POLICY.md                   # Privacy policy
├── NOTICE                              # Upstream credits
└── LICENSE                             # GPLv3
```

## 🙏 致谢 | Acknowledgments

本项目基于以下开源项目二次开发：

This project is built upon the following open-source projects:

| 项目 / Project | 作者 / Author | 许可证 / License |
|---|---|---|
| [EhViewer](https://github.com/seven332/EhViewer) | Hippo Seven | Apache 2.0 |
| [EhViewer_CN_SXJ](https://github.com/xiaojieonly/Ehviewer_CN_SXJ) | xiaojieonly (SXJ_LonelyDog) | GPLv3 |

### 依赖库 | Dependencies

- [AndroidX](https://developer.android.com/jetpack/androidx) (AppCompat, Room, RecyclerView, Biometric)
- [OkHttp](https://github.com/square/okhttp) - HTTP client
- [Coil](https://github.com/coil-kt/coil) - Cover and thumbnail loading
- [kotlinx-serialization](https://github.com/Kotlin/kotlinx.serialization) - JSON serialization
- [kotlinx-coroutines](https://github.com/Kotlin/kotlinx.coroutines) - Async programming

完整开源许可信息请查看应用内 **设置 - 关于 - 许可证**。

Full license details available in-app under **Settings - About - License**.

## 📜 许可证 | License

本项目基于 [GNU General Public License v3.0](LICENSE) 发布。

This project is licensed under the [GNU General Public License v3.0](LICENSE).

原始 EhViewer 代码基于 [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)。详见 [NOTICE](NOTICE)。

Original EhViewer code is licensed under [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0). See [NOTICE](NOTICE).
