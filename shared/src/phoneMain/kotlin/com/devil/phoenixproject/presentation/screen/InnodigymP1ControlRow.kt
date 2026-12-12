package com.devil.phoenixproject.presentation.screen

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FitnessCenter
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.devil.phoenixproject.data.ble.InnodigymP1Action
import com.devil.phoenixproject.data.ble.InnodigymP1ControlState
import com.devil.phoenixproject.data.ble.InnodigymP1DiagnosticResult
import com.devil.phoenixproject.data.ble.InnodigymP1Diagnostics
import com.devil.phoenixproject.data.ble.InnodigymP1Mode
import com.devil.phoenixproject.presentation.components.PhoenixButton
import com.devil.phoenixproject.presentation.components.PhoenixButtonStyle
import com.devil.phoenixproject.presentation.components.PhoenixModalDialogFrame
import com.devil.phoenixproject.presentation.components.PhoenixNavRow
import kotlinx.coroutines.channels.Channel
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import projectphoenix.shared.generated.resources.Res
import projectphoenix.shared.generated.resources.action_apply
import projectphoenix.shared.generated.resources.action_close
import projectphoenix.shared.generated.resources.action_stop
import projectphoenix.shared.generated.resources.cd_start_workout
import projectphoenix.shared.generated.resources.just_lift_tut_standard
import projectphoenix.shared.generated.resources.p1_control_chain
import projectphoenix.shared.generated.resources.p1_control_description
import projectphoenix.shared.generated.resources.p1_control_eccentric
import projectphoenix.shared.generated.resources.p1_control_failed
import projectphoenix.shared.generated.resources.p1_control_load
import projectphoenix.shared.generated.resources.p1_control_safety
import projectphoenix.shared.generated.resources.p1_control_speed
import projectphoenix.shared.generated.resources.p1_control_status
import projectphoenix.shared.generated.resources.p1_control_title
import projectphoenix.shared.generated.resources.p1_diagnostics_in_progress

@Composable
internal fun InnodigymP1ControlRow() {
    var open by remember { mutableStateOf(false) }
    val title = stringResource(Res.string.p1_control_title)
    PhoenixNavRow(
        title = title,
        detail = stringResource(Res.string.p1_control_description),
        leadingIcon = Icons.Default.FitnessCenter,
        onClick = { open = true },
    )
    if (open) InnodigymP1ControlDialog(title, onDismiss = { open = false })
}

@Composable
private fun InnodigymP1ControlDialog(title: String, onDismiss: () -> Unit) {
    val service: InnodigymP1Diagnostics = koinInject()
    val actions = remember { Channel<InnodigymP1Action>(capacity = 1) }
    var mode by remember { mutableStateOf(InnodigymP1Mode.Standard) }
    var loadIndex by remember { mutableIntStateOf(0) }
    var machine by remember { mutableStateOf<InnodigymP1ControlState?>(null) }
    var failed by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) onDismiss()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            actions.close()
        }
    }

    LaunchedEffect(service) {
        val result = service.control(actions) {
            machine = it
            pending = false
        }
        if (result !is InnodigymP1DiagnosticResult.Read) {
            machine = null
            failed = true
        }
    }

    fun send(action: InnodigymP1Action) {
        if (actions.trySend(action).isSuccess) pending = true
    }

    val canConfigure = machine?.canConfigure == true && !pending
    val load = mode.observedLoads[loadIndex]

    PhoenixModalDialogFrame(
        title = title,
        onDismiss = onDismiss,
        dismissOnClickOutside = false,
        actions = {
            PhoenixButton(stringResource(Res.string.action_close), onDismiss, Modifier.weight(1f))
            PhoenixButton(
                stringResource(Res.string.action_stop),
                { send(InnodigymP1Action.Stop) },
                Modifier.weight(1f),
                style = PhoenixButtonStyle.Destructive,
                enabled = machine != null,
            )
        },
    ) {
        Text(stringResource(Res.string.p1_control_safety))
        val status = machine?.telemetry
        when {
            failed -> Text(stringResource(Res.string.p1_control_failed))
            status == null -> Text(stringResource(Res.string.p1_diagnostics_in_progress))
            else -> Text(stringResource(
                Res.string.p1_control_status,
                status.modeRaw,
                status.loadFieldsRaw.joinToString(),
            ))
        }
        val modeName = when (mode) {
            InnodigymP1Mode.Standard -> Res.string.just_lift_tut_standard
            InnodigymP1Mode.Eccentric -> Res.string.p1_control_eccentric
            InnodigymP1Mode.Chain -> Res.string.p1_control_chain
            InnodigymP1Mode.Speed -> Res.string.p1_control_speed
        }
        PhoenixButton(
            stringResource(modeName),
            {
                mode = InnodigymP1Mode.entries[(mode.ordinal + 1) % InnodigymP1Mode.entries.size]
                loadIndex = 0
            },
            Modifier.fillMaxWidth(),
            enabled = canConfigure,
        )
        PhoenixButton(
            stringResource(Res.string.p1_control_load, load),
            { loadIndex = (loadIndex + 1) % mode.observedLoads.size },
            Modifier.fillMaxWidth(),
            enabled = canConfigure && mode.observedLoads.size > 1,
        )
        PhoenixButton(
            stringResource(Res.string.action_apply),
            { send(InnodigymP1Action.Configure(mode, load)) },
            Modifier.fillMaxWidth(),
            enabled = canConfigure,
        )
        PhoenixButton(
            stringResource(Res.string.cd_start_workout),
            { send(InnodigymP1Action.StartAt(load)) },
            Modifier.fillMaxWidth(),
            style = PhoenixButtonStyle.Primary,
            enabled = machine?.canStart == true && !pending && status?.modeRaw == mode.code &&
                status.loadFieldsRaw.take(2) == listOf(load, load),
        )
    }
}
