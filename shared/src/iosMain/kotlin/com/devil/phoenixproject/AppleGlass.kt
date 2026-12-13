@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.devil.phoenixproject

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import com.devil.phoenixproject.presentation.components.GlassControls
import platform.UIKit.UIView

/** Implemented by the Swift host where the iOS 26 SDK is available. */
interface AppleGlassRenderer {
    fun makeBar(): UIView
    fun render(view: UIView, controls: GlassControls?)
}

object AppleGlass {
    var renderer: AppleGlassRenderer? = null
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun AppleControlBar(renderer: AppleGlassRenderer, controls: GlassControls, modifier: Modifier) {
    UIKitView(
        factory = { renderer.makeBar() },
        modifier = modifier,
        update = { renderer.render(it, controls) },
        onRelease = { renderer.render(it, null) },
        // Glass must sample the Metal canvas. The default underlay would cut a
        // rectangular hole in it. The bar lives in the current scene, not a window.
        properties = UIKitInteropProperties(
            interactionMode = UIKitInteropInteractionMode.NonCooperative,
            isNativeAccessibilityEnabled = true,
            placedAsOverlay = true,
        ),
    )
}
