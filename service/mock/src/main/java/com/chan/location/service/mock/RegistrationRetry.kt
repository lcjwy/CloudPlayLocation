package com.chan.location.service.mock

import android.os.SystemClock

/**
 * 注册重试状态机（仅注入线程访问）：按固定节奏重试，首次失败提示一次，
 * 连续 maxFailures 次失败回调终止——瞬时失败（mock 选择竞态）在条件恢复后
 * 自动通过，持续失败才回滚，避免"开关开了又弹回"；系统位置关闭期间由调用方
 * reset() 清零不计（可逆状态，永不触发放弃）。
 */
internal class RegistrationRetry(
    private val maxFailures: Int,
    private val retryIntervalMs: Long,
    private val onFirstFailure: () -> Unit,
    private val onGiveUp: () -> Unit,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private var failures = 0
    private var lastAttemptAt = 0L
    private var errorShown = false

    /** 返回 true 表示注册成功 */
    fun attempt(register: () -> Boolean): Boolean {
        val now = clock()
        if (now - lastAttemptAt < retryIntervalMs) return false
        lastAttemptAt = now
        val success = register()
        if (success) {
            failures = 0
        } else {
            onRegisterFailed()
        }
        return success
    }

    /** 清零失败计数但不尝试注册：用于系统位置关闭等可逆等待期 */
    fun reset() {
        failures = 0
    }

    private fun onRegisterFailed() {
        failures++
        if (!errorShown) {
            errorShown = true
            onFirstFailure()
        }
        if (failures >= maxFailures) onGiveUp()
    }
}
