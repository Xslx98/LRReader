# LR Reader

**简体中文** | [English](README.en.md)

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-9%2B-brightgreen.svg)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.3.21-purple.svg)](https://kotlinlang.org)

LR Reader 是 [LANraragi](https://github.com/Difegue/LANraragi) 的 Android 客户端：在手机上浏览、阅读和下载你自己服务器里的漫画。阅读器沿用 EhViewer 的 GL 渲染框架，按需解码并智能预加载页面。

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="200" alt="图库列表"/>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="200" alt="图库网格"/>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" width="200" alt="阅读器菜单"/>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="200" alt="切换服务器"/>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="200" alt="设置"/>
</p>

## 📥 下载

到 [GitHub Releases](https://github.com/Xslx98/LRReader/releases) 下载最新的 APK。安装包只提供 arm64-v8a 架构，需要 Android 9 及以上。装好之后，App 会自己检查并安装后续更新。

想确认安装包没被改过，可以用 Android SDK build-tools 里的 `apksigner` 核对签名证书：

```
apksigner verify --print-certs LRReader-vX.Y.Z-arm64.apk
```

输出的 SHA-256 摘要应当和下面这串一致（输出是小写、不带冒号）：

`FA:C9:3B:C9:78:5A:35:B4:6D:33:96:87:29:93:34:81:AB:EC:50:E0:32:84:30:74:91:E8:C0:ED:11:D7:21:A8`

> **从 1.x 升级的用户请注意**：直接从 1.x 升到 2.2 及以上版本时，旧版保存的 API 密钥和图案锁无法再读取，App 会提示你为每台服务器重新填写密钥，并重新设置图案。先升到 2.0 或 2.1 再继续升级，可以避免这个问题。

## 🚀 三步开始使用

LR Reader 连接的是你自己的 LANraragi 服务器，所以第一次打开时要告诉它两件事：服务器在哪里，以及进门的钥匙。整个过程一两分钟就够了。

### 1. 填写服务器地址

首次打开会进入引导页。在「服务器地址」里填 LANraragi 的地址和端口，例如 `192.168.1.100:3000`。

开头的 `http://` 或 `https://` 可以不写：App 会先尝试加密的 HTTPS；如果是局域网地址且 HTTPS 连不上，就自动改用明文 HTTP（不再询问），并把这台服务器标为「未加密（HTTP）」。如果你希望只走加密连接，就明确写上 `https://`，这样连不上时会直接报错，不会退回明文。

如果需要从外网访问，建议把 LANraragi 放在支持 HTTPS 的反向代理后面。

### 2. 设置 API 密钥

API 密钥是 App 访问服务器的凭证，在 LANraragi 网页端设置：

1. 用浏览器打开 LANraragi，点右上角的 **Admin Login** 登录。默认管理员密码是 `kamimamita`，登录后请尽快修改。
2. 进入 **Settings**，在左侧选 **Security**，勾选 **Enable Password**。不勾选的话，下面不会出现 API Key 这一项。
3. 在 **API Key** 里填一串你自己定的字符（它不是登录密码，也不能留空），然后点 **Save Settings**。
4. 回到 App，把同一串字符填进「API密钥」。

> 服务器没有开启密码时，App 里的 API 密钥可以留空。如果开了 **No-Fun Mode**，连浏览都需要密码，这时必须填写密钥。

### 3. 测试并保存

点「测试」，能看到服务器名称和版本号就说明连上了，再点「保存并连接」。

以后想添加别的 LANraragi 服务器，打开侧边抽屉里的「站点切换」即可。每台服务器的密钥都单独加密保存。

## ✨ 功能

较新的 LANraragi 版本都可以使用。页面标注、合订本、隐藏已读完等 0.9.8 才有的功能，在旧版服务器上会自动降级。

### 浏览与搜索

- 搜索结果右上角菜单或长按快捷搜索，均可将搜索表达式保存为服务器动态分类。确认前可以修改名称、表达式和置顶状态，原快捷搜索保持不变。
- **搜索**：关键词、分类筛选、多种排序，还能随机推荐。搜索历史按服务器分开保存，可以逐条删除；搜索框为空时，右侧按钮会变成清除历史，可一键清空。
- **隐藏已读完**：浏览时可以把已经读完的档案过滤掉（需要 LANraragi 0.9.8+）。
- **长条漫封面**：服务器生成的缩略图如果是一条细长条，App 会下载原页面，按卡片比例裁出封面（默认取顶部）。在阅读器里长按选「设为封面」，会记住你当时在屏幕上看到的那一段。档案和合订本都适用。原图超过内存预算时保留服务器缩略图。
- **页面预览**：详情页用缩略图网格列出全部页面，点一下就跳到那一页，网格密度可以调。超长预览会缩小，超过内存预算的缩略图不会加载。正文清晰度不受影响。下载列表点封面看详情，点书名阅读。已下载页面可离线预览。高级设置可清除或调整预览磁盘缓存，默认 128 MiB，实际容量受设备配额限制。切换服务器会保留各自的缓存，删除服务器时一并清除。
- **档案评分**：根据标签显示 emoji 星级评分。
- **标签翻译**：中文环境下自动翻译标签（数据来自 EhTagDatabase）。搜索时还能联想数据集里的 E-Hentai 标签；不需要的话可以在「显示」设置里关掉，只保留服务器标签和搜索历史。

### 阅读

- 阅读设置默认只修改当前档案或整本合订本。各项可单独跟随全局设置，也可固定当前值。点「全局设置」修改默认值。
- **流畅的阅读器**：GL 渲染、按需解码、智能预加载。
- **双页阅读**：左右翻页模式下两页并排显示，可在「双页阅读」设置中选择关闭、仅横屏或始终（默认关闭）。从右往左阅读时第一页在右侧，跨页大图独占一屏，两页同步缩放和拖动，首页也可以单独显示。若配对错位，点顶栏的「配对错开一页」即可修正；App 按档案记住这一设置（合订本整本记一次），下次打开保持同样的配对。
- **竖屏切分宽页**：打开「竖屏时切分宽页」后（默认关闭），左右翻页模式下竖屏阅读时，一张横向的双页扫描图会切成左右两半分别满屏显示，按阅读方向先看右半（从右往左）或左半，再翻到另一半；顶栏页码显示为「第 105 / 200 页 · 1/2」。长按页面可选「显示整页」或「切分此页」，这个选择随档案保存；横屏、条漫模式和双页阅读显示时整页显示。
  - **转正横放的跨页**：切分开启时，「转正横放的跨页」（默认开启）会把被转了 90° 存放的跨页（看起来是一张竖图，两页上下叠着横躺）逆时针转正，再按上面的方式切成两半。识别靠尺寸：竖页的宽高正好是同一本书里横向跨页的宽高对调，并且这样的横向跨页比同尺寸的竖页多，所以普通单页、封面和书脊不会被转。方向不对或识别错了，长按页面选「顺时针旋转」或「逆时针旋转」，在当前显示的基础上转 90°，这个选择随档案保存，合订本里设置的页和单独打开该档案时看到的一致。
- **跨档案续读**：读到最后一页时，直接接着读下一本，不用回到列表。
- **继续阅读**：桌面快捷方式，一点回到上次读的档案和页码。
- **章节目录**：从阅读器顶栏打开目录，点一下跳到对应章节（章节信息来自服务器，需要 LANraragi 0.9.70+）。合订本会按成员列出，并在成员下展开各自的章节；没有章节信息的合订本也能按成员跳转。正在读的那一本会显示本内页码（如 12 / 30）。已下载的内容离线时也能看目录。
- **跳转后返回**：通过目录、进度条或标注列表跳页后，进度条上方会出现一个小按钮，点一下就回到跳转前的那一页（竖向模式下回到原来的滚动位置），进度条上也会标出那一页。翻页之后按钮自动消失。
- **页面标注**：在阅读器里查看、添加和编辑页面标注（需要 LANraragi 0.9.8+）。
- **进度同步**：阅读进度与服务器双向同步，换台设备也能接着读。本地进度按服务器分开保存；断网时的进度会在联网后自动补发。
- **统计分析**：阅读量、各服务器的统计和偏好标签；按分类查看库里的标签分布，可筛选，点标签即搜索，还能列出缺内容标签的作品。

### 合订本

> 合订本功能需要 LANraragi 0.9.8+。

- **像图库一样浏览**：抽屉里的「合订本」就是图库列表的合订本模式，同样的卡片、网格和列表视图，支持本地搜索，可以按名称、成员数或最近阅读排序。长按多选后可以批量下载、整理成员顺序（可撤销）或删除。
- 在合订本详情菜单中点「检测缺集」，离线也能按标题检查同系列、同单位的集数空缺及疑似重复项。联网后可点缺集搜索同一服务器，核对候选封面、集数和作者，勾选后点「添加」才会修改成员。
- **像一本书一样阅读**：每个合订本都有自己的详情页，包括封面、评分、分类、标签、成员条和页面预览。阅读时全书统一页码，前后翻页无缝跨过成员边界，并且记得读到哪儿。封面可以取自任意一页。
- **标签与分类**：合订本的标签只属于它自己，不会自动合并成员的标签；成员的标签单独列出供查看。成员所在的静态分类会随成员一起收录进合订本。
- **自动整理**：新建合订本时自动按话数排序，并根据标题相似度提取名称（保留多数成员共有的社团或作者）；选择合订本时，名称相近的已有合订本会置顶显示。向已按标题排好序的合订本添加新成员时，会自动插入对应位置。
- **成员管理**：支持多选整理、拖动排序，以及可撤销的「按标题排序」。排序能识别第 N 话 / 回 / 卷 / 章、Vol / Ch、范围、小数话数（如 24.5）以及上 / 中 / 下，番外排在最后。
- **整本下载**：一键下载整个合订本，下载列表里合成一张卡片，点开就是离线的整本阅读。下载页随机阅读时，每张卡片被抽中的机会相同，抽到合订本会打开整本。已经下载过的成员直接并入，不会重复下载。

### 下载与离线

- **检查下载** 可检查全部下载或所选条目，合订本按成员检查。快速检查核对页码和文件头，深度检查还会尝试解码。中断后可从下载菜单继续。打开最近结果，确认后可单独修复损坏或缺失的页面。旧下载若缺少原始页序记录，仍可检查，但无法安全替换页面。

- **清理冗余目录**：在下载设置中逐项确认。归属未知的目录默认不选，标记无法读取的目录会跳过。删除前会重新核实目录归属。

- **离线下载**：在后台下载整本档案，支持断点续传；断网后会自动等网络恢复再继续，等待期间不占用唤醒锁，比较省电。失败原因会显示在卡片和通知上；存储空间不足时整个队列会暂停；打开阅读器时下载会自动让路。
- **边下边读**：正在下载的档案（包括合订本成员）可以直接打开阅读。已经下载好的页面秒开，阅读器自己取回的页面也会写进下载目录，下载器不必再下一遍。离线时，尚未下载的页面显示为错误页，整本书的页数不会因此被截断。
- **占用空间**：「设置 → 下载」显示下载列表里的档案（包括未下载完的）共占用多少空间、有几项，单位随大小自动切换。已完成的下载会保存测量结果，合订本按实际成员合计。无法测量的项目单列数量，按大小排序时始终排在最后。点「重新计算占用空间」可重新扫描，也可以取消。

### 多选批量操作

- 在档案或合订本列表多选后点「更多 → 编辑标签」，可以预览添加、移除或替换操作。管理成员时只修改选中成员。冲突项会跳过，失败项可以重新预览后重试。
- **滑动多选**：长按一行后继续滑动，即可连续选中多行。多选状态下，长按任意一行或在某一行上横向滑动，可以接着滑选；从已选中的行开始滑，则连续取消选中。手指停在列表上下边缘时，列表会自动滚动。
- **批量操作**：选中后可以批量下载、添加分类、加入合订本、清除 NEW 标记或删除。「加入合订本」会弹出可搜索的底部面板：最近用过的合订本排在前面，每项标出「已含 x/y」，也可以直接输入名称新建；已在合订本里的档案自动跳过，加入时还有汇入动画。

### 服务器与数据

- **多服务器**：可以添加多台 LANraragi 服务器并随时切换，也能跨服务器打开和下载档案。
- **分类管理**：浏览、创建和编辑 LANraragi 分类。
- **上传**：从手机上传档案到服务器，或让服务器通过 URL 下载，过程中显示实时进度。
- **远程删除**：删除服务器上的档案，可选 3 秒倒计时确认，防止误删。
- **备份与恢复**：把服务器列表（不含 API 密钥）、历史、收藏、阅读进度、书架、阅读队列和设置导出成一个文件。一次只能导出一份，需预留临时存储空间。导出和恢复的文件上限均为 128 MiB。导出失败后请丢弃空文件或不完整的文件。恢复时与本机已有数据合并，文件还在的下载也会重新关联上。反复导入也会保留较新的书架进度、队列编辑和手动移除记录。新版能恢复 v1 备份，导出的 v2 备份需要 2.11.0 或更高版本才能打开。同编号的合订本按服务器分别保存，已有的相同下载文件仍可复用。

### 安全与隐私

- **密钥加密**：API 密钥用 Android 密钥库加密保存，并且只会发给它所属的那台服务器。
- **应用锁**：图案锁至少 4 个点，设置时要确认两次，也可以用指纹解锁。
- **连接安全**：明文 HTTP 的服务器会标为「未加密（HTTP）」。使用自签名证书的 HTTPS 服务器，可以按证书指纹信任，也可以导入你自己的 CA（只用于你添加的服务器）。
- **诊断信息**：崩溃报告只保存在手机上。需要反馈问题时，一键生成脱敏后的诊断压缩包，分享给谁由你决定。
- **应用内更新**：自动检查 GitHub Releases，下载后先核对文件大小、SHA-256 和签名证书，全部通过才安装。

### 界面与语言

- **深色模式**：侧边抽屉底部有两个色点，点一下就切换浅色或深色，新主题会从点击处以圆形展开；点左侧进入「显示」设置。在「显示」设置里打开「深色跟随系统」，就能随系统自动切换。
- **10 种语言**：简体中文、繁体中文、粤语、日语、韩语、英语、法语、德语、西班牙语和泰语。

## 🛠️ 从源码构建

### 环境要求

| 工具 | 版本 |
|---|---|
| Android Studio | 支持 AGP 8.13 的版本 |
| JDK | 21+ |
| Android SDK | API 36（compileSdk / targetSdk） |
| Kotlin | 2.3.21（KSP 2.3.14） |
| 最低 Android 版本 | 9.0（API 28） |

### 快速开始

```bash
git clone https://github.com/Xslx98/LRReader.git
cd LRReader

# 构建 Debug APK（不需要签名配置）
./gradlew :app:assembleAppReleaseDebug

# 在本地跑一遍 CI 的全部检查
bash scripts/ci-check.sh
```

Debug APK 生成在 `app/build/outputs/apk/appRelease/debug/`。构建签名的 Release 包需要你自己的密钥，配置写在 `local.properties` 里（`RELEASE_STORE_FILE` 等四项）；参与开发不需要它。

> 代码约定、测试要求和提交规范见 [CONTRIBUTING.md](CONTRIBUTING.md)，行为准则见 [CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md)。发现安全问题请按 [SECURITY.md](SECURITY.md) 私下报告。各版本的更新内容见 [CHANGELOG.md](CHANGELOG.md)。

## 🏗️ 技术栈

| 层 | 技术 |
|---|---|
| **语言** | Kotlin（全部应用代码，包括阅读器的 GL 渲染框架） |
| **网络** | OkHttp 4.12 + Kotlin 协程 |
| **序列化** | kotlinx-serialization（所有 JSON） |
| **数据库** | Room 2.8 + KSP（schema v37，多服务器状态使用复合主键） |
| **图片加载** | 封面和缩略图用 Coil 3；阅读器页面用 Android ImageDecoder 按目标尺寸采样解码，辅以轻量 JNI 辅助库 |
| **安全** | Android Keystore + AES-GCM（API 密钥、图案锁） |
| **构建** | Gradle + R8 |
| **质量门禁** | 单元测试（JUnit + Robolectric）、Android Lint、detekt、JaCoCo 覆盖率下限、Room schema 漂移检查、模拟器上的 Release 冒烟测试 |
| **ABI** | Release：arm64-v8a；Debug：arm64-v8a + x86_64 |

## 📂 项目结构

```
LRReader/
├── app/src/main/
│   ├── java/com/lanraragi/reader/      # 业务代码（Kotlin）
│   │   ├── client/api/                 # LANraragi REST 客户端（LRRArchiveApi、LRRTankoubonApi……）
│   │   ├── server/                     # 服务器配置、连接选择、认证与明文拦截
│   │   ├── dao/                        # Room 数据库（AppDatabase.kt，schema v37）
│   │   ├── domain/                     # 领域模型（Archive……）
│   │   ├── download/                   # 下载子系统（DownloadManager 门面、worker）
│   │   ├── reading/                    # 阅读器数据源（在线流式 / 本地目录 / 混合 / 合订本）
│   │   ├── tankoubon/                  # 合订本规则：成员排序、分类同步、名称提取
│   │   ├── backup/                     # 备份导出与恢复（JSON，合并导入）
│   │   ├── diagnostics/                # 本地崩溃报告与诊断压缩包
│   │   ├── settings/                   # 按模块拆分的设置（隐私、网络、阅读……）
│   │   ├── stats/                      # 阅读统计、按日汇总与库标签统计
│   │   ├── ui/                         # Activity、Scene、ViewModel
│   │   └── ServiceRegistry.kt          # 模块注册表（网络 / 数据 / 协程……）
│   ├── res/                            # 资源（10 种语言）
│   └── assets/                         # 开源许可页面
├── framework/src/main/
│   ├── java/com/lanraragi/framework/   # 阅读器 GL 视图系统、Scene 栈、通用控件（Kotlin，源自 EhViewer）
│   ├── cpp/                            # 极简 JNI 辅助（GL 纹理上传）
│   └── res/                            # 框架自身使用的资源
├── benchmark/                          # Macrobenchmark 与 baseline profile 生成（本地运行）
├── config/                             # detekt 配置、架构规则（verifyArchitecture）
├── fastlane/metadata/android/          # 商店元数据与各版本更新说明（CHANGELOG.md 由此生成）
├── scripts/                            # ci-check.sh 与各项 CI 检查脚本
├── .github/                            # 工作流、Issue / PR 模板、Dependabot
├── CHANGELOG.md                        # 更新日志，由 scripts/changelog.py 生成
├── CONTRIBUTING.md                     # 贡献指南
├── CODE_OF_CONDUCT.md                  # 行为准则（Contributor Covenant）
├── SECURITY.md                         # 安全策略（私下报告）
├── PRIVACY_POLICY.md                   # 隐私政策
├── NOTICE                              # 上游项目署名
└── LICENSE                             # GPLv3
```

## 🙏 致谢

本项目在以下开源项目的基础上开发：

| 项目 | 作者 | 许可证 |
|---|---|---|
| [EhViewer](https://github.com/seven332/EhViewer) | Hippo Seven | Apache 2.0 |
| [EhViewer_CN_SXJ](https://github.com/xiaojieonly/Ehviewer_CN_SXJ) | xiaojieonly (SXJ_LonelyDog) | GPLv3 |

### 依赖库

- [AndroidX](https://developer.android.com/jetpack/androidx)（AppCompat、Room、RecyclerView、Biometric）
- [OkHttp](https://github.com/square/okhttp)：HTTP 客户端
- [Coil](https://github.com/coil-kt/coil)：封面和缩略图加载
- [kotlinx-serialization](https://github.com/Kotlin/kotlinx.serialization)：JSON 序列化
- [kotlinx-coroutines](https://github.com/Kotlin/kotlinx.coroutines)：异步编程

完整的开源许可信息可以在 App 的 **设置 → 更新与支持 → 开源许可** 中查看。

## 📜 许可证

本项目以 [GNU General Public License v3.0](LICENSE) 发布。原始 EhViewer 代码采用 [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)，详见 [NOTICE](NOTICE)。
