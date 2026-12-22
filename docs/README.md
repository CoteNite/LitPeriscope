# 文档索引

这个仓库的文档不是资料堆，而是**约束的可读版本**：每条规则都对应真实事故、源码位置或单测。
接手时按下面的顺序读，不要从第一篇开始通读。

## 十分钟路径

1. [`../README.md`](../README.md) —— 产品是什么、有哪些页面、隐私边界。
2. [`../AGENTS.md`](../AGENTS.md) —— 怎么编译、怎么跑测试、发版规则、硬约束与「静默失效」清单。
3. [`ARCHITECTURE.md`](ARCHITECTURE.md) —— 分层、依赖方向、数据流、导航、存储；逐域细节在第 3 节。
4. [`DEFECTS.md`](DEFECTS.md) —— 当前未修与待观察；没有未修条目时，重点看「明确不是缺陷的」。
5. [`ROADMAP.md`](ROADMAP.md) —— 还剩什么没做、按什么顺序、什么算做完。

写代码前再查：

- 命名/文件组织 → [`NAMING.md`](NAMING.md)
- 已修缺陷与旧实现为什么删除 → [`HISTORY.md`](HISTORY.md)
- 性能基线与测法 → [`PERFORMANCE.md`](PERFORMANCE.md)

## 文档地图

| 文档 | 回答什么问题 | 什么时候更新 |
|---|---|---|
| [`../README.md`](../README.md) | 产品功能、隐私边界、快速开始 | 功能或用户可见行为变化 |
| [`../AGENTS.md`](../AGENTS.md) | 构建、测试、发版、硬约束、提交规范 | 工具链、流程、约束变化 |
| [`../CLAUDE.md`](../CLAUDE.md) | Claude Code 的薄索引 | 只改指向，不复制规则 |
| [`ARCHITECTURE.md`](ARCHITECTURE.md) | 模块与数据流、[iOS 教务课表验收](ARCHITECTURE.md#ios-教务课表验收)、扩展点 | 模块/包结构、构建、数据流、导航变化 |
| [`DEFECTS.md`](DEFECTS.md) | 现在哪里不对、哪些看似缺陷其实不是 | 发现/修复缺陷时 |
| [`HISTORY.md`](HISTORY.md) | D1–D26 修了什么、旧设计为什么删除 | 只追加，不改写 |
| [`PERFORMANCE.md`](PERFORMANCE.md) | 基线数字、测法、已知性能取舍 | 新增基线或性能结论时 |
| [`NAMING.md`](NAMING.md) | 文件、类型、函数怎么命名 | 新增命名规则或豁免时 |
| [`TASKS.md`](TASKS.md) | 任务日程做成什么样、现在到哪一步、还差什么 | 任务功能的模型、交互或排期变化时 |
| [`ROADMAP.md`](ROADMAP.md) | 剩余工作、明确不做的事、验收标准 | 排期或完成一项时 |

## 改哪里要同步什么

| 改了 | 必须同步 |
|---|---|
| Gradle 模块 / 顶层包 | `ARCHITECTURE.md` 第 2 节、`README.md` 仓库结构、本索引 |
| 新增页面 / 导航目的地 | `ARCHITECTURE.md` 2.2、`ROADMAP.md` 验收标准 |
| 新增或删除测试 | `AGENTS.md` 测试表、`ARCHITECTURE.md` 第 6 节 |
| 版本号 / 发版流程 | `gradle.properties`、`AGENTS.md`、`README.md` 仓库段 |
| 新的硬约束 | `AGENTS.md` + 对应单测（测试是约束的可执行版本） |
| 修复缺陷 | `HISTORY.md` 追加一行；若还有未修项，`DEFECTS.md` 同步 |
| 新的性能结论 | `PERFORMANCE.md`；不要在 `DEFECTS.md` 里另存一份 |

## 写作约定

- **一条规则写清三件事**：为什么、对应哪个文件/函数、怎么验证（测试或 `grep`）。
- **行号会漂，函数名和路径不会**。引用源码优先写文件名 + 函数名，不写行号。
- **不重复版本号**。版本唯一来源是 `gradle.properties` 的 `luolit.versionName`，文档里只写「见该文件」。
- **不复制规则**。`AGENTS.md` 是约束唯一入口，`CLAUDE.md` 只做索引；其他文档引用它，不重写一遍。
- **历史与现状分家**：已修内容进 `HISTORY.md`，性能基线进 `PERFORMANCE.md`，`DEFECTS.md` 只留现在不对的东西。

## 自检

`DocLinkTest` 守三件事：文档里的相对链接能打开、反引号里的完整源码路径存在、
`docs/README.md` 覆盖 `docs/` 下所有文档。改完文档后跑：

```bash
./gradlew :app:testDebugUnitTest --tests "com.luolit.app.DocLinkTest"
```

它不能判断语义是否过期（行号会漂、函数名不会），也不能替代架构约束单测
（`NamingConventionTest`、`FeatureBoundaryTest`、`SettingsActionsWiringTest` 等）。
新增会漂移的引用时，优先补断言，而不是靠下次人工发现。
