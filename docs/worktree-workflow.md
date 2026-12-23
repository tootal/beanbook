# Worktree 日常开发与合入流程

本流程参考 `ledger` 仓库的 Worktree 隔离准则，适配 Beanbook 的 `personal` 主干分支。

## 1. 开始新任务前检查状态

```powershell
git -C "C:\Users\TOOTAL\Documents\beanbook" status -sb
git -C "C:\Users\TOOTAL\Documents\beanbook" worktree list
```

确认当前已有哪些任务 worktree 和未提交修改，避免重复命名或覆盖其他任务成果。

## 2. 从 `personal` 创建任务 Worktree

按分支最后一段命名目录，统一放在 `worktrees/` 下：

```powershell
# 示例：新增功能 feat/windows-desktop -> worktrees/windows-desktop
git -C "C:\Users\TOOTAL\Documents\beanbook" worktree add -b feat/<name> "C:\Users\TOOTAL\Documents\beanbook\worktrees\<name>" personal
```

如果 `personal` 尚未合入包含 `worktrees/` 的 `.gitignore`，可先在主仓库 `.git/info/exclude` 中加入 `worktrees/` 作为本地排除，避免主工作区出现未跟踪提示。

## 3. 在 Worktree 中开发与验证

所有文件修改、构建和测试都在 `worktrees\<name>` 中执行：

- **Windows 桌面端（`desktop/`）**：
  ```powershell
  cd "C:\Users\TOOTAL\Documents\beanbook\worktrees\<name>\desktop\src-tauri"
  cargo test
  cargo build --release
  ```
- **Python 引擎（`engine-local/src/main/python/`）**：
  运行对应的 Python 测试，并确认 `desktop/python/desktop_server.py` 仍可正常加载账本。
- **Android 端**：
  按改动模块运行对应的 Gradle test / build 任务。

## 4. 提交并合入 `personal`

1. 在任务 worktree 中审阅并提交：
   ```powershell
   git -C "C:\Users\TOOTAL\Documents\beanbook\worktrees\<name>" status -sb
   git -C "C:\Users\TOOTAL\Documents\beanbook\worktrees\<name>" diff
   git -C "C:\Users\TOOTAL\Documents\beanbook\worktrees\<name>" add <明确的文件列表>
   git -C "C:\Users\TOOTAL\Documents\beanbook\worktrees\<name>" commit -m "feat: <简体中文描述>"
   ```
2. 合入 `personal`（优先在主工作区干净时执行快进合并，或推送分支后通过 PR 合入）：
   ```powershell
   # 先确认主工作区没有冲突的未提交改动
   git -C "C:\Users\TOOTAL\Documents\beanbook" status -sb
   git -C "C:\Users\TOOTAL\Documents\beanbook" merge --no-ff feat/<name>
   ```
   若主工作区 `personal` 当前有其他任务未提交改动，先保持 `feat/<name>` 分支独立提交，不要强行覆盖或 stash 他人成果。

## 5. 安全清理已合入的 Worktree

清理前同时核验以下三项：

```powershell
# 1) 无独有提交（应无输出）
git -C "C:\Users\TOOTAL\Documents\beanbook" log personal..feat/<name> --oneline

# 2) worktree 无未提交/未跟踪文件（应无改动输出）
git -C "C:\Users\TOOTAL\Documents\beanbook\worktrees\<name>" status -sb

# 3) 若曾推送远程，核对远程分支状态
git -C "C:\Users\TOOTAL\Documents\beanbook" ls-remote --heads origin feat/<name>
```

全部满足后执行清理：

```powershell
git -C "C:\Users\TOOTAL\Documents\beanbook" worktree remove "C:\Users\TOOTAL\Documents\beanbook\worktrees\<name>"
git -C "C:\Users\TOOTAL\Documents\beanbook" branch -d feat/<name>
```
