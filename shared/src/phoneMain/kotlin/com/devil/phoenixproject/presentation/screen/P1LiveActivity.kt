package com.devil.phoenixproject.presentation.screen

/**
 * Mirror an opted-in athlete's target, never a motor command or a confirmed result.
 * Send a Unix timestamp in milliseconds for rest, or zero for a target without a timer.
 * End before switching lifters or leaving the workout.
 */
internal expect fun updateP1LiveActivity(exercise: String, target: String, restEndsAtMs: Long)
internal expect fun endP1LiveActivity()
