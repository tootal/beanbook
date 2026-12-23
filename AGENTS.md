# Beanbook 项目 Agent / 开发协作规范

本项目是 Beanbook（包含 Android 端及 `desktop/` 下的 Windows 桌面便携端）。日常开发与协作参考 `ledger` 仓库的 Worktree 隔离规范执行。

## 1. 分支与主工作区约定

- **主仓库目录**：`C:/Users/TOOTAL/Documents/beanbook`
- **个人主干分支**：`personal`（所有个人定制、Android 优化与 Windows 桌面端改动统一合入此分支）
- **上游参考分支**：`main`（用于对照/同步上游改动，不直接混入未审查的日常开发）

**硬性规则：**
- **禁止直接在 `personal` 主工作区开发或提交改动**；无论是新功能、缺陷修复、性能优化、文档更新还是配置调整，统一在独立分支和 Git worktree 中完成。
- 统一将任务 worktree 放在主仓库下的 `worktrees/<branch-last-segment>` 目录（该目录已在 `.gitignore` 中忽略）。
- 推荐分支前缀：`feat/`、`fix/`、`perf/`、`refactor/`、`docs/`、`chore/`。
- 一个 worktree 只承担一个清晰任务，禁止多个 Agent 或会话同时写入同一 worktree。
- 开始工作前先检查 `git status -sb` 与 `git worktree list`，保护已有的 tracked / staged / untracked 成果，严禁覆盖或回滚其他任务的未提交修改。

## 2. 标准开发与合入流程

```text
确定任务 → 从 personal 创建独立分支与 worktree → 开发与验证 → 提交 → 合入 personal → 核验后清理 worktree
```

1. **创建 worktree**：参考 [docs/worktree-workflow.md](docs/worktree-workflow.md) 从 `personal` 切出分支到 `worktrees/<name>`。
2. **按改动范围验证**：
   - Android / Kotlin / Python 引擎改动：运行相关 Gradle 单元测试、构建检查及 Python 测试（`engine-local/src/test/python/`）。
   - Windows 桌面端改动（`desktop/`）：在 `desktop/src-tauri/` 运行 `cargo test` 与 `cargo build --release`，必要时使用真实账本验证 `desktop/python/desktop_server.py`。
   - 仅修改文档：检查链接、路径与格式正确。
3. **审阅与合入 `personal`**：
   - 确认 `git diff` 无越界文件、无无关格式化改动、未误入构建产物或密钥。
   - 合入 `personal` 前先确认主工作区 `personal` 无冲突改动（若存在其他进行中的未提交改动，先等待其处理或仅在干净状态下 merge/PR）。
4. **安全清理**：
   - 同时确认：① 本地分支无独有提交（`git log personal..<branch>` 为空）；② 若已推送远程，远程已确认合入；③ worktree 无未提交/未跟踪成果。
   - 满足以上全部条件后，再移除 worktree 与本地分支；否则保留并说明原因。

## 3. 共享引擎与边界约束

- `engine-local/src/main/python/` 是 Android 与 Windows 桌面端共用的单一真相源（桌面端编译时通过 `include_str!` 直接嵌入）；修改该目录时须兼顾两端兼容性，不得引入未经隔离的 Android/Chaquopy 专属运行时依赖。
- 不要在 `desktop/` 中复制一套独立的 `engine.py` 分叉；桌面端特有适配统一放在 `desktop/python/desktop_server.py`。
- 提交信息与新增中文文档保持表述清晰；`feat`、`fix`、`perf`、`docs`、`chore` 等约定前缀与专有技术名称保留英文。
