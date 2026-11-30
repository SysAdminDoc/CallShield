package com.sysadmindoc.callshield.service.senior

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Blinks the camera flash with CameraManager.setTorchMode, which needs no
 * CAMERA permission. Main thread only.
 *
 * It only ever borrows the torch: a flashlight the user already has on is
 * left alone, and when another app opens the camera (the torch goes
 * unavailable) or turns the torch on or off itself, the blinking stops
 * without touching it again. A light it turned on is always turned off.
 */
internal class TorchBlinker(
    private val scheduler: SeniorRingSession.Scheduler,
    private val torch: Torch,
    private val onMillis: Long = CALL_ON_MS,
    private val offMillis: Long = CALL_OFF_MS,
    /** How many blinks before it stops by itself, or null to blink until stopped. */
    private val times: Int? = null,
) : SeniorRingSession.Light {
    internal interface Torch {
        /**
         * Starts reporting the torch's state: true or false for on or off, null
         * when it can't be used (another app holds the camera). Android reports
         * the current state at once.
         */
        fun watch(onState: (Boolean?) -> Unit)

        fun unwatch()

        /** Returns false when Android refused. */
        fun set(on: Boolean): Boolean
    }

    private var running = false
    private var known = false
    private var litByUs = false
    private var blinks = 0

    override fun start() {
        if (running) return
        running = true
        known = false
        blinks = 0
        torch.watch(::onState)
    }

    override fun stop() = release(turnOff = true)

    private fun onState(on: Boolean?) {
        if (!running) return
        if (!known) {
            known = true
            // The user's own flashlight, or a camera in use: not ours to blink.
            if (on != false) release(turnOff = false) else lightUp()
            return
        }
        when {
            on == null -> release(turnOff = false)
            on != litByUs -> release(turnOff = false)
        }
    }

    // The state is written before the call: the callback's echo of our own change must match it.
    private fun lightUp() {
        if (!running) return
        litByUs = true
        if (!torch.set(true)) {
            litByUs = false
            release(turnOff = false)
            return
        }
        scheduler.postDelayed(onMillis) { darken() }
    }

    private fun darken() {
        if (!running) return
        litByUs = false
        torch.set(false)
        blinks++
        if (times != null && blinks >= times) {
            release(turnOff = false)
            return
        }
        scheduler.postDelayed(offMillis) { lightUp() }
    }

    private fun release(turnOff: Boolean) {
        if (!running) return
        running = false
        scheduler.cancelAll()
        if (litByUs && turnOff) torch.set(false)
        litByUs = false
        torch.unwatch()
    }

    companion object {
        // One flash a second: bright enough to catch the eye, far below the
        // 3 to 30 flashes a second that can trigger photosensitive seizures.
        const val CALL_ON_MS = 500L
        const val CALL_OFF_MS = 500L
        const val REMINDER_BLINKS = 3

        fun forCall(context: Context): TorchBlinker? =
            CameraTorch.create(context)?.let { TorchBlinker(MainScheduler(), it) }

        fun forReminder(context: Context): TorchBlinker? =
            CameraTorch.create(context)?.let { TorchBlinker(MainScheduler(), it, times = REMINDER_BLINKS) }
    }
}

/** The back camera's flash, or the first one with a flash. */
internal class CameraTorch private constructor(
    private val cameraManager: CameraManager,
    private val cameraId: String,
) : TorchBlinker.Torch {
    private val handler = Handler(Looper.getMainLooper())
    private var callback: CameraManager.TorchCallback? = null

    override fun watch(onState: (Boolean?) -> Unit) {
        unwatch()
        val next =
            object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(
                    id: String,
                    enabled: Boolean,
                ) {
                    if (id == cameraId) onState(enabled)
                }

                override fun onTorchModeUnavailable(id: String) {
                    if (id == cameraId) onState(null)
                }
            }
        callback = next
        try {
            cameraManager.registerTorchCallback(next, handler)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't watch the flash", e)
            callback = null
            handler.post { onState(null) }
        }
    }

    override fun unwatch() {
        val current = callback ?: return
        callback = null
        try {
            cameraManager.unregisterTorchCallback(current)
        } catch (_: RuntimeException) {
        }
    }

    override fun set(on: Boolean): Boolean =
        try {
            cameraManager.setTorchMode(cameraId, on)
            true
        } catch (e: CameraAccessException) {
            Log.w(TAG, "The flash is in use", e)
            false
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't set the flash", e)
            false
        }

    companion object {
        private const val TAG = "CameraTorch"

        fun create(context: Context): CameraTorch? =
            try {
                val manager = context.getSystemService(CameraManager::class.java) ?: return null
                val withFlash =
                    manager.cameraIdList.filter { id ->
                        manager.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                    }
                val back =
                    withFlash.firstOrNull { id ->
                        manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                            CameraCharacteristics.LENS_FACING_BACK
                    }
                (back ?: withFlash.firstOrNull())?.let { CameraTorch(manager, it) }
            } catch (e: CameraAccessException) {
                Log.w(TAG, "Couldn't list the cameras", e)
                null
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't list the cameras", e)
                null
            }
    }
}
