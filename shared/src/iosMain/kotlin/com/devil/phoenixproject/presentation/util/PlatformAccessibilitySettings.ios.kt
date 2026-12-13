package com.devil.phoenixproject.presentation.util

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIAccessibilityBoldTextStatusDidChangeNotification
import platform.UIKit.UIAccessibilityDarkerSystemColorsEnabled
import platform.UIKit.UIAccessibilityDarkerSystemColorsStatusDidChangeNotification
import platform.UIKit.UIAccessibilityIsBoldTextEnabled
import platform.UIKit.UIAccessibilityIsReduceMotionEnabled
import platform.UIKit.UIAccessibilityReduceMotionStatusDidChangeNotification
import platform.UIKit.UIAccessibilityIsReduceTransparencyEnabled
import platform.UIKit.UIAccessibilityReduceTransparencyStatusDidChangeNotification

@Composable
actual fun rememberPlatformAccessibilitySettings(): PlatformAccessibilitySettings {
    var boldTextEnabled by remember {
        mutableStateOf(UIAccessibilityIsBoldTextEnabled())
    }
    var reduceMotion by remember {
        mutableStateOf(UIAccessibilityIsReduceMotionEnabled())
    }

    var reduceTransparency by remember { mutableStateOf(UIAccessibilityIsReduceTransparencyEnabled()) }
    var increaseContrast by remember { mutableStateOf(UIAccessibilityDarkerSystemColorsEnabled()) }

    DisposableEffect(Unit) {
        val boldObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = UIAccessibilityBoldTextStatusDidChangeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue(),
            usingBlock = {
                boldTextEnabled = UIAccessibilityIsBoldTextEnabled()
            },
        )
        val reduceMotionObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = UIAccessibilityReduceMotionStatusDidChangeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue(),
            usingBlock = {
                reduceMotion = UIAccessibilityIsReduceMotionEnabled()
            },
        )

        val transparencyObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = UIAccessibilityReduceTransparencyStatusDidChangeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue(),
            usingBlock = { reduceTransparency = UIAccessibilityIsReduceTransparencyEnabled() },
        )
        val contrastObserver = NSNotificationCenter.defaultCenter.addObserverForName(
            name = UIAccessibilityDarkerSystemColorsStatusDidChangeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue(),
            usingBlock = { increaseContrast = UIAccessibilityDarkerSystemColorsEnabled() },
        )
        onDispose {
            NSNotificationCenter.defaultCenter.removeObserver(contrastObserver)
            NSNotificationCenter.defaultCenter.removeObserver(transparencyObserver)
            NSNotificationCenter.defaultCenter.removeObserver(boldObserver)
            NSNotificationCenter.defaultCenter.removeObserver(reduceMotionObserver)
        }
    }

    return PlatformAccessibilitySettings(
        boldTextEnabled = boldTextEnabled,
        reduceMotion = reduceMotion,
        // Either preference calls for opaque controls with a defined edge.
        reduceTransparency = reduceTransparency || increaseContrast,
    )
}
