# Windows 桌面端架构选型与跨端复用演进路线

> **文档状态**：草案定稿（2026-12-24）
> **适用范围**：`desktop/`、`engine-local/src/main/python/` 及后续逐步对齐的 Android `app/` / `core-data/` 模块
> **协作约束**：遵循根目录 [AGENTS.md](../AGENTS.md) 与 [worktree-workflow.md](worktree-workflow.md)，所有变更在独立 worktree 中完成并合入 `personal`

---

## 1. 背景与演进目标

### 1.1 当前现状（`0.1.0` MVP）

Beanbook Windows 桌面端目前已实现轻量化、免安装的单文件便携客户端（Tauri 2 + 原生 WebView2），核心组成如下：

| 层次 | 路径 | 当前体量 / 状态 |
| :--- | :--- | :--- |
| 前端控制栏与覆盖层 | [`desktop/frontend/`](../desktop/frontend/index.html) | 3 个原生 HTML/CSS/ES Module 文件，共 **25.9 KB**；44px 顶栏 + 全屏覆盖层（隐藏 Fava WebView） |
| Rust/Tauri 壳层 | [`desktop/src-tauri/src/`](../desktop/src-tauri/src/lib.rs) | 托盘、单实例、双 WebView 布局、Python 环境探测与 `uv` 引导、多账本切换、`bean-check`、本地 `git.exe`（`status` / `pull --ff-only` / `push`）、启动耗时日志 `startup.log` |
| 桌面 Python 启动器 | [`desktop/python/desktop_server.py`](../desktop/python/desktop_server.py) | 复用共享引擎，`cheroot` → `werkzeug` 垫片、`/\_\_beanbook_auth` Cookie 引导、固定端口 `18500`、`FavaDashboards.js` 预编译快路径、`DesktopWriteSink` |
| 共享 Python 引擎 | [`engine-local/src/main/python/`](../engine-local/src/main/python/engine.py) | 8 个文件共 **161.8 KB**，编译期通过 `include_str!` 全量嵌入桌面端 |

**核心差距**：

1. **大量共享引擎能力尚未接入**：`ledger.py`、`writer.py`、`sharing.py`、`plugins.py`、`engine.versions()` 均已嵌入桌面端，但目前只调用了 `engine.start()` 启动 Fava 网页。
2. **Android 端业务能力缺失严重**：GitHub 同步（OAuth Device Flow / PAT + 托管目录同步）、关于页与版本号/开源许可、完整诊断日志与脱敏导出、外观/默认报表/插件目录配置、局域网 Wi-Fi 共享、加密备份、远程 Fava、快速记账、模板提醒等均未提供。
3. **前端与窗口布局受限**：手写 `innerHTML` 字符串拼接难以承接多分类设置中心与复杂表单；打开覆盖层时直接 `hide()` Fava WebView 的互斥布局，不适合宽屏并排工具与悬浮快捷窗口。

### 1.2 长期演进目标

- **功能对齐，交互桌面化**：覆盖 Android 端绝大部分有桌面价值的功能，但不照搬手机的“底部 Tab + More 折叠菜单”交互，而是按大屏与键鼠习惯设计。
- **逻辑唯一真相源**：避免同一套核心业务在 Kotlin 和 Rust 中长期双写分叉，逐步沉淀至双端共用的 `engine-local/src/main/python/`。
- **稳健渐进迁移**：不一次性推翻 Android 现有稳定代码，先在共享 Python 落地并验证，再逐步替换 Android Kotlin 旧实现。

---

## 2. 硬性边界与质量红线

任何方案选择与功能开发均不得突破以下边界：

1. **Windows 单 EXE 便携分发，体积严格控制在 10 MB 以内**
   - 保持 Tauri 2 + 原生 WebView2 + `Cargo.toml` 的 `lto = true` / `opt-level = "z"` / `strip = true` / `panic = "abort"` 配置。
   - **禁止引入** `libgit2`、JRE、JCEF 或重型前端框架打包链；桌面前端维持原生模块化 ES Modules + CSS。
   - 共享 Python 代码以纯文本通过 `include_str!` 嵌入，增量应保持在几十 KB 量级。
2. **Android 端 APK 体积不明显增长、冷启动及运行性能不回退**
   - 不得破坏 `personal` 分支在 [`engine-local/build.gradle.kts`](../engine-local/build.gradle.kts) 中所做的包体裁剪。
   - 每次涉及 Android 端切换的改动，须与切换前基线对比 APK 体积与冷启动耗时。
3. **共享 Python 零新增第三方依赖 + 严格懒加载**
   - 新增或迁移的共享 Python 模块**仅允许使用 Python 标准库**（`urllib.request`、`json`、`hashlib`、`zipfile`、`ssl`、`pathlib`、`re` 等）及 `engine-local/requirements.lock` 中既有依赖。
   - **禁止**引入新的 pip 包或 native wheel。
   - **强制懒加载（lazy import）**：`engine.start()` 主启动路径不得 `import` 任何非启动必需的新业务模块；仅在用户实际触发 GitHub 同步、备份、快速记账、共享、脚本或模板计算时才导入对应模块。
4. **单一真相源约束**
   - `engine-local/src/main/python/` 是 Android（Chaquopy）与 Windows 桌面端的唯一共享引擎源码目录；不得引入未隔离的 Android/Chaquopy 专属 API。
   - 不在 `desktop/` 中复制独立的 `engine.py` 分叉；桌面端专属适配统一收敛在 [`desktop/python/desktop_server.py`](../desktop/python/desktop_server.py)。

---

## 3. 架构选型记录（ADR）与双端代码边界

### 3.1 候选路线对比

| 路线 | 做法 | 优点 | 缺点 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| **路线 1：Tauri 轻壳 + 共享 Python 业务层** | 保留 Tauri 2 + 原生 WebView2 轻壳；既有 Python 模块直接暴露本地 HTTP API；逐步把可跨端复用的核心业务沉淀到 `engine-local/src/main/python/` | 单 EXE 易守住 `< 10 MB`；原生 WebView2 启动快、内存低；直接复用已嵌入的 `ledger.py` / `writer.py` / `sharing.py` / `plugins.py`；长期实现双端业务单一真相源 | 需要分阶段将部分 Kotlin 逻辑迁至 Python；无账本场景需轻量化 Python helper 启动路径 | **选定** |
| **路线 2：Compose Multiplatform Desktop** | 桌面端直接引入纯 JVM 的 `:core-domain`、`:core-data`、`:core-engine`、`:engine-remote`，UI 用 Compose Desktop 重绘 | Kotlin 业务层当下几乎 100% 复用 | 需捆绑精简 JRE，且内嵌 Fava 网页通常依赖 JCEF，打包体积飙升至数十 MB 以上，内存显著增加，违背单 EXE `< 10 MB` 红线 | 否决 |
| **路线 3：Rust / Kotlin 双端各自重写** | 在 Rust 中重写 GitHub 同步、备份、模板、脱敏等全部逻辑，Android 维持 Kotlin | 短期桌面端迭代不受 Python 环境前置约束 | 长期双份实现、协议/状态/Bug 修复持续漂移，维护成本高 | 否决 |

### 3.2 选定架构：三层职责边界

```mermaid
flowchart LR
    subgraph Android["Android 壳层 (Kotlin / Compose)"]
        AUI["移动端 UI / 导航 / Widget / Tile"]
        AOS["Keystore / CameraX / SAF / 系统分享"]
    end

    subgraph Windows["Windows 壳层 (Tauri 2 / Rust + 原生 ES Modules)"]
        WUI["侧边栏 / 宽屏设置中心 / 快捷键浮窗"]
        WOS["托盘 / 全局快捷键 / Credential Manager / Python 环境探测"]
    end

    subgraph Shared["共享业务层 (engine-local/src/main/python/)"]
        S1["既有：engine.py / ledger.py / writer.py / sharing.py / plugins.py / source_saves.py"]
        S2["规划：github_sync.py / backup.py / templates.py / diag_redact.py"]
    end

    Android -->|"Chaquopy 调用"| Shared
    Windows -->|"desktop_server.py 本地 Token HTTP API"| Shared
```

| 层次 | 允许承担的职责 | 禁止承担的职责 |
| :--- | :--- | :--- |
| **共享 Python 层**<br>`engine-local/src/main/python/` | 账本解析与视图数据（`ledger.py`）、快速写入与原子保存（`writer.py`、`source_saves.py`）、局域网共享（`sharing.py`）、插件与脚本执行（`plugins.py`）；后续沉淀：GitHub API 增量同步与 Device Flow（`github_sync.py`）、归档加密备份（`backup.py`）、模板与到期提醒计算（`templates.py`）、统一日志脱敏规则（`diag_redact.py`） | UI 渲染、系统密钥库读写、Android/Chaquopy 或 Windows API 直接调用、启动期预加载无关重模块 |
| **Windows 壳层**<br>`desktop/src-tauri/` + `desktop/frontend/` | 窗口与子 WebView 布局、托盘图标与菜单、全局快捷键、Windows Credential Manager 凭据存取、文件/目录选择器、外部编辑器打开、Python 环境探测与 `uv` 部署、本地壳层日志落盘与导出、关于页元数据、本地 `git.exe` 高级仓库操作 | 长期复制 Beancount/Fava 业务、插件逻辑、GitHub 树同步算法或加密备份格式 |
| **Android 壳层**<br>`app/` + 平台适配 | Compose 移动 UI、Android Keystore、CameraX 票据扫描与裁剪、Widget / Quick Settings Tile / `ShareActivity`、SAF 外部目录镜像、WorkManager 后台调度 | 在共享 Python 模块完成验收切换后继续保留重复业务副本 |

### 3.3 启动顺序关键设计：无账本场景下的 Python Helper

当前桌面端仅在选中并加载本地 `.bean` 文件后才启动 `desktop_server.py`。为支持**“尚未添加本地账本时直接通过 GitHub 同步拉取第一个账本”**，设计如下：

- 在 `desktop/python/desktop_server.py` 中支持轻量 `--helper-only`（无账本）模式（或独立轻量命令通道）：不导入 `fava` 与 `beancount`，仅按需懒加载 `github_sync.py` 等纯标准库模块。
- 只要本机探测到任意可用 Python 3（甚至无需提前安装 `beancount` / `fava`），即可完成 GitHub 授权与仓库拉取；拉取完成后再正常启动 Fava 引擎。

---

## 4. Android vs Windows 全量功能对照矩阵

对照 Android 端五大主界面与 `MoreSection` 全部 18 个子模块（见 [`LedgerApp.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/LedgerApp.kt)），按四档分类规划：

- **A — 既有共享能力直接接入**：底层 Python 已嵌入，仅需桌面端暴露接口与界面
- **B — 沉淀共享 Python 后双端统一**：按第 6 节 Strangler Fig 流程迁移至 `engine-local/src/main/python/`
- **C — 桌面专属交互重构**：基于电脑大屏、键鼠、原生文件系统能力重新设计交互
- **D — 平台差异无需照搬**：移动端特有系统能力，桌面端以更自然的等价方式替代或略过

### 4.1 主界面（`Surface`）

| Android 模块 | 参考文件 | 分类 | Windows 现状 | 桌面端目标交互与实现方式 | 阶段 |
| :--- | :--- | :---: | :--- | :--- | :---: |
| `HOME` 首页 | [`HomeScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/HomeScreen.kt) | A / C | 直接展示 Fava 网页 | 保持 Fava 主视图为核心；可按需从 `ledger.py` 提供紧凑状态摘要（错误数、待办提醒、同步状态） | Phase 1 / 3 |
| `JOURNAL` 流水 | [`LedgerScreens.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/LedgerScreens.kt) | A | 由 Fava WebView 提供 | 直接复用 Fava 流水页与筛选器，不在桌面端重复造一套原生流水列表 | — |
| `BALANCES` 余额 | [`BalancesScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/BalancesScreen.kt) | A | 由 Fava WebView 提供 | 直接复用 Fava 资产负债表 / 余额页 | — |
| `REPORTS` 报表 | [`ReportsPane.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/ReportsPane.kt) | A | 由 Fava WebView 提供（含预编译快路径） | 直接复用 Fava 与 `fava-dashboards`，增强默认报表与导航快捷跳转 | Phase 1 |
| `MORE` 更多 | [`LedgerApp.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/LedgerApp.kt) | C | 顶部 4 个散落按钮 | 重构为**左侧可折叠工具栏 + 宽屏双栏设置中心** | Phase 1 |

### 4.2 更多菜单（`MoreSection` 全部 18 项）

| Android 模块 | 参考文件 | 分类 | Windows 现状 | 桌面端目标交互与实现方式 | 阶段 |
| :--- | :--- | :---: | :--- | :--- | :---: |
| `PROJECTS` 账本管理 | [`ProjectScreens.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/ProjectScreens.kt) | C | 已有添加/切换/移除/打开目录 | 增强账本级配置（`plugin_dirs`、自定义 Python、别名、默认报表），支持从 GitHub 同步创建托管账本 | Phase 1 / 2 |
| `FILES` 文件与编辑器 | [`RawEditorScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/RawEditorScreen.kt) | C | Fava 自带网页编辑器 | 保留 Fava 源码编辑（已接通 `DesktopWriteSink`），增加“用 VS Code / 默认编辑器打开文件或目录” | Phase 3 |
| `ACCOUNTS` 账户管理 | [`AccountsScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/AccountsScreen.kt) | A | 由 Fava 提供 | 默认复用 Fava；快速记账浮窗通过 `ledger.py` 拉取账户补全 | Phase 3 |
| `ENTRY_FILES` 记账目标文件 | [`EntryFilesScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/EntryFilesScreen.kt) | B | 无 | 与快速记账、模板一同接入共享写入规则配置 | Phase 3 |
| `DOCUMENTS` 文档与凭证 | [`DocumentsScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/DocumentsScreen.kt) | C | 仅 Fava 文档浏览 | 支持拖拽 PDF/图片到窗口自动归档至对应账户凭证目录 | Phase 3 |
| `BACKUP` 加密备份 | [`BackupScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/BackupScreen.kt) | B | 无 | 沉淀共享 `backup.py`（归档结构与校验规则一致，口令加密兼容），桌面端提供手动/定时备份与恢复 | Phase 2 |
| `MIRROR` 外部目录镜像 | [`MirrorScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/MirrorScreen.kt) | D | 无（原生访问本地目录） | Windows 无 Android SAF 沙箱限制，天然无需镜像功能 | 不迁入 |
| `GITHUB_SYNC` GitHub 同步 | [`GitHubSyncScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/GitHubSyncScreen.kt)、[`GitHubSyncController.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/github/GitHubSyncController.kt)、[`core-data/github`](../core-data/src/main/kotlin/io/github/pintofi/beanbook/core/data/github) | B | 仅本地 `git.exe` 的 `status`/`pull`/`push`（无 commit、无 OAuth） | 沉淀纯标准库 `github_sync.py`（Device Flow / PAT、仓库列表、树对比与增量同步、提交历史），Token 存 Windows Credential Manager；与“高级本地 Git 仓库模式”并存并补齐本地 commit | Phase 2 |
| `REMOTE` 远程 Fava | [`RemoteScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/RemoteScreen.kt) | C | 无 | WebView2 直接连接远端 HTTPS Fava 实例，凭据存入系统凭据管理器 | Phase 2 |
| `SHARING` 局域网共享 | [`SharingScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/SharingScreen.kt) | A | 未暴露（`sharing.py` 已嵌入） | 通过 `desktop_server.py` 暴露 `sharing.start/stop/stats`，提供开关、账号密码、可编辑权限、局域网地址与二维码 | Phase 1 |
| `PLUGINS` 插件管理 | [`PluginsScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/PluginsScreen.kt) | A / C | `config.rs` 预留了 `plugin_dirs` 字段，但界面未暴露 | Phase 1 先暴露 `plugin_dirs` 配置与插件加载状态；Phase 3 复用 `plugins.py` 提供插件探测与诊断 | Phase 1 / 3 |
| `DEFAULT_REPORT` 默认报表 | [`DefaultReport.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/DefaultReport.kt) | C | 固定打开 Fava 首页 | 在设置中心增加启动/切换账本时默认打开的 Fava 路径（含自定义仪表盘） | Phase 1 |
| `APPEARANCE` 外观与语言 | [`AppearanceScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/AppearanceScreen.kt) | C | 固定浅色中文界面 | 支持浅色 / 深色 / 跟随系统主题（同步联动控制栏与 Fava 样式）、界面语言、侧边栏折叠状态记忆 | Phase 1 |
| `SCRIPTS` 脚本运行器 | [`ScriptRunnerScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/ScriptRunnerScreen.kt) | A / C | 未暴露（`plugins.py` 已嵌入） | 复用 `plugins.py` 提供桌面脚本运行器面板与实时输出、取消执行 | Phase 3 |
| `LICENCES` 开源许可 | [`LicencesScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/LicencesScreen.kt) | A / C | 无 | 展示桌面壳层与嵌入式 Python 依赖许可清单 | Phase 1 |
| `DIAGNOSTICS` 诊断日志 | [`DiagnosticsScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/DiagnosticsScreen.kt)、[`Diagnostics.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/diagnostics/Diagnostics.kt) | B / C | 仅 `startup.log`（无运行期 stderr/Git/引擎报错持久化，无脱敏导出） | Rust 写统一日志环（引擎 stdout/stderr、Git、启动耗时、错误），复用共享 `diag_redact.py`（或统一脱敏规则），支持按级别筛选、复制与导出脱敏诊断报告 | Phase 1 |
| `STORAGE` 存储与缓存 | [`StorageScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/StorageScreen.kt) | C | 无 | 展示托管 Python 环境、引擎释放目录、WebView2 缓存、日志目录占用，支持一键清理与打开目录 | Phase 1 |
| `ABOUT` 关于页面 | [`AboutSection.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/about/AboutSection.kt) | A / C | `engine.versions()` 已回传 Rust，但前端未展示 | 展示客户端版本号、构建类型、Python / Beancount / Fava 运行时版本、源码仓库与反馈入口、更新日志 | Phase 1 |

### 4.3 其他移动端专属能力

| Android 能力 | 参考文件 | 分类 | 桌面端处理方式 | 阶段 |
| :--- | :--- | :---: | :--- | :---: |
| 快速记账 | [`QuickAddScreen.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/QuickAddScreen.kt) | A / C | 复用 `writer.py`，通过全局快捷键 `Ctrl+Shift+N` 呼出独立轻量浮窗 | Phase 3 |
| 模板与到期提醒 | [`TemplatesSection.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ui/TemplatesSection.kt) | B / C | 沉淀 `templates.py`（模板解析与到期日计算），桌面端接 Windows 系统通知 | Phase 3 |
| 相机票据扫描与裁剪 | [`ScannerScreen.kt`](../app/src/cameraX/kotlin/io/github/pintofi/beanbook/app/ui/ScannerScreen.kt) | D | 不做摄像头扫描，改为拖拽/选择本地票据图片或 PDF 自动归档 | Phase 3 |
| 桌面小组件 | [`BeancountWidgets.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/widget/BeancountWidgets.kt) | D | 以系统托盘菜单与状态悬停提示替代 | — |
| 快捷设置磁贴 | [`NewEntryTile.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/NewEntryTile.kt) | D | 以全局快捷键 `Ctrl+Shift+N` 与托盘菜单“快速记账”替代 | Phase 3 |
| 系统分享接收 | [`ShareActivity.kt`](../app/src/main/kotlin/io/github/pintofi/beanbook/app/ShareActivity.kt) | D | 桌面端无需 Android Intent 分享，后续可按需支持命令行参数/拖放打开文件 | — |

---

## 5. Windows 桌面端交互与前端架构设计原则

### 5.1 桌面交互原则

- **主窗口骨架**：顶部保留紧凑状态控制栏（账本切换、引擎运行状态/耗时、同步状态、常用操作），增加**左侧可折叠导航栏**（Fava 报表、校验、同步、共享、脚本、文档、设置）。
- **宽屏双栏设置中心**：类似桌面开发工具的布局，左侧为分类列表（常规与外观、账本与插件、Python 环境、同步与远程、局域网共享、存储与缓存、诊断日志、关于与许可），右侧为当前分类详情；不再靠顶栏塞按钮或手机式多级跳转。
- **键盘快捷键（规划规范）**：
  - `Ctrl+,`：打开 / 关闭设置中心
  - `Ctrl+R`：重新加载当前账本引擎
  - `Ctrl+Shift+C`：运行 `bean-check` 校验
  - `Ctrl+Shift+N`：呼出快速记账浮窗（全局或应用内，Phase 3）
  - `Esc`：关闭当前面板或浮窗
- **桌面原生效率**：系统托盘快捷菜单、资源管理器/默认编辑器（VS Code 等）直达当前账本文件与目录、票据拖拽归档。
- **逐步解除双 WebView 互斥限制**：Phase 1 先保持稳定切换；后续对于快速记账或诊断窗口，优先使用轻量独立子窗口或浮层 WebView，避免频繁 `hide()` / `show()` 打断用户浏览 Fava 报表。

### 5.2 前端模块化规范（无重型打包链）

继续坚持零构建链、原生 ES Modules，将当前单体 [`desktop/frontend/app.js`](../desktop/frontend/app.js) 按职责拆分为清晰模块：

```text
desktop/frontend/
├── index.html
├── styles/
│   ├── tokens.css          # 浅色/深色主题变量
│   └── app.css             # 布局与基础组件样式
├── app.js                  # 启动入口、路由、快捷键注册
├── api/
│   ├── tauri.js            # invoke / listen 封装与错误统一处理
│   └── state.js            # 轻量前端状态存储
├── components/
│   ├── sidebar.js          # 左侧可折叠导航
│   ├── topbar.js           # 顶部控制栏与状态徽章
│   └── log-viewer.js       # 日志过滤/复制/导出组件
└── panels/
    ├── ledgers.js          # 账本管理与插件目录
    ├── check.js            # bean-check 校验结果
    ├── git.js              # 本地 Git 模式与 GitHub 同步面板
    ├── sharing.js          # 局域网 Wi-Fi 共享
    ├── settings.js         # 双栏设置中心框架与外观/默认报表/Python/存储
    ├── diagnostics.js      # 完整诊断日志与导出报告
    └── about.js            # 关于、版本、更新日志、开源许可
```

---

## 6. 渐进式稳健重构协议（Strangler Fig）

凡是归类为 **B（沉淀共享 Python 后双端统一）** 的功能，统一遵循以下 4 步闭环，禁止一次性大改两端或提前删除旧 Kotlin 代码：

1. **Step 1 — 共享 Python 模块实现与单元测试**
   - 在 `engine-local/src/main/python/` 新增纯标准库（或仅用 `requirements.lock` 既有依赖）模块，例如 `github_sync.py`。
   - 保持严格懒加载，不写入 `engine.py` 模块顶层 import。
   - 在 `engine-local/src/test/python/` 编写完整单元测试（覆盖正常路径、错误码、边界条件与 mock 网络/文件系统）。
   - 门禁：`pytest` / `unittest` 全部通过；`engine.start()` 导入耗时无可见变化。
2. **Step 2 — Windows 桌面端接入并实测**
   - 通过 `desktop/python/desktop_server.py` 暴露最小 HTTP/IPC 接口（注意同步在 `engine.rs` 的 `ENGINE_FILES` 中加入新文件名）。
   - 在真实账本与真实场景下完成端到端验收。
   - 门禁：`cargo test` 与 `cargo build --release` 通过，**单 EXE 体积仍 `< 10 MB`**。
3. **Step 3 — Android 端切换并对照基准**
   - 让 Android 端通过 Chaquopy 调用共享 Python 新模块，保留回归测试对照输出语义一致。
   - 实测对比切换前后的 **Release APK 体积**、**冷启动耗时** 与 **核心流程耗时**（例如首次同步、增量同步）。
   - 门禁：功能等价、性能不回退、APK 体积无明显增长。
4. **Step 4 — 安全清理旧 Kotlin 副本**
   - 仅在 Step 3 验收稳定后，删除已被替代的 Kotlin 重复实现（例如 `:core-data` 中对应的旧引擎实现）及不再使用的测试，保持单次提交范围清晰可回滚。

---

## 7. 分阶段推进路线与进度台账

### Phase 1：桌面端骨架与基础配置补齐（优先，低风险）

> 目标：立起适合 Windows 的双栏设置中心与模块化前端，补齐可观测性与已嵌入但未暴露的基础能力。

- [x] 拆分 `desktop/frontend/app.js` 为模块化原生 ES Modules（`api/`、`components/`、`panels/`、`styles/`），无前端打包依赖
- [x] 实现顶部紧凑栏 + 左侧可折叠导航 + 宽屏双栏设置中心骨架与基础快捷键（`Ctrl+,`、`Ctrl+R`、`Ctrl+Shift+C`、`Esc`）
- [x] **关于页面**：展示客户端版本、编译模式、Python / Beancount / Fava 运行时版本（复用 `engine.versions()`）、仓库地址与反馈入口、开源许可列表
- [x] **完整诊断日志**：Rust 侧持久化运行期日志环（启动耗时、引擎 stdout/stderr、Git 输出、异常），支持按级别筛选、脱敏、一键复制及导出报告文件
- [x] **偏好与账本配置补齐**：外观主题（浅色/深色/跟随系统并联动 Fava）、界面语言、默认打开报表路径、固定端口开关、账本级 `plugin_dirs` 配置界面
- [x] **存储与缓存管理**：展示托管环境/引擎目录/WebView2 缓存/日志目录体积，支持一键打开目录与清理缓存
- [x] **局域网 Wi-Fi 共享**：在 `desktop_server.py` 暴露已嵌入的 `sharing.py`（`start` / `stop` / `stats`），桌面端提供开关、认证配置、局域网地址与纯 JS SVG 二维码（`components/qrcode.js`）

**Phase 1 验收结果**：已通过 `cargo test` 与 `cargo build --release` 并合入 `personal`（`3656fa60`）；整合了 BQL 磁盘缓存、启动骨架页、请求日志与开机托盘自启，产物体积 **`4.74 MB`**（`< 10 MB`）。

### Phase 2：跨端同步、备份与远程连接（核心能力统一）

> 目标：打通最关键的 GitHub 同步体验，并通过 Strangler Fig 逐步消除双端同步逻辑分叉。

- [x] 实现 `desktop_server.py` 无账本轻量 `--github-cmd` 模式，支持首次使用前直接从 GitHub 拉取账本
- [x] **GitHub 同步（共享 Python）**：在 `engine-local/src/main/python/github_sync.py` 用纯标准库实现 OAuth Device Flow / PAT、授权仓库列表、树对比增量同步、提交历史与 manifest 兼容格式，并补齐 Python 单测
- [x] **Windows 接入 GitHub 同步**：Token 经 Windows DPAPI 加密保存，支持托管目录同步；保留“高级本地 Git 仓库模式”并补齐本地 `commit` 能力
- [x] **Android 迁移 GitHub 同步（评估结论：暂不迁移运行层，保持协议 100% 互通）**：
  - 核查 [`engine-local/src/main/python/_nossl.py`](../engine-local/src/main/python/_nossl.py) 与 `gradle.properties` 确认：`personal` 瘦身版 APK 裁剪了 Python OpenSSL（节省约 `2.2 MB`），网络请求统一走 Android/Kotlin 原生 TLS 栈；同时 Android 首页到期提醒运行在主进程（无需拉起独立 `:engine` Chaquopy 进程即可 0ms 响应）。
  - 为严守 **Android APK 体积不涨、冷启动性能不回退** 两条硬红线，Android 端保留现有 Kotlin TLS 同步与主进程模板读取，不强行迁入 Chaquopy；双端通过 **100% 兼容的文件格式与协议契约**（`.beanbook-sync.json`、`GitHubSyncManifest`、明文 `.bcaz` `manifest.json`、`TemplateStore` `v2` 格式、`Reminders` 规则）实现互通，同时继续共用 `engine.py` / `ledger.py` / `writer.py` / `sharing.py` / `plugins.py` / `source_saves.py` 引擎核心。
- [x] **远程 Fava 连接**：桌面端支持配置远端 HTTPS Fava 地址与凭据（DPAPI 加密存储）并直接在 WebView2 打开
- [x] **加密备份与恢复（共享 Python）**：沉淀 `backup.py`（明文 `.bcaz` 与 Android 兼容，支持 `scrypt`+CTR+HMAC 口令加密），桌面端支持手动备份、检视与恢复

**Phase 2 验收结果**：Phase 2A（`0ebe53c7`）与 Phase 2B（`be8f2b13`）均已通过 Python 单测（`test_github_sync.py` 5/5、`test_backup.py` 3/3）及 `cargo test` 9/9 并合入 `personal`；产物体积依次为 **`4.87 MB`**（含 `_nossl.py` 嵌入修复）与 **`4.96 MB`**（`< 10 MB`）。

### Phase 3：Windows 效率能力与其余模块对齐

> 目标：发挥电脑端键鼠与文件系统优势，补齐日常高频操作体验。

- [x] **快速记账面板**：复用 `writer.py` 与运行中 Fava 元数据，支持 `Ctrl+Shift+N` 呼出、账户/商户补全、实时预览与语法校验原子写入
- [x] **模板与到期提醒（共享 Python）**：沉淀 `templates.py`（100% 兼容 Android `TemplateStore.kt` `v2` 格式与月末日期钳位），桌面端集成到期提醒徽章、套用记账与标记已处理
- [x] **脚本运行器面板**：复用 `plugins.py`，提供超时保护、取消按钮与完整输出展示
- [x] **外部编辑器与票据归档**：一键在 VS Code / 默认编辑器打开当前 `.bean` 文件；本地 PDF/图片按 Beancount 目录规范自动归档至 `documents/<Account>/`
- [ ] 按需沉淀统一日志脱敏规则（`diag_redact.py`）并在双端复用

**Phase 3 验收结果**：Phase 3A（`0d86e44c`）与 Phase 3B（`35e68be2`）已全部通过 Python/JS/Rust 校验并合入 `personal`（`test_templates.py` 2/2、`entry/append` 语法拦截与原子写入、`script/run` 冒烟、QR SVG 生成、`cargo test` 9/9）；全部 Phase 1–3B 合计单 EXE 体积 **`5.07 MB`**（5,311,488 bytes，远低于 `10 MB` 红线）。

> 另注：Phase 1–3 新增的 `github_sync.py`、`backup.py`、`templates.py` 均为纯 Python 标准库、零新增第三方依赖、严格懒加载；Android 端冷启动与包体未受任何影响。

---

## 8. 风险与应对

| 风险 | 影响 | 应对措施 |
| :--- | :--- | :--- |
| 标准库 `urllib` 在部分网络/代理环境下 SSL 或超时行为差异 | GitHub 同步连接失败 | 统一封装超时、系统代理读取、清晰错误码与诊断脱敏输出；必要时对照 Android `HttpsGitHubTransport` 行为编写单测 |
| 桌面端无 Python 或用户 `.venv` 缺少部分模块 | `--helper-only` 无法执行 | `github_sync.py` 仅用标准库，任意系统 Python 3 均可运行；无 Python 时引导 `uv` 一键部署 |
| 双端共享 Python 改动意外影响 Android Chaquopy 运行 | APK 崩溃或启动变慢 | 每次改动必跑 `engine-local/src/test/python/` 测试，严禁模块顶层 import 新模块，严禁新增第三方 pip 依赖 |
| 前端无框架随着面板增多导致状态混乱 | 维护成本上升 | 提前按第 5.2 节建立 `api/state.js` 轻状态层与统一 `panels/` 接口约定（`mount` / `unmount` / `refresh`） |
| `engine.rs` 忘记同步嵌入新增共享 Python 文件 | 桌面端运行时 `ModuleNotFoundError` | 新增共享 Python 模块时同步更新 `ENGINE_FILES` 列表及对应 `extracts_all_embedded_engine_files` 单元测试 |

---

## 9. 相关文档

- [AGENTS.md](../AGENTS.md)：项目协作规范与共享引擎约束
- [docs/worktree-workflow.md](worktree-workflow.md)：Worktree 开发与合入流程
- [desktop/README.md](../desktop/README.md)：Windows 桌面端构建与环境探测说明
- [docs/architecture.md](architecture.md)：Beanbook 整体架构说明
