package app.dojazd.ui.screens

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.dojazd.R
import app.dojazd.reminder.Reminder
import app.dojazd.reminder.Reminders
import app.dojazd.routing.Journey
import app.dojazd.routing.Leg
import app.dojazd.ui.showMessage
import app.dojazd.ui.theme.ControlSize
import app.dojazd.ui.theme.Spacing

/** The leads offered for a reminder, in minutes before the moment to set off; any other is typed in. */
private val LEADS = listOf(0, 5, 10, 15)

/**
 * The button on a journey that reminds the user to set off: a bell that shows
 * whether a reminder is set, and opens the choice of them. Nothing at all once
 * the moment to set off has passed with no reminder left.
 */
@Composable
internal fun JourneyReminder(
    journeyId: String,
    journey: Journey,
    /** Where the journey goes, as the reminder is to name it. */
    to: String,
    /** The moment the journey's times count from, in epoch seconds. */
    midnight: Long,
    /** Seconds since that moment. */
    nowSeconds: Int,
    reminders: Reminders,
    /** True when the button stands over a map, where it is drawn filled; false in a top bar. */
    overMap: Boolean,
    modifier: Modifier = Modifier,
) {
    val all by reminders.all.collectAsState()
    val leads = remember(all, journeyId) { all.filter { it.journeyId == journeyId }.map { it.leadMinutes }.sortedDescending() }
    var choosing by rememberSaveable { mutableStateOf(false) }
    // A choice being made stays open even when the moment passes meanwhile, rather than vanish under the finger.
    if (leads.isEmpty() && nowSeconds >= journey.departure && !choosing) return

    val atSetOff = stringResource(R.string.reminder_set_at_set_off)
    val label =
        if (leads.isEmpty()) {
            stringResource(R.string.reminder_add)
        } else {
            val parts = leads.map { if (it == 0) atSetOff else stringResource(R.string.duration_minutes, it) }
            stringResource(R.string.reminder_set, parts.joinToString())
        }
    val icon: @Composable () -> Unit = {
        Icon(
            painterResource(if (leads.isEmpty()) R.drawable.ic_notifications_none else R.drawable.ic_notifications),
            contentDescription = label,
        )
    }
    val onClick = { choosing = true }
    when {
        // In a top bar it is an action like any other, told apart by its colour once set.
        !overMap -> {
            val colors =
                if (leads.isEmpty()) {
                    IconButtonDefaults.iconButtonColors()
                } else {
                    IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.primary)
                }
            IconButton(onClick = onClick, modifier = modifier, colors = colors) { icon() }
        }

        // Over the map it is a button like the one that leads back, and stands out once set.
        leads.isEmpty() -> {
            FilledTonalIconButton(onClick = onClick, modifier = modifier) { icon() }
        }

        else -> {
            FilledIconButton(onClick = onClick, modifier = modifier) { icon() }
        }
    }

    if (choosing) {
        val firstRide = journey.legs.firstOrNull { it is Leg.Ride } as Leg.Ride?
        ReminderDialog(
            setOffClock = departureClock(journey.departure),
            // How many minutes there still are: a lead longer than that would be due in the past.
            minutesLeft = Math.floorDiv(journey.departure - nowSeconds, SECONDS_PER_MINUTE),
            initial = leads,
            reminders = reminders,
            onConfirm = { chosen ->
                reminders.set(
                    journeyId,
                    chosen.map { lead ->
                        Reminder(
                            journeyId = journeyId,
                            leadMinutes = lead,
                            setOff = midnight + journey.departure,
                            to = to,
                            line = firstRide?.line?.name,
                            stop = firstRide?.from?.name,
                            departs = firstRide?.let { departureClock(it.departure) },
                        )
                    },
                )
                choosing = false
            },
            onDismiss = { choosing = false },
        )
    }
}

/**
 * The choice of when to be reminded: at the moment to set off, some minutes
 * before it, or any number of minutes typed in, and as many of these as wanted.
 */
@Composable
private fun ReminderDialog(
    setOffClock: String,
    minutesLeft: Int,
    initial: List<Int>,
    reminders: Reminders,
    onConfirm: (leads: List<Int>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var chosen by rememberSaveable { mutableStateOf(initial.filter { it in LEADS }) }
    val initialCustom = remember { initial.firstOrNull { it !in LEADS } }
    var custom by rememberSaveable { mutableStateOf(initialCustom != null) }
    var customText by rememberSaveable { mutableStateOf(initialCustom?.toString().orEmpty()) }
    val customMinutes = customText.toIntOrNull()?.takeIf { it in 1..Reminders.MAX_LEAD_MINUTES && it <= minutesLeft }
    val leads = (chosen + listOfNotNull(customMinutes.takeIf { custom })).distinct()

    // Looked at again on coming back from the system's settings, where leave to set exact alarms is given.
    var exact by remember { mutableStateOf(reminders.canBeExact) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { exact = reminders.canBeExact }

    val denied = stringResource(R.string.reminder_notifications_off)
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) onConfirm(leads) else context.showMessage(denied, long = true)
        }

    fun confirm() {
        when {
            // Taking every reminder away needs no leave from anyone.
            leads.isEmpty() -> {
                onConfirm(leads)
            }

            // Asked for when the first reminder is set, not at the first start of the app.
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !reminders.canNotify -> {
                permission.launch(
                    Manifest.permission.POST_NOTIFICATIONS,
                )
            }

            !reminders.canNotify -> {
                context.showMessage(denied, long = true)
            }

            else -> {
                onConfirm(leads)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.reminder_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // Without leave to set exact alarms there is nothing to choose yet: only the way to give it.
                if (!exact) {
                    ExactAlarmsRequest()
                    return@Column
                }
                Text(
                    stringResource(R.string.journey_set_off_at, setOffClock),
                    modifier = Modifier.padding(bottom = Spacing.small),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                for (lead in LEADS) {
                    LeadRow(
                        label =
                            if (lead == 0) {
                                stringResource(R.string.reminder_at_set_off)
                            } else {
                                stringResource(R.string.reminder_minutes_before, lead)
                            },
                        checked = lead in chosen,
                        // One already set can always be taken away, even when it could no longer be set.
                        enabled = lead <= minutesLeft || lead in chosen,
                        onCheckedChange = { on -> chosen = if (on) chosen + lead else chosen - lead },
                    )
                }
                LeadRow(
                    label = stringResource(R.string.reminder_custom),
                    checked = custom,
                    enabled = minutesLeft >= 1 || custom,
                    onCheckedChange = { custom = it },
                ) {
                    if (custom) {
                        OutlinedTextField(
                            value = customText,
                            onValueChange = { text -> customText = text.filter(Char::isDigit).take(MAX_DIGITS) },
                            modifier = Modifier.width(CUSTOM_FIELD_WIDTH),
                            suffix = { Text(stringResource(R.string.reminder_minutes_unit)) },
                            isError = customMinutes == null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                        )
                    }
                }
            }
        },
        confirmButton = {
            // A number that cannot be a lead is said to be wrong in its field, and is not saved as nothing.
            if (exact) {
                TextButton(onClick = ::confirm, enabled = !custom || customMinutes != null) { Text(stringResource(R.string.save)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Why reminders need leave to set exact alarms, and the button that leads to where it is given. */
@Composable
private fun ColumnScope.ExactAlarmsRequest() {
    val context = LocalContext.current
    Text(
        stringResource(R.string.reminder_needs_exact),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        TextButton(
            onClick = {
                try {
                    context.startActivity(
                        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri()),
                    )
                } catch (e: ActivityNotFoundException) {
                    // Some systems have no such screen; no reminder can be set there.
                }
            },
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = Spacing.small),
        ) { Text(stringResource(R.string.reminder_allow_exact)) }
    }
}

/** One lead to tick, with [content] at its end when it has more to it than a tick. */
@Composable
private fun LeadRow(
    label: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    content: @Composable () -> Unit = {},
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = ControlSize.touchTarget)
                .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Spacing.medium),
    ) {
        // The row is what is tapped and read out; the box only shows it.
        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        content()
    }
}

private const val SECONDS_PER_MINUTE = 60

/** As many digits as the longest lead has. */
private const val MAX_DIGITS = 3

private val CUSTOM_FIELD_WIDTH = 120.dp
