package io.github.qdimap0.pocketdeck.desk

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import io.github.qdimap0.pocketdeck.ui.PocketDeckTheme

/**
 * "Стол": the phone as a desk panel for the PC. Landscape, full screen, the screen stays on
 * while the phone is charging.
 */
class DeskActivity : ComponentActivity() {
    private val vm: DeskViewModel by viewModels()

    private val power = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = applyPower(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyDebugExtras(intent)
        applyUsbLaunch(intent)
        enableEdgeToEdge()
        hideSystemBars()
        applyKeepOn()
        lifecycleScope.launch { vm.settings.collect { applyKeepOn() } }
        setContent {
            PocketDeckTheme {
                DeskScreen(vm, onDimmed = ::setDimmed)
                var firstRun by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(!io.github.qdimap0.pocketdeck.L.firstRunDone) }
                if (firstRun) io.github.qdimap0.pocketdeck.ui.FirstRunDialog { changed -> firstRun = false; if (changed) recreate() }
            }
        }
    }

    /** Test hooks, debug builds only: `--ez demo`, `--es debug_type`, `--ei full_warn_min`. */
    private fun applyDebugExtras(intent: Intent?) {
        val debuggable = (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!debuggable || intent == null) return
        if (intent.hasExtra("demo")) vm.setDemo(intent.getBooleanExtra("demo", false))
        intent.getStringExtra("debug_type")?.let { t -> lifecycleScope.launch { kotlinx.coroutines.delay(3_000); vm.typeText(t) } }
        if (intent.hasExtra("full_warn_min")) PhoneBattery.FULL_WARN_MS = intent.getIntExtra("full_warn_min", 180) * 60_000L
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        applyDebugExtras(intent)
        applyUsbLaunch(intent)
    }

    /** Opened by the PC agent over adb when the phone is plugged in: show over the lock screen. */
    private fun applyUsbLaunch(i: Intent?) {
        if (i?.getBooleanExtra("usb", false) == true) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
    }

    override fun onStart() {
        super.onStart()
        val sticky = ContextCompat.registerReceiver(
            this, power, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        sticky?.let(::applyPower)
        vm.onStart()
    }

    override fun onStop() {
        unregisterReceiver(power)
        vm.onStop()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private var plugged = false

    private fun applyPower(intent: Intent) {
        plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        if (level >= 0) vm.onBattery(level * 100 / scale, plugged, intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10f)
        applyKeepOn()
    }

    /** Screen stays on always (default) or only while charging. */
    private fun applyKeepOn() {
        if (vm.settings.value.keepOn || plugged) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Night mode: low but visible backlight (the clock must stay readable, not look "off"). */
    private fun setDimmed(dimmed: Boolean) {
        window.attributes = window.attributes.apply {
            screenBrightness = if (dimmed) 0.15f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}
