# Beanbook Desktop (Windows)

轻量、免安装、双击即用的 Windows 便携单文件客户端（Tauri 2 + 原生 WebView2），直接复用 `engine-local/src/main/python/` 中的 Beanbook 核心 Fava 引擎（含内容哈希缓存、BQL 查询缓存、`TokenGate` 鉴权与 `source_saves` 原子写回路由）。

## 目录结构

- `frontend/`：极简原生 HTML/CSS/ES Module 控制栏与覆盖层面板（无前端构建链依赖）
- `python/desktop_server.py`：桌面端 Python 引擎启动器，内嵌 `cheroot` → `werkzeug` 兼容垫片、一次性 Cookie 引导路由 `/__beanbook_auth`、`DesktopWriteSink` 与 `stdin` 退出监听
- `src-tauri/`：Tauri 2 Rust 外壳（编译期 `include_str!` 嵌入 `engine-local/src/main/python/*.py` 与 `desktop_server.py`）

## Python 环境优先级

1. 账本文件所在目录向上最多 3 层的 `.venv` / `venv`
2. 用户手动指定的 `python.exe`
3. 系统 `PATH` 中的 `python.exe`（需已安装 `beancount` 与 `fava`）
4. 应用内通过 `uv` 自动部署的隔离环境（`%LOCALAPPDATA%\BeanbookDesktop\env\.venv`）

## 构建

```powershell
cd desktop\src-tauri
cargo build --release
```

产物位于 `desktop/src-tauri/target/release/beanbook-desktop.exe`（纯绿色单文件，直接双击运行，无需安装包）。

## 演进规划与架构文档

- [Windows 桌面端架构选型与跨端复用演进路线](../docs/desktop-roadmap.md)：架构选型（ADR）、硬性边界（单 EXE `< 10 MB`、零新增第三方 Python 依赖、懒加载）、Android vs Windows 全量功能对照矩阵、渐进式重构协议与 Phase 1–3 推进台账。
