package com.chan.location.service.mock

import java.util.concurrent.atomic.AtomicReference

/** 把命令代次与是否允许启动作为同一快照发布，停止不必等待持久化才能生效。 */
internal class MockCommandVersion {
    private data class Snapshot(
        val version: Long,
        val allowStart: Boolean,
    )

    private val snapshot = AtomicReference(Snapshot(version = 0L, allowStart = true))

    val currentVersion: Long get() = snapshot.get().version

    fun start(): Long =
        snapshot
            .updateAndGet { previous ->
                Snapshot(version = previous.version + 1L, allowStart = true)
            }.version

    fun stop(): Long =
        snapshot
            .updateAndGet { previous ->
                Snapshot(version = previous.version + 1L, allowStart = false)
            }.version

    fun matches(version: Long): Boolean = snapshot.get().version == version

    fun canStart(version: Long): Boolean {
        val current = snapshot.get()
        return current.version == version && current.allowStart
    }
}
