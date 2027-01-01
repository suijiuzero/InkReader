# 墨阅 · Ink Reader

本地阅读、整理书籍与批注的安卓电子书阅读器。支持离线使用，可选开启 Wi-Fi 传书或配对电脑朗读。
An Android reader for local books and annotations, with optional Wi-Fi transfer and paired computer voices.

[![License: Apache 2.0](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![Android](https://img.shields.io/badge/Android-7.0%2B%20(API%2024)-brightgreen.svg)](https://developer.android.com/)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0-purple.svg)](https://kotlinlang.org/)
[![Compose](https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4.svg)](https://developer.android.com/jetpack/compose)
[![Version](https://img.shields.io/badge/version-1.20.4-orange.svg)](CHANGELOG.md)

[简体中文](#简体中文) ｜ [English](#english)

## 简体中文

当前版本 **1.20.4（versionCode 80）**。不需要账号，没有广告。书籍解析、正文、批注和阅读进度保存在本机。界面与应用内说明支持简体中文、English、日本語；部分电脑语音控件仍使用中文标签。

### 主要功能

- **书架与封面**：继续阅读、网格／列表、书名／作者搜索、阅读状态筛选与分组。「我的书架」旁可按最近阅读、最近导入、书名或进度排序；「＋」展开新建、导入与 Wi-Fi 传书。分组封面按书籍数量排布，默认书籍封面提供十二种离线构图、四组配色。
- **六种格式**：TXT、DOCX、Markdown、PDF、HTML、EPUB；支持常见编码、文档标题和嵌入图片。PDF 普通文字页重排，扫描、无文字矢量和图片解码失败的页面保留整页画面，不做 OCR。
- **导入与分章**：独立成书、合并、追加、智能排序或按选择顺序；结合文件名与正文判断结构。TXT 支持编码预览、识别疑点、全书校对及手动纠错记忆。无编号篇名识别与自有模型辅助默认关闭。
- **复杂章节**：零号章节、合章范围、部分连续长标题及小数幕号；修复重复标题、目录条目和结束标记造成的伪空章。番外、序章、后记等通过相邻章节关系保留原文位置；已有分卷分别排序，手动确认优先。
- **大书与恢复**：TXT 预览、导入、合并、追加及大书重分章共用磁盘索引。导入可收起到书架、暂停与恢复；重分章、合并与拆章可撤销最近一次操作。
- **阅读与定位**：连续跨章、翻页／滚动、四种翻页动画、音量键、自动翻页、目录、全文搜索与批注。整书进度条预览目标章及章内页码，松手定位；上一章／下一章仍跳到章首。
- **逐章已读记录**：跳过的章节保持未读；读过的章节变灰，未读完另显示「已读15%」，读完隐藏百分比，回看保留完成状态。旧版只迁移最后已知章内位置；重新分章生成的新章节重新记录，撤销及完整备份保留对应记录。
- **主题与插图**：五套主题，纯色、八种离线纹理及自定义背景；可调浓度、模糊和裁剪，支持单书／全局设置，不影响分页。图片可放大、缩放、保存、跨章浏览，返回正文时定位到当前图片。
- **听书与导出**：手机系统 TTS、配对 Windows 电脑的本地晓晓／七海，以及可选晓晓云端。整本／单章导出 TXT、EPUB、DOCX、PDF，后三者保留插图；完整书库备份另用 `.inkbackup`。

### 快速开始

1. 书架右下角「＋」→ 导入，添加小说文件夹并授予读取权限。
2. 点选或长按批量选择，展开「预计导入次序」核对。
3. 继续导入，分别确认各自成书／合并、文件顺序和分章方式。复杂书源可先查看识别与疑点，也可直接开始。
4. 点击封面阅读；点正文中央呼出工具栏，进入目录、主题、朗读或搜索。

无编号且正文无标题的散篇，可选「合并为一本书」＋「每个文件作为一章」＋「按选择顺序」。普通 ZIP 请先解压，再选择其中受支持的书籍文件。Wi-Fi 上传后仍需在手机确认导入。详细操作见 [使用说明](docs/使用说明.md)。

电脑朗读支持同一可信、可互通的局域网，包括共同连接 Wi‑Fi、手机开启热点后电脑连接该热点，以及允许局域网访问的 VPN。配对一次即可随网络地址变化自动重连；如自动发现受限，可在「电脑语音 → 电脑连接 → 更新电脑地址」验证原电脑并更新 IPv4，无需取消配对。从 1.20.4 起，首次配对和重连都要求电脑支持第二版身份验证。请等任务完成后退出旧服务，用更新后的「启动电脑晓晓.cmd」打开控制台，保留原配对。网络隔离仍会影响连接。语速、音调数值右侧各有独立重置图标，恢复 1.0。基础朗读模型可明确选手机系统 TTS（即使电脑已连接也不请求电脑合成，保留配对和音色），或选电脑晓晓等。播放状态显示实际起播的手机/电脑音源，电脑多人声未就绪时的单声回退与手机回退明确区分。分页朗读按真实页边界拆分，系统语音以实际范围回调自动翻页；电脑音频以已校准的拆分单元起播翻页，不估算字级时间。手动浏览可暂时取消追随，点「回到朗读」恢复。

基础朗读模型目录现在由配对电脑动态提供：打开目录自动刷新，新电脑基础音源可直接加载；手机系统 TTS 始终独立内置，旧服务及离线缓存兼容。可选鲸鲸 Q4 本地单声按需加载，其多人声配置在切回支持的音源后恢复。 原电脑文字转语音工作台同样可选已就绪的鲸鲸，与手机共用本地音色、合成实例与精确缓存，听书优先。

### 能力与数据边界

- 单个源文件最多 **200 MiB**，TXT 索引最多 **50 万行**；压缩文档另有解压和图片预算。大书识别、重分章、搜索和全书页数统计需要时间，低于大小上限也不保证任意复杂文件均可处理。
- 识别依赖原文结构，不保证任意书源都正确；升级不会自动重写已有书籍的章序。重新分章前核对预览，重要内容先做完整备份。
- 阅读导出不包含私人批注和进度；TXT 不保存可恢复的图片内容。完整备份保存正文、样式、批注、进度、封面、分组、背景、识别记忆、阅读设置、自定义字体、排版预设和听书背景选择。请使用 1.20.4 或更新版本恢复新版备份，恢复添加副本；重复恢复可能产生重复书籍。
- 电脑配对、目录授权、导入任务和性能缓存不在完整备份中。相同签名覆盖安装保留数据；卸载或清除数据前，把备份另存到应用之外。Android 系统备份由系统控制，电脑配对凭据排除在系统备份之外。
- 本地阅读无需开启联网功能。Wi-Fi 传书及电脑语音的手机—电脑连接使用带口令／配对的局域网 HTTP，无 TLS，请使用可信网络。主动选择「晓晓（云端）」后，电脑会将当前及预取下一句发送至配置的 Azure Speech 服务，需要电脑联网；本地音色不走这条云端路径。

### 1.18.0 验证记录

本轮通过 413 项单元测试、17 组模拟器检查及 54 份本地备份的 108 次直接／预览后导入；七份重点样本另核对重分章、撤销、批注和位置。私人书籍及原始运行记录保留在本地。

四份固定 TXT 的同机直接导入对照为合计平均 **26.910 → 27.716 秒（+3.00%）**，本轮准确性修复仍有耗时开销，不宣称各种格式普遍提速。口径及未覆盖范围见 [分章修复与验证](docs/备份书籍分章修复-2026-12-04.md)。更早的测量按各自提交与设备解释。

### 构建与文档

需要 JDK 17、Android SDK platform 34；Android Studio 可选。SDK 路径写入本机 `local.properties`，不要提交。

```bash
./gradlew :app:unitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
# Windows: .\gradlew.bat 后接相同任务
adb devices
adb -s DEVICE_SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
```

替换实际设备序列号。发布构建须配置正式签名，不会静默回退 debug 签名。GitHub Actions 检查冻结样本、构建、单测与 lint；构建测试 APK 不等于运行模拟器测试，远端结果以对应提交的 Actions 为准。

| 文档 | 内容 |
| --- | --- |
| [使用说明](docs/使用说明.md) | 导入、书架、阅读、背景、分章、朗读、导出与恢复 |
| [更新日志](CHANGELOG.md) | 当前版本与历史变更 |
| [贡献指南](CONTRIBUTING.md) | 构建、签名、文档同步和提交约定 |
| [测试工具](tools/testing/README.md) | 测试入口、样本与设备前置条件 |
| [电脑语音](tools/natural-voice/README.md) | 本地音色、可选云端、配对与连接 |
| [自有标题模型](docs/1.16.0-自有章节模型.md) | 实验模型、训练与能力边界 |

主要代码在 `app/src/main/java/com/inkreader/`；应用内三语精简说明在 `app/src/main/assets/help/`。历史审计是对应版本的记录，不代表所有当前设备均通过。

## English

Chapter reading history is independent of the current book position: skipped chapters remain unread, read chapters turn grey, partial chapters also show a percentage, and completed chapters stay grey without a percentage when revisited. Older versions can migrate only the last known chapter position. Newly generated chapters after resplitting start new records; undo and full backups preserve the corresponding records.

Current version: **1.20.4 (versionCode 80)**, Android 7.0+. Books, annotations and progress stay on-device, without accounts or ads. The interface and bundled help support Chinese, English and Japanese; some computer-voice controls retain Chinese labels.

Paired computer speech reconnects across reachable trusted LANs, including Wi-Fi, a phone-hosted hotspot and VPNs that allow local access. If automatic discovery is blocked, update the PC's IPv4 in computer-voice connection settings without unpairing. Isolation imposed by a hotspot, guest network or VPN is respected. Rate and pitch each have an independent reset to 1.0. Phone system TTS is an explicit base model even when a PC is paired; pairing and voice choices remain saved. The player reports the audio source that actually starts, separating PC single-voice fallback from phone TTS. Paginated listening splits at real page boundaries, follows system-TTS range callbacks and actual PC segment starts, and offers a return-to-reading action after manual browsing.

### Features and workflow

- Import TXT, DOCX, Markdown, PDF, HTML or EPUB, including embedded illustrations. Ordinary PDF text pages reflow; scans, textless vector pages and pages with unsupported image decoding retain their full page image. There is no OCR.
- Continue reading from the shelf, use grid/list and filters, or sort beside My library. The bottom-right **+** opens New book, Import and Wi-Fi transfer. Generated covers offer twelve designs and four palettes; group covers adapt to book count and theme.
- Import separately, merge or append. Selection order preserves the chosen sequence; smart recognition combines filenames and body structure. TXT offers encoding review, whole-book correction and saved manual boundaries. Unnumbered-title detection and the experimental local model are opt-in.
- Rules cover zero numbering, ranges, special chapters and evidence-backed fractional acts. Special chapters retain relationships with neighboring chapters; sorting works within existing volumes. Manual choices take priority.
- Page or scroll across chapters, search, annotate and listen. The whole-book slider previews a chapter and its page; Previous/Next chapter still go to chapter starts. The image viewer supports zoom, saving and cross-chapter navigation, returning to the selected illustration.
- Five themes, eight offline textures, plain and custom backgrounds, with per-book/global settings that do not change pagination. Import can run behind a compact shelf panel, pause and resume. Chapter operations retain one undo snapshot.
- Export TXT, EPUB, DOCX or PDF, or create a separate `.inkbackup` for library recovery.

Start from **+ → Import**, grant folder access, select files, review their expected sequence and confirm splitting separately from file order. For untitled scattered files, use Merge + One chapter per file + Selection order. Extract ordinary ZIP archives first. Wi-Fi uploads still require import confirmation on the phone.

### Limits, voices and verification

Sources are limited to **200 MiB**, indexed TXT to **500,000 lines**, with additional archive, image and temporary-space budgets. Recognition can remain ambiguous; updating the app does not silently reorder existing books. Full backups restore copies and reading settings; reading exports exclude private annotations and progress. Back up outside the app before uninstalling or clearing its data.

Wi-Fi transfer and paired Windows voices use token/pairing-protected LAN HTTP without TLS. Use a trusted network. Local computer voices use installed Xiaoxiao/Nanami. Separately configured **Xiaoxiao (cloud)** requires Internet access on the PC and sends the current and next prefetched sentence to Azure Speech. Pairing credentials are excluded from Android system backup and library backup.

The 1.18.0 checks include 413 unit tests, 17 emulator groups and 108 direct/after-preview imports from 54 private backup inputs. Four fixed TXT inputs averaged **26.910 → 27.716 seconds (+3.00%)** on one emulator; this accuracy update is not a general speedup claim. See [verification and limits](docs/备份书籍分章修复-2026-12-04.md). Private books, APKs and raw local results are not committed.

Build with JDK 17, Android SDK 34 and the Gradle tasks above. Install with an explicit device serial; same-signature replacement preserves data. Release tasks require a release keystore. See the [manual](docs/使用说明.md), [changelog](CHANGELOG.md), [contributing guide](CONTRIBUTING.md), [test tools](tools/testing/README.md) and [PC voice setup](tools/natural-voice/README.md).

## License

[Apache-2.0](LICENSE). Third-party components retain their respective licenses.
