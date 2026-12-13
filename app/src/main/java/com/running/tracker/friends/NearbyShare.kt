package com.running.tracker.friends

import android.Manifest
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.running.tracker.log.AppLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Direct phone-to-phone exchange with Google Nearby Connections (Bluetooth / Wi-Fi, no internet).
 *
 * One phone shows its QR code and advertises; the other scans it and looks for exactly that
 * phone. Once connected, either side can send its activities or ask for the other's.
 */
object NearbyShare {
    private const val SERVICE_ID = "com.running.tracker.share"
    private const val TAG = "Nearby"
    private const val REQUEST = "REQUEST"

    sealed interface Status {
        data object Idle : Status
        data object Advertising : Status
        data class Searching(val name: String) : Status
        data class Connected(val friendId: String, val name: String) : Status
        data class Failed(val message: String) : Status
    }

    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status.asStateFlow()

    /** True when the other phone asked for our activities (cleared by the UI). */
    val incomingRequest = MutableStateFlow(false)

    /** Last thing received, for the UI to show ("Received 12 activities from Alex"). */
    val received = MutableStateFlow<String?>(null)

    /** Transfer in progress (0..1), or null. */
    val progress = MutableStateFlow<Float?>(null)

    private var client: ConnectionsClient? = null
    private var endpointId: String? = null
    private var targetId: String? = null
    private var pendingName: String? = null
    private val incomingFiles = HashMap<Long, Payload>()

    /** Runtime permissions Nearby Connections needs on this Android version. */
    fun requiredPermissions(): Array<String> = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.NEARBY_WIFI_DEVICES)
    }.toTypedArray()

    private fun endpointName() = "${Profile.id}|${Profile.name.value}"

    private fun parseName(endpointName: String): Pair<String, String> {
        val id = endpointName.substringBefore('|')
        val name = endpointName.substringAfter('|', "").ifEmpty { "Friend" }
        return id to name
    }

    private fun client(context: Context): ConnectionsClient =
        client ?: Nearby.getConnectionsClient(context.applicationContext).also { client = it }

    /** Show-my-code side: wait for the phone that scans our QR code. */
    fun advertise(context: Context) {
        stop()
        val options = AdvertisingOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()
        client(context).startAdvertising(endpointName(), SERVICE_ID, lifecycle, options)
            .addOnSuccessListener {
                _status.value = Status.Advertising
                AppLog.i(TAG, "Waiting for a friend to scan this phone's code")
            }
            .addOnFailureListener { fail("Couldn't start: ${it.message}") }
    }

    /** Scanning side: look for the phone whose code we scanned. */
    fun connectTo(context: Context, friendId: String, name: String) {
        stop()
        targetId = friendId
        val options = DiscoveryOptions.Builder().setStrategy(Strategy.P2P_POINT_TO_POINT).build()
        client(context).startDiscovery(SERVICE_ID, discovery(context), options)
            .addOnSuccessListener {
                _status.value = Status.Searching(name)
                AppLog.i(TAG, "Looking for $name nearby")
            }
            .addOnFailureListener { fail("Couldn't search: ${it.message}") }
    }

    private fun discovery(context: Context) = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
            val (friendId, _) = parseName(info.endpointName)
            if (info.serviceId != SERVICE_ID || friendId != targetId) return
            client(context).stopDiscovery()
            client(context).requestConnection(endpointName(), id, lifecycle)
                .addOnFailureListener { fail("Couldn't connect: ${it.message}") }
        }

        override fun onEndpointLost(id: String) = Unit
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            // Advertiser: only the phone that just scanned our code can reach us, so accept.
            // Discoverer: we only asked the phone whose code we scanned.
            pendingName = info.endpointName
            client?.acceptConnection(id, payloads)
        }

        override fun onConnectionResult(id: String, result: ConnectionResolution) {
            if (!result.status.isSuccess) {
                fail("Connection refused or failed")
                return
            }
            endpointId = id
            client?.stopAdvertising()
            client?.stopDiscovery()
            pendingName?.let { onConnectedAs(it) }
        }

        override fun onDisconnected(id: String) {
            if (id == endpointId) {
                endpointId = null
                _status.value = Status.Idle
                AppLog.i(TAG, "Disconnected")
            }
        }
    }

    /** Remembers the other phone's identity once connected (its name comes with the connection). */
    private fun onConnectedAs(endpointName: String) {
        val (friendId, name) = parseName(endpointName)
        runCatching { Friends.add(friendId, name) }
        _status.value = Status.Connected(friendId, name)
        AppLog.i(TAG, "Connected to $name")
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, payload: Payload) {
            when (payload.type) {
                Payload.Type.BYTES -> {
                    val text = payload.asBytes()?.toString(Charsets.UTF_8) ?: return
                    if (text == REQUEST) incomingRequest.value = true
                }
                Payload.Type.FILE -> incomingFiles[payload.id] = payload
                else -> Unit
            }
        }

        override fun onPayloadTransferUpdate(id: String, update: PayloadTransferUpdate) {
            val total = update.totalBytes
            when (update.status) {
                PayloadTransferUpdate.Status.IN_PROGRESS ->
                    if (total > 0) progress.value = update.bytesTransferred.toFloat() / total
                PayloadTransferUpdate.Status.SUCCESS -> {
                    progress.value = null
                    val payload = incomingFiles.remove(update.payloadId) ?: return
                    readReceived(payload)
                }
                PayloadTransferUpdate.Status.FAILURE, PayloadTransferUpdate.Status.CANCELED -> {
                    progress.value = null
                    incomingFiles.remove(update.payloadId)
                    AppLog.w(TAG, "Transfer failed")
                    received.value = "Transfer failed. Try again."
                }
            }
        }
    }

    private fun readReceived(payload: Payload) {
        try {
            val pfd = payload.asFile()?.asParcelFileDescriptor() ?: return
            val bytes = ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
            val r = Friends.importPackage(bytes)
            received.value = "Received ${r.total} activities from ${r.friend.name} (${r.newActivities} new)"
        } catch (e: Exception) {
            AppLog.e(TAG, "Couldn't read what was received", e)
            received.value = "Couldn't read what was received"
        }
    }

    fun sendRequest() {
        val id = endpointId ?: return
        client?.sendPayload(id, Payload.fromBytes(REQUEST.toByteArray()))
        AppLog.i(TAG, "Asked for the other phone's activities")
    }

    fun sendFile(file: File) {
        val id = endpointId ?: return
        runCatching { client?.sendPayload(id, Payload.fromFile(file)) }
            .onFailure { AppLog.e(TAG, "Couldn't send", it) }
    }

    fun stop() {
        client?.apply {
            stopAdvertising()
            stopDiscovery()
            stopAllEndpoints()
        }
        endpointId = null
        targetId = null
        incomingFiles.clear()
        progress.value = null
        _status.value = Status.Idle
    }

    private fun fail(message: String) {
        AppLog.w(TAG, message)
        _status.value = Status.Failed(message)
    }
}
