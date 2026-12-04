package org.shramko.goggleslink.probe

import java.util.function.Supplier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal class ConnectionTask : AutoCloseable {
    private val scope = CoroutineScope(Dispatchers.IO)

    fun check(probe: Runnable) {
        scope.launch { runInterruptible { probe.run() } }
    }

    fun start(connect: Supplier<out AutoCloseable?>) {
        scope.launch {
            var client: AutoCloseable? = null
            try {
                runInterruptible { client = connect.get() }
                if (client != null) awaitCancellation()
            } finally {
                client?.close()
            }
        }
    }

    override fun close() {
        scope.cancel()
    }
}
