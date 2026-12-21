package io.github.pintofi.beanbook.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.ui.theme.BeancountTheme

/** What a message is, which decides its colour and icon. */
enum class NoticeKind { ERROR, SUCCESS, INFO }

/**
 * Which kind a status message is, from how the app words it. The messages are written as
 * sentences ("Not saved: ...", "Could not ...", "Imported 3 files."), and every one of them
 * starts the same way for the same kind, so the words are the one place all of them can be
 * classified without each call site naming a kind.
 */
fun noticeKindOf(text: String): NoticeKind {
    val start = text.trimStart()
    return when {
        ERROR_STARTS.any { start.startsWith(it) } || ERROR_WORDS.any { it in text } -> NoticeKind.ERROR
        SUCCESS_STARTS.any { start.startsWith(it) } -> NoticeKind.SUCCESS
        else -> NoticeKind.INFO
    }
}

private val ERROR_STARTS = listOf(
    "Not ", "Could not", "Couldn't", "Can't", "Cannot", "Failed", "Unable", "Refused", "Wrong ",
    "That is not", "That did not", "That was not", "Something went wrong",
    "Nothing changed:", "Nothing changed.\n", "Nothing was installed",
    // The same openings in the app's other language, so a translated message is sorted the same.
    "无法", "不能", "未能", "失败", "拒绝", "出错", "不是", "没有变化", "未安装", "未保存",
    "没能", "什么都没变", "没有连接", "找不到",
    "未改名", "未撤销", "什么都没保存", "无法开始",
    "出了点问题", "只能附上", "这里只能", "那个文件",
    "没有可以归档", "Android 不让",
)
private val ERROR_WORDS = listOf(
    " failed", " was refused", " went wrong", " could not", " cannot ", " did not load",
    "失败", "被拒绝", "出错", "无法", "未能加载", "没能", "找不到", "没有连接",
    "又变了", "是空的", "读不出来",
    // Wording the core modules use for a failure that could not be listed above as an opening.
    "不是 Beancount 备份", "备份不完整", "与校验和不符", "但清单里写的",
    "压缩包里有", "口令打不开", "超过了", "已损坏", "试图逃出", "是绝对路径",
    "是符号链接", " 冲突", "不止一次", "嵌套了", "太长了", "是保留名称",
    "实际传输的字节数", "账本链接了", "没有安装来源", "没有可更新的内容",
    "下载内容与目录不符", "下载内容不是", "压缩包成员超出", "没有安装任何东西",
    "没有读到最后", "保持原样", "没有可以回退", "没有早期版本", "不安全的相对路径",
    "路径超出了", "找不到根文件", "必须写成 owner/repo", "名称无效", "分支不能为空",
    "必须是项目内的相对路径", "必须是有效的文件夹名称", "应为一个 JSON 对象",
    "必须是字符串", "必须只包含字符串", "名称不能为空", "名称必须只有一行",
    "名称最多", "不会重写它", "PyPI 的响应", "PyPI 指向的文件", "PyPI 没有为",
    "不是金额、日期", "不是花括号里的批次", "不是形如", "这个批次没有以",
    "不是目录 id", "没有 Python", "不运行用户 Python", "原生代码", "桥接",
    "插件文件夹之外", "没有地方保留", "还没有添加", "没有上限",
)
private val SUCCESS_STARTS = listOf(
    "Imported", "Saved", "Deleted", "Moved", "Restored", "Renamed", "Done", "Exported", "Copied", "Added",
    "已导入", "已保存", "已删除", "已移动", "已恢复", "已重命名",
    "完成", "已导出", "已复制", "已添加", "已开设", "已关闭", "已更新", "已同步", "已写入",
    "已撤销",
)

/**
 * A message in a box of its own: an error in the error colours with a warning mark, a result that
 * went well in green with a tick, anything else in a neutral tone with an information mark. The
 * words are never the only sign of which it is, and an error is announced at once where the rest
 * wait for the screen reader to finish.
 */
@Composable
fun MessageBox(
    text: String,
    modifier: Modifier = Modifier,
    kind: NoticeKind = noticeKindOf(text),
) {
    val scheme = MaterialTheme.colorScheme
    val tone = when (kind) {
        NoticeKind.ERROR -> NoticeTone.PROBLEM
        NoticeKind.SUCCESS -> NoticeTone.SUCCESS
        NoticeKind.INFO -> NoticeTone.QUIET
    }
    val accent = when (kind) {
        NoticeKind.ERROR -> scheme.error
        NoticeKind.SUCCESS -> BeancountTheme.ledger.positive
        NoticeKind.INFO -> scheme.primary
    }
    val icon = when (kind) {
        NoticeKind.ERROR -> Icons.Filled.Warning
        NoticeKind.SUCCESS -> Icons.Filled.CheckCircle
        NoticeKind.INFO -> Icons.Filled.Info
    }
    Notice(
        tone,
        modifier = modifier.semantics {
            liveRegion = if (kind == NoticeKind.ERROR) LiveRegionMode.Assertive else LiveRegionMode.Polite
        },
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * A failure of something the person just did, in a dialog they have to answer, with the message in
 * the error box. A banner further down a long screen is easy to miss: the update that was undone
 * is told here, where it cannot be. Nothing is shown for a message that is not an error.
 */
@Composable
fun ErrorDialog(message: String?, onDismiss: () -> Unit) {
    if (message == null || noticeKindOf(message) != NoticeKind.ERROR) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.error_dialog_title)) },
        text = { MessageBox(message, kind = NoticeKind.ERROR) },
        confirmButton = { Button(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
