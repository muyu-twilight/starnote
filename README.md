# 星笺（StarNote）

一个 Android 本地单机个人备忘录，按个人需求文档 v1.3 实现，主要给自己用。

- **目标 / 验收设备**：iQOO Neo8（Android 16，API 36）；仅在该机型上做真机验收。
- **兼容性**：`minSdk 36`，只支持 Android 16 及以上；不保证兼容其他手机或厂商系统（其他 Android 16 机型理论可安装，但未验证）。
- **使用**：代码公开，欢迎有需要的人自行构建、使用和修改。这是个人自用项目，不提供兼容性承诺，也不保证持续维护。

应用信息：

- 应用名：星笺
- 包名 / applicationId：`com.starnote.app`
- 版本：`1.0`（versionCode 1）
- 技术栈：Kotlin 2.2.21 + Jetpack Compose + Material 3 + Room 2.8.4 + Coil 2.7.0
- 构建：AGP 8.13.2 + Gradle 8.14.3（JDK 17）

需求基线为作者本地的《星笺-需求文档.md》（v1.3，未纳入本仓库版本控制）。

## 功能范围

- 标题、正文内容块（普通文本 / 待办项 / 图片）自由混排，自动保存。
- 0–5 整星、可选 deadline（无 / 仅日期 / 仅时间 / 日期+时间）、待办 / 已完成 / 已终止任意互切。
- 首页单列卡片：待办米白、逾期浅橙 + deadline 亮红、已完成浅绿、已终止浅灰；回收站浅灰并显示删除时间。
- 搜索（当前状态列表；按空白分词、全部关键词命中、字面子串、英文不区分大小写、同时搜索已勾选/未勾选待办文字）。
- 五种排序（自定义 / 紧急程度 / deadline / 创建时间 / 最后修改时间），三个状态各自独立保存排序方式与方向；长按卡片拖动并固化为当前列表的自定义顺序。
- 回收站：移入、恢复、二次确认彻底删除；彻底删除同步清理原图、缩略图。
- 图片：相册多选（系统照片选择器）与拍照（系统相机应用）；支持 JPEG / PNG / WebP / HEIF；原图原样复制到应用私有目录，不压缩原画质；另生成最长边 512px 的 WebP 缩略图；无法读取、格式不支持、损坏或无法生成缩略图时提示失败且不留下残缺内容；点击图片全屏查看，支持双指缩放。
- 仅时间 deadline 在保存瞬间解析为固定本地到期日期（严格晚于当前时分取今天，否则明天），之后不逐日滚动；前台每秒检查并在跨过到期时刻/午夜、回到前台或系统时间调整后刷新逾期样式。

本版不包含：通知/提醒、账号、应用内同步/导入导出/备份、分类标签、富文本、OCR、裁剪标注、图片替换入口、回收站自动清理、块拖动重排或类型转换、应用锁。

## 兼容性说明

- 只在 iQOO Neo8、Android 16 上验收；其他机型、系统版本或厂商 ROM 的使用风险请自行评估。
- 应用依赖 Android 16 的系统照片选择器、系统相机应用与系统 HEIF 解码能力；不同厂商对这些能力的实现差异可能影响相册/拍照/图片显示。
- 应用自身完全离线运行；Android 系统级云备份与换机迁移是例外，见下文。

## 权限与隐私说明

- 应用清单**不声明 `INTERNET` 权限**，不声明通知、位置、联系人、存储、相机等权限。拍照通过系统相机应用 + 临时 FileProvider URI 完成；相册使用系统照片选择器。
- 应用自身不访问网络、不主动上传、不收集统计、不设账号。
- 数据主副本保存在应用私有存储：Room 数据库 + `files/images` 原图 + `files/thumbs` 缩略图 + 排序偏好 SharedPreferences。

### Android 系统级备份与迁移

应用保持 `android:allowBackup="true"`，并通过 `dataExtractionRules` 对 **系统云备份（cloud-backup）** 与 **换机迁移（device-transfer）** 均包含 `file`、`database`、`sharedpref` 数据。也就是说：

- 数据**可能**经 Android 系统、设备厂商的备份/迁移服务被复制到云端或其它设备；这由系统、厂商及用户设置决定，不是应用自身功能。
- 应用不保证系统备份成功、完整或可恢复，也不提供应用内恢复入口。
- 卸载应用或清除应用数据会删除本机上的全部备忘录、图片和排序设置，数据仍可能永久丢失。
- 如需避免数据离开本机，请在系统设置中自行关闭该应用的云备份/迁移；应用不提供关闭入口。

## 项目结构

- `app/src/main/java/com/starnote/app/model/`：状态、排序方式、deadline 与本地时间模型。
- `app/src/main/java/com/starnote/app/domain/`：排序、搜索、逾期、草稿初始状态等纯规则。
- `app/src/main/java/com/starnote/app/data/`：Room 实体/DAO、仓库、图片导入与清理、排序偏好。
- `app/src/main/java/com/starnote/app/ui/`：首页、编辑页、回收站、图片查看器与 ViewModel。
- `app/src/test/java/com/starnote/app/`：排序/搜索/时间等单元测试。

## 构建

环境要求：

- **JDK 17**：AGP 8.13.2 / Gradle 8.14.3 需要 JDK 17。Android Studio 中在 `Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JDK` 选择 JDK 17；命令行构建时设置 `JAVA_HOME`。仓库中没有写死本机的 JDK 路径。
- Android SDK Platform 36、Build-Tools 36.1.0。
- 首次构建需要联网下载 Gradle 与依赖；应用运行时完全离线。

```powershell
# 在本目录执行（把 JAVA_HOME 换成你机器上的 JDK 17 路径）
$env:JAVA_HOME = "C:\path\to\jdk-17"
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:lintDebug
```

APK 输出：`app\build\outputs\apk\debug\app-debug.apk`。

当前仓库 `gradle-wrapper.properties` 使用腾讯云 Gradle 发行包镜像，`settings.gradle.kts` 优先使用阿里云 Maven 镜像，并保留 Google / Maven Central 官方仓库作为回退。若在其它网络环境构建，可按需替换镜像地址。

## 安装

手机开启开发者选项与 USB 调试（无线调试亦可），连接电脑并授权后：

```powershell
adb devices -l
adb install -r app\build\outputs\apk\debug\app-debug.apk
```

也可以直接安装 Release/APK 附件（如有）。调试与 release 构建目前都使用本机调试签名；换电脑或清除调试密钥后可能无法覆盖安装，需先卸载旧版（会清除本地数据）。

### 安装时出现 `device unauthorized`

这表示手机已连上电脑，但这台电脑的 RSA 调试密钥还没被手机允许，和 APK 本身无关。

1. 解锁手机并保持亮屏，确认已打开“开发者选项 → USB 调试”。
2. 手机应弹出“允许 USB 调试吗？”对话框（带 RSA 指纹），勾选“一律允许使用这台计算机进行调试”，点“允许”。若之前误点了拒绝，在开发者选项里点“撤销 USB 调试授权”，然后重新插拔数据线。
3. 没有弹窗时，确认 USB 模式不是“仅充电”，换一个 USB 口或数据线再试；vivo / iQOO 手机如仍不识别可安装对应 USB 驱动或改用无线调试。
4. 电脑端执行：

```powershell
adb kill-server
adb start-server
adb devices -l
```

设备状态应为 `device`；若是 `unauthorized`，继续在手机上确认授权弹窗；若是 `offline`，重新插拔或重启手机 USB 调试。

## 功能验收清单（开发自测）

建议在 iQOO Neo8、Android 16 上人工验收：

1. 首次启动为待办列表；新建空草稿直接返回不产生卡片；设置非默认字段（星级/deadline/状态）后返回保留。
2. 文本块回车换行；待办块回车新增空待办；工具栏在光标处插入；删除块；空普通文本块离开后清理，空待办保留。
3. 仅时间 deadline 在晚于当前分钟时取今天、否则明天，界面只显示 `HH:mm`；把系统时间调到到期后观察待办卡片变浅橙且 deadline 红字；已完成/已终止/回收站不高亮。
4. 相册多选与拍照；关闭原图后仍有缩略图；删除块后私有目录原图/缩略图清理；移入回收站保留；彻底删除后清理。
5. 三个状态标签、搜索词跨标签保留、搜索期间禁用拖动；字段排序下拖动后切换为自定义并保持新顺序；回收站删除时间排序可反向。
6. 浅色/深色跟随系统切换；断网下全部功能可用；应用信息中无联网权限。
7. 编辑中把应用切到后台/杀掉进程后重开，确认已输入内容保留；首页出现“继续编辑草稿”入口。

## 说明与已知取舍

- 自用场景下 `minSdk` 定为 36，仅在 iQOO Neo8 / Android 16 上验收，不承诺其他设备兼容性。
- 调试与 release 构建目前都使用本机调试签名（个人自用，未生成/提交正式签名密钥）；换电脑或清除调试密钥后可能无法覆盖安装。
- 每次进入编辑页使用独立 ViewModel；编辑内容每次实际改动立即落库（新建草稿也落库并带 `isDraft`），进程被杀后重开会保留草稿并在首页顶部显示“继续编辑草稿”入口；离开新建页时若仍全部为初始状态则丢弃且清理图片文件。
- 仅时间 deadline 的解析日期保存在本地日期字段（不随时区换算）；创建/修改/删除时间以“手机本地时间的字面秒值”保存，显示不随系统时区改变。
- 排序/搜索逻辑在 `app/src/test/java/com/starnote/app/NoteRulesTest.kt` 中有单元测试覆盖。
- 应用没有自行实现的导入/导出/备份/恢复功能；数据安全依赖用户自己承担（系统级备份也不保证）。
