package app.omnibridge.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlin.math.roundToInt

internal enum class Charge(val label: Int) {
    charging(R.string.charging),
    full(R.string.full),
    discharging(R.string.discharging),
    idle(R.string.idle),
    unknown(R.string.unknown_charge),
}

internal data class Battery(val percent: Int? = null, val charge: Charge = Charge.unknown)

internal fun Intent.battery(): Battery {
    if (!getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)) return Battery()
    val level = getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    val percent = if (scale > 0 && level in 0..scale) (100.0 * level / scale).roundToInt() else null
    val charge = when (getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
        BatteryManager.BATTERY_STATUS_CHARGING -> Charge.charging
        BatteryManager.BATTERY_STATUS_FULL -> Charge.full
        BatteryManager.BATTERY_STATUS_DISCHARGING -> Charge.discharging
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> Charge.idle
        else -> Charge.unknown
    }
    return Battery(percent, charge)
}

@Composable
internal fun batteryLabel(battery: Battery): String {
    val state = stringResource(battery.charge.label)
    return if (battery.percent == null) stringResource(R.string.battery_unavailable)
    else stringResource(R.string.battery_status, battery.percent, state)
}

@Composable
internal fun rememberBattery(): Battery {
    val context = LocalContext.current
    var reading by remember { mutableStateOf(Battery()) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_BATTERY_CHANGED) reading = intent.battery()
            }
        }
        // This protected system broadcast also supplies the most recent reading on registration.
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.let { reading = it.battery() }
        onDispose { context.unregisterReceiver(receiver) }
    }
    return reading
}
