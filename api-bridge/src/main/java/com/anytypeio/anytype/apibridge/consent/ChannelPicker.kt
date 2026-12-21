package com.anytypeio.anytype.apibridge.consent

import android.view.MotionEvent
import android.view.View
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.anytypeio.anytype.apibridge.Access
import com.anytypeio.anytype.apibridge.SpaceRef
import com.anytypeio.anytype.core_ui.R
import com.anytypeio.anytype.core_ui.foundation.DefaultSearchBar
import com.anytypeio.anytype.core_ui.foundation.Divider
import com.anytypeio.anytype.core_ui.foundation.Section
import com.anytypeio.anytype.core_ui.views.BodyRegular
import com.anytypeio.anytype.core_ui.views.Caption1Medium
import com.anytypeio.anytype.core_ui.views.Caption1Regular
import com.anytypeio.anytype.core_ui.widgets.objectIcon.SpaceIconView
import com.anytypeio.anytype.localization.R as Loc
import kotlinx.coroutines.delay

/*
 * The access and channel choice that desktop's AI-apps settings show, shared by the consent
 * sheet and the Change access sheet. Stateless: the caller owns the [ConsentState].
 */

/** Test tag of a channel row; [SpaceRef.id] follows the colon. */
internal fun channelTag(spaceId: String) = "channel:$spaceId"

internal const val ALL_CHANNELS_TAG = "all-channels"

/** The permission, first on the sheet: Read and edit, or Only read. */
@Composable
internal fun AccessChooser(access: Access, onAccess: (Access) -> Unit, enabled: Boolean = true) {
    Section(title = stringResource(Loc.string.api_bridge_consent_access), textPaddingStart = 20.dp)
    Column(Modifier.selectableGroup()) {
        AccessRow(stringResource(Loc.string.api_bridge_access_read_write), access == Access.READ_WRITE, enabled) {
            onAccess(Access.READ_WRITE)
        }
        Divider()
        AccessRow(stringResource(Loc.string.api_bridge_access_read_only), access == Access.READ_ONLY, enabled) {
            onAccess(Access.READ_ONLY)
        }
    }
    Divider()
}

/**
 * The channel list: a header with the count, a search field for a long list, one checkbox row
 * per channel (or a line saying that none matches the search), and below the list the "all
 * channels" checkbox. While all channels is on, the rows
 * stay visible but are disabled, and the individual choice under them is kept.
 */
@Composable
internal fun ChannelChooser(
    state: ConsentState,
    onToggle: (String) -> Unit,
    onAllChannels: (Boolean) -> Unit,
    onQuery: (String) -> Unit,
    enabled: Boolean = true
) {
    Row(Modifier.fillMaxWidth().padding(end = 20.dp), verticalAlignment = Alignment.Bottom) {
        Section(
            modifier = Modifier.weight(1f),
            title = stringResource(Loc.string.api_bridge_consent_channels),
            textPaddingStart = 20.dp
        )
        Text(
            pluralStringResource(Loc.plurals.api_bridge_selected_count, state.selectedCount, state.selectedCount),
            Modifier.padding(bottom = 8.dp),
            style = Caption1Medium,
            color = colorResource(R.color.text_secondary)
        )
    }
    if (state.searchable) {
        DefaultSearchBar(
            value = state.query,
            onQueryChanged = onQuery,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            hint = Loc.string.api_bridge_search_channels
        )
    }
    val rowsEnabled = enabled && !state.allSpaces
    if (state.visibleSpaces.isEmpty() && state.query.isNotBlank()) {
        Divider()
        Text(
            stringResource(Loc.string.api_bridge_no_channels_found),
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 16.dp),
            style = BodyRegular,
            color = colorResource(R.color.text_secondary)
        )
    }
    state.visibleSpaces.forEach { space ->
        Divider()
        ChannelRow(space, checked = state.allSpaces || space.id in state.selected, enabled = rowsEnabled) {
            onToggle(space.id)
        }
    }
    Divider()
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(state.allSpaces, enabled, Role.Checkbox) { onAllChannels(it) }
            .testTag(ALL_CHANNELS_TAG)
            .heightIn(min = 52.dp)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(Loc.string.api_bridge_all_channels_toggle),
                style = BodyRegular,
                color = colorResource(R.color.text_primary)
            )
            Text(
                stringResource(Loc.string.api_bridge_all_channels_hint),
                style = Caption1Regular,
                color = colorResource(R.color.text_secondary)
            )
        }
        Spacer(Modifier.width(12.dp))
        Checkbox(state.allSpaces)
    }
    Divider()
}

@Composable
private fun ChannelRow(space: SpaceRef, checked: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(checked, enabled, Role.Checkbox) { onClick() }
            .testTag(channelTag(space.id))
            .height(52.dp)
            .padding(horizontal = 20.dp)
            .alpha(if (enabled) 1f else DISABLED_ALPHA),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SpaceIconView(mainSize = 24.dp, icon = space.icon)
        Spacer(Modifier.width(12.dp))
        Text(
            space.name,
            Modifier.weight(1f),
            style = BodyRegular,
            color = colorResource(R.color.text_primary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.width(12.dp))
        Checkbox(checked)
    }
}

@Composable
private fun Checkbox(checked: Boolean) {
    Image(
        painterResource(if (checked) R.drawable.ic_checkbox_checked else R.drawable.ic_checkbox_default),
        contentDescription = null,
        modifier = Modifier.size(24.dp)
    )
}

@Composable
private fun AccessRow(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .selectable(selected, enabled, Role.RadioButton, onClick = onClick)
            .height(52.dp)
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, Modifier.weight(1f), style = BodyRegular, color = colorResource(R.color.text_primary))
        if (selected) {
            Image(painterResource(R.drawable.ic_option_checked), contentDescription = null, modifier = Modifier.size(24.dp))
        }
    }
}

/**
 * Arms a control that widens access only once [ready] content has been on screen, in a focused
 * window, for [delayMs]: the requesting app can open the sheet right under a finger that is about
 * to tap where the control appears. Losing focus disarms it, and the delay starts over.
 */
@Composable
internal fun ArmAfterDelay(ready: Boolean, delayMs: Long, onArmed: (Boolean) -> Unit) {
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(ready, focused) {
        onArmed(false)
        if (ready && focused) {
            delay(delayMs)
            onArmed(true)
        }
    }
}

/** Sees every DOWN on the control without consuming it, so the click handler can check it later. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.onTouchDown(onDown: (MotionEvent) -> Unit): Modifier = pointerInteropFilter { ev ->
    if (ev.actionMasked == MotionEvent.ACTION_DOWN) onDown(ev)
    false
}

/** True when another window covered the view, wholly or in part, as the event happened. */
internal val MotionEvent.isObscured: Boolean
    get() = flags and (MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0

/**
 * Checks the taps on a control that widens access. [record] keeps the latest DOWN on it (from
 * [onTouchDown]): whether another window covered it, and whether the control was armed then.
 * [admits] takes that record and lets the click through only when its DOWN was not obscured and,
 * when [admits] is told the control must be armed, came while it was. A click without a touch
 * (keyboard, accessibility tools) has no record and passes.
 */
internal class TapGate {
    private class Down(val obscured: Boolean, val whileArmed: Boolean)

    private var down: Down? = null

    fun record(ev: MotionEvent, armed: Boolean) {
        down = Down(ev.isObscured, armed)
    }

    fun admits(mustBeArmed: Boolean): Boolean {
        val d = down
        down = null
        return d == null || (!d.obscured && (!mustBeArmed || d.whileArmed))
    }
}

/** How long a control that widens access waits before it works; see [ArmAfterDelay]. */
internal const val ARM_DELAY_MS = 750L

/**
 * Call first in the content of a sheet that changes access. The sheet is its own window: the
 * compose view (LocalView) never consults filterTouchesWhenObscured, so the filter goes on the
 * root view of the sheet's window, which every touch passes first. See [protect].
 */
@RequiresApi(35)
@Composable
internal fun ProtectSheetWindow() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.rootView.protect()
        onDispose { }
    }
}

/**
 * Drops touches while another window covers this view, and hides it from accessibility services
 * that do not declare isAccessibilityTool. Both hold for every view under it as well: a
 * ViewGroup that drops a touch never passes it on, and a view inherits data sensitivity from its
 * ancestors.
 */
@RequiresApi(35)
internal fun View.protect() {
    filterTouchesWhenObscured = true
    setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
}

private const val DISABLED_ALPHA = 0.5f
