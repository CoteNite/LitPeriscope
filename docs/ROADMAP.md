# 洛理Lite 路线图

> 更新于 2026-12-09。这份文档回答一个问题：**还剩什么没做，按什么顺序做。**
> 当前未修与结构债在 [`DEFECTS.md`](./DEFECTS.md)，分层与机制在 [`ARCHITECTURE.md`](./ARCHITECTURE.md)，
> 已修历史在 [`HISTORY.md`](./HISTORY.md)，性能基线在 [`PERFORMANCE.md`](./PERFORMANCE.md)。
> 迁移阶段（M1–M7）已全部完成，过程记录留在 git 历史里，这里不再重复。

## 一、当前位置

**八个页面全部原生**（概览 / 课表 / 考试 / 成绩 / 校园生活 / 设置 / 澡堂 / 查寝），旧 Web 主界面、
Vue 源码与 M3E 主题已删除，学校登录页保留 WebView。

| 层 | 状态 | 说明 |
|---|---|---|
| 构建 | Android + iOS 模拟器样例 | [CI 和本地验证](ARCHITECTURE.md#ios-样例验证)，不替换 Android 正式页面 |
| 设计系统 | 完成 | mochi-compose 0.3 + mochi-icons。`LitTheme` 只做深浅翻译，`LitIcons` 收语义名 |
| 核心模型 | 完成 | `:core:model` KMP 共享课表/考试/成绩快照模型，Android 专属统计规则按 source set 保留 |
| 持久化 | 完成 | `:core:data` 的 `SnapshotStorage` / `FileSnapshotStorage` / `SnapshotRecalculator` |
| 七个页面 | 完成 | 真机验证过滚动、搜索、下拉刷新、深色、大字号、空周、只读态 |
| 周边能力 | 完成 | 小组件（Glance）、澡堂、查寝、校园生活标签页、WebDAV、上课提醒、定时刷新、诊断页 |

**当前模块与宿主**：

```text
:app                    组装根：Application、导航壳、桌面小组件、feature/* 各页
:core:model             KMP 共享模型（commonMain + Android 专属规则）
:core:data              Android 网络、认证、解析、持久化、仓库实现
:core:designsystem      Android Mochi 主题 + 图标语义层 + 共用色板
:shared                 Compose Multiplatform 共享样例界面
iosApp/                 iOS 26+ Xcode 宿主与模拟器 UI 冒烟测试
```

依赖方向见 [架构文档](ARCHITECTURE.md#2-分层与包职责)。`feature/` 是包不是模块，边界由 `FeatureBoundaryTest` 守。

**新增一个页面的成本**：`feature/<name>/` 三件套 + `ui/<name>/` 一个 ViewModel，
再在 `NativeApp` 挂一个目的地，不改任何既有页面。

## 二、剩余工作

按「用户能不能感觉到」排序，不是按工作量。

### 1. 收尾（原 M8）

- **无障碍**：TalkBack 标签、48dp 最小点击区、大字号不截断。
- **性能**：冷启动到首屏可交互、列表滚动掉帧复查、图标预加载是否还需要。
  基线数据与测法见 [`PERFORMANCE.md`](./PERFORMANCE.md)。
- **关键路径的仪器测试**（Compose UI Test）：标签切换、搜索过滤、下拉刷新、主题切换。
  这几条现在只能靠真机目测，是回归风险最高的地方。
- **Baseline Profile**：目前只有 R8 混淆规则，没有启动配置文件。

### 2. 结构债

暂无。2026-12-06 清完 U1–U5、U7；`CardController` / `PowerController` 的对称复核后判定
不是缺陷（换票路径与状态机不同，同源部分已收在 `SsoRenew.kt`），理由记在
`DEFECTS.md` 的「明确不是缺陷的」。

### 3. 实时状态通知（本地实现，未排期）

把「现在什么状态」做成一条**常驻通知**，不用打开应用就知道。**不引服务端、不引推送 SDK、不建长连接**，
全部在本机算 —— 与「服务端推送」是两件事。

现状：三条通知都是「到点响一次、响完就消失」（`setAutoCancel(true)`，三个 `IMPORTANCE_HIGH` 渠道），
没有一条是常驻的。想知道「现在是不是在上课 / 下一节在哪 / 今天查寝签了没」只能进应用。

| 想显示 | 数据来源 | 什么时候变 |
|---|---|---|
| 正在上课：课程名 + 还有几分钟下课 | `Snapshot` + `WeekAnchor` | 上课 / 下课 |
| 今天没课：下一节是哪天第几节 | 同上 | 跨天 |
| 查寝还没签 | `xsfw` 状态（需要一次网络） | 签到 / 20:35 |
| 校园卡余额、寝室电费 | 上次刷新的结果 | 刷新 |

实现要点，也就是「本地」的全部含义：

- **倒计时交给系统走，别自己刷**：`setWhen(下课时刻)` + `setUsesChronometer(true)` +
  `setChronometerCountDown(true)`，通知栏每秒自己变，应用一次都不用醒（minSdk 26，这个 API 安全）。
  **不要为此开前台服务** —— 常驻通知已经占住通知栏，再挂一个只会被 HyperOS 清掉，还多一条耗电记录。
- **只在事件边界被唤醒**：复用 `ClassReminderScheduler` 的链式精确闹钟（一次只排最近一个边界，
  触发后重排下一个），不轮询。边界就是上课、下课、跨天。
- **重排挂在已有的 `BootReceiver` 上**：它已经在收 `BOOT_COMPLETED` / `TIME_SET` / `TIMEZONE_CHANGED` /
  `MY_PACKAGE_REPLACED` / `SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`，加一条重建状态通知即可。
- **必须 `setOnlyAlertOnce(true)` + 单独的低优先级渠道**（`IMPORTANCE_LOW`）。复用现有三个 HIGH 渠道
  会让每次更新都响一声。
- **`setOngoing(true)` 挡不住清理**：HyperOS 清后台后通知可能被移除，回到前台时要重建。
  这条坑真机上踩过 —— 应用被 `force-stop` 后小组件停在 `initialLayout`，表现同样是「什么都没有，但不报错」。
- **开关默认关**：常驻通知是侵入式的，设置里给一个总开关，不替用户先占住通知栏。

还没定的三件事：

- 内容对旁人可见（课表、余额），要不要做「只显示课程名」的简版
- 与课前 15 分钟提醒的关系：状态条能不能顺带承担提醒，避免两条并存
- 若用自定义 `RemoteViews`，大字号 / 深色 / 窄屏都得验一遍；否则退回系统模板（`BigTextStyle`）

## 三、明确不做的事

写在路线图里，是为了防止以后反复讨论：

- **不保留旧界面**。旧 M3E、Vue、WebShell、Neo 拟态都已删除，不做灰度共存，不做双入口。
- **不为旧版本做数据兼容层**。快照格式变了就写迁移函数一次性转换，不维护多套解析。
- **不自建组件库**。Mochi 有的就用 Mochi，缺的才在 `:core:designsystem` 里加，且必须跨页面复用才允许进。
- **不引 Hilt / Koin**。当前规模手写 `AppContainer` 足够，多一个注解处理器只会拖慢构建。
- **不做多语言**。只有中文一种界面语言，文案硬编码在代码里（不抽 `strings.xml`），
  文案与布局一起读更直观。
- **不做页面顺序**。标签顺序固定，跟 `NavPage` 枚举走 —— 可拖动的顺序会让「点第三个标签」
  这类肌肉记忆失效，收益不值得。**显隐做**（设置 → 页面设置），但概览与课表不可关：
  标签栏最少要留两个能点的页面，否则用户连这一页都进不去。
- **不做字号 / 纯黑 / 触感开关**。字号跟系统走，触感跟系统总开关走；「有读写、没有消费方」的偏好一律删掉。
- **不在后台弹「输入动态码」**。Android 12+ 禁止后台启动 Activity，动态码来自企业微信、
  两分钟失效。后台撞到动态码就熔断并记下原因（`ssoAutoBlockedReason`），
  用户下次打开时在账户页看到「被动态码挡住，需手动登一次」。
- **不追新 API 的时髦**。技术选型以「谷歌推荐 + 社区验证过」为准，预览版 API 只在有明确收益时用。

## 四、页面「算做完」的标准

双端课表样例以 [Issue #2 的模拟器验收](ARCHITECTURE.md#ios-样例验证) 为准。
Android 正式新页面照此对齐（与 `ARCHITECTURE.md` 第 9 节同一套）：

1. UI 状态与 mapper 有纯单测（不碰 Android 框架）。
2. 至少浅色、深色、大字号三个 `@Preview`。
3. 真机验证返回键、旋转、下拉刷新、空态、登录失效态。
4. 不保留旧 Web 或第二套原生入口。

第 3 条不能拿模拟器顶替：Launcher 不响应合成触摸（小组件加不上），教务数据要真实账号，
HyperOS 的后台限制与通知行为也只在真机上出现。模拟器能替的是崩溃、切页、深浅色、字号、横竖屏。
