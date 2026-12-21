package com.anytypeio.anytype.apibridge.access

import androidx.annotation.RequiresApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.anytypeio.anytype.apibridge.Access
import com.anytypeio.anytype.apibridge.Grant
import com.anytypeio.anytype.apibridge.SpaceRef
import com.anytypeio.anytype.apibridge.consent.ARM_DELAY_MS
import com.anytypeio.anytype.apibridge.consent.ConsentState
import com.anytypeio.anytype.apibridge.joinParts
import com.anytypeio.anytype.core_ui.R
import com.anytypeio.anytype.core_ui.extensions.contentWidthDp
import com.anytypeio.anytype.core_ui.foundation.Section
import com.anytypeio.anytype.core_ui.views.BodyCalloutMedium
import com.anytypeio.anytype.core_ui.views.BodyCalloutRegular
import com.anytypeio.anytype.core_ui.views.ButtonSize
import com.anytypeio.anytype.core_ui.views.ButtonWarning
import com.anytypeio.anytype.core_ui.views.Caption1Regular
import com.anytypeio.anytype.core_ui.views.Title1
import com.anytypeio.anytype.localization.R as Loc
import java.time.Clock
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * One connected app, shown in place of the list in [ConnectedAppsActivity]'s secure window: its
 * access with a Change button, when it was last used and connected, and Disconnect. Change and
 * Disconnect each open a secure sheet ([ChangeAccessSheet], [DisconnectSheet]); the activity
 * runs what they decide.
 *
 * [spaces] is null until the channel list has loaded: Change then asks for it ([onNeedSpaces],
 * which calls back with true once it has loaded) instead of opening a sheet with no channels.
 * [busy] is true while a change of this app runs. While either runs, progress takes Change's
 * place, and Change and Disconnect are disabled.
 */
@RequiresApi(35)
@Composable
internal fun AppDetail(
    row: ConnectedAppsActivity.AppRow,
    spaces: List<SpaceRef>?,
    onNeedSpaces: (onDone: (loaded: Boolean) -> Unit) -> Unit,
    busy: Boolean,
    onChange: (Access, Grant) -> Unit,
    onDisconnect: () -> Unit,
    onBack: () -> Unit,
    armDelayMs: Long = ARM_DELAY_MS,
    clock: Clock = Clock.systemDefaultZone()
) {
    val a = row.approval
    var changing by remember(a.packageName) { mutableStateOf(false) }
    var confirming by remember(a.packageName) { mutableStateOf(false) }
    var loadingSpaces by remember(a.packageName) { mutableStateOf(false) }
    val working = busy || loadingSpaces
    Scaffold(
        modifier = Modifier.fillMaxSize().testTag(ConnectedAppsActivity.detailTag(a.packageName)),
        containerColor = colorResource(id = R.color.background_primary),
        contentWindowInsets = WindowInsets(0.dp),
        topBar = { BridgeTopBar("", onBack) }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                Modifier
                    .widthIn(max = contentWidthDp())
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
            ) {
                Header(row)
                Section(title = stringResource(Loc.string.api_bridge_consent_access), textPaddingStart = 0.dp)
                AccessCard(
                    summary = accessSummary(a),
                    working = working,
                    onChange = {
                        if (spaces != null) {
                            changing = true
                        } else {
                            loadingSpaces = true
                            onNeedSpaces { loaded ->
                                loadingSpaces = false
                                changing = loaded
                            }
                        }
                    }
                )
                Spacer(Modifier.height(16.dp))
                val res = LocalContext.current.resources
                val locale = LocalConfiguration.current.locales[0]
                lastUsedLabel(row.lastUsedAt, clock.instant(), clock.zone, res, locale)?.let { Info(it) }
                val connected = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                    .withLocale(locale)
                    .format(Instant.ofEpochMilli(a.approvedAt).atZone(clock.zone))
                Info(stringResource(Loc.string.api_bridge_connected_on, connected))
                Text(
                    joinParts(a.packageName, ConsentState.shortCert(a.certSha256)),
                    Modifier.padding(top = 4.dp),
                    style = Caption1Regular,
                    color = colorResource(R.color.text_secondary)
                )
                Spacer(Modifier.height(24.dp))
                ButtonWarning(
                    text = stringResource(Loc.string.api_bridge_disconnect_app, row.label),
                    onClick = { confirming = true },
                    size = ButtonSize.Large,
                    isEnabled = !working,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(ConnectedAppsActivity.revokeTag(a.packageName))
                )
                Spacer(Modifier.height(24.dp))
            }
        }
    }
    if (changing && spaces != null) {
        ChangeAccessSheet(
            row = row,
            spaces = spaces,
            armDelayMs = armDelayMs,
            onSave = { access, grant ->
                changing = false
                onChange(access, grant)
            },
            onDismiss = { changing = false }
        )
    }
    if (confirming) {
        DisconnectSheet(
            label = row.label,
            onConfirm = {
                confirming = false
                onDisconnect()
            },
            onDismiss = { confirming = false }
        )
    }
}

@RequiresApi(35)
@Composable
private fun Header(row: ConnectedAppsActivity.AppRow) {
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        row.icon?.let {
            Image(it, contentDescription = null, modifier = Modifier.size(56.dp))
            Spacer(Modifier.height(12.dp))
        }
        Text(
            row.label,
            style = Title1,
            color = colorResource(R.color.text_primary),
            textAlign = TextAlign.Center
        )
    }
}

/** "Read and edit · 2 channels", with a trailing Change, or progress while [working]. */
@RequiresApi(35)
@Composable
private fun AccessCard(summary: String, working: Boolean, onChange: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .border(shape = shape, width = 0.5.dp, color = colorResource(id = R.color.shape_primary))
            .padding(start = 16.dp, end = 8.dp)
            .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            summary,
            Modifier.weight(1f).padding(vertical = 12.dp),
            style = BodyCalloutRegular,
            color = colorResource(R.color.text_primary)
        )
        Spacer(Modifier.width(8.dp))
        if (working) {
            CircularProgressIndicator(
                Modifier
                    .padding(horizontal = 8.dp)
                    .size(20.dp)
                    .testTag(ConnectedAppsActivity.CHANGE_PROGRESS_TAG),
                color = colorResource(R.color.glyph_active),
                strokeWidth = 2.dp
            )
        } else {
            Text(
                stringResource(Loc.string.api_bridge_change),
                Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClick = onChange)
                    .testTag(ConnectedAppsActivity.CHANGE_TAG)
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                style = BodyCalloutMedium,
                color = colorResource(R.color.text_primary)
            )
        }
    }
}

@Composable
private fun Info(text: String) {
    Text(
        text,
        Modifier.padding(vertical = 2.dp),
        style = BodyCalloutRegular,
        color = colorResource(R.color.text_secondary)
    )
}

/**
 * True when the grant ([this], with [newAccess]) reaches something that [old] with [oldAccess]
 * did not: a channel it did not name, all channels where it named some, or edit where it only
 * read. Order of the channel ids does not matter.
 */
internal fun Grant.widens(old: Grant, newAccess: Access, oldAccess: Access): Boolean {
    if (newAccess == Access.READ_WRITE && oldAccess == Access.READ_ONLY) return true
    if (old.allSpaces) return false
    if (allSpaces) return true
    return spaceIds.any { it !in old.spaceIds }
}

/** The same channels (as a set) and the same all-channels choice. */
internal fun Grant.sameAs(other: Grant): Boolean =
    allSpaces == other.allSpaces && (allSpaces || spaceIds.toSet() == other.spaceIds.toSet())
