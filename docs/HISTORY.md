# 已修缺陷索引（D1–D26）

> 历史文档，不用逐条读。这里只留「问题 → 根因 / 修法」，完整推演与真机验证数据用编号去
> `git log --grep`。
>
> 当前未修与待观察在 [`DEFECTS.md`](DEFECTS.md)；性能基线在 [`PERFORMANCE.md`](PERFORMANCE.md)。

| 编号 | 问题 | 根因 / 修法 |
|---|---|---|
| D1 | 教务与校园卡的定时刷新整条链没有界面入口 | 迁移时丢了入口。新增 `RefreshController`，设置 → 自动刷新 |
| D2 | 概览卡片的排序与显隐没有编辑入口 | 模型与持久化早就通了，入口缺失。补设置 → 概览卡片页 |
| D3 | `MainActivity` 的 `overviewLayout` 每次重组都新建 | 没有 `remember`，每帧重算排布 |
| D4 | 校园卡「解绑」没有界面入口 | 能力齐全、零调用。入口放设置 → 账户 |
| D5 | SSO 自动重登的诊断入口全部悬空 | 三个诊断方法零调用。收进设置 → 账户 → 诊断 |
| D6 | `TaskViewModel` 里 18 个零调用方法 | 多数不是死代码，是**没接线**。分四类：能力缺失 / 已被取代 / 纯冗余 / 旧界面残留 |
| D7 | `versionName` 与 tag 未对齐 | 更新检查会死循环。`checkVersionTag` 在发版前挡住 |
| D8 | 诊断页未做 | 补设置 → 诊断（日志、会话、凭证状态） |
| D9 | `AutoRefreshScheduler` 的注释在说谎 | 随 D1 一起改正 |
| D10 | `local.properties` 的 lint Error | 本机环境问题，仓库无需改动 |
| D11 | 同一张卡充完第一次，第二次点充值静默失效 | `payRequest` 被 `recharge()` 当门禁读，清零方 `consumePayRequest()` 零调用。接上清零 |
| D12 | 自动重登没有节流，成功也可能一天登 96 次 | 成功分支加最小间隔 20 分钟；失败日上限 8 次。2026-12-06 起额度只统计失败，成功不再占用 |
| D13 | release 包起不来：R8 删掉了 Room 的构造器 | `WorkDatabase_Impl` 由反射创建，Java 侧无静态调用点。补 keep 规则 |
| D14 | release 包的桌面小组件永远停在加载占位 | 同上，Glance 整套被 R8 删掉。补 `-keep class androidx.glance.**` |
| D15 | 「从网盘取回」永远无法完成（P0） | 迁到原生设置页时，导入确认弹层没搬，留下三个空壳。补 `MochiConfirmationDialog` |
| D16 | 提醒健康只诊断、不给出口（P1） | 缺通知权限时只说「还差权限」。补跳转系统设置，`ON_RESUME` 回来重查 |
| D17 | `themeLight` / `themeDark` 是死键（P2） | README 承诺了一个渲染层从没读过的功能。删键、删导出/导入、删承诺 |
| D18 | 迁移后残留的零调用包装（P2） | D6 的同形复发。删 `requestDavImport` 等四个转发、`Phase.DavSetup`、`toggleDark`、`submitSign` |
| D19 | 网盘应用密码只能存下最后一个字符 | 受控输入框 `value` 写成字面量 `""`，每次重组清空缓冲。绑 `remember` 草稿，并加源码守卫 |
| D20 | 点「导入」后界面说「已取消导入」 | Mochi 对话框**先 onClick 再 onDismissRequest**。取消回调必须幂等 |
| D21 | `OverviewLogic` 的进度文案与时间轴布局整块零引用（P2） | 界面已改用节点列表，按比例布局是旧设计残留。删 `progressLabel` / `DayBounds` / `TimeSlot` / `TimelineLayout` / `timeSlotsOf` / `dayBoundsOf` 及对应测试 |
| D22 | 小组件「哪天有课」与快照两份实现（P2） | `WidgetRows` 不再遍历原始 JSON，改读 `FileSnapshotStorage` 的 `TimetableData`，日期判定复用 `Week.lessonsOn` |
| D23 | `SettingsMapper` 1108 行 / `OverviewScreen` 1324 行（P2） | 按分组拆成 `Settings*Sections.kt`、按卡片拆成 `Overview*Section.kt`；入口与页面骨架不变，调用方与测试无需改 |
| D24 | 四个 WebView Activity 各复制一份样板（P2） | 系统栏/insets/dp 抽到 `WebViewChrome.kt`，CAS 填表脚本抽到 `CasFill.kt`，保存回调经参数区分 |
| D25 | `MainActivity` 一个文件装 4 个 launcher 与全部副作用（P2） | 登录/绑卡拆到 `LoginLaunchEffects.kt`，事件与查寝/支付启动拆到 `AppEventEffects.kt`，充值弹层拆到 `RechargeSheetHost.kt`；16 条状态流仍留在入口（页面本身需要） |
| D26 | `OverviewSection.Grades` 那一格放的是「寝室电费」（P2） | 枚举改名 `Power`，`OverviewLayout.parse` 把旧偏好里的 `Grades` 映射回来（顺序与显隐都不丢） |

D1–D6、D8–D9、D15–D22、D26 都有对应的回归测试；D7 / D10 是发布流程与本机环境，
D21 / D23 / D24 是删除死代码或纯搬移，D25 保留 `EventConsumerTest` 的消费者守卫，都没有新增测试。

- `xcode-27` 托管镜像启动模拟器后持续过载，导致 iOS CI 超时。冒烟验证迁到 Apple Silicon `macos-26`，给模拟器初始化和结果上传分别留出时间。[托管镜像故障](https://github.com/actions/runner-images/issues/15553)
- [#3](https://github.com/CoteNite/LitPeriscope/issues/3) 修正 iOS 教务维护页误判。确认新会话要求首页返回当前用户标记，失败时保留原会话与缓存。
- [#3](https://github.com/CoteNite/LitPeriscope/issues/3) 修正 iOS 完全退出中断后旧数据重新出现：清理完成前不恢复旧会话和课表，重启后继续清理。
- [#3](https://github.com/CoteNite/LitPeriscope/issues/3) 修正「完全退出」后已初始化的网盘状态和自定义服务器残留：退出停掉同步并清掉完整 DAV 配置，迟到的同步响应不再写回本机。
- [#3](https://github.com/CoteNite/LitPeriscope/issues/3) 修正「退出并清除教务账户」误重置统一身份自动登录开关与熔断记录；只退教务后重启仍保留这两项。
