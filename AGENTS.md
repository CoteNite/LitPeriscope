# AGENTS.md

给在本仓库工作的编码 Agent 的入口。这里只写**不读就会做错**的部分。

- 产品功能与发版规则 → [`README.md`](README.md)
- 文档索引与阅读顺序 → [`docs/README.md`](docs/README.md)
- 分层、数据流、导航、扩展点 → [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)
- 命名与文件组织（含每条规则的来历） → [`docs/NAMING.md`](docs/NAMING.md)
- **已知缺陷、结构债与排查陷阱** → [`docs/DEFECTS.md`](docs/DEFECTS.md)
- 已修缺陷索引 D1–D26 → [`docs/HISTORY.md`](docs/HISTORY.md)
- 性能基线与测法 → [`docs/PERFORMANCE.md`](docs/PERFORMANCE.md)
- **还剩什么没做** → [`docs/ROADMAP.md`](docs/ROADMAP.md)

接手时先看 [`docs/DEFECTS.md`](docs/DEFECTS.md) 的「未修与待观察」与 [`docs/ROADMAP.md`](docs/ROADMAP.md) 的「剩余工作」；
「已修索引」在 [`docs/HISTORY.md`](docs/HISTORY.md)，是历史，不用逐条读。

---

## 项目

洛阳理工学院教务客户端。Kotlin 能力层（`core/`）+ Jetpack Compose 原生界面（Mochi）+ Glance 桌面小组件。
**只读访问教务接口，不修改任何教务数据。**

当前 `versionName` 见 `gradle.properties` 的 `luolit.versionName`（唯一来源，别在别处写死）。

## 构建与测试

需要 **JDK 21**；Android SDK 路径写在 `local.properties` 的 `sdk.dir`（不入库，没有就自己建一行）。
**提交前必须编译 + 跑单测**：

```bash
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug \
  :core:model:testAndroidHostTest :core:data:testDebugUnitTest \
  :core:designsystem:testDebugUnitTest :shared:testAndroidHostTest --console=plain
```

Windows PowerShell 把 `./gradlew` 换成 `.\gradlew.bat`，多行命令合并为一行。
iOS 的构建和验收见[架构文档](docs/ARCHITECTURE.md#ios-教务课表验收)。

### 工作区布局

仓库只放源代码、资源与文档。本机开发用到、但不该入库的东西都在仓库外的 `LocalDevelopment/`
（与仓库目录平级，不在 git 里）：

```
LocalDevelopment/
├── secrets/       # keystore.properties + keystore/luoli.jks（签名密钥，别复制回仓库）
├── vendor/        # mochi-compose 组件库源码，只作查阅，不参与构建
├── screenshots/   # 历史界面截图
├── builds/        # 已发布的历史 APK
└── notes/         # 发布说明草稿
```

`app/build.gradle.kts` 找签名的顺序：环境变量 → 仓库根 `keystore.properties` →
`../LocalDevelopment/secrets/keystore.properties`。三处都没有时 `assembleRelease` 出未签名包，不会失败。

`./gradlew` 会按 `gradle/wrapper/gradle-wrapper.properties` 下载固定版本。
如果本机把 Gradle 缓存放在非默认位置，自己 `export GRADLE_USER_HOME=<你的路径>` 指过去 ——
**具体路径是本机的事，不写进仓库**（写在 gitignored 的 `DEVICE-SETUP.md` 里）。

以下测试守住项目约束和样例验收条件：

| 测试 | 守什么 |
|---|---|
| `NamingConventionTest` | 无 `.java`、文件名 PascalCase、无 `I` 前缀、无 `Manager/Helper/Util` 后缀、`model` 下 `*UiState` |
| `MochiUiConventionTest` | Android 正式页面用 Mochi；正式页面和共享样例都不引 Material |
| `TimetableSmokeTests` | iPhone 模拟器可见共享样例课表，正式周课表可进入账户设置 |
| `EduTimetableControllerTest` | 只读浏览、换号、维护页保留原会话与缓存、并发登录验证、冷启动与两种退出 |
| `SchoolTimetableServiceTest` | 教务日历夹具的节次、周次、会话失效与空日历判定 |
| `StoreTest` | Android 既有快照与手动考试仍可读取 |
| `LogoutScopeTest` | Android 两种退出的账号、缓存和偏好范围 |
| `FeatureBoundaryTest` | `feature/` 不许 `import com.luolit.app.data` |
| `EventConsumerTest` | `AppEvents` 有人 `emit(` 就必须有 `collect` |
| `PushedPageEntryTest` | 每个推入页都要有可达入口 |
| `SettingsActionsWiringTest` | `SettingsActions` 的每个方法在 `feature/settings/` 里都有调用点（**先剥掉 `PreviewActions`** —— 那里的 `= Unit` 会让零调用看起来像有引用） |
| `CourseColorConsistencyTest` | 同一门课在课表页与小组件颜色一致 |
| `SettingsMapperTest` | 设置项副标题 ≤ 14 汉字（超出会折行、撑高整组行高） |
| `DocLinkTest` | 文档里的相对链接能打开、完整源码路径存在、`docs/README.md` 覆盖所有文档 |

### 发版

```bash
# 1. 改 gradle.properties 的 versionName / versionCode（code = 主*10000 + 次*100 + 修订）
# 2. git tag v2.1.4   ← 必须与 versionName 同源，checkVersionTag 会挡
# 3. :app:assembleRelease
# 4. adb install -r 装到真机，启动一次，看课表页有没有内容
```

正式包由 GitHub Actions 出：推 `v*` tag 触发 `.github/workflows/release.yml`，
官方托管机（`ubuntu-latest`，**不需要自备主机**）装 JDK 21、跑 `assembleRelease`、
上传 Artifact，并把签名后的 APK 挂到该 tag 的 Release。
签名从仓库 **Secrets** 注入（Settings → Secrets and variables → Actions）：

| 变量 | 内容 |
|---|---|
| `LUOLIT_KEYSTORE_BASE64` | `luoli.jks` 的 base64（`base64 -w0 luoli.jks`） |
| `LUOLIT_KEYSTORE_PASSWORD` | keystore 密码 |
| `LUOLIT_KEY_ALIAS` | `luolit` |
| `LUOLIT_KEY_PASSWORD` | key 密码（与 keystore 相同） |

少配变量不会失败，只是产出未签名包。
**任何情况下都不要把 `.jks` 或密码提交进仓库** —— `.gitignore` 只是兜底，不是许可。

发布入口只有 GitHub Actions：推 `v*` tag 触发 `.github/workflows/release.yml`。
仓库、Issue、Release、检查更新都只在 GitHub。

### 多人协作

- **只有维护者打 tag。** 协作者推分支、开 PR，`v*` tag 由发版人一个人打。
  GitHub 的 Write 权限本身允许推 tag，要限制就在 Settings → Rules → Rulesets
  新建 tag ruleset，目标 `v*`，只允许管理员创建。
- **版本号归当次发版人。** `luolit.versionName` / `versionCode` 一次提交改完；
  两个人同时改必然冲突，也必然有一个 tag 对不上 `checkVersionTag`。
- **签名密钥不在任何人的本机流转。** 只以 base64 存在 Secrets；协作者本地不需要 `luoli.jks`，
  也不需要知道密码。fork 来的 PR 拿不到 Secrets，这是 GitHub 默认行为，别去关。
- **并发发版靠 tag 唯一性排队**：后推的 tag 会被远端拒绝，不需要额外加锁。
- **想测但不发版**：在 Actions 里手动 `Run workflow`（`workflow_dispatch`），
  只产出 Artifacts，不建 Release。

**`assembleRelease` 成功 ≠ release 包能用。** debug 不开 R8，「反射按类名创建、Java 侧没有静态调用点」
的类只在真机装 release 时暴露。已经踩过三次，`app/proguard-rules.pro` 里那三条 keep 规则就是它们的墓碑：
Room 的 `WorkDatabase_Impl`、WorkManager 的 `InputMerger`、Glance 整套。
**加任何用反射创建对象的框架，都要先想 keep 规则。** 排查手法：关键路径加一行日志，debug 与 release 各装一次对比。

## 硬约束

- **Android 正式界面用 Mochi**，缺控件就基于基础件拼。Glance 小组件（跑在 `RemoteViews` 上）共用
  `LitPalette` / `CoursePalette`；共享课表用 Compose Foundation。两端都不引 Material。
- **两边都要用的东西抽到 `core:model` / `core:designsystem`**，不要各留一份。
- 中文文案硬编码在代码里，**不抽 `strings.xml`**（只有一种语言）。
- `combine` 最多 5 条流，超出打包成 data class。
- 导航：根页 `MochiTabScaffold`（最多五个标签，页面显隐由 `PageLayout` 管），其余由 `MochiNavHost` 推入。**不要手写 `Box` 叠加 + `BackHandler`**。

## 这个仓库最常见的坏法是「静默失效」

不崩溃、不报错，界面上只是**没反应**。所以判断「做完了」的标准是**最外层用户能不能点到**，
不是 Controller 写没写完。改代码前后各问一遍：

1. **谁调用它？** 写完一个方法先 `grep` 它的调用方。历史上多次出现「模型 + 存储 + 渲染全通，就差一个入口」。
2. **声明了 Activity 就等于欠一个 `startActivity`。** 新页面上线前 `grep -rn "SomeActivity::class" app/src`。
3. **加状态字段要问三件事：谁写、谁读、谁清。** 只问「谁读」会漏掉「清零方不存在」这类死锁
   （校园卡充过一次后再也充不了，就是这个）。
4. **动偏好读写前先对一遍旧格式。** 把 `putString("on"/"off")` 改成 `putLong(1L/0L)`、读端还在 `num()`，
   不崩溃，只是功能静默不生效。
5. **没有消费方的偏好不许做成开关。** 拨了不生效比没有开关更糟。
6. **图标常量不许两个名字指同一个 Ionicons 名**（`LitIconsTest` 按指向去重）。**新增一行设置项，
   `leadingIcon()` 必须补 key** —— 按分组前缀兜底会让整组同一个图标。
7. **「有接口、有实现、有预览空实现」三件套齐全，不等于接好了。** 判据只有一个：`grep` 到调用点。
   `override fun xxx() = Unit` 会让 IDE 的 find usages 看起来是「有」。
   `SettingsActionsWiringTest` 守这一条，但它会把预览块剥掉再判 —— 手写判断时也要这么做。
8. **对话框的按钮是「先 onClick、再 onDismissRequest」。** 取消动作接在 dismiss 上时，
   点「确定」也会走一遍取消。取消类的动作必须幂等（`pendingImport` 为空就什么都不做）。

## 提交

```
type(scope) : subject
```

`type` 限 `feat` / `fix` / `docs` / `style` / `refactor` / `perf` / `test` / `build` / `revert` / `chore`；
`scope` 可选（`widget`、`settings`、`build`…）；`subject` ≤ 50 字，说清**改了什么、为什么**。

一个可验证的完整改动一次提交。**每次 commit 之后要向用户说明改了哪些文件、为什么这么改、测试结果。**
