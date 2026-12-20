# 命名规范

> 适用范围：`app/`、`core/*/`、`shared/` 下全部 Kotlin 源码。
> 优先级：**语义 > 一致 > 短**。一个名字首先要让人看出「这是什么东西、做什么、会不会联网/落盘」，
> 其次才是与同类保持一致，最后才追求简短。缩写只允许出现在行业术语里（`Http`、`Dav`、`Sso`）。

这份规范不是从别处抄的风格指南，而是从本仓库实际踩过的坑里反推出来的。
每条规则后面都写了「为什么」，以及对应到哪个真实文件。

---

## 1. 文件

| 规则 | 说明 |
|---|---|
| 一个文件一个主要声明 | 文件名 = 主声明的名字（`LitTheme.kt` 里是 `LitTheme`，`CheckinUiState.kt` 里是 `CheckinUiState`） |
| 文件名 PascalCase | `WidgetRows.kt`，不是 `widget_rows.kt` / `widgetRows.kt` |
| 全部 Kotlin | 不留 `.java`。混语言会让增量编译、空安全、扩展函数全部打折 |
| 不用 `Impl` 后缀 | 实现类按**实现方式**命名：`StoreGradesRepository`（把 Store 接成仓库），而不是 `GradesRepositoryImpl` |

**例外**（允许一个文件多个声明）：

- `*Screen.kt`：可以带私有 `@Composable` 子组件，它们不进公共 API。
- 小组件：`ScheduleGlance.kt` 同时放 `ScheduleGlanceWidget` / `ScheduleWidgetReceiver` / 入口对象。
  Glance 的 widget 与 receiver 是强绑定的，拆文件只会增加跳转成本。
- `AppearancePrefs.kt`：`ThemeMode` / `NameMode` 两个外观枚举放一起，因为它们共享同一个偏好命名空间。
- `SsoRenew.kt`：只有几个顶层扩展函数（`CasAutoAuth.Result.ecardOrThrow` 等），没有主类型。
  文件名取**这组函数服务的那件事**，而不是硬凑一个只有静态方法的 object —— 后者会让人误以为
  它需要实例化。

## 2. 类型后缀

后缀不是装饰，它承诺了**这个类会做什么、不会做什么**。看名字就该知道它有没有网络、有没有状态。

| 后缀 | 位置 | 职责 | 例子 |
|---|---|---|---|
| `*Controller` | `app/data/<feature>` | 持有领域状态（`StateFlow`）+ 编排动作；不碰 UI | `CheckinController`、`ExamController` |
| `*ViewModel` | `app/ui/<feature>` | 把 Controller 的状态暴露给页面，处理界面意图；不写业务规则 | `CheckinViewModel` |
| `*Repository` | `core:data` | 聚合多个数据源，返回领域模型 | `GradesRepository` |
| `*Service` | `core:data/<system>` | 单个外部系统的 HTTP 客户端与响应解析 | `BathService`、`XsfwService` |
| `*Storage` | `core:data` | 纯本地持久化（文件 / 数据库） | `SnapshotStorage` |
| `*Store` | `core:data`、`app/data` | 键值或文件门面（prefs、缓存） | `PreferenceStore`、`SecretStore` |
| `*Scheduler` | `app/notify` | 定时任务的登记、取消、下次触发时间 | `ClassReminderScheduler` |
| `*Receiver` | `app/notify` | 广播接收器：只做转发，不放业务 | `BootReceiver` |
| `*UiState` | `app/model` | 一个页面/领域的不可变状态快照 | `CheckinUiState`、`GradesUiState` |
| `*Screen` | `app/feature/<x>` | 无状态 Composable，参数全部由外部传入 | `GradesScreen` |
| `*Mapper` | `app/feature/<x>` | 领域模型 → UI 模型 | `GradesMapper` |

**怎么选**（按「有没有状态、碰不碰 UI、碰不碰网络」）：

| 这个类要做的事 | 后缀 |
|---|---|
| 持有领域 `StateFlow` + 编排动作，不碰 UI | `*Controller` |
| 只把 Controller 的状态和意图转给页面 | `*ViewModel` |
| 聚合多个数据源，返回领域模型 | `*Repository` |
| 包一个外部系统的 HTTP 与响应解析 | `*Service` |
| 纯本地文件/数据库读写 | `*Storage` |
| 键值或文件门面（prefs、缓存） | `*Store` |
| 登记/取消定时任务 | `*Scheduler` |
| 广播接收器，只转发 | `*Receiver` |
| 不可变页面状态 | `*UiState` |
| 无状态 Composable | `*Screen` |
| 领域模型 → UI 模型的纯函数 | `*Mapper` |

**禁用**：`*Manager`、`*Helper`、`*Util`、`*Utils`。

> 为什么禁 `Manager`：它是唯一一个既能持有状态、又能发请求、又能弹 toast 的后缀，
> 于是什么都会往里塞。本仓库曾有 4 个 `*Manager` 合计约 1900 行，其中
> `CampusCardManager` 同时管余额、电费、SSO 凭证三件不相干的事。
> 现在统一叫 `*Controller`，并按职责拆成了 `data/campus/` 下几个类。

## 3. 接口

- **不加 `I` 前缀**：`GradesRepository` 而不是 `IGradesRepository`。Kotlin 的接口和类在调用点没有区别，
  前缀只会让 `import` 变长。
- **单方法接口用 `fun interface`**：`CaptchaSolver`、`DavTransport`。这样调用点能写 lambda，
  测试里也不必造一个匿名对象。
- 接口名用**名词**，不要用动词短语：`SnapshotStorage` 而不是 `StorageProvider`。

## 4. 函数

### 4.1 动词表

同一个动作只允许一个动词。下表按「是否联网 / 是否落盘」区分，选错会导致调用方误判代价。

| 动词 | 语义 | 联网 | 落盘 |
|---|---|---|---|
| `refresh*` | 拉最新数据，更新本地缓存与内存状态 | 是 | 是 |
| `reload*` | 从本地重新读一遍（外部改过文件、或需要丢弃内存态） | 否 | 否 |
| `fetch*` | 发请求拿结果返回，**不改**本地状态 | 是 | 否 |
| `read*` | 读本地，失败返回空值/默认值，不抛异常 | 否 | 否 |
| `write*` / `save*` | 写本地 | 否 | 是 |
| `restore*` | 启动时把本地数据恢复到内存 | 否 | 否 |
| `load*` | 组装（可能混合读写）—— **尽量不用**，能说清就用上面某一个 | 可能 | 可能 |
| `clear*` | 清数据，不可恢复 | 否 | 是 |
| `reset*` | 回到初始状态（可能保留持久化） | 否 | 可能 |
| `consume*` | 消费一次性事件（消费后即失效） | 否 | 否 |
| `on*` | 外部回调入口：生命周期、点击、Activity 结果 | — | — |

布尔返回 / 布尔属性统一 `is*`、`can*`、`has*`、`should*`：`isVisible`、`canHide`、`hasSession`、`shouldNotify`。

**不用 `get` 前缀**。Kotlin 的属性本身就是 getter，`getBalance()` 在 Kotlin 里应该写成 `balance`。

### 4.2 反例与修正

| 写法 | 问题 | 改成 |
|---|---|---|
| `loadCard()` / `loadCard(force)` 两个重载 | 一个走缓存、一个走网络，名字看不出代价 | `readCard()` / `fetchCard()` |
| `getXxx()` | Kotlin 不需要 getter 前缀 | 属性 `xxx` |
| `doRefresh()`、`handleClick()` | 动词空洞，没信息量 | `refresh()`、`openSchedule()` |
| `checkLogin()` 返回布尔 | `check` 既像动作又像判断 | `isLoggedIn()` |

## 5. 属性、常量、资源

- 常量 `UPPER_SNAKE_CASE`，且**必须**是 `const val` 或 `@JvmField`：`SCAN_DAYS`、`KEY_THEME_MODE`。
- 可变的类字段用 `private var`，不暴露 `var` 到公共 API（状态变更走方法）。
- 资源：`模块_语义_修饰` 三段式，名字描述**用途**而不是色值（`widget_card_bg` 而不是
  `widget_gray_1`）。注意小组件现在**不走颜色资源**了，配色由 `LitPalette` / `CoursePalette`
  在代码里生成（见第 9 节），所以 `res/values*` 里只剩 `themes.xml` 这类框架必需项。
- 文案不写在代码里？—— 现阶段中文硬编码是**有意的**（只有中文一种语言，抽 strings.xml 会让
  「文案跟布局一起读」这个优势消失）。一旦要加第二语言，必须全量抽到 `strings.xml`。

## 6. 包与可见性

```
com.luolit.app
├── data/          Controller + 平台能力（依赖 Android）
├── model/         UI 状态模型（零 Android 依赖，可纯 JVM 单测）
├── feature/<x>/   独立功能切片：Screen + Mapper + UiState + ViewModel
├── ui/<x>/        导航壳与尚未迁出的编排
├── notify/        通知、定时、广播
├── widget/        桌面小组件
└── login/         内置 WebView 登录
```

- `feature/*` **不许** `import com.luolit.app.data`（`FeatureBoundaryTest` 守着）。需要存储时由 ViewModel 注入端口。
- 默认可见性 `internal` 或 `private`；`public` 只在**跨模块**需要时使用。
- 一个包里的类互相引用是正常的；跨包引用要能说清为什么。

## 7. 豁免清单（技术债，不是规范）

下面这些名字**不符合本规范**，但暂时保留。加新代码不要模仿它们。

| 名字 | 现状 | 何时消化 |
|---|---|---|
| `Store` | 名字太泛（和 `PreferenceStore`/`SessionStore`/`SecretStore` 并列时看不出层级），但引用处太多 | 未定。M2 之后它只剩缓存门面，改名仍是大范围改动 |
| `DataService` | 名字没信息量（实际是教务数据解析） | 未定。已迁到 `core:data/jw/`，改名影响面小了，随时可做 |
| `Xsfw*` / `Zhyd*` | 学校系统原名（学工服务 / 智慧水电），不翻译 | 长期保留 |

已消化（曾在本表里）：

- ~~`UiStyle` / `SeedPreset`~~ —— 连同旧渲染实现一起删除。
- ~~`OverviewLogic` 及其配套~~ —— 已搬进 `feature/overview/`，被概览页真实调用；
  没人用的进度文案与按比例时间轴已在 2026-12-06 连同测试一起删除（`DEFECTS.md` D21）。

## 8. 机器检查

`app/src/test/java/com/luolit/app/NamingConventionTest.kt` 扫描源码，守下面几条。
**这些是硬约束，违反就红**：

1. 源码目录里不存在 `.java` 文件。
2. 所有 `.kt` 文件名是 PascalCase。
3. 不存在以 `I` + 大写字母开头的类型（防匈牙利前缀）。
4. 不存在 `Manager` / `Helper` / `Util` / `Utils` 结尾的类型。
5. `app/model` 下不存在 `*Ui` 结尾（但非 `*UiState`）的类型。

另有一份 `MochiUiConventionTest.kt` 守 UI 语言的统一：

6. Android 正式界面与共享样例都不 import `androidx.compose.material` / `material3`。
7. Android 正式界面中声明了 `@Composable` 的文件必须使用 `ui.feice.mochi.*`，
   Glance 小组件和只挂副作用的文件除外。

格式类规则（缩进、行宽、尾随逗号、import 顺序）由根目录 `.editorconfig` 声明，
IDE 与 ktlint 直接读取，不在本文档重复。

## 9. UI 语言：Android 正式界面用 Mochi

**两端都不使用 `androidx.compose.material` / `androidx.compose.material3`。**
Android 正式页面使用 Mochi（`ui.feice.mochi.*`）。双端课表样例使用 Compose Foundation，因为 Mochi 没有 iOS 构件。

为什么这不是洁癖：

- 两套语言混用时，**同一件小事在不同页面表现不同** —— 一半按钮按下有水波纹、一半没有；
  一半是胶囊、一半是圆角矩形。用户说不清哪里不对，但会觉得这个 App 有点糙。
- **改一次设计要改两遍**。Mochi 那边升级了组件，Material 写的页面不会跟着变，
  于是两边越走越远。
- Material 的主题和 Mochi 的主题**不能同时生效**，混用意味着某个页面的配色是靠猜的。

缺控件时的正确做法：基于 Mochi 的基础件（`MochiListSection` / `MochiButton` /
`MochiDropdown` / `Text`）自己拼，而不是 `import` 一个 Material 组件过来。

### 桌面小组件

Glance 跑在 `RemoteViews` 上，**没有 Compose 运行时**，Mochi 的组件一个都用不了
（`MochiButton` 依赖 `MochiTheme` 的 `CompositionLocal`，用了会直接崩）。
所以 `ScheduleGlance.kt` 只能用 Glance 自己的 `Text` / `Column`。

但它**必须共用同一份配色**：颜色从 `LitPalette.toMochiColorScheme()` 和
`CoursePalette` 取，不许自己写色值，也不许用 `values-night` 资源跟随系统深浅 ——
应用允许独立选浅色 / 深色，小组件跟系统走就会出现「桌面是黑卡片、点进去是白底」。

> 以前的 `colors_widget.xml` + `values-night/colors_widget.xml` 就是这么来的，
> 已经删掉了。小组件深浅现在由 `PreferenceStore.resolvedDark` 决定 ——
> 界面算好写盘的结果，小组件只读，不自己判断系统状态。
