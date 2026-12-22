package io.github.pintofi.beanbook.app.engine

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import io.github.pintofi.beanbook.core.engine.EngineClient
import io.github.pintofi.beanbook.core.engine.EngineStatus
import io.github.pintofi.beanbook.core.engine.ReportPath
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class EngineManagerTest {

    @Test
    fun `returning while the background stop is still running starts the engine again`() = runBlocking {
        val engine = FakeEngine(gateStop = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = manager(engine, scope)
            manager.start("/ledger")
            awaitServing(manager)

            manager.onStop(OWNER)
            withTimeout(2_000) { engine.stopStarted.await() }
            manager.onStart(OWNER)
            engine.allowStop.complete(Unit)

            withTimeout(2_000) { engine.restarted.await() }
            awaitServing(manager)
            assertEquals(2, engine.starts)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `returning after the engine already stopped starts it again`() = runBlocking {
        val engine = FakeEngine(gateStop = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = manager(engine, scope)
            manager.start("/ledger")
            awaitServing(manager)

            manager.onStop(OWNER)
            withTimeout(2_000) { manager.status.first { it is EngineStatus.Stopped } }
            manager.onStart(OWNER)

            withTimeout(2_000) { engine.restarted.await() }
            awaitServing(manager)
            assertEquals(2, engine.starts)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `returning before the grace period keeps the running engine`() = runBlocking {
        val engine = FakeEngine(gateStop = false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val manager = EngineManager(
                engine,
                scope,
                gracePeriodMillis = 5_000,
                logInfo = { _, _ -> },
                logWarn = { _, _ -> },
            )
            manager.start("/ledger")
            awaitServing(manager)

            manager.onStop(OWNER)
            manager.onStart(OWNER)
            kotlinx.coroutines.delay(100)

            assertEquals(1, engine.starts)
            assertEquals(EngineStatus.Serving::class, manager.status.value::class)
        } finally {
            scope.cancel()
        }
    }

    private fun manager(engine: EngineClient, scope: CoroutineScope) = EngineManager(
        engine,
        scope,
        gracePeriodMillis = 1,
        logInfo = { _, _ -> },
        logWarn = { _, _ -> },
    )

    private suspend fun awaitServing(manager: EngineManager) {
        withTimeout(2_000) {
            manager.status.first { it is EngineStatus.Serving }
        }
    }

    private class FakeEngine(gateStop: Boolean) : EngineClient {
        private val mutable = MutableStateFlow<EngineStatus>(EngineStatus.Stopped)
        override val status: StateFlow<EngineStatus> = mutable.asStateFlow()

        val stopStarted = CompletableDeferred<Unit>()
        val allowStop = CompletableDeferred<Unit>().also { if (!gateStop) it.complete(Unit) }
        val restarted = CompletableDeferred<Unit>()

        @Volatile
        var starts = 0

        override suspend fun start(projectPath: String): EngineStatus {
            starts += 1
            val serving = EngineStatus.Serving(
                origin = "http://127.0.0.1:${5000 + starts}",
                ledgerSlug = "ledger",
                startupMillis = starts.toLong(),
            )
            mutable.value = serving
            if (starts >= 2) restarted.complete(Unit)
            return serving
        }

        override suspend fun stop() {
            stopStarted.complete(Unit)
            allowStop.await()
            mutable.value = EngineStatus.Stopped
        }

        override fun urlFor(report: ReportPath): String = error("unused")

        override fun allowedOrigins(): Set<String> =
            setOfNotNull((mutable.value as? EngineStatus.Serving)?.origin)
    }

    private companion object {
        val OWNER = object : LifecycleOwner {
            override val lifecycle: Lifecycle
                get() = error("not used")
        }
    }
}