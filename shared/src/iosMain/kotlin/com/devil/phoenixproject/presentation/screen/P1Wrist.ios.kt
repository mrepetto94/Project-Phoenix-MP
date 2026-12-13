@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.devil.phoenixproject.presentation.screen

import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue

internal actual fun observeP1Wrist(
    onCommand: (WristMessage) -> Boolean, onStatus: (WristMessage) -> Unit, onRefresh: () -> Unit,
): () -> Unit {
    val center = NSNotificationCenter.defaultCenter
    val queue = NSOperationQueue.mainQueue()
    // The host and KMP run on the same main queue. Never defer positive
    // acknowledgements: a missing workout session must fail closed.
    val commands = center.addObserverForName("P1Watch.command", null, queue) { note ->
        val msg = note?.userInfo?.entries?.mapNotNull { (key, value) ->
            if (key is String && value is String) key to value else null
        }?.toMap().orEmpty()
        val id = msg["id"]
        if (id != null) {
            val accepted = runCatching { onCommand(msg) }.getOrDefault(false)
            center.postNotificationName("P1Watch.reply", null,
                mapOf("id" to id, "accepted" to if (accepted) "1" else "0"))
        }
    }
    val status = center.addObserverForName("P1Watch.status", null, queue) { note ->
        val info = note?.userInfo
        onStatus(listOf("paired", "installed", "reachable").associateWith { key ->
            (info?.get(key) as? String) ?: "0"
        })
    }
    // A live Watch message can wake iOS before the next scheduled UI update.
    // Read back the state only, never advance the BLE freshness clock here.
    val refresh = center.addObserverForName("P1Watch.refresh", null, queue) { onRefresh() }
    center.postNotificationName("P1Watch.query", null)
    return {
        center.removeObserver(commands)
        center.removeObserver(status)
        center.removeObserver(refresh)
    }
}

internal actual fun publishP1Wrist(message: WristMessage) {
    val data = mutableMapOf<Any?, Any>()
    for ((key, value) in message) data[key] = value
    NSNotificationCenter.defaultCenter.postNotificationName("P1Watch.snapshot", null, data)
}
