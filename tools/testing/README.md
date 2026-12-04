# 模拟器测试工具

## 删除书籍与共享资源

```powershell
adb -s emulator-5554 shell am instrument -w -r -e bookDeletion true com.inkreader.test/com.inkreader.AuditInstrumentation
```

在隔离存储内创建独立正文文件，保留一本 1,000 章图文书，验证不同规模的删除、共享图片、`.bak`／`.new` 残留、缺失文件、封面／纠错／撤销清理、数据库失败回滚和损坏元数据的保守回收。输出 6 个删除场景的耗时、CPU、累计分配及 5 ms 采样堆峰值；造数和完整性校验不计入删除时间。可使用同一个兼容检查包对照旧、新主包。

`realCorpus` 的单本模式同时输出 `deleteMs`，`corpusHeap=true` 时另外记录 `deleteHeap`。无预览对照必须指定 `corpusCold=true`，并核验原始来源及导入摘要，避免将预览缓存收益当作直接导入提速。完整结果见 [直接导入与删书验证](../../docs/直接导入与删书性能-2026-12-03.md)。

## 特殊章节位置与排序性能

在任务专用模拟器上，安装同一次兼容构建的主包和测试包后运行：

```powershell
adb -s emulator-5554 shell am instrument -w -r -e chapterPositions true com.inkreader.test/com.inkreader.AuditInstrumentation
adb -s emulator-5554 shell am instrument -w -r -e chapterPositions true -e benchmarkOnly true com.inkreader.test/com.inkreader.AuditInstrumentation
```

第一条执行隔离书库中的主动／自动排序、无预览批量导入、文件排序、追加、分卷、拖拽保存、导出往返及中断恢复，核对身份、正文哈希、全部五类标记和阅读位置。第二条只测万章主动／自动排序及两千章追加，可在旧基线和新版主包上使用同一个兼容测试包；它跳过新顺序契约断言，但仍检查身份、正文及关联数据完整性。

基准不计造数和正文校验时间，使用生产仓库 API；`allocatedBytes` 是 ART 累计分配量，`heap` 是每 5 ms 采样的托管堆使用量，不是 RSS 或精确瞬时峰值。对照时采用相同配置、A-B-B-A 次序并停止并发构建。完整实测和覆盖范围见 [特殊章节排序说明](../../docs/特殊章节锚定排序.md)。

## 大书导入和重新分章基线

安装同一次构建的主包和测试包后，在专用模拟器运行：

```powershell
adb -s emulator-5554 shell am instrument -w -r -e largeImport true com.inkreader.test/com.inkreader.AuditInstrumentation
```

测试生成长行和短行两份约 13 MB 的 TXT，各 1320 章。输出记录首次预览、重复预览、预览后导入及重新分章的耗时。内存约每 100 毫秒取样，包括 Java 堆使用量和进程 PSS，用于比较样点峰值。导入及重新分章后逐章校验标题和正文。比较版本时使用相同模拟器配置、测试参数和样本顺序，并避免同时构建或跑其他测试。

使用 `-e largeImportStyle short -e resplitRepeats 2` 可单独复测短行样本。输出的 `progressElapsedMs` 是各处理阶段完成时距启动的毫秒数，`reusedChapterFiles` 是本轮保留的正文文件数。使用 `-e resplitFileReuse true` 可验证部分章节改写时，内存及流式重分章都能正确取消、迁移批注和进度并撤销。

加上 `-e resplitChangeBoundaries true` 会忽略每个偶数章的边界，把 1320 章两两合并，逐章核对合并正文、批注和阅读位置，并计时撤销恢复。对比 `planned` 和 `split` 的时间差可单独查看正文组装和清洗，`planned` 与 `normalized` 的差是分章规划时间。

## 1.15.1 中文重点来源

第三批 [real-source-v3](../../tests/fixtures/real-source-v3/README.md) 增加 32 份作品／选集书源、96 例，其中 24 份中文。JVM 使用 `INK_SOURCE_V3_PARTITION=development/holdout/all`；CI 配置 all。运行前校验全部 381 个冻结文件。

Android 可单独使用 `-e sourceV3 true` 执行全部第三批预览／磁盘导入检查；也已纳入 recognition 组。无编号篇名的 capability 案例单列 FN，不当作识别成功；正文块保存仍须通过。只允许在实际分章接缝处出现空白差异，内部空格、字符、顺序和次数仍严格核对。

## 1.15.0 日常体验与第二批真实书源

`INK_SOURCE_V2_PARTITION=development/holdout/all` 控制 JVM 第二批来源评估；与旧评估的 `INK_EVAL_PARTITION` 分开。来源与冻结格式见 [real-source-v2](../../tests/fixtures/real-source-v2/README.md)。CI 对两批分区都使用 all。

安装同一次构建的主包及测试包后，可分别执行：

```powershell
adb -s emulator-5554 shell am instrument -w -r -e dailyLogic true com.inkreader.test/com.inkreader.AuditInstrumentation
adb -s emulator-5554 shell am instrument -w -r -e sourceV2 true com.inkreader.test/com.inkreader.AuditInstrumentation
adb -s emulator-5554 shell am instrument -w -r -e navigation true com.inkreader.test/com.inkreader.AuditInstrumentation
```

dailyLogic 复现写锁占用时页面退出丢进度、高频写入及可选日志的容量／隐私／导出／清空；sourceV2 校验全部 24 例的实际导入，两个能力限制单列；navigation 验证坐标恢复、换词回顶及真实绘制记录。device 组补充字号、横竖屏和后台恢复的阅读锚点检查。均限定专用模拟器和独立测试书库，不替代多日实机使用。

这些脚本用于可控的开发模拟器，不是安装到手机后的自动操作程序。ADB 目标固定为 **emulator-5554**，不会自动选择列表中的手机；请确认该编号对应你准备好的测试模拟器。

## 环境与构建

- Python 3.10+、JDK 17、Android SDK platform 34，以及运行中的 Android 模拟器。
- ADB 从 PATH、ANDROID_HOME、ANDROID_SDK_ROOT 或仓库本机 local.properties 的 sdk.dir 发现，不再固定开发者磁盘路径。
- 从仓库根目录运行。以下任务构建主包、独立测试包并检查静态问题：

```powershell
.\gradlew.bat :app:unitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

Unix 使用 ./gradlew。两个包必须来自同一次兼容构建和相同签名；不要通过卸载主包来解决签名冲突，以免丢失已有数据。

## 可独立执行的隔离检查

返回位置专项检查（先安装本版主包和检查包）：

```powershell
adb -s emulator-5554 shell am instrument -w -r -e navigation true com.inkreader.test/com.inkreader.AuditInstrumentation
```

该组在临时书库打开真实导航页面，对比返回前后的条目文字和屏幕坐标，覆盖书架网格／列表、设置／说明、搜索、分组及保存状态的序列化恢复。结束后切回原书架，不复用原书库作为样本。它会操作模拟器界面，执行时不要同时手动操作模拟器。必须看到 `PASS` 与 `INSTRUMENTATION_CODE: -1` 才算通过，ADB 进程返回 0 本身不代表检查成功。

```powershell
python tools/testing/run_full_audit.py device
python tools/testing/run_full_audit.py order
python tools/testing/run_full_audit.py full
python tools/testing/run_full_audit.py additional
python tools/testing/run_full_audit.py soak
```

| 模式 | 内容 |
| --- | --- |
| device | 数据回滚、格式导入、分页、编辑退出保存与阅读界面；不依赖真实电脑语音播放 |
| order | 导入／追加顺序、偏好恢复和文件夹入口数据行为 |
| full | 万章、1050 万字符、千文件真实导入、取消、并发写入、大队列和长段落分页 |
| additional | 大 Word、HTML、Markdown、PDF、EPUB，旧数据库迁移、并发导出和快速切章 |
| soak | 20 轮导入、分组、搜索、批注、编辑、删除，检查残留文件、记录和回收后内存 |

测试主体使用 runner 创建的独立临时数据库与正文目录，结束清理，不复用现有书架正文。部分界面检查会启动主应用并临时渲染测试页面，建议使用专用模拟器。导出测试创建带随机标识的测试文件并在结束时清理其副本。

运行器每约两秒采样一次进程 PSS，保存文本日志、结果 JSON 和内存 CSV；采样最大值不是真正瞬时峰值。输出目前位于历史验收目录 app/build/audit/full-2026-10-24/，同一模式重跑会覆盖对应结果，保留历史前请先复制。

## TXT 语料与实际点击脚本

- [154 份 TXT 语料说明](../../tests/fixtures/txt-corpus/README.md)：独立预期、编码、各种标题和识别能力边界。
- generate_txt_corpus.py --push：生成并复制样本到明确的模拟器；不会替你点击导入。
- verify_emulator_txt.py --expanded：在实际完成语料导入后读回数据库与正文核对，不能拿空书库直接运行。
- exercise_ordered_picker.py、exercise_folder_home.py、exercise_file_batch.py：按阶段操作文件选择界面，依赖预先授权的 INK_PICKER_UI 等目录与对应文件。
- full_audit_ui.py：保留 1.11.23 两千长文件名的复现／复测流程；依赖该验收模拟器已有的样本、授权和 396 本测试书基线，**不是通用的一键初始化工具**。picker-baseline 故意复现旧版崩溃，只应在可丢弃的旧版测试环境运行。
- 其他 exercise_* 脚本是特定验收会话的点击辅助工具，运行前阅读其前置条件；语音相关脚本可能需要已配对的本地电脑服务。

原始输出与截图、生成的大文件、APK、Python 缓存都不提交。仓库中的 TXT 与 manifest 是人工定义预期的测试样本，不是用户书库。压力结果与可推广的范围见 [审计报告](../../docs/1.11.23-全面审计与模拟器压力测试.md)。


## 1.12.0 编码与章节回归

新增金标准位于 `tests/fixtures/recognition-gold/`。预期标题和正文标记独立标注；原有 154 份样本中的能力探测仍按识别限制单独计数。

构建并覆盖安装 debug 主包和 androidTest 包到 `emulator-5554` 后，运行：

```powershell
python tools/testing/run_algorithm_audit.py --rounds 2
```

默认依次运行 recognition、device、order、full、additional、soak 六组，每组每轮分别保存日志和结果到忽略的 `app/build/audit/algorithm-日期-时间/`。可用 `--modes recognition,full` 选择组别，用 `--output` 指定结果目录。驱动固定选择模拟器，不会选择真机；不自动安装、清数据或卸载。单组超时 30 分钟，缺少完整结果按失败处理，不把中断当通过。

recognition 在隔离测试书库实际导入全部旧样本和新标注样本，核对预览与最终章节、手动编码、取消分章点、取消预览、并发分析和错误章节归属。连续压力为有限轮次，不能据此保证所有设备、书源或长期无泄漏。

## 1.13.0 分区评估与磁盘导入

`tests/fixtures/recognition-eval/` 新增64份冻结输入与标注，开发40／留出24；T 为原样标题，L 为规范化后的边界行号，P64 为完整原始段落。核对段落时仅按既定导入契约移除行尾空白。默认 JVM 测试仅选开发分区，设置环境变量 `INK_EVAL_PARTITION=holdout` 单独记录首次留出结果，最终 `all` 跑全部。来源组不能跨分区；按语言分别输出 TP、FP、FN、精确率、召回率和段落错误。生成器不读取解析输出，拒绝覆盖既有样本；这不是第三方盲标。

recognition 组增加 Android 64份实际预览—导入核对、单书记忆重启／关闭／清除、缓存失效、并发源隔离、400章大 TXT 及流式写入故障回滚。只操作 runner 的临时书库。磁盘缓存以完整源字节和选项为键；每个仓库独占缓存会话，旧会话清理不会删除其他活跃仓库文件。

`run_algorithm_audit.py` 现在也约每2秒采样主进程PSS，每组保存内存CSV、样本数和采样最大值；无样本记为null，不能解释为零内存或真正瞬时峰值。当前版本结果见[1.13.0验收记录](../../docs/1.13.0-多语言分章与磁盘导入验收.md)。


## 1.14.0 全书校正与可靠性

真实来源摘录见 `tests/fixtures/real-source/`，出处、原始 HTML 指纹、摘录规则和独立边界均保留。`generate_source_fixtures.py` 不调用分章器，拒绝覆盖现有标注。先运行 `python tools/testing/verify_frozen_fixtures.py`；最终 JVM 设置 `INK_EVAL_PARTITION=all`。

recognition 组新增完整备份往返、路径/校验和/错误设置拒绝、SQL 故障回滚、持久撤销、失败操作保留旧撤销点、153 万字符磁盘重分章的样式/批注/进度、取消清理，以及各自成书/合并/追加的中断恢复和提交凭据原子性。搜索测试报告冷/暖查询用时、跳过章节数量，并校验修改后缓存失效；用时是具体设备测量，不作为所有硬件的承诺。

`exercise_upgrade_ui.py` 是明确限定 emulator-5554 的分阶段点击辅助，支持 show/tap/hold/query/shot/back/scroll。它不会自动选择其他模拟器或手机；需先安装本版主包，准备独立 INK1140_UI 样本并授权其上层目录。若存在本轮 `before/baseline.json` 则隐藏原有书名。没有基线时不要把 show 输出当作可公开日志。完整验收还需在专用样本上实际核对全书校对、重分章/撤销、暂停/杀进程/继续、备份/恢复、阅读翻页和原书库不变。

自动检查配置在 `.github/workflows/android-checks.yml`，本地工作树不能代表远端已触发或已通过；它也不自动执行模拟器。结果与限制见 [1.14.0验收](../../docs/1.14.0-全书校正与可靠性升级.md)。


## 1.14.1 复审反例

`AuditFollowupChecks` 加入较早源失败后的合并／追加顺序、重分章／手工拆章跨界批注、空章节书签进度、仅剩 AtomicFile 备份的读取与导出、已有空书失败追加、结束任务等待活动导入，以及无效重排参数。先在旧主包上跑出 5 个失败，再修复；最终 recognition 每轮 29 项，其余组数量不变。200 JVM、两轮全套 228 安卓检查结果与真实选择器重试流程见 [1.14.1复审记录](../../docs/1.14.1-复审修复与验证.md)。界面辅助输出默认改为 `app/build/audit/emulator-1.14.1/`。


## 整书页级进度条

安装对应 debug 与 androidTest 包后，在专用 `emulator-5554` 运行 `adb -s emulator-5554 shell am instrument -w -r -e readerPageSeek true com.inkreader.test/com.inkreader.AuditInstrumentation`。检查使用独立临时书库和合成文本，核对实际分页、跨章与章内跳转、连续请求、未完成计数、空章、单章书、进度保存、五套主题与四种动画，并注入触摸事件检查预览／释放／取消。过程不会访问手机书架；结果的 `failed` 必须为 0，不能只检查进程退出码。


## 零号章节与动画中的阅读定位

`-e jointStructure true` 在独立书库验证卷、章、章节范围及后日谈混合的十章输入，覆盖自动／选择顺序、普通／可恢复导入、预览、内存／大书重分章、重复重分章、撤销、批注和阅读位置；另验证单文件角色及超过 12 万字原章的坐标保持与文件复用。`fileMerge` 同时检查真实 4／7 文件书及合成样本在智能重新分章后的边界稳定性。

`-e backupTxtChapters true` 使用专用测试设备缓存中的 `backup-txt-chapters/manifest.json` 及 `corpus-ID.txt` 验证私有复现样本。清单提供源字节校验值及独立核对的章节数／标题顺序；检查无伪空章、原标记保留、预览、两条重分章路径、撤销、批注与阅读位置。书籍和预期标题清单仅保留在本地，不收入 APK。

`-e fileMerge true` 验证智能多文件合并中的文件名回退、`#编号`、无尾号首篇、选择／自动顺序及普通／可恢复导入。可选实书样本位于专用模拟器应用缓存的 `file-merge-inputs/pack5`、`pack6`，各目录带 `manifest.json`；所有实书只保留在本地，不纳入源码或 APK。

`-e shelfSort true` 检查五套主题下四种排序的菜单展开、选取与收起，并保存主题截图。`-e sourceLabels true` 使用专用模拟器应用缓存中的 `source-label-input.txt`（GB18030，本地提供，不打包进 APK），逐章核对重复“章节目录”前缀的标题和正文在直接导入、预览、重分章、撤销后保持一致。两个入口均使用独立临时书库。

`-e zeroHeadings true` 在临时书库验证 UTF-8／GB18030／UTF-16LE × 智能／严格章回的 6 个组合，核对零号重复标题、前置目录原文、直接导入／预览／重分章／撤销、批注及位置。

`-e readerPageSeek true` 增加正常动画中的页级定位、搜索锚点和章节跳转，以及滚动空章音量键、全部翻页动画的字号锚点检查。应在专用模拟器的动画时长比例为 1 时运行；另以比例 0 验证关闭动画的情况，结束后恢复原设置。只在模拟器改设置，测试不修改主题和书籍数据的生产存储。等待新挂载会话使用独立组合标识，避免连续相同配置复用旧测试会话。
