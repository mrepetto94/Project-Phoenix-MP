package com.devil.phoenixproject.presentation.screen

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import org.jetbrains.compose.resources.painterResource
import projectphoenix.shared.generated.resources.Res
import projectphoenix.shared.generated.resources.p1_device

/** The adjacent action already names the device. Only drawn on the empty training screen. */
@Composable
internal fun P1DeviceIllustration(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(Res.drawable.p1_device),
        contentDescription = null,
        modifier = modifier,
        contentScale = ContentScale.Fit,
    )
}
