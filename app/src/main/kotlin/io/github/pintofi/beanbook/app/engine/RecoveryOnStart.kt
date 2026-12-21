package io.github.pintofi.beanbook.app.engine

import android.util.Log
import io.github.pintofi.beanbook.core.data.ProjectWriter
import io.github.pintofi.beanbook.app.R
import io.github.pintofi.beanbook.app.Strings

/**
 * Recovery runs before a project is shown, not after (docs/architecture.md §5).
 *
 * Process death mid-write is assumed, not exceptional: an interrupted write is decided by
 * re-parsing — kept if the result parses, rolled back to the snapshot if it does not —
 * and the outcome is reported to the user rather than fixed silently (invariant 3).
 */
class RecoveryOnStart(private val writer: ProjectWriter) {

    data class Report(val rolledForward: Int, val rolledBack: Int) {
        val recovered: Int get() = rolledForward + rolledBack
        val isClean: Boolean get() = recovered == 0

        /** Wording the user sees; deliberately plain about what happened to their data. */
        fun describe(): String = when {
            isClean -> Strings.get(R.string.recovery_none)
            rolledBack == 0 -> Strings.get(R.string.recovery_finished)
            rolledForward == 0 -> Strings.get(R.string.recovery_rolled_back)
            else -> Strings.get(R.string.recovery_mixed, recovered, rolledForward, rolledBack)
        }
    }

    suspend fun run(projectId: String): Report {
        val outcomes = writer.recover(projectId)
        val report = Report(
            rolledForward = outcomes.count { it.rolledForward },
            rolledBack = outcomes.count { !it.rolledForward },
        )
        if (!report.isClean) {
            Log.w(TAG, "recovery: ${report.describe()}")
            outcomes.forEach {
                Log.w(TAG, "  txn=${it.txnId} op=${it.operation} rolledForward=${it.rolledForward}")
            }
        } else {
            Log.w(TAG, "recovery: clean start, no pending writes")
        }
        return report
    }

    private companion object {
        const val TAG = "Recovery"
    }
}
