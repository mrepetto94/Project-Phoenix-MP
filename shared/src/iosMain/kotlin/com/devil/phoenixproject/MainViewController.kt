package com.devil.phoenixproject

import androidx.compose.runtime.CompositionLocalProvider
import com.devil.phoenixproject.presentation.screen.LocalP1Phone
import com.devil.phoenixproject.presentation.components.LocalGlassControls
import androidx.compose.ui.window.ComposeUIViewController
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.crossfade
import coil3.util.DebugLogger
import com.devil.phoenixproject.util.installIosDiagnostics
import kotlin.native.Platform as NativePlatform

/**
 * Creates the main UIViewController for iOS that hosts the Compose Multiplatform UI.
 * This is called from Swift via: MainViewControllerKt.MainViewController()
 */
fun MainViewController() = run {
    // Crash hook + release log level; idempotent, also called first in doInitKoin().
    installIosDiagnostics()
    ComposeUIViewController {
        ensureImageLoader()
        val glass = AppleGlass.renderer
        if (glass != null) {
            CompositionLocalProvider(
                LocalGlassControls provides { controls, modifier -> AppleControlBar(glass, controls, modifier) },
            ) {
                val native = P1PhoneHost.renderer
                if (native != null) CompositionLocalProvider(
                    com.devil.phoenixproject.presentation.screen.LocalP1IO provides native,
                    LocalP1Phone provides { page, modifier -> PhoneController(native, page, modifier) },
                ) { IosAppHost() } else IosAppHost()
            }
        } else {
            IosAppHost()
        }
    }
}

/**
 * Mirrors the Android Application image loader setup so Coil uses Ktor and crossfade on iOS too.
 * setSafe prevents re-initialization if the controller is recreated.
 */
private fun ensureImageLoader() {
    SingletonImageLoader.setSafe { context ->
        ImageLoader.Builder(context)
            .components {
                add(KtorNetworkFetcherFactory())
            }
            .crossfade(true)
            // DebugLogger only in debug builds — iOS has no BuildConfig, use kotlin.native.Platform
            .apply {
                @OptIn(kotlin.experimental.ExperimentalNativeApi::class)
                if (NativePlatform.isDebugBinary) logger(DebugLogger())
            }
            .build()
    }
}
