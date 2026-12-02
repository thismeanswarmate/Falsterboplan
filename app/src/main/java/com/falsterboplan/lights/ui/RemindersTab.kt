package com.falsterboplan.lights.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.falsterboplan.lights.auth.Auth
import com.falsterboplan.lights.data.SyncState
import com.falsterboplan.lights.reminders.Alert
import com.falsterboplan.lights.reminders.AlertMethod
import com.falsterboplan.lights.reminders.CalendarEmail
import com.falsterboplan.lights.reminders.Reminder
import com.falsterboplan.lights.reminders.ReminderScheduler
import com.falsterboplan.lights.reminders.Reminders
import com.falsterboplan.lights.reminders.Repeat
import com.falsterboplan.lights.reminders.RepeatUnit
import com.falsterboplan.lights.reminders.WEEKDAY_SHORT_SV
import com.falsterboplan.lights.reminders.alertText
import com.falsterboplan.lights.reminders.clockText
import com.falsterboplan.lights.reminders.dateText
import com.falsterboplan.lights.reminders.done
import com.falsterboplan.lights.reminders.finished
import com.falsterboplan.lights.reminders.methodText
import com.falsterboplan.lights.reminders.offsetText
import com.falsterboplan.lights.reminders.pending
import com.falsterboplan.lights.reminders.repeatText
import com.falsterboplan.lights.reminders.whenText
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** The Reminders tab: what is overdue, what is coming, and what has been done. */
@Composable
fun RemindersTab() {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    val me = remember { Auth.email(context) }
    val all by Reminders.items(context).collectAsStateWithLifecycle()
    val sync by Reminders.sync.collectAsStateWithLifecycle()

    // Re-read the clock now and then so "Idag", "Försenad" and the order stay right.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            now = System.currentTimeMillis()
        }
    }

    // Whether Android lets the app show notifications at all; checked again whenever the app
    // comes back to the front, for example from the phone's settings.
    var canNotify by remember { mutableStateOf(ReminderScheduler.canNotify(context)) }
    LifecycleResumeEffect(Unit) {
        canNotify = ReminderScheduler.canNotify(context)
        onPauseOrDispose {}
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        canNotify = ReminderScheduler.canNotify(context)
        // Android stops showing its question after two refusals; the settings page is then the only way.
        if (!granted && !canNotify) openNotificationSettings(context)
    }
    fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            openNotificationSettings(context)
        }
    }

    var editing by remember { mutableStateOf<Reminder?>(null) }
    var creating by remember { mutableStateOf(false) }
    if (creating || editing != null) {
        ReminderEditor(existing = editing, me = me, zone = zone, onClose = {
            creating = false
            editing = null
        })
    }

    val open = all.filter { !it.finished(zone) }.sortedBy { it.pending(zone) }
    val overdue = open.filter { (it.pending(zone) ?: Long.MAX_VALUE) < now }
    val coming = open - overdue.toSet()
    val finished = all.filter { it.finished(zone) }.sortedByDescending { it.doneThrough }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!canNotify) {
                item(key = "notify") {
                    Card(colors = CardDefaults.cardColors(containerColor = Brand.Mint), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Notiser är avstängda för appen", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Påminnelser med notis eller larm kan inte visas förrän appen får skicka notiser.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Button(onClick = ::allowNotifications, shape = RoundedCornerShape(20.dp)) { Text("Tillåt notiser") }
                        }
                    }
                }
            }
            (sync as? SyncState.Failed)?.let { failed ->
                item(key = "sync") {
                    Text(
                        "Delningen fungerar inte just nu, så påminnelser sparas bara på den här mobilen. (${failed.reason})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            if (all.isEmpty()) {
                item(key = "empty") {
                    Text(
                        "Inga påminnelser än. Lägg till den första med knappen här nedanför.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 16.dp, start = 4.dp),
                    )
                }
            }
            fun section(title: String, key: String, list: List<Reminder>, trailing: (@Composable () -> Unit)? = null) {
                if (list.isEmpty()) return
                item(key = key) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(top = 12.dp, start = 4.dp))
                        trailing?.invoke()
                    }
                }
                items(list, key = { "$key-${it.id}" }) { reminder ->
                    ReminderRow(
                        reminder, now, zone, me,
                        onToggle = { checked ->
                            Reminders.change(context) { items ->
                                items.map { if (it.id != reminder.id) it else if (checked) it.done(zone) else it.copy(doneThrough = 0) }
                            }
                        },
                        onEdit = { editing = reminder },
                    )
                }
            }
            section("Försenade", "late", overdue)
            section("Kommande", "next", coming)
            section("Klara", "done", finished) {
                TextButton(onClick = {
                    finished.forEach { CalendarEmail.remove(context, it.id) }
                    Reminders.change(context) { items -> items.filterNot { it.finished(zone) } }
                }) { Text("Rensa klara") }
            }
        }
        Button(
            onClick = { creating = true },
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp).fillMaxWidth().heightIn(min = 52.dp),
        ) { Text("Ny påminnelse", style = MaterialTheme.typography.titleMedium) }
    }
}

@Composable
private fun ReminderRow(reminder: Reminder, now: Long, zone: ZoneId, me: String?, onToggle: (Boolean) -> Unit, onEdit: () -> Unit) {
    val done = reminder.finished(zone)
    val time = reminder.pending(zone) ?: reminder.doneThrough.takeIf { it > 0 } ?: reminder.at
    val late = !done && time < now
    Card(onClick = onEdit, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(
                checked = done,
                onCheckedChange = onToggle,
                colors = CheckboxDefaults.colors(checkedColor = Brand.Pink, uncheckedColor = Brand.InkSoft),
                modifier = Modifier.semantics { contentDescription = "Klar: ${reminder.title}" },
            )
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                Text(
                    reminder.title,
                    style = MaterialTheme.typography.titleMedium,
                    textDecoration = if (done) TextDecoration.LineThrough else null,
                    color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    (if (late) "Försenad · " else "") + whenText(time, now, zone) +
                        if (reminder.repeat.unit != RepeatUnit.NONE) " · " + repeatText(reminder.repeat, reminder.at, zone) else "",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp),
                    color = if (late) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val who = when {
                    reminder.onlyFor == null -> null
                    reminder.isFor(me) -> "Bara du"
                    else -> "Bara ${reminder.onlyFor.substringBefore('@')}"
                }
                val how = reminder.alerts.map { methodText(it.method) }.distinct().joinToString(", ").ifEmpty { "Ingen avisering" }
                Text(
                    listOfNotNull(how, who, reminder.note.takeIf { it.isNotBlank() }).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
        }
    }
}

/** Opens the phone's notification settings for this app directly, so it doesn't have to be searched for. */
private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private val OFFSETS = listOf(0, 10, 30, 60, 1440, 10080)

/** A full-screen form for a new or existing reminder, laid out like Google Calendar's event editor. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ReminderEditor(existing: Reminder?, me: String?, zone: ZoneId, onClose: () -> Unit) {
    val context = LocalContext.current
    val startAt = existing?.at?.let { Instant.ofEpochMilli(it).atZone(zone) }

    var title by remember { mutableStateOf(existing?.title.orEmpty()) }
    var note by remember { mutableStateOf(existing?.note.orEmpty()) }
    // "In a while" for new reminders, a fixed date and time when changing one.
    var relative by remember { mutableStateOf(existing == null) }
    var amount by remember { mutableStateOf("30") }
    var unitMinutes by remember { mutableIntStateOf(1) }
    var date by remember { mutableStateOf(startAt?.toLocalDate() ?: LocalDate.now(zone).plusDays(1)) }
    var time by remember { mutableStateOf(startAt?.toLocalTime()?.withSecond(0)?.withNano(0) ?: LocalTime.of(8, 0)) }
    var repeat by remember { mutableStateOf(existing?.repeat ?: Repeat()) }
    var alerts by remember { mutableStateOf(existing?.alerts ?: listOf(Alert())) }
    // Further times on the same day, in minutes after midnight.
    var extraTimes by remember { mutableStateOf(existing?.repeat?.extraTimes.orEmpty()) }
    var addTime by remember { mutableStateOf(false) }
    var onlyMe by remember { mutableStateOf(existing?.onlyFor != null) }

    var pickDate by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }
    var pickRepeat by remember { mutableStateOf(false) }
    var addAlert by remember { mutableStateOf(false) }

    fun chosenTime(): Long = if (relative) {
        // On the whole minute, so it reads cleanly and matches a calendar event.
        (System.currentTimeMillis() + (amount.toLongOrNull() ?: 0) * unitMinutes * 60_000) / 60_000 * 60_000
    } else {
        date.atTime(time).atZone(zone).toInstant().toEpochMilli()
    }
    fun mainMinute(): Int = Instant.ofEpochMilli(chosenTime()).atZone(zone).let { it.hour * 60 + it.minute }
    fun fullRepeat() = repeat.copy(extraTimes = extraTimes.filter { it != mainMinute() }.distinct().sorted())
    val valid = title.isNotBlank() && (!relative || (amount.toIntOrNull() ?: 0) > 0)

    fun save() {
        val at = chosenTime()
        val base = existing ?: Reminder(id = System.currentTimeMillis(), title = "", at = at, createdBy = me.orEmpty())
        // A changed time makes it due again, even if the old time had been ticked off.
        val reminder = base.copy(
            title = title.trim(), note = note.trim(), at = at, repeat = fullRepeat(), alerts = alerts,
            onlyFor = if (onlyMe) me else null,
            doneThrough = if (existing != null && existing.at == at && existing.repeat == fullRepeat()) existing.doneThrough else 0,
        )
        ReminderScheduler.skipPast(context)
        Reminders.change(context) { items -> if (items.any { it.id == reminder.id }) items.map { if (it.id == reminder.id) reminder else it } else items + reminder }
        CalendarEmail.sync(context, reminder, zone)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
        onClose()
    }

    // Ask for what the chosen ways of reminding need, then save whatever the answer.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { save() }
    fun saveWithPermissions() {
        val needed = buildList {
            if (alerts.any { it.method == AlertMethod.EMAIL } && !CalendarEmail.allowed(context)) addAll(CalendarEmail.PERMISSIONS)
            if (alerts.any { it.method != AlertMethod.EMAIL } && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) save() else ask.launch(needed.toTypedArray())
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.systemBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onClose) { Text("Avbryt") }
                    Text(
                        if (existing == null) "Ny påminnelse" else "Ändra påminnelse",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    )
                    Button(onClick = ::saveWithPermissions, enabled = valid, shape = RoundedCornerShape(20.dp)) { Text("Spara") }
                }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it.take(80) },
                        label = { Text("Vad ska du bli påmind om?") },
                        singleLine = true,
                        shape = RoundedCornerShape(20.dp),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Heading("När")
                    Segments(listOf("Om en stund", "Datum och tid"), if (relative) 0 else 1) { relative = it == 0 }
                    if (relative) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(Triple("10 min", "10", 1), Triple("30 min", "30", 1), Triple("1 h", "1", 60), Triple("3 h", "3", 60), Triple("1 dag", "1", 1440))
                                .forEach { (label, n, unit) ->
                                    FilterChip(selected = amount == n && unitMinutes == unit, onClick = { amount = n; unitMinutes = unit }, label = { Text(label) })
                                }
                        }
                        OutlinedTextField(
                            value = amount,
                            onValueChange = { amount = it.filter(Char::isDigit).take(4) },
                            label = { Text("Eller ange själv: om så här många") },
                            singleLine = true,
                            shape = RoundedCornerShape(20.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("minuter" to 1, "timmar" to 60, "dagar" to 1440, "veckor" to 10080).forEach { (label, unit) ->
                                FilterChip(selected = unitMinutes == unit, onClick = { unitMinutes = unit }, label = { Text(label) })
                            }
                        }
                        if (valid || (amount.toIntOrNull() ?: 0) > 0) {
                            Quiet("Det blir ${whenText(chosenTime(), System.currentTimeMillis(), zone).replaceFirstChar { it.lowercase() }}.")
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { pickDate = true }, shape = RoundedCornerShape(20.dp), modifier = Modifier.weight(1f).heightIn(min = 52.dp)) {
                                Text(dateText(date), color = Brand.Ink)
                            }
                            OutlinedButton(onClick = { pickTime = true }, shape = RoundedCornerShape(20.dp), modifier = Modifier.heightIn(min = 52.dp)) {
                                Text("%02d:%02d".format(time.hour, time.minute), color = Brand.Ink)
                            }
                        }
                    }

                    Heading("Upprepning")
                    OutlinedButton(onClick = { pickRepeat = true }, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Text(repeatText(repeat.copy(extraTimes = emptyList()), chosenTime(), zone), color = Brand.Ink)
                    }

                    Heading("Tider på dagen")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
                        // The first time is the one chosen under "När"; change it there.
                        FilterChip(selected = true, onClick = {}, label = { Text(clockText(mainMinute())) })
                        extraTimes.filter { it != mainMinute() }.sorted().forEach { minute ->
                            InputChip(
                                selected = false,
                                onClick = { extraTimes = extraTimes - minute },
                                label = { Text(clockText(minute)) },
                                trailingIcon = { Icon(Icons.Filled.Close, contentDescription = "Ta bort ${clockText(minute)}", modifier = Modifier.size(18.dp)) },
                            )
                        }
                        if (extraTimes.size < 11) TextButton(onClick = { addTime = true }) { Text("Lägg till tid") }
                    }
                    if (extraTimes.isNotEmpty()) Quiet("Påminnelsen kommer vid varje tid, alla dagar den gäller.")

                    Heading("Aviseringar")
                    alerts.forEachIndexed { index, alert ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(alertText(alert), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(start = 4.dp))
                            IconButton(onClick = { alerts = alerts.filterIndexed { i, _ -> i != index } }) {
                                Icon(Icons.Filled.Close, contentDescription = "Ta bort ${alertText(alert)}")
                            }
                        }
                    }
                    if (alerts.isEmpty()) Quiet("Utan avisering syns påminnelsen bara i listan.")
                    if (alerts.size < 4) TextButton(onClick = { addAlert = true }) { Text("Lägg till avisering") }
                    if (alerts.any { it.method == AlertMethod.EMAIL }) {
                        Quiet("E-post skickas av Google Kalender till ditt Google-konto. Appen lägger därför in påminnelsen som en händelse i din kalender.")
                    }

                    Heading("För vem")
                    Segments(listOf("Alla i hushållet", "Bara mig"), if (onlyMe) 1 else 0) { onlyMe = it == 1 }

                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it.take(200) },
                        label = { Text("Anteckning") },
                        shape = RoundedCornerShape(20.dp),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (existing != null) {
                        HorizontalDivider(Modifier.padding(top = 4.dp))
                        TextButton(onClick = {
                            CalendarEmail.remove(context, existing.id)
                            Reminders.change(context) { items -> items.filterNot { it.id == existing.id } }
                            onClose()
                        }) { Text("Ta bort påminnelsen", color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }
    }

    if (pickDate) {
        DateDialog(date, onDismiss = { pickDate = false }) {
            date = it
            pickDate = false
        }
    }
    if (pickTime) {
        val state = rememberTimePickerState(initialHour = time.hour, initialMinute = time.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickTime = false },
            title = { Text("Klockslag") },
            text = { TimeInput(state = state) },
            confirmButton = {
                TextButton(onClick = {
                    time = LocalTime.of(state.hour, state.minute)
                    pickTime = false
                }) { Text("OK") }
            },
            dismissButton = { TextButton(onClick = { pickTime = false }) { Text("Avbryt") } },
        )
    }
    if (addTime) {
        val state = rememberTimePickerState(initialHour = 12, initialMinute = 0, is24Hour = true)
        AlertDialog(
            onDismissRequest = { addTime = false },
            title = { Text("Ytterligare en tid") },
            text = { TimeInput(state = state) },
            confirmButton = {
                TextButton(onClick = {
                    extraTimes = (extraTimes + (state.hour * 60 + state.minute)).distinct()
                    addTime = false
                }) { Text("Lägg till") }
            },
            dismissButton = { TextButton(onClick = { addTime = false }) { Text("Avbryt") } },
        )
    }
    if (pickRepeat) {
        RepeatDialog(repeat, chosenTime(), zone, onDismiss = { pickRepeat = false }) {
            repeat = it
            pickRepeat = false
        }
    }
    if (addAlert) {
        AlertDialogFor(onDismiss = { addAlert = false }) {
            if (it !in alerts) alerts = alerts + it
            addAlert = false
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.6.sp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp, start = 4.dp),
    )
}

@Composable
private fun Quiet(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Segments(options: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, label ->
            SegmentedButton(
                selected = index == selected,
                onClick = { onSelect(index) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                icon = {},
            ) { Text(label, maxLines = 1, softWrap = false) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateDialog(initial: LocalDate, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    // The picker works in UTC midnights.
    val state = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) } ?: onDismiss()
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Avbryt") } },
    ) { DatePicker(state = state) }
}

@Composable
private fun Option(selected: Boolean, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 46.dp).selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
    }
}

/** Google Calendar's repeat chooser: a handful of ready-made choices and "custom". */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RepeatDialog(current: Repeat, start: Long, zone: ZoneId, onDismiss: () -> Unit, onPick: (Repeat) -> Unit) {
    val weekday = Instant.ofEpochMilli(start).atZone(zone).dayOfWeek.value
    val ready = listOf(
        Repeat(),
        Repeat(RepeatUnit.DAY),
        Repeat(RepeatUnit.WEEK, weekdays = listOf(weekday)),
        Repeat(RepeatUnit.MONTH),
        Repeat(RepeatUnit.YEAR),
        Repeat(RepeatUnit.WEEK, weekdays = listOf(1, 2, 3, 4, 5)),
    )
    var custom by remember { mutableStateOf(current !in ready) }
    var chosen by remember { mutableStateOf(current) }
    // The custom choice's own settings.
    var unit by remember { mutableStateOf(if (current.unit == RepeatUnit.NONE) RepeatUnit.WEEK else current.unit) }
    var every by remember { mutableStateOf(current.every.coerceAtLeast(1).toString()) }
    var days by remember { mutableStateOf(current.weekdays.ifEmpty { listOf(weekday) }.toSet()) }
    var end by remember { mutableIntStateOf(if (current.count != null) 2 else if (current.until != null) 1 else 0) }
    var count by remember { mutableStateOf((current.count ?: 10).toString()) }
    var until by remember {
        mutableStateOf(current.until?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: Instant.ofEpochMilli(start).atZone(zone).toLocalDate().plusMonths(3))
    }
    var pickUntil by remember { mutableStateOf(false) }

    fun customRepeat() = Repeat(
        unit = unit,
        every = (every.toIntOrNull() ?: 1).coerceIn(1, 999),
        weekdays = if (unit == RepeatUnit.WEEK) days.sorted() else emptyList(),
        until = if (end == 1) until.atTime(23, 59, 59).atZone(zone).toInstant().toEpochMilli() else null,
        count = if (end == 2) (count.toIntOrNull() ?: 1).coerceIn(1, 999) else null,
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Upprepning") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ready.forEach { option ->
                    Option(!custom && chosen == option, repeatText(option, start, zone)) {
                        custom = false
                        chosen = option
                    }
                }
                Option(custom, "Anpassat…") { custom = true }
                if (custom) {
                    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = every,
                                onValueChange = { every = it.filter(Char::isDigit).take(3) },
                                label = { Text("Var") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f),
                            )
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(RepeatUnit.DAY to "dag", RepeatUnit.WEEK to "vecka", RepeatUnit.MONTH to "månad", RepeatUnit.YEAR to "år").forEach { (u, label) ->
                                FilterChip(selected = unit == u, onClick = { unit = u }, label = { Text(label) })
                            }
                        }
                        if (unit == RepeatUnit.WEEK) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                WEEKDAY_SHORT_SV.forEachIndexed { index, label ->
                                    val day = index + 1
                                    FilterChip(
                                        selected = day in days,
                                        // At least one weekday stays chosen.
                                        onClick = { days = if (day in days && days.size > 1) days - day else days + day },
                                        label = { Text(label) },
                                    )
                                }
                            }
                        }
                        Text("Slutar", style = MaterialTheme.typography.labelLarge)
                        Option(end == 0, "Aldrig") { end = 0 }
                        Option(end == 1, "Den ${dateText(until).replaceFirstChar { it.lowercase() }}") {
                            end = 1
                            pickUntil = true
                        }
                        Option(end == 2, "Efter ett antal gånger") { end = 2 }
                        if (end == 2) {
                            OutlinedTextField(
                                value = count,
                                onValueChange = { count = it.filter(Char::isDigit).take(3) },
                                label = { Text("Antal gånger") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(repeatText(customRepeat(), start, zone), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onPick(if (custom) customRepeat() else chosen) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Avbryt") } },
    )
    if (pickUntil) {
        DateDialog(until, onDismiss = { pickUntil = false }) {
            until = it
            pickUntil = false
        }
    }
}

/** Choose how to be told and how long before, as in Google Calendar's "add notification". */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlertDialogFor(onDismiss: () -> Unit, onAdd: (Alert) -> Unit) {
    var method by remember { mutableStateOf(AlertMethod.NOTIFICATION) }
    var minutes by remember { mutableIntStateOf(0) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Lägg till avisering") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Hur", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AlertMethod.entries.forEach { m ->
                        FilterChip(selected = method == m, onClick = { method = m }, label = { Text(methodText(m)) })
                    }
                }
                Text(
                    when (method) {
                        AlertMethod.NOTIFICATION -> "En vanlig notis på mobilen."
                        AlertMethod.ALARM -> "En notis med larmljud som fortsätter tills du svarar."
                        AlertMethod.EMAIL -> "Ett mejl från Google Kalender till ditt Google-konto."
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("När", style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OFFSETS.forEach { value ->
                        FilterChip(selected = minutes == value, onClick = { minutes = value }, label = { Text(offsetText(value).replaceFirstChar { it.uppercase() }) })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onAdd(Alert(method, minutes)) }) { Text("Lägg till") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Avbryt") } },
    )
}
