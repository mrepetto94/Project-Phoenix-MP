@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.devil.phoenixproject.presentation.screen

import platform.Foundation.NSNotificationCenter
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

// Always enqueue on the same serial queue. Close before handoff, even if the
// previous update has not reached the Swift host yet. No user notifications.
internal actual fun updateP1LiveActivity(exercise: String, target: String, restEndsAtMs: Long) {
    dispatch_async(dispatch_get_main_queue()) {
        NSNotificationCenter.defaultCenter.postNotificationName(
            "P1LiveActivity.update",
            null,
            mapOf(
                "exercise" to exercise,
                "target" to target,
                "restEndsAtMs" to restEndsAtMs.toString(),
            ),
        )
    }
}

internal actual fun endP1LiveActivity() {
    dispatch_async(dispatch_get_main_queue()) {
        NSNotificationCenter.defaultCenter.postNotificationName("P1LiveActivity.end", null)
    }
}
