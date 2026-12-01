package com.chan.location.service.mock

/** 进程内注入状态；仅描述本应用观测，不能代表其他应用已经采用模拟位置。 */
enum class MockRuntimeState {
    STOPPED,
    STARTING,
    WAITING_LOCATION,
    INJECTING,
    VERIFYING,
    RECOVERING,
    ERROR,
}
