# CLAUDE.md

本文件只做**索引**，不复制规则。与 `AGENTS.md` 或 `docs/` 冲突时，以它们为准。

## 先读什么

按顺序：

1. [`AGENTS.md`](AGENTS.md) —— 构建、测试、发版、硬约束、「静默失效」清单、提交规范。**提交前必读。**
2. [`docs/README.md`](docs/README.md) —— 文档地图、阅读顺序、改哪里要同步什么。
3. [`README.md`](README.md) —— 产品功能与隐私边界。
4. [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) —— 分层、依赖方向、数据流、导航、存储。
5. [`docs/DEFECTS.md`](docs/DEFECTS.md) + [`docs/ROADMAP.md`](docs/ROADMAP.md) —— 现在哪里不对、还剩什么没做。

命名与历史： [`docs/NAMING.md`](docs/NAMING.md)、[`docs/HISTORY.md`](docs/HISTORY.md)、
[`docs/PERFORMANCE.md`](docs/PERFORMANCE.md)。

## 项目

洛阳理工学院教务客户端（洛理Lite）。Kotlin 能力层 + Jetpack Compose（Mochi）+ Glance 桌面小组件。
**只读访问教务接口，不修改任何教务数据。**

- 版本号唯一来源：`gradle.properties` 的 `luolit.versionName` / `luolit.versionCode`，代码只读 `BuildConfig`。
- `namespace = com.luolit.app`（R / BuildConfig 包路径），`applicationId = com.luolit.lite`（安装身份），两者刻意分离。

## 构建与测试

环境与双端验证命令见 [`AGENTS.md`](AGENTS.md) 的「构建与测试」。

Windows PowerShell 用 `.\gradlew.bat`。跑单个测试类：

```bash
./gradlew :app:testDebugUnitTest --tests "com.luolit.app.NamingConventionTest"
```

## 架构（只记方向）

`:app` → `:core:data` → `:core:model`；`:app` → `:core:designsystem`。反向依赖不允许。
`feature/` 是 `:app` 内的包，不是 Gradle 模块；`feature/` 不许 `import com.luolit.app.data`。
细节、导航、三种存储、扩展点全部在 [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md)。

## 发版

改 `gradle.properties` 的版本号 → 打同名 tag `v<versionName>` → `./gradlew :app:assembleRelease`
（前置 `checkVersionTag` 校验）→ 推 tag 触发 GitHub Actions。
完整规则、签名 Secrets、多人协作见 [`AGENTS.md`](AGENTS.md) 的「发版」与「多人协作」。

## 硬约束

界面、导航、状态和入口规则见 [`AGENTS.md`](AGENTS.md) 的「硬约束」与「这个仓库最常见的坏法是静默失效」。

## 提交

`type(scope) : subject`，`subject` ≤ 50 字；每次提交说明改了哪些文件、为什么、测试结果。
