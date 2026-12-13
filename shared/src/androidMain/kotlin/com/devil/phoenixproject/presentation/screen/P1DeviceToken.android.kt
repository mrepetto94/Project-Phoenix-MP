package com.devil.phoenixproject.presentation.screen

import com.devil.phoenixproject.data.auth.sha256

// Device pairing is available in the locally provisioned iOS build only.
internal actual fun p1DeviceToken(profile: String): String? = null
internal actual fun p1PairCode(token: String): String = sha256(token.encodeToByteArray())
    .take(4).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
internal actual fun p1CoachOrigin(): String? = null
