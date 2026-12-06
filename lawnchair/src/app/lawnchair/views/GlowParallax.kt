/*
 * Copyright 2026 Glow Launcher contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package app.lawnchair.views

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Choreographer
import android.view.View
import app.lawnchair.preferences.PreferenceManager
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherState
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot

/**
 * Liquid Glass 3D parallax: the home screen's icons, dock and page dots float a few dp above
 * the wallpaper and drift against it as the phone tilts, so the screen reads as layers with
 * depth rather than a flat picture.
 *
 * Only changes of tilt count: the resting angle follows the hand within a second or two, so
 * however the phone is held the icons sit at their place and only a tilt moves them.
 *
 * The layers move at draw time (DragLayer.drawChild), not through their view translation:
 * that one belongs to the state and reorder animations. The few dp of offset don't matter
 * for touch; while anything else happens (another state, a drag, an open folder or menu)
 * the layers glide back to their place.
 */
class GlowParallax private constructor(private val launcher: Launcher) :
    SensorEventListener, Choreographer.FrameCallback {

    private val maxShiftPx = MAX_SHIFT_DP * launcher.resources.displayMetrics.density

    private var sensorManager: SensorManager? = null
    private var listening = false

    // Tilt in radians: around the long axis (left/right) and the short axis (towards you)
    private var baseRoll = Float.NaN
    private var basePitch = Float.NaN
    private var lastSensorNanos = 0L

    private var targetX = 0f
    private var targetY = 0f

    /** Current offset of the layers, in px. */
    var offsetX = 0f
        private set
    var offsetY = 0f
        private set

    private var frameScheduled = false
    private var lastFrameNanos = 0L

    /** Whether [child] of the DragLayer is one of the layers that float. */
    fun isLayer(child: View): Boolean {
        val workspace = launcher.workspace ?: return false
        return child === workspace ||
            child === launcher.hotseat ||
            child === workspace.pageIndicator
    }

    /** True while the layers are at rest at their place (nothing to draw differently). */
    fun isIdle(): Boolean = abs(offsetX) < 0.05f && abs(offsetY) < 0.05f

    private fun start() {
        if (listening) return
        if (!GlowGlass.animationsEnabled()) return
        if (!PreferenceManager.getInstance(launcher).glowTiltParallax.get()) return
        val manager = launcher.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
        val sensor = manager.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            ?: return
        sensorManager = manager
        baseRoll = Float.NaN
        basePitch = Float.NaN
        listening = manager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
    }

    private fun stop() {
        if (listening) {
            sensorManager?.unregisterListener(this)
            listening = false
        }
        targetX = 0f
        targetY = 0f
        scheduleFrame()
    }

    override fun onSensorChanged(event: SensorEvent) {
        val gx = event.values[0]
        val gy = event.values[1]
        val gz = event.values[2]
        val roll = atan2(gx, hypot(gy, gz))
        val pitch = atan2(gz, gy)

        val now = event.timestamp
        val dt = if (lastSensorNanos == 0L) 0f else ((now - lastSensorNanos) / 1e9f).coerceIn(0f, 0.5f)
        lastSensorNanos = now
        if (baseRoll.isNaN() || basePitch.isNaN()) {
            baseRoll = roll
            basePitch = pitch
        } else {
            // The resting angle follows the hand slowly
            val follow = 1f - exp(-dt / REST_FOLLOW_S)
            baseRoll += wrap(roll - baseRoll) * follow
            basePitch += wrap(pitch - basePitch) * follow
        }

        if (!isActive()) {
            targetX = 0f
            targetY = 0f
        } else {
            val dRoll = (wrap(roll - baseRoll) / MAX_TILT_RAD).coerceIn(-1f, 1f)
            val dPitch = (wrap(pitch - basePitch) / MAX_TILT_RAD).coerceIn(-1f, 1f)
            // A near layer drifts towards the edge that tilts away from the eye
            targetX = -dRoll * maxShiftPx
            targetY = dPitch * maxShiftPx
        }
        scheduleFrame()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun isActive(): Boolean =
        launcher.isInState(LauncherState.NORMAL) &&
            !launcher.dragController.isDragging &&
            AbstractFloatingView.getTopOpenView(launcher) == null

    private fun scheduleFrame() {
        if (frameScheduled) return
        frameScheduled = true
        lastFrameNanos = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        frameScheduled = false
        val dt = if (lastFrameNanos == 0L) 1f / 60f else ((frameTimeNanos - lastFrameNanos) / 1e9f).coerceIn(0f, 0.1f)
        lastFrameNanos = frameTimeNanos
        // Smooth, critically damped follow of the sensor (hides its steps and the hand's tremor)
        val k = 1f - exp(-dt / SMOOTHING_S)
        val newX = offsetX + (targetX - offsetX) * k
        val newY = offsetY + (targetY - offsetY) * k
        val moved = abs(newX - offsetX) > 0.02f || abs(newY - offsetY) > 0.02f
        offsetX = if (abs(newX - targetX) < 0.05f) targetX else newX
        offsetY = if (abs(newY - targetY) < 0.05f) targetY else newY
        if (moved || isIdle()) launcher.dragLayer?.invalidate()
        if (abs(offsetX - targetX) > 0.05f || abs(offsetY - targetY) > 0.05f) {
            frameScheduled = true
            lastFrameNanos = frameTimeNanos
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    companion object {
        /** How far the layers drift at most. Small: depth, not a sliding screen. */
        private const val MAX_SHIFT_DP = 7f

        /** Tilt (from the resting angle) that gives the full shift: ~17°. */
        private const val MAX_TILT_RAD = 0.3f

        /** How quickly the resting angle catches up with the hand. */
        private const val REST_FOLLOW_S = 1.6f

        /** Smoothing of the motion itself. */
        private const val SMOOTHING_S = 0.07f

        private val instances = WeakHashMap<Launcher, GlowParallax>()

        private fun of(launcher: Launcher): GlowParallax =
            instances.getOrPut(launcher) { GlowParallax(launcher) }

        /** The parallax of the launcher that owns this DragLayer context, if it runs. */
        @JvmStatic
        fun forLauncher(launcher: Launcher?): GlowParallax? = launcher?.let { instances[it] }

        @JvmStatic
        fun onResume(launcher: Launcher) = of(launcher).start()

        @JvmStatic
        fun onPause(launcher: Launcher) {
            instances[launcher]?.stop()
        }

        @JvmStatic
        fun onDestroy(launcher: Launcher) {
            instances.remove(launcher)?.let {
                it.stop()
                Choreographer.getInstance().removeFrameCallback(it)
            }
        }

        private fun wrap(angle: Float): Float {
            var a = angle
            val pi = Math.PI.toFloat()
            while (a > pi) a -= 2 * pi
            while (a < -pi) a += 2 * pi
            return a
        }
    }
}
