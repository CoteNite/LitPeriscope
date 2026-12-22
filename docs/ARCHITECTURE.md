# 架构说明

> 适用于 `lit_-periscope`（洛理Lite · 洛阳理工学院教务客户端）。
> 本文回答四个问题：代码怎么分层、依赖往哪边走、新功能该往哪加、现在欠了什么。
> 注：旧 Web 主界面、Vue 源码与 Neo 主题实现已删除，七个页面全部原生。
> 学校登录页仍保留 WebView。
> 剩余工作与已知缺陷见 `docs/ROADMAP.md`、`docs/DEFECTS.md`，命名规则（文件 / 类型后缀 / 函数动词表）见 `docs/NAMING.md`。

## 本文导航

| 主题 | 去哪里 |
|---|---|
| 定位、技术栈 | [1. 定位与边界](#1-定位与边界) |
| 模块与包职责、三种存储 | [2. 分层与包职责](#2-分层与包职责) |
| 导航、概览排布、设备偏好 | 2.2 导航 / 2.3 概览排布 / 2.4 设备偏好 |
| 一次刷新、成绩、考试、概览、只读态、校园卡、WebDAV | [3. 一次刷新的数据流](#3-一次刷新的数据流) |
| 主题、尺寸、组件、触感 | [4. 主题与设计系统](#4-主题与设计系统) |
| 构建、工具链、模拟器 | [5. 构建与工具链](#5-构建与工具链) |
| 测试策略 | [6. 测试策略](#6-测试策略) |
| 技术债与已知风险 | [7. 技术债与已知风险](#7-技术债与已知风险) |
| 加页面 / 加字段 / 加图标 | [8. 扩展点](#8-扩展点) |
| 页面「算做完」的标准 | [9. 页面算做完的标准](#9-页面算做完的标准) |

> 本文较长：先读第 1、2 节建立地图，需要改某个域时再跳到第 3 节对应小节。
> 已修历史与性能基线不在本文，见 [`HISTORY.md`](HISTORY.md)、[`PERFORMANCE.md`](PERFORMANCE.md)。

## 1. 定位与边界

只读客户端：所有网络请求都是查询，不提交任何会改变教务数据的写操作（选课、评教、报名一律不碰）。
登录态只保存在本机，不上传任何服务器；教务系统只有一个域名 `lljw.lit.edu.cn`。

### 1.1 技术栈

不追求「兼容老版本」——没有历史包袱，能用新的就用新的。版本号唯一来源是
`gradle/libs.versions.toml`。

| 层 | 选型 | 为什么 |
|---|---|---|
| 语言 / 构建 | Kotlin、AGP 与 Gradle wrapper（版本见构建配置） | Android App 用 AGP 内置 Kotlin；共享库用 KMP，工具链在 KMP 兼容表范围内 |
| 字节码 | Java 21（`VERSION_21` / `JVM_21`） | D8 全量 desugar，record / sealed / 模式匹配都能用 |
| SDK | compileSdk 37.2、targetSdk 37、minSdk 26 | minSdk 26 是 `java.time` 与 Keystore AES-GCM 的下限 |
| UI | Compose BOM 2026.12 + mochi-compose 0.3 + mochi-icons | 只维护一套 iOS 风格组件，Material 依赖已全部移除 |
| 网络 | OkHttp 5.5（唯一出口 `LitHttp`） | 任意方法名（WebDAV 的 MKCOL/PROPFIND）、连接池、透明 gzip、协程取消 |
| 序列化 | kotlinx-serialization（快照 / 同步包 / 教务 JSON 校验） | 编译期生成，无反射；`org.json` 只留在「结构不稳定的爬虫字段」上 |
| 并发 | kotlinx-coroutines（`Semaphore` 限流 + `async` 并发） | 刷新是 N 个独立请求，串行纯属浪费 |
| 安全 | Android Keystore AES-256/GCM | cookie 与密码不落明文；Keystore 不可用时降级明文而不是丢弃会话 |
| 验证码 | ONNX Runtime 1.22（full 版） | int8 模型含 `ConvInteger`，mobile 版缺该算子；1.32 的 arm64 库 36MB，1.22 只有 18MB（APK 内 6.6MB），两者都 16KB 页对齐 |
| 测试 | JUnit4 + Robolectric 4.18 + MockWebServer 3 | 纯 JVM 跑，不依赖真机；网络层用 MockWebServer 断言方法名与响应体 |

## 2. 分层与包职责

```
com.luolit.app
├── LitApplication.kt  进程入口：创建唯一的 AppContainer（手写 DI，不引 Hilt）
├── data/           app 侧存储、业务编排与平台能力
│   ├── AppContainer.kt     依赖容器：Store + 事件通道 + 账号代际 + 各 Controller
│   ├── AppEvents.kt        一次性事件通道（提示 / 打开网页 / 拉起支付页），与状态流分开
│   ├── SessionGate.kt      账号代际，登录/退出 +1，在飞的刷新据此作废
│   ├── Store.kt            缓存数据门面：快照、手动考试、余额、电费、浴室、查寝记录
│   ├── StoreGradesRepository.kt  成绩仓库适配器（把 Store + DataService 接成端口）
│   ├── CaptchaOcr.kt       验证码识别（ONNX + 模型 assets，属于平台能力，不进 core:data）
│   ├── CasSso.kt / CasAutoAuth.kt / CasSliderSolver.kt   WebView 登录流程
│   ├── XsfwWebSession.kt / ZhydWebSession.kt   统一身份换票后的 WebView 会话
│   ├── DeviceLocation.kt
│   ├── checkin/CheckinController.kt  智能查寝：状态、定位、签到（自有 StateFlow）
│   ├── exams/ExamController.kt       手动考试：排序规则与落盘
│   ├── dav/DavController.kt          WebDAV 同步的界面侧编排
│   ├── edu/                         教务刷新与登录失效
│   │   ├── EduController.kt          一次刷新 = 一个 Snapshot
│   │   ├── EduAuthController.kt      教务自有登录口（自动登录）
│   │   └── RefreshLabels.kt          刷新结果的措辞
│   ├── settings/                    偏好、提醒、刷新、诊断、更新
│   │   ├── AppearanceController.kt   深浅 / 动态取色 / 液态玻璃 / 称呼
│   │   ├── NotifyController.kt       提醒开关与本地通知
│   │   ├── RefreshController.kt      后台定时刷新的开关与节流
│   │   ├── DiagnosticController.kt   登录日志、会话与凭证状态
│   │   └── UpdateController.kt       版本检查
│   └── campus/                       统一身份域，六件套
│       ├── CardController.kt         校园卡：余额、静默续签、充值下单
│       ├── PowerController.kt        电费：读数、用量预测、充值（换票路径与卡不同）
│       ├── SsoController.kt          统一身份：Keystore 凭证与自动重登熔断
│       ├── CampusCoordinator.kt      跨域动作：绑定回调、模拟掉线、重登诊断、解绑
│       ├── BathController.kt         澡堂：浴室列表、选时段、下单、退订
│       └── SsoRenew.kt               自动重登结果 → 异常的统一映射
├── model/          与 UI 无关的纯状态模型（AppearancePrefs / *UiState）
├── feature/        原生功能垂直切片，一页一个目录，**不许 import app.data**
│   │               （见 FeatureBoundaryTest）
│   ├── overview/          OverviewScreen / Mapper / UiState + OverviewLogic / TimelineTouch / NextClassHint
│   │                      + LitRechargeSheet（校园卡与电费共用的充值弹层）
│   ├── schedule/          ScheduleScreen / Mapper / UiState
│   ├── exams/             ExamsScreen / Mapper / UiState
│   ├── grades/            GradesScreen / Mapper / UiState / GradesViewModel
│   ├── checkin/           CheckinScreen / Mapper / UiState
│   ├── bath/              BathScreen / Mapper / UiState
│   └── settings/          SettingsScreen / Mapper / UiState
├── ui/             原生表现层的公共部分与 ViewModel
│   ├── native/            Mochi 导航壳（NativeApp：MochiTabScaffold + MochiNavHost）
│   ├── overview/ schedule/ exams/ checkin/ bath/ settings/
│   │                      各页 ViewModel：只转发 Controller 的状态与意图
│   ├── TaskViewModel.kt   跨页共享的界面状态与生命周期动作
│   └── AutoRefreshScheduler.kt  定时刷新
├── widget/         桌面小组件（Glance + Compose，与主界面同一套设计语言）
└── login/          内置 WebView 登录（刻意不用 Compose）

core/
├── model/          KMP 共享课表/考试/成绩快照模型；Android 专属统计规则在 androidMain
├── data/
│   ├── net/                LitHttp（唯一 HTTP 出口，OkHttp 5）、LitApi（教务接口 + 登录失效判定）、ApiException
│   ├── jw/                 DataService（一次刷新 = 一个 Snapshot）、JwAuth、手动考试、周次锚点、登录日志
│   ├── card/               CardApi、充值
│   ├── campus/             洗浴、电费、查寝、用电预测
│   ├── sync/               WebDav 客户端、同步包与冲突判定
│   ├── support/            更新检查
│   ├── pref/               PreferenceStore：主题、排布、提醒开关、WebDAV 配置
│   ├── session/            SessionStore：各类 cookie（Keystore 加密）、账号信息
│   ├── security/           SyncSecret（Keystore AES-GCM）、SecretStore（自动登录凭证）
│   ├── SnapshotStorage.kt  快照文件读写端口
│   ├── SnapshotRecalculator.kt  统计重算
│   └── GradesRepository.kt 成绩仓库端口
└── designsystem/   Android Mochi 主题 + Ionicons 图标语义层（LitIcons / LitIcon / LitIconTile）

shared/
├── commonMain/    Compose Multiplatform 课表、账户设置、教务会话与缓存规则，依赖 core:model
└── iosMain/       WKWebView 手动登录、URLSession 只读取数、Keychain 会话和本机缓存

iosApp/
└── iOS 26+ 宿主与 TimetableSmokeTests
```

> 增删目录时**顺手改这张图**。历史上 `ui/OverviewLogic.kt`、`ui/*Controller.kt`、
> `ui/native/NativeMigrationPlaceholder.kt` 长期留在图里，而代码早已搬走或失去引用，
> 结果是读文档的人去找一个不存在的文件。

### 2.1 三种存储的分界

| 存什么 | 位置 | 退出登录时 |
|---|---|---|
| 主题、页面/卡片排布、提醒开关、WebDAV 配置 | `PreferenceStore` | 保留（设备偏好），只重置与账号相关的开关 |
| 教务/校园卡/查寝/电费 cookie、账号信息、自动登录凭证 | `SessionStore` | 全清 |
| 快照、手动考试、余额、电费、浴室、查寝记录 | `Store` | 全清 |

三者共用同一个 `litkb` SharedPreferences 文件，所以老用户升级不需要迁移数据。

凭据用 `SyncSecret`（Android Keystore 里一把不可导出的 AES-256，AES/GCM）加密后存 `<key>.enc`。
首次读到明文旧值时就地迁移：加密写回、删掉原文。Keystore 不可用（定制 ROM、被 root）时
**退回明文而不是丢弃**——cookie 丢了等于每次打开都要重新登录，那比明文更糟。

Gradle 模块依赖方向是 **app → core:data → core:model**，以及 **app → core:designsystem**；
共享课表走 **iosApp → shared → core:model**，Android debug 样例也使用共享的 `Week` / `Lesson` 和课程呈现。
Android 正式页面继续用 Mochi，沿用现有快照和偏好格式。
`feature/` 是 `:app` 内的包，不是独立 Gradle 模块。`:core:designsystem` 不依赖任何业务模块，
`:core:data` 不依赖 app 或 `TaskViewModel`。反向依赖不允许：

- **`feature/` 为什么不拆模块**：每个页面都要读好几个 Controller 的 `StateFlow`，拆成模块后要么
  给每个 Controller 建一遍端口接口，要么让 `:feature:*` 依赖 `:app`（反向）。边界改用
  `FeatureBoundaryTest` 守（`feature/` 下任何文件不许 `import com.luolit.app.data`），
  等模块边界真能带来编译期收益（并行开发、单独出包）再拆。

- `core:model` 不依赖 Android UI、app 或网络；
- `core:data` 不 import `ui` 或 app 基础设施；平台能力（WebView 登录、ONNX 验证码识别）留在 app，通过端口注入；
- 快照模型、学期代码、成绩统计与文件读写只在 `core:model` / `core:data` 有唯一实现，app 侧不再保留类型别名或转发入口，直接 import 核心模块；
- 成绩页不直接发网络请求，经 `GradesRepository`；其余页面的数据由 `data/` 下各域 Controller 编排，界面只消费 `StateFlow`；
- 小组件不解析教务原始 JSON，只读 `Store` 落盘的 `snapshot.json`，经 `FileSnapshotStorage`
  解成 `core:model` 的 `TimetableData` 后再排版。
- 小组件是 **Glance（Compose）** 实现：一个 `GlanceAppWidget` 用 `SizeMode.Responsive` 覆盖
  紧凑 / 单栏 / 双栏三种尺寸，布局是 Kotlin 代码 —— 没有 XML 布局、没有 `RemoteViewsService`、
  没有「先推列表再推容器」那套时序补丁。
- **只回答一个问题：接下来上什么课。** 今天有课就显示今天；今天没课就往后找第一个有课的
  日子，标题写明「明天 / 后天 / 本周日 / 下周一」，两周内都没课才转空态。没有切换按钮，
  也就没有需要按实例持久化的偏移状态。
- 行数据仍由纯函数 `WidgetRows` 产出（`rowsAt(data, offset)` / `summaryAt(data, offset)`），
  因此「哪几天有课、排序对不对、相对日期怎么写」都能在 JVM 里断言。
- 「哪天有课」复用 `Week.lessonsOn`，与课表页同一份规则；小组件不再自己遍历原始 JSON。
- 一次渲染只读一遍 `snapshot.json`（`WidgetRows.load`），今天、明天、下次课程共用这份 `TimetableData`。
- **点击一律是 `actionStartActivity` 打开 App**：卡片与课程行都绑同一个启动意图（落到课表页），
  桌面上的直觉是「点哪儿都进 App」。Glance 的 action 由系统以本应用身份执行，接收器保持
  `exported=false` 即可 —— 不需要为某个桌面开后门。
- **配色不跟系统走，跟应用偏好走**。颜色从 `LitPalette.toMochiColorScheme()` 与
  `CoursePalette` 生成（`widget/WidgetColors.kt`），**没有 `values-night` 资源、也没有
  独立的 `widget_*` 色号**。深浅读的是 `PreferenceStore.resolvedDark`（界面算好写盘的结果），
  小组件自己不判断系统深浅 —— 它跑在后台渲染路径上，`configuration.uiMode` 读到的是旧值，
  出过「跟随系统 + 系统深色时桌面卡片是白的」。
- **Glance 的 `ColorProvider` 能吃 Compose `Color`**（`ColorProvider(color)` 重载），
  这是小组件和主界面共用同一份配色的前提。

这样做的收益是可测：`OverviewLogic`、`TermCode`、`WeekAnchor`、`UpdateChecker`、成绩 mapper 与 `GradesViewModel` 都能在 JVM 里直接断言，不需要 Robolectric 之外的重型依赖。

### 2.2 导航：标签页 + 推入式二级页

iOS 正式入口为共享周课表，账户设置和首页都可打开学校登录页。登录页使用原生导航控制器呈现；
取消会回到原页和缓存。Android debug 样例独立启动，双端验收见 [iOS 教务课表验收](#ios-教务课表验收)。

导航不用自建的 `HorizontalPager` + 底部条，而是 Mochi 的两层结构：

```
NativeApp
 ├─ MochiTabScaffold(items = 可见标签, state = tabState)   ← 根页：概览 / 课表 / 考试 / 成绩 / 校园生活
 └─ MochiNavHost(startDestination = TabsRoute)             ← 其余页面由它推入
      ├─ "settings"                 设置首页
      ├─ "setting/<page>"           设置分组页（账户 / 外观 / 概览卡片 / 页面设置 / 提醒 / 自动刷新 / 网盘同步 / 诊断 / 关于）
      ├─ "bath"                     澡堂详情
      └─ "checkin"                  查寝详情
```

标签页**最多五个**，由 `PageLayout` 决定显示哪几页（设置 → 页面设置）。概览与课表不可关：
标签栏最少要留两个能点的页面，否则用户连「页面设置」都进不去。隐藏的页面不是被删除 ——
`NavPage` 枚举里仍在，外部跳转（通知 / 小组件）落到被关掉的页面时会先把它重新打开。

**根页是标签、其余是推入**，不要反过来：设置首页不是标签，但它必须能从每个一级页面
右上角的 `LitSettingsButton` 进去，所以它只能是推入页。

#### 为什么用 `MochiNavHost` 而不是自己叠 `Box` + `BackHandler`

自建叠层只有「按下即返回」：没有预测性返回时那个跟手缩放的圆角配对动画。要用上它，**两件事
必须同时成立**：

1. `MochiNavHost(predictiveBack = true)`；
2. `AndroidManifest` 里 `android:enableOnBackInvokedCallback="true"`。

第 2 条漏了不会报错、不会警告，只是功能静默不存在 —— 已经漏过一次。改返回手势前先查 manifest。

#### 路由归一化

外部通知、小组件、`EXTRA_ROUTE` 三个来源的写法不一致（`settings` / `setting` /
`setting/account`）。`normalizeHint()` 把 `setting` / `settings` 统一成 `SettingsRoute`，
**不归一的话旧的 `setting` 会被当成标签路由，静默跳不动**。

`isInSettings()` 判断要写成「等于设置首页 **或** 以 `setting/` 开头」：只判前缀的话，
停在分组页时会叠出两层设置页。

#### 推入页必须自带 `refresh()`

各 Controller 初始是空状态。路由分支里要 `LaunchedEffect(Unit) { refresh() }`，
不然进去看到一片空白 —— 页面「做完了但进去是空的」通常就是漏了这一句。

### 2.3 概览卡片：首页也是一份排布

`OverviewLayout` 与页面排布无关，它只管「首页先看哪张卡」：`order` + `hidden`、存名字不存下标、
隐藏保留坑位。概览页真的按它决定渲染哪些卡、按什么顺序。

```
OverviewLayout(order = 卡片的顺序, hidden = 关掉的卡)
        │
        └─ visible ──► OverviewScreen 的 LazyColumn 按序逐张渲染（item key = 区块名）
```

- **最后一张不能关**（`canHide`）：首页整页空白会被当成加载失败，而不是「我自己关的」。
  模型里 `withVisible` 挡一次。
- **考试倒计时与学期进度会因为没数据而整块不渲染**，即使开关是开的。所以不要把这两行
  显示成「已隐藏」——「没数据」和「用户关了」是两件事，混在一起用户会以为设置没生效。
- **宽屏并排只在相邻时生效**：默认顺序里「学期进度」和「这一周」挨着，平板/横屏合成一行两列；
  用户把别的卡插到中间，它们就各占一行。判断写在渲染循环里（`sections.getOrNull(i + 1)`），
  不为这种组合再造一个「复合区块」。
- **`item(key = 区块名)`**：上移下移是同一张卡换位置，key 让 Compose 认得出是同一条内容，
  滚动位置与内部状态（比如「这一周」的网格）跟着走，而不是被当成新 item 重建。

编辑入口在 **设置 → 概览卡片**：顺序、显隐、恢复默认都在这一页，改完立刻生效。

### 2.4 设备偏好：哪些跟着账号、哪些不跟

`Store` 里两类键混存，退出登录时**只清账号相关**（`clearAll`）：

| 跟随账号（退出即清） | 设备偏好（退出保留） |
|---|---|
| `cookie` / `userName` / `userId` / `dataAt` | `themeMode`（浅色/深色/跟随系统） |
| `snapshot.json`（快照文件） | `dynamicColor`（是否跟随壁纸取色） |
| | `overviewOrder` / `overviewHidden`（首页卡片排布，见 2.3） |
| | `nameMode` / `nickname`（概览称呼） |
| `manual-exams.json`（手动考试） | |
| `cardCookie` / `cardBalance` / `cardNo` …（校园卡，见 3.9） | |

校园卡那组单独一行是有意的：它**不是**教务登录态的一部分，两边各存各的，
一边过期清 cookie 不会把另一边带走（`StoreTest` 有对应用例）。

**但「退出登录」两套一起清**：用户点的是「退出登录」，不是「退出教务」；
而且登录态在盘上有两份——`Store` 里那串 cookie，和内置 WebView 的 `CookieManager`。
只清前者的话，下次点「登录」WebView 会带着旧会话直接跳回内网，用户看到的是
「退出没生效」。所以 `logout()` / `unbindCard()` / `fullLogout()` 都调 `WebSession.clear()`。

`OverviewLayout`（首页卡片顺序与显隐）走「读时回落」而不是「切时写状态」：存的名字认不出来时
由解析逻辑丢掉、补缺页，所以降级安装、手工改偏好都不会出现半张卡。成绩页的学期选择同理，
由 `activeGradeTerm` 在读取时校验，不落盘。

（`DockStyle` 与 `NavLayout` 曾经也是这条规则的例子，两者已随「没有消费方的偏好」一起删除 ——
现在的页面显隐是 `PageLayout`：它只存「关掉了哪几页」，概览与课表强制显示。）

偏好的**类型**也要容错。`prefs.getInt` / `getString` 在磁盘上的类型与声明不符时抛
`ClassCastException`，而 `Store` 的读取发生在 `TaskViewModel` 构造里 —— 一抛就是启动即崩，
用户连设置页都进不去自救。所以读取统一走 `prefs.all[key] as? String / as? Number`：

| 场景 | 结果 |
|---|---|
| 键不存在 | 缺省值 |
| 类型不符（如 `snapSchema` 存成字符串） | 缺省值（等价于「这项没设置过」） |
| 正常写入 | 原值 |

正常升级不会撞上（同一把 key 的类型不复用），但刷机迁移、降级安装、手工导入偏好都会造出这种数据。
`StoreTest` 锁住这条：整数键被写成字符串时，`readSnapshot` 返回 null 而不是崩。

## 3. 一次刷新的数据流

```
EduController.refresh()
  └─ DataService.build(cookie)            IO 线程
       ├─ LitApi.alive()                  探活，区分「登录失效」与「网络错误」
       ├─ LitApi.monthWeekMap()           校历 → 当前周次 + 学期代码
       ├─ LitApi.calendar()               课表事件（lx=kb）
       ├─ LitApi.terms() + examEvents()   历史学期考试（lx=ks，仅公共课）
       └─ LitApi.grades()                 全部成绩
     ↓ 组装 Snapshot（周次 / 18 周课表 / 考试 / 成绩统计）
Store.writeSnapshot()                     filesDir/snapshot.json + 时间戳
     └─ ScheduleWidgets.refresh()         通知小组件重绘
（手动添加的考试不在这里：独立文件 manual-exams.json，与快照各自存活）
StateFlow<EduUiState> → Compose 重绘
```

失败语义统一在 `ApiException.auth` 上：`auth=true` 才会清登录态并回到登录门，网络错误只提示不清数据。

### 3.0 刷新入口与反馈

**没有刷新按钮**：各页刷新都走下拉刷新手势，由 Mochi 脚手架（`MochiLazyLargeTitleScaffold`
的 `onRefresh`）提供。手势只在当前页已经滚到顶部时接管，不影响列表滚动。

「未登录」与「登录已失效」必须分得开：前者是用户自己的选择（主动退出、从未登录、刚解绑），
后者才是故障。旧实现把两者都写成「已失效」，退出登录后下拉会被告知「已失效」；
后来矫枉过正，干脆一声不吭 —— 现在统一为「任何一次手动刷新都给一句原因」，只是语气不同，
措辞在 `data/edu/RefreshLabels.kt`。

### 3.1 成绩统计口径

GPA 必须与教务「平均学分绩点」对得上，否则用户第一眼就认为数据错。教务的算式是
`Σ(学分 × 课程绩点) / Σ学分`，但**分母不含通识选修课**（线上慕课、线下公选）；
这类课成绩普遍偏高，混进去会把 GPA 抬高 0.05~0.23。

成绩接口不返回课程类别，只能按本校教务的命名约定从前缀识别（`Gpa.isGeneralElective`）：

| 前缀 | 含义 | 例子 |
|---|---|---|
| `m…` | 线上慕课 | `m《论语》精读` |
| `x…` | 线下公选 | `x摄影基础与鉴赏（线下）` |

规则要求前缀后紧跟非 ASCII 字符，避免误伤 `Math…`；0 学分课程（入学教育）本来就不加权。
口径一改，`Store.SCHEMA` 必须 +1，让旧快照里的派生统计失效重拉。

`SnapshotRecalculatorTest` 的「GPA 按教务口径算 不含通识选修」用例锁住口径
（高数 + 两门通识选修 + 英语 → 3.73），`GradeStats.gpa` 是唯一实现。改统计逻辑前先看它。

### 3.2 成绩页的显示范围

只有**一个状态**：当前选了哪个学期，空串就是全部。UI 上是一个学期下拉框（`TermSelect`）：
默认「全部学期」，展开是各学期倒序。`visibleGradeTerms` 决定「看哪些学期」，`gradeStatFor` 决定「顶部四格算什么」：

| 选中 | 学期卡片 | 顶部四格 |
|---|---|---|
| 空串（默认） | 全部学期，倒序平铺 | 累计：GPA / 加权均分 / 门数 / 学分 |
| 某个学期键 | 只留该学期 | 该学期自己的 stat（`GradeTerm.stat`） |

四格必须跟着范围走，否则会出现「累计 53 门」压在「13 门 · 28 学分」上面的自相矛盾 ——
两个数字都来自教务，只是一个累计一个单学期。

早先这里是「全部学期 / 单学期」两段式（`GradeMode`）加一个只在单学期下出现的胶囊条。之所以拆掉：
先切模式再挑学期要多一次点击，而且「模式」与「学期」两个状态并存时容易各说各话
（模式还是单学期、筛的却是上一轮留下的学期）。现在点哪一项就是哪个范围，没有中间态。

学期一多，横向胶囊条就要滑着找，而且「当前选的是哪个」只能靠颜色分。所以胶囊条换成了下拉：
点开是完整列表，当前项带对号。`TermSelect` 是同一个组件在考试页、成绩页、考试编辑表单里复用的。

选了学期后统计行只说「25–26 春 · 共 13 门」，门数不重复报第二遍。

学期选择不落盘，`activeGradeTerm` 在读取时校验：存在就沿用，被新数据淘汰（换账号、教务撤学期）
就回落到「全部」。**不回落最近学期**——默认视图应是全貌，不该在用户没点的情况下悄悄缩成一个学期。

### 3.3 考试：教务只给公共课，专业课手动补

教务没有独立的考试接口，考试是日历接口里 `lx=ks` 的事件。**只有公共课/学科基础课的统考会进这个事件流**：
考场、座位号由教务处统一排，所以查得到；专业课的期末考试时间由任课老师通知，系统里根本没有。

所以「哪门课算公共课」不需要猜——**判据就是它在不在这个事件流里**。用真机数据核对过：
17 场历史考试全部是思政、数学、英语、物理、军事理论，而成绩单上 53 门课里的
Java、数据结构、操作系统、计算机组成原理、数据库、软件工程、Windows/Linux、Web、算法、Python
一门都没有出现过。教务接口里也**没有课程性质字段**，只能靠这个来源判断，不能按课名推断。

两个取数上的坑：

- **学期归属按考试日期反推**（`TermCode.ofDate`），不跟着「这次请求是为哪个学期发的」走。
  一次日历请求的区间可能跨学期，沿用循环变量会把 6 月的考试挂到下一个学年。
- **春季学期的起始日是次年的 2 月**。`202502` 是 2025-2026 学年第二学期，2026 年 2 月开学；
  早先错用了学年起始年，区间整体前移一年，结果 2026 年 7 月的三场考试一直没被拉到。

于是「考试」页有两个数据来源，在 `ManualExam.merge` 里合成一份再按学期分组：

| 来源 | 存储 | 可编辑 | 说明 |
|---|---|---|---|
| 教务 `lx=ks` | 快照 `snapshot.json` | 否 | 每次刷新整体覆盖，权威数据（考场 / 座位） |
| 手动添加 | `filesDir/manual-exams.json` | 是 | 用户手敲，落盘即存，退出登录才清 |

两条硬规则：

1. **手动记录不能进快照**。快照每次刷新被整份覆盖，混进去必然被冲掉；也不放 SharedPreferences
   ——那是一份 XML，`Store` 在构造 ViewModel 时同步读，记录一多会拖慢开屏。
2. **同一场考试以教务为准，但只对手动那条生效**。判重只看「同一天 + 同一开始时刻 + 同一门课」：
   手写时用户常常还不知道考场，等教务发布了应当覆盖自己那条，而不是并排显示两条。
   **手动记录之间不互相去重**——一门课本就可能有多场（期中与期末、正考与补考、理论与上机），
   各自有独立 id。早先在「已合并结果」里查重，第二条手写记录被第一条吞掉：文件里存了两条，
   页面上只显示一条。放开之后列表 key 必须换成 `id`，「日期|时刻|课程」会撞 key 直接崩溃。
   备注（`note`）就为了这几场能分开：卡片时间行最前面显示，如「补考 · 09:00–11:00 · XD415」。
3. 清理时机跟账号走：`clearAll()`（退出登录）删文件，`clearData()`（刷新 / 换登录态）不动它。

校验与时间归一也在 `ManualExam`（纯函数，`ManualExamTest` 覆盖）：`9:00` / `0900` / 全角冒号
都收成 `09:00`，时间不合法时明确说是「开始」还是「结束」不对，而不是一句「格式错误」。

### 3.4 概览的三态：有课 / 正在上 / FREE

`headlineOf` 把「此刻」归成三种 tone，卡片据此换形态：

| tone | 含义 | 折叠态 | 展开态 |
|---|---|---|---|
| 0 | 正在上 / 还没到下一节 | 灰点 + 「正在上课 · 课名」/「下一节 · 课名」 | 今日时间轴 |
| 1 | 今天的课已上完 | 彩色 `FREE` + 下次上课提示 | **下次上课**（日期 + 当天课程） |
| 2 | 今天没有课 | 同上 | 同上 |

tone 1/2 展开后不再显示今天的时间轴：今天的课都结束了，再看一遍流水账没有意义，
用户此刻要的是「下次什么时候上课」。`nextClassDay` 扫**全学期**课表，取「还没开始的最早那节课」
所在的那一天——所以周五晚上看到的「下次」是下周一，而不是空列表。

### 3.5 概览的考试倒计时

概览里所有「还剩多久」的信息都走纯函数，界面只负责画：

| 函数 | 作用 |
|---|---|
| `upcomingExams(exams, today, now, limit)` | 取「还没考完」的最近几场，按日期 / 开始时刻 / 课程名排序 |
| `ExamCountdown.running(now)` | 今天这场是否已开考（用于显示「进行中」而不是「0 天」） |

判定用的是**结束时刻**而不是开始时刻：今天 11:00 考完的那场，晚上还挂在卡片上说「今天」
是错的。`limit` 默认 3 —— 概览只回答「最近要考什么」，完整清单在考试页。

脏数据（日期解析不了）逐条跳过而不是整卡消失：一条坏记录不该把倒计时藏起来。
概览的卡片不放跳转按钮（「查看课表 ›」「全部成绩 ›」都已移除），翻页统一交给底部标签栏：
一块可点的文字压在不可点的卡片里，点偏一点就没反应，反而不如明确只从底部导航走。

### 3.6 学期进度条：高度就是每周课量

那一排竖条不只是刻度尺，还是整学期的课量柱状图。`weekLoads(weeks)` 把每周节数折成
0.18~1 的比例，界面用 `barHeight * ratio` 当静止高度：

- **相对刻度，不是绝对刻度**。按「节数 / 最满的一周」算，22~26 节的常态排布只差几 dp，
  看不出起伏；改成「最满 = 1、最闲 = 0.18」的相对刻度，这几点差异会铺满整根条。
- **0.18 是给空周的地板**。假期、调课周的竖条缩成一小截而不是消失——「这周没课」与
  「这周没数据」在视觉上必须分开。
- **全学期课量一致时退回等高**：高度不承载信息时不要假装有信息。
- **高度读不出数字，就把数字写出来**：`第 N 周` 右侧补 `N 节`，0 节写「无课」，
  拖动时跟着手指指向的那一周实时变化。
- 条高变化不影响卡片高度：那一排的容器仍然是固定 `barHeight + 10dp`，卡片不随数据抖动。
- 拖动时选中的那条拉到 `barHeight + 8dp`（比任何一周都高），保证按下一定有反馈——
  哪怕当前周本来就顶满，也得看得出「手指抓住了哪一条」。
- **松手不再跳转，上滑才进课表**。条子一格只有十几 dp 宽，原来「长按拖到某周、松手即跳」
  时手指一抖就翻页；而概览是 pager 的第一页，翻错要滑两次才回来。现在拖动只做预览
  （`第 N 周 · N 节` 跟着手指走），要继续往上推过 `ConfirmLift = 40dp` 才进入那一周，
  松手生效，推够的瞬间轻震一下。
- **横向每过一格震一记（表针刻度）**：`dragIndex` 真的变化时调 Mochi 的触感接口。
  条子一格才十几 dp，手指盖住时看不出选中哪条，这一下一下叠起来就是可数的定位；
  只在变化时震，同格内的指尖抖动不会连成嗡嗡声。
- **提示只在按住时出现，且画在条子上方**（周次那一行右端）。常驻一句「长按拖动选周，上滑
  进入课表」等于每次看概览都要读一遍，而真正需要它的只有手已经按下去的那一瞬间；放上方
  还有个实际原因——手指按住条子时，下半张卡都在手掌底下。两句话随进度切换：
  「上滑进入第 N 周课表」→ 推够后「松手进入第 N 周课表」并转主题色。
- 上滑与「横向选周」方向正交，不会互相误触发；起手 `ArmLift = 12dp` 之后周次就锁死，
  否则手指上滑时带的几像素横移会把落点改到隔壁周。手势状态机仍是一个 `pointerInput`：
  单击、长按、拖动、上滑共用同一串事件，拆成多个会互相吃掉 down。

### 3.7 登录态失效：只读，不锁门

教务接口用 `ApiException.auth == true` 表示「未登录」。这条分支的处理方式是产品层面的取舍，
值得单独写下来：

| | 旧做法 | 现在 |
|---|---|---|
| cookie | 清掉 | 清掉（已经无效，留着只会再失败一次） |
| 快照 / 手动考试 | **一起清掉** | **保留** |
| 界面 | 跳登录门，什么都看不到 | 进「只读浏览」，照常看图 |
| 想刷新的用户 | 只能看到登录页 | 下拉刷新给出「未登录」；账户管理里一次点击登录 |

**为什么保留缓存**：课表、考试、成绩是「离线也有用」的信息。cookie 过期只在需要访问教务时
才有意义，用户此刻最需要的恰恰是「明天几点上课」。清掉缓存等于把可用信息换成一个登录按钮。

三处配套的状态，缺一个就会露馅：

- `Store.sessionExpired`：**持久化**的失效标记。cookie 已经被清掉，「cookie 为空」既可能是
  「从没登录过」也可能是「刚失效」，必须靠这个标记区分——否则重启后缓存还在却仍被送去登录门。
- `UiState.readOnly`：界面据此收掉「＋」、拦下写操作；下拉刷新会给出「未登录 / 登录已失效」。
- `UiState.everExpired`：区分「被服务端判失效」与「自己退出」。两者都只读，但文案与是否兜底不同。
- `UiState.loginRequest`：只增不减的计数器。布尔值在「连点两次刷新」时第二次不变化，
  界面收不到事件；计数每次 +1，外壳 `LaunchedEffect` 拉到变化就去开登录页。

写入边界画在**会改数据或要账号**的动作上：新增/删除手动考试、上传到网盘、刷新。**读一律不拦**——
那正是缓存留着的目的。`blockedByReadOnly()` 统一拦下并给出「只读浏览中，重新登录后才能修改」。

只读态**不自动重试**：cookie 已经没了，定时刷新只会白费一次往返，还会把「刷新失败」的叉号闪给用户看。

#### iOS 共享课表

`EduTimetableController` 只提交当前教务会话成功取得的课表，课表请求独立于成绩和考试。
手动登录依据受保护首页的当前用户标记确认会话。维护页等未知响应提示暂不可用，保留原会话和缓存。
学校成功返回新会话的课表前，先前课表仍标为只读。当前用户标记须用授权账号核对本校格式。
[同厂商部署参考](https://github.com/xiongyuanjiu-sudo/chengfang-edu-api-docs#35-教务系统会话建立get-newssologin)
同一会话只更新已查询周，未重查的周保留原更新时间。换会话不合并先前课表；即使查询返回空课表，也整份替换旧会话缓存。
并发手动登录按验证发起代际提交，较早的验证不能覆盖较晚的登录结果或退出动作。

iOS 使用无痕 `WKWebView` 打开学校页面。应用不读取密码，只接收适用于教务接口的 Cookie，并用设备绑定的 Keychain 保存。
课表与成功时间写入不参与系统备份的本机账号目录。自动刷新仅在前台按开关和数据更新时间判断；
有缓存且关闭自动刷新时不发起请求，首次无缓存且已登录时仍可加载。
完全退出清理期间不显示旧课表、不接收新会话；应用下次启动或回前台时重试，成功后回到初始入口。
「退出并清除教务账户」仍保留课表供只读浏览。

### 3.8 状态卡：两支分支，一个「现在」

顶部那张卡分两支：今天有课时是**时间轴**，空闲时是**下次上课**。它们共用 `ScheduleRow`，
所以时间列宽（56dp）、卡片圆角、状态胶囊位置、meta 行都天然一致——此前是两套独立实现，
改一处文案就漏一处。

折叠态的三段式：`title`（在上什么/下一节）、`detail`（时间 + 教室）、`badge`（还剩多久）。
**badge 必须单独占位**：它原先是拼在 detail 末尾的（「… · 还有 65 分钟下课」），
一行放不下就被省略号吃掉，最要紧的那个数正好被吃掉。

展开态修过一个把事实说反的 bug：**「现在」不再单独成行**。旧规则按时间顺序把 `NowNode`
插进节点序列，上课时就落在「当前这节课」之后、「下一节」之前，读起来像「这节已经下课、现在是课间」。
现在的规则是：

- 有课正在上 → 不产生 `NowNode`，那一刻由这节课自身承载（行内写 `现在 10:35`，
  线路上的大圆环也画在它身上）；
- 空闲（课间 / 课前）→ 插一行虚线 `现在 · FREE`，位置在下一节课之前；
- 课上完 / 全天没课 → 整支换成「下次上课」，此时用户关心的是下一次，不是今天的流水账。

`todayAxis` 是纯函数，这三条规则在 `OverviewLogicTest` 里逐条断言。
四个时段（上课中 / 下一节 / 课间 / 放课后）的界面形态仍靠真机目测，暂无渲染冒烟测试
（原因见第 6 节）。

### 3.9 校园卡余额：登录归 WebView，取数归 App

一校通（校园虚拟卡）和教务是两套完全不同的账号体系，但落地方式是同一套：**WebView 人工登录一次，
把 cookie 存下来，之后所有请求都带着它走**。差别在于「登录之后」怎么取数。

链路（实测）：

```
GET http://ecard.lit.edu.cn/homesso/openHomePage
  → 302 http://ids.lit.edu.cn/authserver/login?service=...   （未登录）
  → 登录成功回跳到 homesso，页面服务端渲染余额
```

关键在于：**首页是服务端渲染的**，并非前端画出来的。所以只要带上 `ecard` 域的 JSESSIONID
直接 GET，拿到的 HTML 里就有：

```html
<input id="cardbal" type="hidden" value="10.62">      ← 主取值点
<span name="showbalanceid">余额：10.62  元</span>      ← 兜底
```

据此分工：`CardLoginActivity` 只负责登录并交出 cookie，`CardService` 负责带 cookie 取数与解析
（`CardApi.parse`）。这样做的三个好处：

1. **刷新不必再开网页**：一次普通 GET，比拉 WebView 便宜得多；
2. **解析规则可单测**：`CardApiTest` 直接喂真实 HTML 片段；
3. **失败可分辨**：302 到 CAS = 登录失效（`ApiException(auth = true)`），有页面但没余额 = 页面改版，
   两者对应界面上的不同文案。

#### 凭证分仓

校园卡 cookie 存 `cardCookie`，与教务的 `cookie` **完全分开**：

- 教务 401 只清教务的，卡片照常显示（顶多是「上次读到」）；
- 卡片过期只清卡片的，课表不受影响；
- 退出登录（`clearAll`）把两者一起清——换个人登录不该看见上一个人的余额；
- **CAS 密码不落盘**。一校通的登录态是「有验证码 + 设备指纹」的人工登录，
  为了省一次输入把密码存起来，性质和「只读教务」完全不同。

#### 失效后保留数字

`ApiException(auth = true)` 时清 cookie 但**保留余额字符串**，界面进入「已失效」形态：
数字压暗、副行写「登录已失效 · 上次读到 21:23」、按钮变成`重新绑定`。
理由是余额是「钱」：一个标了时间的旧数字比一片空白有用，但不能假装它还准——
所以压暗 + 明说上一次是什么时候读的，两者缺一不可。

状态推导全在 `CardUi` 的三个取值上：`bound`（有没有 cookie）、`hasBalance`（有没有数字）、
`error`（最近一次失败的原因）。界面按 `when { busy / !bound / else }` 给**唯一一个**动作，
不做「绑定 + 刷新」并排——没绑定时刷新没有意义。

#### 明文流量

`ecard` 与 `ids` 都只有 http 入口，而 `AndroidManifest` 原本全局禁明文。
`res/xml/network_security_config.xml` 用白名单只给这两个域开口，其余仍是 `cleartextTrafficPermitted="false"`。
**不做全局放开**：教务和更新检查走 https，没有理由让别的域名也能明文传输。

### 3.10 跨设备同步：为什么走 WebDAV，以及为什么不传凭据

这一块替换掉了 v1.1 之前的「扫码同步」。旧做法是把**教务 cookie 本身**编码进二维码，另一台设备扫一下就沿用同一条会话。它有两个绕不过去的问题：

1. **二维码里就是凭据**：截图外传、投屏、当众展示都会泄露；TTL 与校验和只能防误扫，防不了泄露。
2. **它只能同步「登录态」**：手动考试、外观设置、页面排布这些真正丢一次就要重来的东西，一样带不过去。

WebDAV 把三类业务数据分别存到用户网盘（见 `SyncChannel`）。

| 文件 | 记录粒度 |
|---|---|
| `luolit-exams-v2.json` | 按手动考试 ID |
| `luolit-prefs-v2.json` | 每个可同步设置字段 |
| `luolit-timetable-v2.json` | 课表元信息、教学周描述及每节课 |

每条新增、修改和删除在本机写入时记时间。删除保留时间和记录身份。合并取同一记录最新版本，
同一毫秒的冲突固定裁决，删除优先于同一时刻的普通记录。另一端缺少某条记录表示未知；
旧版包没有删除标记，首次迁移只使用可读数据，旧版文件保留。

已有远端文件使用强 ETag 条件写入，新文件使用 `If-None-Match: *`。
遇到 HTTP 409 或 412 重新读取并合并。缺少强 ETag 时，每个安装实例只写自己独有的文件，读取时合并主文件和各实例文件。
网盘数据统计也按这些文件合并后的状态显示。安装实例标识保存在不参与系统备份的本地目录。
成绩、余额、电费、澡堂、查寝、会话与密码留在本机。不同教务账号的课表跳过同步。

课表可供不登录教务的设备只读浏览。教务刷新只标记查询时段内已消失的课程。

#### 传输层：一个 OkHttp 客户端到底

全应用只有一个 HTTP 出口 `LitHttp`（OkHttp 5）。教务、校园卡、一卡通、水电、查寝、WebDAV、
更新检查走它，连接池与 HTTP/2 复用，gzip 透明解压。

历史上有两段弯路，都记在这里免得再走回去：

- **`HttpURLConnection` 发不出 `MKCOL` / `PROPFIND`**。它的方法白名单只有
  OPTIONS/GET/HEAD/POST/PUT/DELETE/TRACE/PATCH，设 `requestMethod = "MKCOL"` 直接抛
  `ProtocolException: Expected one of [...] but was MKCOL`。这是「坚果云登录失败」在真机上
  最初的真相 —— 与账号、密码、路径全都无关，但界面上显示成了一句「坚果云拒绝了这次请求」。
- **`java.net.http.HttpClient` 要求 API 30**，本项目 minSdk 26，直接崩在旧机上。

于是当时手写了一层直连 socket 的 HTTP/1.1 客户端：拼请求行、自己解 chunked、自己校验证书
主机名，三百行。OkHttp 允许任意方法名，这些代码现在全部删掉了，只剩四十行的
`OkHttpDavTransport`。

两条从手写时代留下来的约束，仍然写在实现里：

- **`Content-Length` 只由传输层写一次**。调用方再传一个会发出重复头，nginx 直接
  `400 Bad Request`（上传大快照时踩过，探活小文件没传这个头所以看不出问题）。
  `Host` / `Connection` 同理，不接受调用方覆盖。
- **不自动跟随重定向**。教务用 302 表示「登录态失效」，跟过去只会拿到登录页 HTML，
  再想分辨「过期」和「页面改版」就难了。只有更新检查这一个「拉公开内容」的
  场景显式走 `LitHttp.redirecting`。

#### 服务器地址里的 `/dav` 不是目录

坚果云地址 `https://dav.jianguoyun.com/dav/` 里那段 `/dav` 是**服务端点**，不是用户目录。
早先 `parseServer` 把整段路径当成目录，又被用户填的 `/luolit` 覆盖掉，请求变成
`https://dav.jianguoyun.com/luolit` —— 服务器回 **410 Gone**。现在 [ServerUrl] 显式分成
`basePath`（来自地址）与 `directory`（用户可改），`root` 才是两者拼接的结果。
另外**不能对端点本身发 `MKCOL`**（回 301），只有「端点 + 用户目录」才是该建的。

三个实测出来的坑，都写进了 `WebDavClient.check`：

| 服务端返回 | 含义 | 处理 |
|---|---|---|
| `401` | 应用密码错（用户填了登录密码） | `auth = true`，提示去「生成应用密码」 |
| `403` | 没开 WebDAV / 本月流量超额 | 同上，归到「检查账号」 |
| `410` | **用户名不存在**（坚果云实测） | 同 401，不能甩一句「同步失败：HTTP 410」 |

`PROPFIND` 的结果不能当作「文件在不在」的唯一依据：个别服务端返回 207 但正文为空，或者不认 `Depth: 0`。所以解析不出内容时退回一次 `GET`，用「读得到正文」判断——宁可多一次请求，也不谎报「云端没有文件」把用户已上传的数据放进「要重新上传」。

#### 同步入口

「立即同步」读取、合并并写回三个通道。「网盘数据」仅读取统计。
自动同步仍按实际改动的通道调度，关闭自动同步后可继续手动同步。

#### 应用密码：Keystore 加密后落盘

`SyncSecret` 用 AndroidKeyStore 里一把不可导出的 AES-256 密钥做 AES/GCM，密文（IV 拼接）再交给 `Store`。两条边界：

- **解密失败一律当「没有密码」**：换机恢复、Keystore 重建都会让旧密文永远解不开，这时候抛异常会把设置页打崩，让用户重填一次才是对的。
- **密码永远不回显**：设置页只显示「已保存，重新输入可覆盖」与一个「清除」，因为设置页会被人看到（递手机、投屏、录屏）。

自动同步只有一个开关，且不参与合并：`刷新后自动上传`（默认开——开关接线前就是每次刷新都传，默认关会让老用户的云端存档无声停掉；管的是下拉刷新与一卡通刷新两个入口）。

## 4. 主题与设计系统

### 4.0 设计取向

使用场景决定了取向：早上出门前看「今天几节课」5 秒、课间走廊上看「下一节在哪」3 秒、
食堂排队看余额 2 秒、考前看「还有几天」3 秒 —— 都是**站着、单手、扫一眼就走**。
信息要在第一屏被找到，不能靠滚动和点击才看到。

两条硬规则：

- **信息可达性优先于装饰。** 某个设计让它更「好看」但要多看半秒才能找到信息，就不做。
- **每块都要能表达「没有」。** 未登录 / 登录失效 / 加载中 / 加载失败 / 确实没数据，
  五种状态分开写，不能只画「有数据」那一种。

### 4.1 视觉体系

当前只维护一套视觉体系：**[mochi-compose](https://github.com/feice11/mochi-compose)**（`io.github.feice11:mochi-compose`）
加它自带的图标库 **[mochi-icons](https://github.com/feice11/mochi-compose)**（`io.github.feice11:mochi-icons`，内置 Ionicons 8.1，MIT）。
旧 Neo 拟态、Monet Web 色板注入、Vue 样式和自建 M3E 主题已经删除，
Compose UI 既不依赖 `androidx.compose.material3`，也不依赖 `androidx.compose.material:material-icons-*`。

唯一主题入口是 `:core:designsystem` 的 `LitTheme`，它只做一件事：把应用的深浅色偏好翻译成 Mochi 的 `ThemeController`。

- 跟随系统时用 `ColorSchemeMode.MonetLight` / `MonetDark`（动态取色），显式浅色/深色时用 `Light` / `Dark`。
- 种子色默认 `#4659C7`（洛理蓝），`PaletteStyle.TonalSpot`。设置 → 外观里可换一组预设
  （`LitSeedColors`，Mochi 的 `MochiSeedPalette` 色板）：选色会关闭动态取色，因为壁纸取色时种子色不参与计算；
  桌面小组件一直用这枚固定种子色，换色时与界面同步刷新。
- 标题字阶（display / headline / largeTitle / navTitle）走系统衬线体（Mochi 的 `withSerifDisplay()`，
  中文回退到 Noto Serif CJK），正文、列表、按钮保持无衬线。只在 `LitTheme` 改这一处。
- 颜色读 `MochiTheme.colorScheme`，字号读 `MochiTheme.textStyles`；不再有 `LocalSpacing`、`LitTypography`、`LitShapes`。
- 图标来自 mochi-icons 的 Ionicons，不再有 Material `ImageVector` 资源，也不再有 `Icons.Default.*`。

### 4.2 图标

`:core:designsystem` 的 `icon` 包只有两个文件，页面不直接碰 mochi-icons 的 API：

| 文件 | 职责 |
|---|---|
| `LitIcons.kt` | 图标名常量（`LitIcons.Grades = "stats-chart"`）、`LitIcon` 组合函数、`ProvideLitIcons` |
| `LitIconTile.kt` | 列表行首的 28×28 图标块（「设置」App 那种），配 `MochiListLeadingStyle.Tile` |

约定：

- 图标名只在 `LitIcons` 里写一次，页面里不出现字符串字面量。写错名字在 debug 包里会抛异常，**release 包里什么也不画**，
  所以 `app/src/test/java/com/luolit/app/icon/LitIconsTest.kt` 对着图标库真实目录逐个核对，把这类错误挡在构建阶段。
- 选中态用实心、未选中用描边（iOS 习惯）：`MochiTabItem` 同时给 `selectedIcon` 和 `icon` 两个槽位，
  `LitIcon(..., filled = true)` 切到 `MochiIconStyle.Filled`。
- `ProvideLitIcons` 把 Mochi 组件**内部**画的几个符号（搜索框放大镜、列表行 ›、返回箭头、清除按钮、勾）
  也换成 Ionicons，整屏图标出自同一套笔触。Mochi 请求的是 SF Symbols 的名字，`LitIcons.mochiSymbol` 负责翻译，
  翻不出来就返回 null，组件退回自己手画的兜底。这里必须直接调 `MochiIonicons.vector`：
  走 `MochiIonicon` 会回查 provider，绕回来就是无限递归。
- 图标资源约 600KB 文本，`MainActivity` 启动时在后台 `MochiIonicons.preload`，第一次画图标不卡这一下。

外观偏好由 `model/AppearancePrefs.kt` 的 `NameMode` 与 `ThemeMode` 持久化；字号不再是可选项，跟系统走。
`UiStyle`（含 `Neo`）与 `SeedPreset` 已连同旧渲染实现一起删除 —— 它们没有消费方，
留着只会让人以为还能切回旧外观。

### 4.3 尺寸与留白

页面不再持有自己的间距表，留白由 Mochi 组件内置（`MochiListSection` 的分组间距、`MochiListRow` 的行高与内边距、
`MochiLargeTitleScaffold` 的标题区留白）。只有页面自己拼的布局（如课表的时间轴、成绩的概况卡）才写显式 `dp`，
并且只用 4 的倍数。圆角一律来自 Mochi，不在页面里写魔法圆角。

自定义卡片的内边距统一走 `Modifier.litCardPadding()`、字阶加粗统一走 `emph(style, weight)`，
两者在 `:core:designsystem` 的 `component` 包（`LitCardStyle.kt`）——
概览、课表、成绩共用一份，避免同一张卡在不同页缩进不一样。

### 4.4 组件与交互

新页面直接使用 Mochi 组件：

| 场景 | 组件 |
|---|---|
| 底部导航 | `MochiTabScaffold` + `MochiTabItem`（浮动胶囊，滚动时收缩成当前项） |
| 二级页容器 | `MochiNavHost`（预测性返回、右滑手势、返回键） |
| 页面骨架 | `MochiLargeTitleScaffold` / `MochiLazyLargeTitleScaffold`（大标题、搜索栏、下拉刷新） |
| 页面骨架（紧凑） | `MochiLazyCompactTitleScaffold`（设置分组页这类无大标题的） |
| 列表 | `MochiListSection` / `MochiListRow` |
| 筛选 | `MochiChipGroup` / `MochiChip` / `MochiDropdown` |
| 按钮 | `MochiButton` / `MochiBarIconButton` |
| 状态 | `MochiEmptyState` / `MochiActivityIndicator` |
| 浮层 | `MochiSheet` / `MochiConfirmationDialog`（**按钮语义是先 onClick、再 onDismissRequest**，取消回调必须幂等） |

**两种 content receiver 不能混用**：`MochiLargeTitleScaffold` 要 `ColumnScope`，
`MochiLazyLargeTitleScaffold` / `MochiLazyCompactTitleScaffold` 要 `LazyListScope`。
想在两种骨架间复用正文，只能把内容写成 `LazyListScope` 扩展（例子见设置页的
`sectionsItems`），硬套会编译不过，绕过则会叠出两层标题栏。

**胶囊/圆角默认值是按「一行字的中等按钮」定的**：往里塞多行内容、或与列表卡片并排时必须
显式指定圆角（`MochiListSection` 是 26dp，`MochiDropdown` 默认 `buttonCornerRadius = 10000.dp`，
`MochiListButton` 固定胶囊且没有参数可调），否则形状互相打架。

只有跨页面重复出现的语义组件才进入 `:core:designsystem`（`LitIcon` / `LitIconTile`、
`LitSettingsButton` 这类四处复用的入口按钮，以及 `component` 包里的 `LitStatusPill` ——
概览的状态标、课表的「本周 / 今天 / 正在上课」、考试页的倒计时共用同一颗胶囊）。
概览卡片不再在卡片上方挂分组小标题，标题收进卡片内的中性胶囊 `LitCardTitle`：
彩色胶囊留给状态，灰色胶囊表示「这张卡叫什么」，同框时不会读混。
旧的 `Controls.kt`、`PullRefresh.kt`、`Widgets.kt`、`Haptics.kt` 等自绘组件已删除，避免同一功能出现两套实现。

学期筛选胶囊的文案也只有一个来源：`TermCode.chipLabel`（`26–27 秋` 这种极简写法）。
考试页与成绩页都调它；分组标题才用 `TermCode.label` 的全称。

写页面前先翻 [mochi 的示例应用](https://github.com/feice11/mochi-compose/tree/main/example)：分组列表、图标块、
空态、搜索、下拉刷新的组合方式它都演示过一遍，照着它的骨架写比自创布局更省事，也不会踩到组件本身的留白和动效约定。

下拉刷新要等真实请求结束：`onRefresh` 里触发请求后，用 `snapshotFlow` 等 `isRefreshing` 从 true 落回 false，
Mochi 的指示器才会跟着请求收放，而不是调用完立刻收起。

### 4.5 触感

触感**没有应用内开关**（`haptics` 偏好已按「没有消费方」删除）。下拉刷新越过阈值的震动由 Mochi 自己发（`MochiHapticProfile.IosLike`），
其余交互使用 Compose 原生触感反馈或系统 `View.performHapticFeedback`，并遵守系统总开关；不再引入旧的 `LocalHaptics` 体系。

## 5. 构建与工具链

需要 **JDK 21**；Android SDK 路径写 `local.properties` 的 `sdk.dir`（不入库）。命令一律用 wrapper
（Windows PowerShell 把 `./gradlew` 换成 `.\gradlew.bat`；完整流程以 [`AGENTS.md`](../AGENTS.md) 为准）：

```bash
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

- 依赖版本**唯一来源**是 `gradle/libs.versions.toml`，`app/build.gradle.kts` 只引用 catalog。
- 签名信息读 `keystore.properties`（不入库）；缺失时 release 退化为未签名包，不会让 clone 者构建失败。
- Gradle 版本由 `gradle/wrapper/gradle-wrapper.properties` 决定，首次自行下载。
  本机把缓存放在别处时自己 `export GRADLE_USER_HOME=<路径>` —— **具体路径不写进仓库**。
- Robolectric 的缓存目录由 `lit.tools.dir`（默认 `../tools`）推导；目录不存在时回退到默认缓存，不影响 clone 者。

### iOS 教务课表验收

在配有 JDK 21 的 Apple Silicon Mac 打开 `iosApp/iosApp.xcodeproj`，选择 `iosApp` scheme。
[CI](../.github/workflows/ci.yml) 使用 Xcode 26.6，每次新建 iOS 26.5 的 iPhone 17 模拟器，宿主最低版本为 iOS 26.0。
冒烟测试覆盖 [#2](https://github.com/CoteNite/LitPeriscope/issues/2) 的离线样例和 [#3](https://github.com/CoteNite/LitPeriscope/issues/3) 的正式账户入口。
「确认完全退出」仅在 CI 新建的模拟器中执行；在真机或本地现有模拟器运行默认 **Test** 不会自动确认退出。
应用日常启动进入正式周课表。Debug 可用启动参数 `--sample-timetable` 打开固定样例。
Android 安装 debug APK 后，可用 `adb shell am start -n com.luolit.lite/com.luolit.app.debug.SharedTimetableActivity` 打开同一份样例。

真实链路验收需要由维护者选择开发团队，将 `iosApp` 安装到 iOS 26+ 的 iPhone，使用获授权的教务账户：

1. 从周课表或账户设置打开学校登录页，人工输入凭据，登录后点「完成」。确认应用能识别学校受保护首页的当前用户标记。
   核对课程、节次、时间、教室，手动刷新并切周、回到本周。
2. 关闭自动刷新，记录上次成功更新时间。让设备断网并结束应用，重新打开后核对只读提示、课程、切周及更新时间。
3. 会话失效后刷新应提示重新登录；取消登录后核对先前课表。若有第二个获授权的账户，登录后核对先前课程未混入新课表。
4. 确认两种退出的范围。「退出并清除教务账户」后课表可只读浏览且停止自动刷新，「完全退出」回到初始入口。

双端验收通过后才能切换 Android 正式入口。Android 升级验收以保留原安装身份覆盖安装为准，
核对旧课表、手动考试和网盘配置仍能读取。iOS 手动考试和 WebDAV 的取数与编辑由后续各功能迁移提供。

### 模拟器（x86_64 AVD）调试

`abiFilters` 按 buildType 分开：**release 只有 `arm64-v8a`，debug 额外带 `x86_64`**。

原因：`onnxruntime` 的 AAR 同时带四种 ABI，全带上发布包会翻倍。但 x86_64 的 AVD 能装上只含 arm64 的包（系统不校验 ABI），直到 `System.loadLibrary("onnxruntime4j_jni")` 时才找不到对应架构的 `.so`，进程直接 `SIGSEGV`——tombstone 里只有一帧 `/memfd:exec (deleted)`、无符号，看起来像玄学崩溃，实际只是 ABI 不对。debug 多带一份 x86_64 解决，代价是 debug 包约 40MB（多一份 21.9MB 的 x86_64 库）；release 只带 arm64，约 13.4MiB。

```bash
# 起模拟器（pixel37 = Android 17 / API 37 / x86_64）
"$ANDROID_HOME/emulator/emulator.exe" -avd pixel37 -gpu auto
adb -s emulator-5554 install -r app/build/outputs/apk/debug/app-debug.apk
```

模拟器适合做**冒烟与适配**：启动崩溃、切页、深浅色、字号、横竖屏、小屏裁切。不适合做的：需要登录教务的真实数据（要账号密码）、桌面小组件的真实交互（`PendingIntent` 行为与真机桌面不同）、HyperOS 的后台限制与通知。这些仍走真机 `240705da`。

想在没有登录态时看深色界面，直接改偏好（debug 包可 `run-as`）：

```bash
adb shell run-as com.luolit.lite sed -i s/Light/Dark/ shared_prefs/litkb.xml
adb shell am force-stop com.luolit.lite   # 改完必须重启进程，prefs 是启动时读的
```


## 6. 测试策略

- 纯逻辑（课表时间轴、学期进度、每周课量、下次上课、考试倒计时、学期代码、版本比较、考试解析、手动考试校验与合并、成绩筛选范围、校园卡首页解析与卡片文案）走 JUnit 直测，不碰 Android 框架。
- 涉及资源与 Context 的走 Robolectric（当前只缓存了 sdk 35 的 `android-all`，`@Config(sdk = [35])`）。
- **有状态的场景**（登录态失效 → 只读）也让 `TaskViewModel` 在 Robolectric 里跑：用真实的 `Store` 造
  「有缓存 + 无 cookie + 失效标记」的现场，断言阶段、只读标记、写操作是否被拦、刷新是否改成拉登录。
- 规则：**新增纯函数先写测试**；`TermCode` / `WeekAnchor` / `Gpa` 这类被多处复用的规则，改动必须同步补用例。
- 与外部系统对齐的算法（绩点口径、周次推算）要用**真实数据做夹具**，只测自己编的例子会漏掉口径差异。
- `TimetableSmokeTests` 验证共享样例与正式账户入口；在 CI 新建的模拟器上另验证完全退出后返回周课表，不依赖教务账户。
- `SchoolTimetableServiceTest` 的合成夹具遵循 Android `LitApi.calendar` / `monthWeekMap` 的字段约定，
  会话夹具覆盖未登录跳转、维护页和已确认的空日历。真实课表字段和登录仍需用授权账号真机验收。
- `EduTimetableControllerTest` 从共享状态和用户动作验证会话失效、换号及在途响应隔离、维护期间重新登录保留原会话和课表、
  落盘后离线冷启动、刷新开关、退出范围，以及完全退出遇到存储故障或进程中断时的清理恢复。
- `StoreTest` 回归 Android 既有课表及手动考试格式；`LogoutScopeTest` 核对三种退出范围，含只退教务后重启保留统一身份重登状态。
- WebDAV 那一路**不碰网络**：`WebDavClient` 吃一个 `DavTransport`，单测里换成假的实现喂状态码，把 401/403/410/404 与「PROPFIND 不支持时回退 GET」这些真机上很难造的分支全覆盖；同步包另有「序列化结果里不含 `JSESSIONID`」的断言把「不传凭据」锁死。

## 7. 技术债与已知风险

只列**现在还活着**的债。已经解决的不留在这里（判据与修法见 [`HISTORY.md`](HISTORY.md)），
未修的结构性问题另见 [`DEFECTS.md`](DEFECTS.md)「未修与待观察」。

| 级别 | 项 | 状态 | 说明 |
|---|---|---|---|
| 高 | 刷新请求数偏多 | 已缓解 | 课表 / 成绩 / 学期列表改为并发（限流 6）。仍会逐月探测学期区间，未做分级返回 |
| 中 | 校园卡余额靠解析 HTML | 长期 | 学校改模板就得改解析；主取值点 `#cardbal` 是页面 JS 的钩子，比可见文字稳，但没有契约保证 |
| 中 | WebDAV 文件是整份传输 | 已缓解 | 三个通道分别按记录时间和删除记录合并，使用条件 PUT 防止并发覆盖 |
| 中 | 无分页 / 增量 | 长期 | 每次全量拉成绩与考试，学期变多后会更慢 |
| 中 | BASE 与 UA 硬编码 | 长期 | 换校区或接口改版要改代码，没有配置出口 |
| 中 | `Store.kt` 仍是偏好/账号/登录态/快照的混合体 | 待拆 | 读一处要翻九百行；拆的时候注意偏好类型容错那套（见 2.4） |
| 低 | 无仪器测试 | 待补 | 只有单元测试，UI 回归靠手测；滑动切页、主题切换目前靠真机目测 |
| 低 | 错误文案直出 | 长期 | 接口原始 message 直接展示给用户 |

### 7.1 Android 发布版本号规范

语义化三段式，只写数字，日期不进版本号：MAJOR 用于不兼容的大改、MINOR 用于新增功能、PATCH 用于修复。
`gradle.properties` 的 `luolit.versionName` 存裸数字 `x.y.z`，GitHub tag 写成 `vx.y.z`；
`versionCode = MAJOR*10000 + MINOR*100 + PATCH`（`1.2.3 → 10203`），随版本号单调递增。

「检查更新」＝ GitHub Releases 的 tag ⟷ 包内 `versionName` 比版本号。两者**必须同源**，
否则会出现「远端比包内新 → 提示更新 → 下载的还是同一个包 → 装完再提示」的死循环。

约束的落点：

| 环节 | 机制 |
|---|---|
| 版本号定义 | `gradle.properties` 的 `luolit.versionName` / `luolit.versionCode`，代码里只读 `BuildConfig` |
| 发布前校验 | `checkVersionTag` 任务（`assembleRelease` 前置），格式不合规或 tag 与版本号不一致都直接失败 |
| 选最新 release | `parseReleases` 对合规 tag（`v a.b.c`）取**版本号最大**的一条；数组顺序与 `created_at` 不参与 |
| 同版本次序 | 重复发布同号 tag 时取发行时间更新的、带 APK 的那条 |
| 无合规 tag 兜底 | 老仓库只剩 `1.0-20261107` 这类写法时，退回「发行时间最新」，避免彻底查不到更新 |
| 预发布隔离 | `prerelease=true` 的 release 不参与「最新」判定，测试包不会推给正式用户 |
| 解析逻辑 | `UpdateChecker.parseReleases` 是纯函数，单测直接喂真实响应，避免测「自己复刻的副本」 |

「最大 tag」而不是「最新时间」的理由：`created_at` 只说明谁最后上传。补发一个修复包、
或把旧 release 删了重发，时间都会把用户领到更旧的版本；版本语义的唯一来源是 tag。
代价是 tag 必须规范——`v1.2`、`v1.2-beta`、`1.0-20261107` 一律不参赛（后者混了日期，
字符串比较会出现 `1.2-20261110` > `1.10.0` 这种笑话）。

### 7.2 包名与 namespace 分离

`namespace = com.luolit.app` 决定 R / BuildConfig / 资源类的包路径，`applicationId = com.luolit.lite`
决定安装身份。两者解耦后改包名只动一行 build 配置，不用改任何 Kotlin 代码、不用做数据迁移：
旧包按旧 id 留在设备上，新包是全新安装（`Store` 的偏好与快照都从头开始）。

### 7.3 同步的单一真相

- 时间属于记录。仅在记录内容变化或被删除时更新，不取同步文件整体时间作删除依据。
- 同一设备的记录时间向前推进。设备之间使用各自的系统时间，建议设备保持自动校时。
- 本机编辑期间发生的导入会再次与当前磁盘状态合并，后续有本机修改的通道继续排队。
- 导入课表保留本机成绩、教务考试和登录态。授予登录态的凭据不进入同步记录。

## 8. 扩展点

- **加页面**：两处各加一行 —— `NavPage`（若进标签栏）或 `NativeApp` 的 `when` 里加一条
  推入路由；`feature/<name>/` 建 `Screen` / `Mapper` / `UiState` 三件套；`ui/<name>/` 建 ViewModel。
  数据从 `UiState` 取，不新增网络调用。
  - 若这个页面**不是**标签页、而是「某张卡或某个入口才进得去」，别忘了兜底入口：
    澡堂要 `activeOrder != null`、查寝要 `bound && loaded`，可用户恰恰没订单、没绑定时才最需要进去。
    `PushedPageEntryTest` 守着路由分支与 `refresh()` 调用。
  - 推入页的 `when` 分支必须 `LaunchedEffect(Unit) { refresh() }`，Controller 初始是空状态。
  - 想让它出现在标签栏：在 `NavPage` 里加一项，`NativeApp` 的 `when (pages.getOrNull(index))`
    里加对应分支，并在 `SettingsRows.leadingIcon()` 补 `pages-<key>`。页面显隐由「页面设置」管，
    用户自己开关；概览与课表固定显示。
- **加数据字段**：课表字段由 `SchoolLesson.parse` 统一映射，教务考试字段见 `DataService.toExam`。
  模型新字段给出默认值，旧 `Snapshot` 仍可读取。
- **加主题**：见第 4 节。
- **换数据来源**（如同接口的另一个部署）：`LitApi.BASE` 与 `UA` 是唯一出口，抽成构造参数即可。
- **加图标**：只在 `LitIcons` 里加一个常量，页面不写字符串。加完跑 `LitIconsTest` ——
  它按**指向**去重，两个常量名指向同一个 Ionicons 名会红（出过：`Cloud` 与 `Upload` 都是
  `"cloud-upload"`，设置页那组四行在真机上看起来一个样，而「名字存在性」测试全绿）。
- **给小组件加字段**：界面先算好结果写进 prefs，小组件只读结果、不自己判断系统状态
  （规则见 2.1 的小组件配色那几条）。写盘要在 `refresh()` 之前，顺序反了会「闪一下又被纠正」。
- **多端复用**：学期/周次规则（`TermCode`、`WeekAnchor`）只此一份，别在别的项目里再抄一遍；契约用真实接口响应做夹具最稳。

## 9. 页面「算做完」的标准

七个页面都走这一套验收，新页面照此对齐：

1. UI 状态与 mapper 有纯单测（不碰 Android 框架）。
2. 至少浅色、深色、大字号三个 `@Preview`。
3. 真机验证返回键、旋转、下拉刷新、空态、登录失效态。
4. 不保留旧 Web 或第二套原生入口。

第 3 条不能拿模拟器顶替：Launcher 不响应合成触摸（小组件加不上），教务数据要真实账号，
HyperOS 的后台限制与通知行为也只在真机上出现。模拟器能替的是崩溃、切页、深浅色、字号、横竖屏。
