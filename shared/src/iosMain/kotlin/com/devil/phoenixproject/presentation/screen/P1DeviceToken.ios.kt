package com.devil.phoenixproject.presentation.screen

import com.devil.phoenixproject.data.auth.sha256
import com.devil.phoenixproject.domain.model.generateUUID
import com.russhwolf.settings.ExperimentalSettingsImplementation
import com.russhwolf.settings.KeychainSettings
import platform.Foundation.NSBundle
import platform.Foundation.NSLock
import platform.Foundation.NSUserDefaults

private val tokenLock = NSLock()

/** A different Keychain account per athlete. Never fall back to storage in plaintext. */
@OptIn(ExperimentalSettingsImplementation::class)
internal actual fun p1DeviceToken(profile: String): String? {
    if (profile.isBlank()) return null
    val bundle = NSBundle.mainBundle.bundleIdentifier ?: return null
    tokenLock.lock()
    return try {
        // Keychain may survive deletion. Scope it to this installation so a fresh
        // install with a default profile cannot inherit a previous owner's pairing.
        val defaults = NSUserDefaults.standardUserDefaults
        val marker = "p1.coach.installation"
        val install = defaults.stringForKey(marker) ?: generateUUID().also {
            defaults.setObject(it, forKey = marker)
        }
        if (install.isBlank() || defaults.stringForKey(marker) != install) return null
        val keychain = KeychainSettings(service = "$bundle.p1.coach.$install")
        keychain.getStringOrNull(profile)?.let { return it.takeIf { value -> value.isNotBlank() } }
        val token = ("${generateUUID()}-${generateUUID()}").lowercase()
        keychain.putString(profile, token)
        keychain.getStringOrNull(profile)?.takeIf { it == token }
    } catch (_: Exception) {
        // The device may be locked or the signing profile may not support this service.
        null
    } finally {
        tokenLock.unlock()
    }
}

internal actual fun p1PairCode(token: String): String = sha256(token.encodeToByteArray())
    .take(4).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

internal actual fun p1CoachOrigin(): String? =
    NSBundle.mainBundle.objectForInfoDictionaryKey("P1CoachOrigin") as? String
