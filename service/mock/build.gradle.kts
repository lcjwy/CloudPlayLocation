plugins {
    id("location.android.library")
}

android {
    namespace = "com.chan.location.service.mock"
    compileSdk {
        version =
            release(36) {
                minorApiLevel = 1
            }
    }
    testOptions {
        // 单测运行在 JVM：android.* 框架方法（如 Log）返回默认值而非抛
        // "not mocked"，被测代码里的告警日志才能正常执行
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    testImplementation(libs.junit4)
    testImplementation(libs.mockito.core)
    implementation(project(":core:common"))
    implementation(project(":core:data"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
}
