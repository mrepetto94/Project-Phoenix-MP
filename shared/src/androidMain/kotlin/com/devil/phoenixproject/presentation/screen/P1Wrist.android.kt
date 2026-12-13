package com.devil.phoenixproject.presentation.screen

internal actual fun observeP1Wrist(
    onCommand: (WristMessage) -> Boolean, onStatus: (WristMessage) -> Unit, onRefresh: () -> Unit,
): () -> Unit = {}
internal actual fun publishP1Wrist(message: WristMessage) = Unit
