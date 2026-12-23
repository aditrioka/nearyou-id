package id.nearyou.app.config

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.darwin.Darwin
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.Platform

actual fun httpClientEngine(): HttpClientEngine =
    Darwin.create {
        // Keep this: without it the system writes API responses to its URL cache on disk.
        configureSession { URLCache = null }
    }

@OptIn(ExperimentalNativeApi::class)
actual val isDebugBuild: Boolean
    get() = Platform.isDebugBinary
