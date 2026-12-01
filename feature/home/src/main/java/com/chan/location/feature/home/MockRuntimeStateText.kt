package com.chan.location.feature.home

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.chan.location.service.mock.MockRuntimeState

@Composable
internal fun MockRuntimeStateText(state: MockRuntimeState) {
    Text(
        text = state.label(),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun MockRuntimeStateDescription(state: MockRuntimeState) {
    val description = state.description() ?: return
    Text(
        text = description,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
    )
}

private fun MockRuntimeState.label(): String =
    when (this) {
        MockRuntimeState.STOPPED -> "已停止"
        MockRuntimeState.STARTING -> "启动中"
        MockRuntimeState.WAITING_LOCATION -> "等待系统位置"
        MockRuntimeState.INJECTING -> "正在注入"
        MockRuntimeState.VERIFYING -> "等待定位回调"
        MockRuntimeState.RECOVERING -> "恢复注入中"
        MockRuntimeState.ERROR -> "注入异常"
    }

private fun MockRuntimeState.description(): String? =
    when (this) {
        MockRuntimeState.STOPPED -> null
        MockRuntimeState.STARTING -> "正在启动模拟位置服务"
        MockRuntimeState.WAITING_LOCATION -> "请开启系统“位置信息”，开启后继续注入"
        MockRuntimeState.INJECTING -> "系统已返回模拟位置，请在目标应用确认定位结果"
        MockRuntimeState.VERIFYING -> "正在发送模拟位置，等待系统返回新的定位结果"
        MockRuntimeState.RECOVERING -> "正在恢复模拟位置通道，请留意目标应用的定位结果"
        MockRuntimeState.ERROR -> "请检查系统位置与“模拟位置信息应用”选择后重新开启"
    }
