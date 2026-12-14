@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.devil.phoenixproject

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitViewController
import com.devil.phoenixproject.presentation.screen.P1PhonePage
import platform.UIKit.UIViewController

interface P1PhoneRenderer : com.devil.phoenixproject.presentation.screen.P1PhoneIO {
    fun makePhone(): UIViewController
    fun updatePhone(controller: UIViewController, page: P1PhonePage?)
}

object P1PhoneHost { var renderer: P1PhoneRenderer? = null }

@Composable
internal fun PhoneController(renderer: P1PhoneRenderer, page: P1PhonePage, modifier: Modifier) {
    UIKitViewController(
        factory = { renderer.makePhone() },
        modifier = modifier,
        update = { renderer.updatePhone(it, page) },
        onRelease = { renderer.updatePhone(it, null) },
        properties = UIKitInteropProperties(
            interactionMode = UIKitInteropInteractionMode.NonCooperative,
            isNativeAccessibilityEnabled = true,
        ),
    )
}
