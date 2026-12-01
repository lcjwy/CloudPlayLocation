package com.chan.location.service.mock

import android.os.Handler
import android.os.HandlerThread
import android.os.Process

/** 跨 Service 实例共享队列，避免旧会话的 Binder/清理与新注册并发。 */
internal object MockInjectionWorker {
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var owner: Any? = null

    @Synchronized
    fun isAlive(): Boolean = thread?.isAlive == true

    @Synchronized
    private fun currentHandler(): Handler {
        if (thread?.isAlive != true) {
            // 旧队列已不可执行，旧所有权不能阻止新线程清理残留 provider。
            owner = null
            val created = HandlerThread("MockLocation", Process.THREAD_PRIORITY_FOREGROUND)
            created.start()
            thread = created
            handler = Handler(created.looper)
        }
        return checkNotNull(handler)
    }

    fun post(action: (Handler) -> Unit) {
        val current = currentHandler()
        val accepted = current.post { action(current) }
        // 线程可能在存活检查之后退出；只在线程确实死亡时重建，不能并发绕过卡住的 Binder。
        if (!accepted && !isAlive()) {
            val replacement = currentHandler()
            replacement.post { action(replacement) }
        }
    }

    // 下列所有权方法只允许注入线程调用。
    fun claim(session: Any) {
        owner = session
    }

    fun owns(session: Any): Boolean = owner === session

    fun hasOwner(): Boolean = owner != null

    fun release(session: Any) {
        if (owner === session) owner = null
    }
}
