package com.mytvhome.adb

import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent

/**
 * Tiny helper started by TV Home *inside the TV's debugging shell* (`app_process`, running as the shell user,
 * which may inject key presses). Reads one key code per line from stdin and presses it. Only remote-control
 * keys are accepted. Not used inside the app itself.
 */
object KeyInjector {
    private val ALLOWED = setOf(
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
    )

    @JvmStatic
    fun main(args: Array<String>) {
        val im = Class.forName("android.hardware.input.InputManager").getMethod("getInstance").invoke(null)
        val inject = im.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        println("ready")
        val reader = System.`in`.bufferedReader()
        while (true) {
            val line = reader.readLine() ?: break
            val code = line.trim().toIntOrNull() ?: continue
            if (code !in ALLOWED) continue
            val t = SystemClock.uptimeMillis()
            for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                val ev = KeyEvent(t, SystemClock.uptimeMillis(), action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                    0, InputDevice.SOURCE_KEYBOARD)
                inject.invoke(im, ev, 0)
            }
        }
    }
}
