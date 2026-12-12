package com.running.tracker.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.google.android.gms.common.api.ResolvableApiException
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationSettingsRequest
import com.google.android.gms.location.Priority
import com.running.tracker.log.AppLog

fun hasPreciseLocation(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

fun isLocationEnabled(context: Context): Boolean {
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    return runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)
}

fun openAppPermissionSettings(context: Context) {
    context.startActivity(
        Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

private fun openLocationSettings(context: Context) {
    Toast.makeText(context, "Turn on location, then come back to Running", Toast.LENGTH_LONG).show()
    context.startActivity(
        Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}

/**
 * Returns a function that makes sure the phone's location is on, then calls [onEnabled].
 * With Google Play services it shows Android's one-tap "Turn on location" dialog;
 * otherwise it opens the location settings screen.
 */
@Composable
fun rememberLocationEnabler(onEnabled: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val currentOnEnabled by rememberUpdatedState(onEnabled)
    val resolver = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            AppLog.i("Location", "User turned location on")
            currentOnEnabled()
        } else {
            AppLog.w("Location", "User left location off")
            Toast.makeText(context, "Location is off: GPS can't record", Toast.LENGTH_LONG).show()
        }
    }
    return remember(context, resolver) {
        {
            if (isLocationEnabled(context)) {
                currentOnEnabled()
            } else {
                AppLog.i("Location", "Location is off, asking to turn it on")
                val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L).build()
                val settingsRequest = LocationSettingsRequest.Builder()
                    .addLocationRequest(request)
                    .setAlwaysShow(true)
                    .build()
                try {
                    LocationServices.getSettingsClient(context)
                        .checkLocationSettings(settingsRequest)
                        .addOnSuccessListener {
                            if (isLocationEnabled(context)) currentOnEnabled() else openLocationSettings(context)
                        }
                        .addOnFailureListener { e ->
                            if (e is ResolvableApiException) {
                                resolver.launch(IntentSenderRequest.Builder(e.resolution).build())
                            } else {
                                AppLog.w("Location", "No in-app location dialog (${e.javaClass.simpleName}), opening settings")
                                openLocationSettings(context)
                            }
                        }
                } catch (e: Exception) {
                    AppLog.w("Location", "Google Play services unavailable, opening settings", e)
                    openLocationSettings(context)
                }
            }
        }
    }
}

/** What the GPS looks like before recording starts, so you can wait for a good signal. */
data class GpsPreview(val permission: Boolean, val enabled: Boolean, val accuracy: Float?, val fixAt: Long)

/** Listens to the GPS while [active] (Record screen idle), without recording anything. */
@SuppressLint("MissingPermission")
@Composable
fun rememberGpsPreview(active: Boolean, now: Long): GpsPreview {
    val context = LocalContext.current
    val permission = hasPreciseLocation(context)
    var enabled by remember { mutableStateOf(isLocationEnabled(context)) }
    var accuracy by remember { mutableStateOf<Float?>(null) }
    var fixAt by remember { mutableStateOf(0L) }

    // Re-check the switch regularly: the user may change it from quick settings.
    val enabledNow = isLocationEnabled(context)
    if (enabledNow != enabled) enabled = enabledNow

    DisposableEffect(active, permission, enabled) {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                accuracy = if (location.hasAccuracy()) location.accuracy else null
                fixAt = System.currentTimeMillis()
            }

            @Deprecated("Deprecated in Android API")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) { enabled = true }
            override fun onProviderDisabled(provider: String) { enabled = false }
        }
        var registered = false
        if (active && permission && enabled) {
            registered = runCatching {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper())
            }.isSuccess
        }
        onDispose { if (registered) lm.removeUpdates(listener) }
    }

    // A fix older than 10 s no longer counts as a signal.
    val fresh = fixAt > 0 && now - fixAt < 10_000
    return GpsPreview(permission, enabled, if (fresh) accuracy else null, fixAt)
}
