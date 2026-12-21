package com.anytypeio.anytype.apibridge.access

import android.view.MotionEvent
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import com.anytypeio.anytype.apibridge.Access
import com.anytypeio.anytype.apibridge.Grant
import com.anytypeio.anytype.apibridge.SpaceRef
import com.anytypeio.anytype.apibridge.consent.AccessChooser
import com.anytypeio.anytype.apibridge.consent.ArmAfterDelay
import com.anytypeio.anytype.apibridge.consent.ChannelChooser
import com.anytypeio.anytype.apibridge.consent.ConsentChoices
import com.anytypeio.anytype.apibridge.consent.ConsentState
import com.anytypeio.anytype.apibridge.consent.ProtectSheetWindow
import com.anytypeio.anytype.apibridge.consent.TapGate
import com.anytypeio.anytype.apibridge.consent.onTouchDown
import com.anytypeio.anytype.core_ui.R
import com.anytypeio.anytype.core_ui.extensions.contentWidthDp
import com.anytypeio.anytype.core_ui.foundation.AlertTitle
import com.anytypeio.anytype.core_ui.foundation.Warning
import com.anytypeio.anytype.core_ui.views.ButtonPrimary
import com.anytypeio.anytype.core_ui.views.ButtonSecondary
import com.anytypeio.anytype.core_ui.views.ButtonSize
import com.anytypeio.anytype.core_ui.widgets.dv.DragHandle
import com.anytypeio.anytype.localization.R as Loc

/*
 * The two sheets of [AppDetail]. Each is a window of its own, so each gets the secure policy
 * and the obscured-touch filter on its root ([ProtectSheetWindow]); the activity window under
 * them already hides overlays and is FLAG_SECURE.
 */

/**
 * Edits the app's access and channels, pre-filled from its approval. Save works only for a
 * change ([ConsentState.canAllow] and different from what the sheet opened with). A change that
 * widens access ([widens]) arms Save like the consent sheet's Allow: only after [armDelayMs] in
 * a focused window, and never for a tap whose DOWN was obscured or came before it was armed.
 *
 * Channels of the grant that are no longer listed (a channel left since) are dropped from the
 * pre-fill, so a save narrows them away.
 */
@RequiresApi(35)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChangeAccessSheet(
    row: ConnectedAppsActivity.AppRow,
    spaces: List<SpaceRef>,
    armDelayMs: Long,
    onSave: (Access, Grant) -> Unit,
    onDismiss: () -> Unit
) {
    val a = row.approval
    val initial = remember(a, spaces) {
        ConsentState(
            appLabel = row.label,
            packageName = a.packageName,
            certShort = ConsentState.shortCert(a.certSha256),
            accountName = "",
            spaces = spaces
        ).withChoices(ConsentChoices(a.grant.allSpaces, a.grant.spaceIds, a.access))
    }
    var edit by remember(initial) { mutableStateOf(initial) }
    var armed by remember { mutableStateOf(false) }
    // The latest DOWN on Save; checked and cleared by the click.
    val saveTaps = remember { TapGate() }

    val target = if (edit.canAllow) edit.grant() else null
    val initialGrant = if (initial.canAllow) initial.grant() else null
    val changed = target != null &&
        (edit.access != initial.access || initialGrant == null || !target.sameAs(initialGrant))
    val widening = target != null && target.widens(a.grant, edit.access, a.access)

    ModalBottomSheet(
        // A tall sheet (a phone in landscape, many channels) stops below the status bar.
        modifier = Modifier.statusBarsPadding(),
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = contentWidthDp(),
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        containerColor = colorResource(id = R.color.background_secondary),
        scrimColor = colorResource(id = R.color.modal_screen_outside_background),
        dragHandle = { DragHandle() },
        properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn)
    ) {
        ProtectSheetWindow()
        ArmAfterDelay(ready = widening, delayMs = armDelayMs, onArmed = { armed = it })
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            Spacer(Modifier.height(18.dp))
            AlertTitle(stringResource(Loc.string.api_bridge_change_access))
            AccessChooser(edit.access, { edit = edit.setAccess(it) })
            ChannelChooser(
                state = edit,
                onToggle = { edit = edit.toggleSpace(it) },
                onAllChannels = { edit = edit.setAllSpaces(it) },
                onQuery = { edit = edit.setQuery(it) }
            )
            Spacer(Modifier.height(20.dp))
            ButtonPrimary(
                text = stringResource(Loc.string.save),
                onClick = onClick@{
                    val admitted = saveTaps.admits(mustBeArmed = widening)
                    if (target == null || !changed || !admitted) return@onClick
                    if (widening && !armed) return@onClick
                    onSave(edit.access, target)
                },
                enabled = changed && (!widening || armed),
                size = ButtonSize.Large,
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .fillMaxWidth()
                    .onTouchDown { ev: MotionEvent -> saveTaps.record(ev, armed) }
                    .testTag(ConnectedAppsActivity.SAVE_TAG)
            )
            Spacer(Modifier.height(8.dp))
            ButtonSecondary(
                text = stringResource(Loc.string.cancel),
                onClick = onDismiss,
                size = ButtonSize.LargeSecondary,
                modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth()
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Asks before Disconnect; swiping it away, Back and a tap on the scrim all mean Cancel. */
@RequiresApi(35)
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DisconnectSheet(label: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        modifier = Modifier.statusBarsPadding(),
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = contentWidthDp(),
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        containerColor = colorResource(id = R.color.background_secondary),
        scrimColor = colorResource(id = R.color.modal_screen_outside_background),
        dragHandle = { DragHandle() },
        properties = ModalBottomSheetProperties(securePolicy = SecureFlagPolicy.SecureOn)
    ) {
        ProtectSheetWindow()
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            Warning(
                title = stringResource(Loc.string.api_bridge_disconnect_title, label),
                subtitle = stringResource(Loc.string.api_bridge_disconnect_body),
                actionButtonText = stringResource(Loc.string.api_bridge_disconnect),
                cancelButtonText = stringResource(Loc.string.cancel),
                onNegativeClick = onDismiss,
                onPositiveClick = onConfirm,
                footerHeight = 16.dp
            )
        }
    }
}
