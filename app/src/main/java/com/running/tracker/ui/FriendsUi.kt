@file:OptIn(ExperimentalMaterial3Api::class)

package com.running.tracker.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.running.tracker.data.ActivityStore
import com.running.tracker.data.ImportResult
import com.running.tracker.data.Importer
import com.running.tracker.friends.DeepLinks
import com.running.tracker.friends.Friend
import com.running.tracker.friends.Friends
import com.running.tracker.friends.NearbyShare
import com.running.tracker.friends.Profile
import com.running.tracker.log.AppLog
import com.running.tracker.model.ActivitySummary
import com.running.tracker.model.ActivityType
import com.running.tracker.stats.Fitness
import com.running.tracker.stats.Stats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt

// ============================================================== helpers

/** QR code image for [text]. */
fun qrImage(text: String, size: Int = 512): ImageBitmap {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val pixels = IntArray(size * size) { i -> if (matrix[i % size, i / size]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** Opens Google's QR scanner (no camera permission needed). */
fun scanQr(context: Context, onResult: (String) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()
    GmsBarcodeScanning.getClient(context, options).startScan()
        .addOnSuccessListener { code -> code.rawValue?.let(onResult) }
        .addOnFailureListener { e ->
            AppLog.w("Friends", "QR scanner unavailable: ${e.message}")
            Toast.makeText(context, "QR scanner unavailable. Ask your friend to send you their link instead.", Toast.LENGTH_LONG).show()
        }
}

private fun shareText(context: Context, text: String, title: String) {
    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), title))
}

/** Builds a share package from [activities] and opens the share sheet (Signal, WhatsApp, email…). */
private suspend fun sendViaMessaging(context: Context, activities: List<ActivitySummary>) {
    try {
        val file = withContext(Dispatchers.IO) { Friends.buildPackage(context, activities) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TEXT, "My Running activities: open this file with the Running app.")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Send activities"))
    } catch (e: Exception) {
        AppLog.e("Friends", "Couldn't prepare the activities to send", e)
        Toast.makeText(context, "Couldn't prepare the file (see Log)", Toast.LENGTH_LONG).show()
    }
}

private fun requestMessage(): String =
    "Hi! I'd like to compare our activities in Running. Open this link on your phone to send me yours: " +
        "${Profile.requestLink()}\n(Or in Running: Friends → ${Profile.name.value.ifEmpty { "me" }} → Send my activities.)"

private fun ActivitySummary.date(zone: ZoneId): LocalDate = Instant.ofEpochMilli(startTime).atZone(zone).toLocalDate()

private fun ago(ms: Long): String {
    if (ms <= 0) return "no data yet"
    val days = ChronoUnit.DAYS.between(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate(), LocalDate.now())
    return when (days) {
        0L -> "data from today"
        1L -> "data from yesterday"
        else -> "data from $days days ago"
    }
}

// ============================================================== activity picker

/** Lets you choose which activities to send: tick them one by one or use quick picks. */
@Composable
fun ActivityPickerDialog(all: List<ActivitySummary>, onDismiss: () -> Unit, onSend: (List<ActivitySummary>) -> Unit) {
    val zone = ZoneId.systemDefault()
    var chosen by remember { mutableStateOf(all.filter { it.startTime >= System.currentTimeMillis() - 7 * 86_400_000L }.map { it.id }.toSet()) }
    fun pick(predicate: (ActivitySummary) -> Boolean) { chosen = all.filter(predicate).map { it.id }.toSet() }
    val today = LocalDate.now(zone)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose activities to send") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(false, onClick = { pick { it.startTime >= System.currentTimeMillis() - 7 * 86_400_000L } }, label = { Text("7 days") })
                    FilterChip(false, onClick = { pick { it.startTime >= System.currentTimeMillis() - 30 * 86_400_000L } }, label = { Text("30 days") })
                    FilterChip(false, onClick = { pick { it.date(zone).year == today.year } }, label = { Text("This year") })
                    FilterChip(false, onClick = { pick { true } }, label = { Text("All") })
                    FilterChip(false, onClick = { chosen = emptySet() }, label = { Text("None") })
                }
                Text(
                    "Only stats are sent (date, type, distance, time, elevation, records, training load). Never your routes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(all, key = { it.id }) { a ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { chosen = if (a.id in chosen) chosen - a.id else chosen + a.id },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = a.id in chosen, onCheckedChange = { c -> chosen = if (c) chosen + a.id else chosen - a.id })
                            Column {
                                Text("${a.type.label} · ${Fmt.distance(a.distanceM)}", style = MaterialTheme.typography.bodyMedium)
                                Text(Fmt.date(a.startTime), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = chosen.isNotEmpty(), onClick = { onSend(all.filter { it.id in chosen }) }) {
                Text("Send ${chosen.size}")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ============================================================== Friends tab

private enum class Board(val label: String) { WEEK("This week"), MONTH("This month"), YEAR("This year") }
private enum class BoardMetric(val label: String) { DISTANCE("Distance"), TIME("Time"), ELEVATION("Elevation") }

@Composable
fun FriendsScreen(store: ActivityStore, onOpenFriend: (String) -> Unit, onOpenNearby: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val friends by Friends.friends.collectAsState()
    val myName by Profile.name.collectAsState()
    val changes by store.changes.collectAsState()
    var mine by remember { mutableStateOf<List<ActivitySummary>>(emptyList()) }
    LaunchedEffect(changes) { mine = withContext(Dispatchers.IO) { store.list() } }

    var showCode by remember { mutableStateOf(false) }
    var editName by remember { mutableStateOf(myName.isEmpty()) }
    var nameField by remember(myName) { mutableStateOf(myName) }
    var addCandidate by remember { mutableStateOf<Profile.Identity?>(null) }
    var requestFrom by remember { mutableStateOf<Profile.Identity?>(null) }
    var pickFor by remember { mutableStateOf<String?>(null) } // friend name we're sending to
    var pasteDialog by remember { mutableStateOf(false) }
    var importResult by remember { mutableStateOf<ImportResult?>(null) }

    // running://friend and running://request links opened from a message or the camera app.
    val link by DeepLinks.pending.collectAsState()
    LaunchedEffect(link) {
        val uri = link ?: return@LaunchedEffect
        DeepLinks.pending.value = null
        val identity = Profile.parse(uri.toString()) ?: return@LaunchedEffect
        if (identity.id == Profile.id) return@LaunchedEffect
        if (uri.host == "request") requestFrom = identity else addCandidate = identity
    }

    fun handleCode(text: String) {
        val identity = Profile.parse(text)
        when {
            identity == null -> Toast.makeText(context, "That's not a Running friend code", Toast.LENGTH_LONG).show()
            identity.id == Profile.id -> Toast.makeText(context, "That's your own code", Toast.LENGTH_LONG).show()
            else -> addCandidate = identity
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch { importResult = withContext(Dispatchers.IO) { Importer.run(context, store, uris) } }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Friends", style = MaterialTheme.typography.headlineMedium)

        // ---- Your name and code ----
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (editName || myName.isEmpty()) {
                    Text("Your name, as friends will see it", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(nameField, { nameField = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Button(enabled = nameField.isNotBlank(), onClick = { Profile.setName(nameField); editName = false }) { Text("Save") }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(myName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { editName = true }) { Text("Edit") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { showCode = !showCode }) { Text(if (showCode) "Hide my code" else "Show my code") }
                        OutlinedButton(onClick = { shareText(context, "Add me on Running: ${Profile.friendCode()}", "Share my code") }) {
                            Text("Send my link")
                        }
                    }
                    if (showCode) {
                        val code = remember(myName) { qrImage(Profile.friendCode()) }
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Image(code, "My friend code", Modifier.size(220.dp), filterQuality = FilterQuality.None)
                        }
                        Text("Your friend scans this with Running (Friends → Scan a code) or with their camera.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        // ---- Add / exchange ----
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { scanQr(context) { handleCode(it) } }) { Text("Scan a code") }
            OutlinedButton(onClick = { pasteDialog = true }) { Text("Paste a link") }
            OutlinedButton(enabled = myName.isNotEmpty(), onClick = onOpenNearby) { Text("Nearby") }
            OutlinedButton(onClick = { importLauncher.launch(arrayOf("*/*")) }) { Text("Open received file") }
        }

        if (friends.isEmpty()) {
            Text(
                "Add a friend by scanning their code. Then send each other activities, through any messaging app " +
                    "or directly when you're together (Nearby), and compare your progress.",
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            Leaderboard(mine, friends, myName)
            Text("Your friends", style = MaterialTheme.typography.titleMedium)
            friends.sortedBy { it.name.lowercase() }.forEach { f ->
                Card(Modifier.fillMaxWidth().clickable { onOpenFriend(f.id) }) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = MaterialTheme.typography.titleMedium)
                            Text("${f.activityCount} activities · ${ago(f.updatedAt)}", style = MaterialTheme.typography.bodySmall)
                        }
                        Text("Compare ›", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    }

    // ---- Dialogs ----
    addCandidate?.let { who ->
        AlertDialog(
            onDismissRequest = { addCandidate = null },
            title = { Text("Add ${who.name}?") },
            text = { Text("You'll be able to send each other activities and compare progress.") },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { Friends.add(who.id, who.name) }
                    addCandidate = null
                    Toast.makeText(context, "${who.name} added", Toast.LENGTH_SHORT).show()
                }) { Text("Add") }
            },
            dismissButton = { TextButton(onClick = { addCandidate = null }) { Text("Cancel") } },
        )
    }
    requestFrom?.let { who ->
        AlertDialog(
            onDismissRequest = { requestFrom = null },
            title = { Text("${who.name} asks for your activities") },
            text = { Text("Choose which activities to send to ${who.name}. Only stats are sent, never routes.") },
            confirmButton = {
                TextButton(onClick = {
                    runCatching { Friends.add(who.id, who.name) }
                    pickFor = who.name
                    requestFrom = null
                }) { Text("Choose") }
            },
            dismissButton = { TextButton(onClick = { requestFrom = null }) { Text("Not now") } },
        )
    }
    pickFor?.let {
        ActivityPickerDialog(mine, onDismiss = { pickFor = null }) { chosen ->
            pickFor = null
            scope.launch { sendViaMessaging(context, chosen) }
        }
    }
    if (pasteDialog) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pasteDialog = false },
            title = { Text("Paste your friend's link") },
            text = { OutlinedTextField(text, { text = it }, placeholder = { Text("running://friend?…") }) },
            confirmButton = { TextButton(onClick = { pasteDialog = false; handleCode(text.substringAfter("running://", "").let { "running://$it" }.trim()) }) { Text("Add") } },
            dismissButton = { TextButton(onClick = { pasteDialog = false }) { Text("Cancel") } },
        )
    }
    importResult?.let { ImportResultDialog(it, onDismiss = { importResult = null }) }
}

@Composable
private fun Leaderboard(mine: List<ActivitySummary>, friends: List<Friend>, myName: String) {
    var board by remember { mutableStateOf(Board.WEEK) }
    var metric by remember { mutableStateOf(BoardMetric.DISTANCE) }
    var type by remember { mutableStateOf<ActivityType?>(null) }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val from = when (board) {
        Board.WEEK -> today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        Board.MONTH -> today.withDayOfMonth(1)
        Board.YEAR -> today.withDayOfYear(1)
    }
    fun total(list: List<ActivitySummary>): Double = list
        .filter { !it.date(zone).isBefore(from) && (type == null || it.type == type) }
        .let { l ->
            when (metric) {
                BoardMetric.DISTANCE -> l.sumOf { it.distanceM }
                BoardMetric.TIME -> l.sumOf { it.movingTimeMs }.toDouble()
                BoardMetric.ELEVATION -> l.sumOf { it.elevationGainM }
            }
        }
    fun show(v: Double): String = when (metric) {
        BoardMetric.DISTANCE -> Fmt.distance(v).toString()
        BoardMetric.TIME -> Fmt.duration(v.toLong()).toString()
        BoardMetric.ELEVATION -> Fmt.elevation(v).toString()
    }
    data class Row3(val name: String, val value: Double, val isMe: Boolean, val note: String)
    val rows = remember(mine, friends, board, metric, type) {
        (listOf(Row3(myName.ifEmpty { "You" } + " (you)", total(mine), true, "")) +
            friends.map { f -> Row3(f.name, total(Friends.activities(f.id)), false, ago(f.updatedAt)) })
            .sortedByDescending { it.value }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Leaderboard", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Board.entries.forEach { b -> FilterChip(b == board, { board = b }, label = { Text(b.label) }) }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BoardMetric.entries.forEach { m -> FilterChip(m == metric, { metric = m }, label = { Text(m.label) }) }
                (listOf<ActivityType?>(null) + ActivityType.entries).forEach { t ->
                    FilterChip(t == type, { type = t }, label = { Text(t?.label ?: "All") })
                }
            }
            rows.forEachIndexed { i, r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}.", Modifier.size(28.dp, 20.dp), fontWeight = FontWeight.SemiBold)
                    Column(Modifier.weight(1f)) {
                        Text(r.name, fontWeight = if (r.isMe) FontWeight.Bold else FontWeight.Normal)
                        if (r.note.isNotEmpty()) Text(r.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(show(r.value), style = MaterialTheme.typography.titleSmall)
                }
            }
            Text(
                "Friends' totals only include what they have sent you.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ============================================================== one friend: side-by-side

@Composable
fun FriendScreen(store: ActivityStore, friendId: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val friends by Friends.friends.collectAsState()
    val friend = friends.firstOrNull { it.id == friendId }
    var mine by remember { mutableStateOf<List<ActivitySummary>?>(null) }
    var theirs by remember { mutableStateOf<List<ActivitySummary>>(emptyList()) }
    var picking by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }

    LaunchedEffect(friendId, friend?.updatedAt) {
        mine = withContext(Dispatchers.IO) { store.list() }
        theirs = withContext(Dispatchers.IO) { Friends.activities(friendId) }
    }

    if (friend == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val me = mine
    if (me == null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val zone = ZoneId.systemDefault()

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            Column {
                Text("You vs ${friend.name}", style = MaterialTheme.typography.headlineSmall)
                Text("${friend.activityCount} activities received · ${ago(friend.updatedAt)}", style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { picking = true }) { Text("Send my activities") }
            OutlinedButton(onClick = { shareText(context, requestMessage(), "Ask ${friend.name} for activities") }) { Text("Ask for theirs") }
            TextButton(onClick = { confirmRemove = true }) { Text("Remove") }
        }

        if (theirs.isEmpty()) {
            Text("${friend.name} hasn't sent you any activities yet. Tap \"Ask for theirs\".", style = MaterialTheme.typography.bodyMedium)
        }

        // ---- Weekly distance, side by side ----
        val weeks = remember(me, theirs) {
            val thisWeek = LocalDate.now(zone).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            (11 downTo 0).map { thisWeek.minusWeeks(it.toLong()) }
        }
        fun weekly(list: List<ActivitySummary>) = weeks.map { start ->
            Fmt.inBigUnit(list.filter { val d = it.date(zone); !d.isBefore(start) && d.isBefore(start.plusWeeks(1)) }.sumOf { it.distanceM })
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Weekly distance", style = MaterialTheme.typography.titleMedium)
                BarChart(
                    labels = weeks.map { it.format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())) },
                    values = weekly(me),
                    values2 = weekly(theirs),
                    legend = listOf("You", friend.name),
                    yLabel = { if (it >= 10 || it == 0.0) it.roundToInt().toString() else String.format(Locale.US, "%.1f", it) },
                    yUnit = Fmt.bigUnit,
                    labelEvery = 3,
                )
            }
        }

        // ---- Totals ----
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Totals", style = MaterialTheme.typography.titleMedium)
                CompareRow("", "You", friend.name, header = true)
                val today = LocalDate.now(zone)
                listOf(
                    "This week" to today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)),
                    "This month" to today.withDayOfMonth(1),
                    "This year" to today.withDayOfYear(1),
                    "All time" to LocalDate.MIN,
                ).forEach { (label, from) ->
                    fun sum(l: List<ActivitySummary>) = l.filter { !it.date(zone).isBefore(from) }.sumOf { it.distanceM }
                    CompareRow(label, Fmt.distance(sum(me)).toString(), Fmt.distance(sum(theirs)).toString())
                }
                fun count(l: List<ActivitySummary>) = l.count { it.startTime >= System.currentTimeMillis() - 30 * 86_400_000L }
                CompareRow("Activities (30 days)", count(me).toString(), count(theirs).toString())
            }
        }

        // ---- Fitness, side by side ----
        val fitness = remember(me, theirs) {
            val a = Fitness.daily(Fitness.loads(me)).associateBy { it.date }
            val b = Fitness.daily(Fitness.loads(theirs)).associateBy { it.date }
            val days = (89 downTo 0).map { LocalDate.now(zone).minusDays(it.toLong()) }
            Triple(days, days.map { a[it]?.fitness ?: 0.0 }, days.map { b[it]?.fitness ?: 0.0 })
        }
        if (theirs.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Fitness (last 90 days)", style = MaterialTheme.typography.titleMedium)
                    val (days, ya, yb) = fitness
                    LineChart(
                        xs = days.indices.map { it.toDouble() },
                        ys = ya, ys2 = yb,
                        legend = listOf("You", friend.name),
                        xLabel = { days[it.roundToInt().coerceIn(0, days.lastIndex)].format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())) },
                        yLabel = { it.roundToInt().toString() },
                        xUnit = "", yUnit = "fitness",
                        yMinOverride = 0.0, minYRange = 20.0, fill = false,
                    )
                    Text(
                        "Estimated from pace and terrain; their curve only counts the activities they sent.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // ---- Best efforts ----
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Best efforts", style = MaterialTheme.typography.titleMedium)
                CompareRow("", "You", friend.name, header = true)
                listOf(1_000, 5_000, 10_000, 21_097, 42_195).forEach { d ->
                    fun best(l: List<ActivitySummary>) = l.filter { it.type != ActivityType.RIDE }.mapNotNull { it.bestEfforts[d] }.minOrNull()
                    val a = best(me)
                    val b = best(theirs)
                    if (a != null || b != null) CompareRow(Stats.effortLabel(d), a?.let { Fmt.clock(it) } ?: "–", b?.let { Fmt.clock(it) } ?: "–")
                }
                val va = Fitness.vdotAt(me, System.currentTimeMillis())
                val vb = Fitness.vdotAt(theirs, System.currentTimeMillis())
                if (va != null || vb != null) {
                    CompareRow("VO2max estimate", va?.let { String.format(Locale.US, "%.1f", it) } ?: "–", vb?.let { String.format(Locale.US, "%.1f", it) } ?: "–")
                }
            }
        }
    }

    if (picking) {
        ActivityPickerDialog(me, onDismiss = { picking = false }) { chosen ->
            picking = false
            scope.launch { sendViaMessaging(context, chosen) }
        }
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove ${friend.name}?") },
            text = { Text("Their activities will be deleted from this phone.") },
            confirmButton = { TextButton(onClick = { confirmRemove = false; Friends.remove(friendId); onBack() }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun CompareRow(label: String, a: String, b: String, header: Boolean = false) {
    val weight = if (header) FontWeight.SemiBold else FontWeight.Normal
    Row {
        Text(label, Modifier.weight(1.2f))
        Text(a, Modifier.weight(1f), fontWeight = weight, maxLines = 1)
        Text(b, Modifier.weight(1f), fontWeight = weight, maxLines = 1, color = MaterialTheme.colorScheme.tertiary)
    }
}

// ============================================================== Nearby

@Composable
fun NearbyScreen(store: ActivityStore, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by NearbyShare.status.collectAsState()
    val incomingRequest by NearbyShare.incomingRequest.collectAsState()
    val received by NearbyShare.received.collectAsState()
    val progress by NearbyShare.progress.collectAsState()
    var mine by remember { mutableStateOf<List<ActivitySummary>>(emptyList()) }
    var picking by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    LaunchedEffect(Unit) { mine = withContext(Dispatchers.IO) { store.list() } }
    DisposableEffect(Unit) { onDispose { NearbyShare.stop() } }

    val permissions = NearbyShare.requiredPermissions()
    fun granted() = permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) pendingAction?.invoke()
        else Toast.makeText(context, "Nearby needs Bluetooth, Wi-Fi and location access", Toast.LENGTH_LONG).show()
        pendingAction = null
    }
    fun withPermissions(action: () -> Unit) {
        if (granted()) action() else { pendingAction = action; permissionLauncher.launch(permissions) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            Text("Nearby exchange", style = MaterialTheme.typography.headlineSmall)
        }
        Text(
            "With both phones together: one shows its code, the other scans it. The phones then connect " +
                "directly (Bluetooth / Wi-Fi, no internet needed).",
            style = MaterialTheme.typography.bodyMedium,
        )

        when (val s = status) {
            NearbyShare.Status.Idle, is NearbyShare.Status.Failed -> {
                if (s is NearbyShare.Status.Failed) Text(s.message, color = MaterialTheme.colorScheme.error)
                Button(onClick = { withPermissions { NearbyShare.advertise(context) } }, modifier = Modifier.fillMaxWidth()) {
                    Text("Show my code")
                }
                OutlinedButton(
                    onClick = {
                        withPermissions {
                            scanQr(context) { text ->
                                val who = Profile.parse(text)
                                if (who == null || who.id == Profile.id) {
                                    Toast.makeText(context, "That's not a friend's Running code", Toast.LENGTH_LONG).show()
                                } else {
                                    NearbyShare.connectTo(context, who.id, who.name)
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Scan their code") }
            }
            NearbyShare.Status.Advertising -> {
                val code = remember { qrImage(Profile.friendCode()) }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(code, "My code", Modifier.size(240.dp), filterQuality = FilterQuality.None)
                }
                Text("Waiting for your friend to scan this code (Friends → Nearby → Scan their code)…")
                TextButton(onClick = { NearbyShare.stop() }) { Text("Cancel") }
            }
            is NearbyShare.Status.Searching -> {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Text("Looking for ${s.name}'s phone…")
                }
                TextButton(onClick = { NearbyShare.stop() }) { Text("Cancel") }
            }
            is NearbyShare.Status.Connected -> {
                Card(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Connected to ${s.name}", style = MaterialTheme.typography.titleMedium)
                        Button(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) { Text("Send my activities") }
                        OutlinedButton(onClick = {
                            NearbyShare.sendRequest()
                            Toast.makeText(context, "Asked ${s.name} for their activities", Toast.LENGTH_SHORT).show()
                        }, modifier = Modifier.fillMaxWidth()) { Text("Ask for theirs") }
                        progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
                        TextButton(onClick = { NearbyShare.stop() }) { Text("Disconnect") }
                    }
                }
            }
        }
        received?.let { Text(it, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary) }
    }

    val connectedName = (status as? NearbyShare.Status.Connected)?.name
    if (incomingRequest && connectedName != null) {
        AlertDialog(
            onDismissRequest = { NearbyShare.incomingRequest.value = false },
            title = { Text("$connectedName asks for your activities") },
            text = { Text("Choose which activities to send. Only stats are sent, never routes.") },
            confirmButton = { TextButton(onClick = { NearbyShare.incomingRequest.value = false; picking = true }) { Text("Choose") } },
            dismissButton = { TextButton(onClick = { NearbyShare.incomingRequest.value = false }) { Text("Not now") } },
        )
    }
    if (picking) {
        ActivityPickerDialog(mine, onDismiss = { picking = false }) { chosen ->
            picking = false
            scope.launch {
                val file = withContext(Dispatchers.IO) { Friends.buildPackage(context, chosen) }
                NearbyShare.sendFile(file)
                Toast.makeText(context, "Sending ${chosen.size} activities…", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
