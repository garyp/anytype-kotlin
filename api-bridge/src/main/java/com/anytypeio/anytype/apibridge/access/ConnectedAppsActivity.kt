package com.anytypeio.anytype.apibridge.access

import android.content.res.Resources
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.anytypeio.anytype.apibridge.Access
import com.anytypeio.anytype.apibridge.ApiBridge
import com.anytypeio.anytype.apibridge.AppApprovals
import com.anytypeio.anytype.apibridge.Approval
import com.anytypeio.anytype.apibridge.BridgeController.ChangeResult
import com.anytypeio.anytype.apibridge.Grant
import com.anytypeio.anytype.apibridge.SpaceRef
import com.anytypeio.anytype.apibridge.appIcon
import com.anytypeio.anytype.apibridge.consent.ARM_DELAY_MS
import com.anytypeio.anytype.apibridge.consent.ConsentState
import com.anytypeio.anytype.apibridge.joinParts
import com.anytypeio.anytype.apibridge.safeAppLabel
import com.anytypeio.anytype.core_ui.R
import com.anytypeio.anytype.core_ui.extensions.contentWidthDp
import com.anytypeio.anytype.core_ui.foundation.EmptyState
import com.anytypeio.anytype.core_ui.foundation.Section
import com.anytypeio.anytype.core_ui.foundation.noRippleThrottledClickable
import com.anytypeio.anytype.core_ui.views.BodyCalloutMedium
import com.anytypeio.anytype.core_ui.views.BodyCalloutRegular
import com.anytypeio.anytype.core_ui.views.Caption1Regular
import com.anytypeio.anytype.core_ui.views.PreviewTitle1Regular
import com.anytypeio.anytype.core_ui.views.Title1
import com.anytypeio.anytype.localization.R as Loc
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lists the apps the user approved for the running account (`APPLICATION_PREFERENCES`). A tap
 * on an app opens its detail in place of the list, in this same secure window; system Back
 * returns to the list.
 *
 * Disconnecting drops the approval, then deletes the app's keys from the local API when it
 * can: heart rejects a revoked key at once, which is what cuts off an app that is connected
 * right now. When the account is not running, the pending revoke stays queued and the next
 * connect for that account sweeps the keys. When a key revoke fails, the list shows a notice
 * whose Retry sweeps the pending revokes again; the bridge also retries in the background
 * while the account runs.
 *
 * A revoke completes even when the user leaves the screen before it is done.
 *
 * The gateway makes blocking calls, so they, and the package lookups, run on [Dispatchers.IO];
 * [AppApprovals] does its own I/O.
 *
 * An AppCompatActivity, so it follows Anytype's own Light/Dark setting.
 */
@RequiresApi(35)
class ConnectedAppsActivity : AppCompatActivity() {

    internal data class AppRow(
        val approval: Approval,
        val label: String,
        val icon: ImageBitmap?,
        /**
         * Unix seconds of the app's latest key use, 0 when never used; null while unknown (not
         * loaded yet, the account isn't running, or the keys couldn't be listed).
         */
        val lastUsedAt: Long? = null
    )

    private data class UiState(
        val loading: Boolean = true,
        /** Why the list is unavailable; null when it loaded. */
        @StringRes val error: Int? = null,
        val rows: List<AppRow> = emptyList(),
        /** Packages whose revoke or access change is running. */
        val busy: Set<String> = emptySet(),
        /**
         * A key is still queued for revocation while the account runs: a revoke failed and is
         * retried in the background. Read from the queue on every refresh, so the notice also
         * shows when the screen opens, and goes once the queue is empty or the account stops.
         */
        val revokeIncomplete: Boolean = false,
        /** A Retry of the pending revokes is running. */
        val retrying: Boolean = false,
        /** The package whose detail shows in place of the list; null shows the list. */
        val detailFor: String? = null,
        /**
         * The running account's channels, for Change access; null until they have loaded, and
         * while they fail to load. An empty list means the account has no channel.
         */
        val spaces: List<SpaceRef>? = null
    )

    private var ui by mutableStateOf(UiState())
    private lateinit var approvals: AppApprovals
    private var accountId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        // Edge to edge, with system bar icons that contrast with the light or dark background.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // No other app may draw over a screen whose buttons remove access, and no screenshots.
        window.setHideOverlayWindows(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        approvals = ApiBridge.approvals(applicationContext)
        // A rotation keeps the open detail; it shows again once the list has loaded.
        ui = UiState(detailFor = savedInstanceState?.getString(KEY_DETAIL))
        setContentView(ComposeView(this).apply {
            filterTouchesWhenObscured = true
            setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
            setContent {
                val state = ui
                val detail = state.detailFor?.let { pkg -> state.rows.find { it.approval.packageName == pkg } }
                BackHandler(enabled = detail != null) { closeDetail() }
                if (detail != null) {
                    AppDetail(
                        row = detail,
                        spaces = state.spaces,
                        onNeedSpaces = ::onNeedSpaces,
                        busy = detail.approval.packageName in state.busy,
                        onChange = { access, grant -> onChange(detail, access, grant) },
                        onDisconnect = { onRevoke(detail) },
                        onBack = ::closeDetail,
                        armDelayMs = armDelayMs,
                        clock = clock
                    )
                } else {
                    AccessContent(state, onOpen = ::openDetail, onRetry = ::onRetry, onBack = ::finish)
                }
            }
        })
        lifecycleScope.launch { load() }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_DETAIL, ui.detailFor)
    }

    private fun openDetail(row: AppRow) {
        ui = ui.copy(detailFor = row.approval.packageName)
    }

    private fun closeDetail() {
        ui = ui.copy(detailFor = null)
    }

    private suspend fun load() {
        val launcher = ApiBridge.launcher
        if (launcher == null || ApiBridge.gateway == null) {
            ui = ui.copy(loading = false, error = Loc.string.api_bridge_not_ready)
            return
        }
        val account = try {
            withContext(Dispatchers.IO) { launcher.runningAccount() ?: launcher.ensureStarted() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ui = ui.copy(loading = false, error = Loc.string.api_bridge_sign_in_first)
            return
        }
        accountId = account.id
        loadSpaces()
        refresh()
    }

    /** The channel load in flight, or the last one; null before the account is known. */
    private var spacesLoad: Deferred<Boolean>? = null

    /**
     * Loads the channels that Change access offers, unless a load is already running; true once
     * they have loaded. A failure leaves [UiState.spaces] null rather than empty: an empty list
     * would pre-fill the sheet with no channel, and leave "all channels", which widens access,
     * as the only way to save.
     */
    private fun loadSpaces(): Deferred<Boolean> {
        spacesLoad?.takeIf { it.isActive }?.let { return it }
        return lifecycleScope.async {
            val spaces = try {
                ApiBridge.spaces?.let { withContext(Dispatchers.IO) { it.activeSpaces() } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "channels unknown", e)
                null
            }
            if (spaces != null) ui = ui.copy(spaces = spaces)
            spaces != null
        }.also { spacesLoad = it }
    }

    /**
     * Change was tapped before the channels loaded: waits for the load in flight, or loads them
     * again after a failure, then calls [onDone] with true to open the sheet. A failure says so.
     */
    private fun onNeedSpaces(onDone: (Boolean) -> Unit) {
        if (accountId == null) return onDone(false)
        lifecycleScope.launch {
            val loaded = loadSpaces().await()
            if (!loaded) toast(getString(Loc.string.api_bridge_something_went_wrong))
            onDone(loaded)
        }
    }

    /**
     * Shows the approvals at once, then fills in Last used row by row: it lists the keys,
     * which can be slow, and does not hold up the list.
     */
    private suspend fun refresh() {
        val acc = accountId ?: return
        val px = (ICON_DP * resources.displayMetrics.density).toInt()
        val known = ui.rows.associate { it.approval.packageName to it.lastUsedAt }
        val rows = withContext(Dispatchers.IO) {
            approvals.all().filter { it.accountId == acc }.sortedBy { it.packageName }.map {
                AppRow(
                    it,
                    packageManager.safeAppLabel(it.packageName),
                    packageManager.appIcon(it.packageName, px),
                    known[it.packageName]
                )
            }
        }
        // A detail whose app is gone (disconnected meanwhile) returns to the list.
        val detailFor = ui.detailFor?.takeIf { pkg -> rows.any { it.approval.packageName == pkg } }
        ui = ui.copy(loading = false, rows = rows, detailFor = detailFor)
        val controller = ApiBridge.controller(applicationContext) ?: return
        // Sweeps what is queued (under the bridge's lock), so the notice shows only for a key
        // that still cannot be revoked.
        val revokesDone = try {
            controller.retryRevokes(acc)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "sweep of pending revokes failed", e)
            false
        }
        ui = ui.copy(revokeIncomplete = !revokesDone)
        for (row in rows) {
            val pkg = row.approval.packageName
            val lastUsed = try {
                controller.lastUsed(acc, pkg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "last use of $pkg unknown", e)
                null
            }
            ui = ui.copy(rows = ui.rows.map { if (it.approval.packageName == pkg) it.copy(lastUsedAt = lastUsed) else it })
        }
    }

    /**
     * The detail's confirmed Disconnect. Closes the detail; the row shows progress until the
     * revoke is done. The toast follows once the approval is gone, even when a key revoke failed
     * or threw after that (the list then shows the notice), and even when the user left the
     * screen meanwhile. Only when the approval could not be removed does it say that failed.
     */
    private fun onRevoke(row: AppRow) {
        val acc = accountId ?: return
        val pkg = row.approval.packageName
        if (pkg in ui.busy) return
        ui = ui.copy(busy = ui.busy + pkg, detailFor = null)
        val disconnected = getString(Loc.string.api_bridge_disconnected, row.label)
        val failed = getString(Loc.string.api_bridge_something_went_wrong)
        lifecycleScope.launch {
            withContext(NonCancellable) {
                val removed = try {
                    revoke(acc, pkg)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "revoke of $pkg failed", e)
                    approvalGone(acc, pkg)
                }
                toast(if (removed) disconnected else failed)
            }
            ui = ui.copy(busy = ui.busy - pkg)
            refresh()
        }
    }

    /**
     * The Change access sheet's Save. Runs [BridgeController.changeAccess] to the end even when
     * the user leaves the screen, and toasts its outcome. When the app was disconnected
     * meanwhile (NOT_FOUND), the refresh drops it and the detail returns to the list, without a
     * toast: the list already shows that it is gone.
     */
    private fun onChange(row: AppRow, access: Access, grant: Grant) {
        val acc = accountId ?: return
        val pkg = row.approval.packageName
        if (pkg in ui.busy) return
        val controller = ApiBridge.controller(applicationContext)
        if (controller == null) {
            toast(getString(Loc.string.api_bridge_something_went_wrong))
            return
        }
        ui = ui.copy(busy = ui.busy + pkg)
        val updated = getString(Loc.string.api_bridge_access_updated)
        val reconnect = getString(Loc.string.api_bridge_access_updated_reconnect, row.label)
        val failed = getString(Loc.string.api_bridge_something_went_wrong)
        lifecycleScope.launch {
            withContext(NonCancellable) {
                val result = try {
                    controller.changeAccess(acc, pkg, access, grant)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "access change of $pkg failed", e)
                    null
                }
                when (result) {
                    ChangeResult.UPDATED -> toast(updated)
                    ChangeResult.REVOKED_FOR_RECONNECT -> toast(reconnect)
                    ChangeResult.NOT_FOUND -> Unit
                    null -> toast(failed)
                }
            }
            ui = ui.copy(busy = ui.busy - pkg)
            refresh()
        }
    }

    /** True when [pkg] has no approval left under [accountId]; false when that is unknown. */
    private suspend fun approvalGone(accountId: String, pkg: String): Boolean = try {
        approvals.find(accountId, pkg) == null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        false
    }

    /** On the application context: a toast may follow the user out of this screen. */
    private fun toast(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()

    /**
     * Goes through the [com.anytypeio.anytype.apibridge.BridgeController], which serializes
     * it with connects: a connect already past its approval check cannot mint a key after the
     * revoke. Without a controller (bridge not installed) only the approval is removed and the
     * pending revoke stays queued. Either way it is not cancellable: leaving the screen (Back,
     * a rotation) right after the tap must not skip it. A key revoke that failed is retried in
     * the background, and the refresh that follows shows the notice.
     */
    private suspend fun revoke(accountId: String, pkg: String) {
        withContext(NonCancellable) {
            val controller = ApiBridge.controller(applicationContext)
            if (controller == null) approvals.revoke(accountId, pkg) else controller.revokeApp(accountId, pkg)
        }
    }

    /** Sweeps the pending revokes again (in [refresh]); the notice stays until none is left. */
    private fun onRetry() {
        if (accountId == null || ui.retrying) return
        ui = ui.copy(retrying = true)
        lifecycleScope.launch {
            try {
                refresh()
            } finally {
                ui = ui.copy(retrying = false)
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun AccessContent(
        state: UiState,
        onOpen: (AppRow) -> Unit,
        onRetry: () -> Unit,
        onBack: () -> Unit
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = colorResource(id = R.color.background_primary),
            contentWindowInsets = WindowInsets(0.dp),
            topBar = { BridgeTopBar(stringResource(Loc.string.api_bridge_connected_apps), onBack) }
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    stringResource(Loc.string.api_bridge_intro),
                    Modifier.widthIn(max = contentWidthDp()).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    style = BodyCalloutRegular,
                    color = colorResource(R.color.text_secondary)
                )
                // Above the list, so it stays visible when revoking the last app empties it.
                if (state.revokeIncomplete) {
                    RevokeNotice(retrying = state.retrying, onRetry = onRetry)
                }
                when {
                    state.loading -> CircularProgressIndicator(
                        Modifier.padding(top = 48.dp),
                        color = colorResource(R.color.glyph_active)
                    )
                    state.error != null -> EmptyState(
                        modifier = Modifier.padding(top = 48.dp).widthIn(max = contentWidthDp()),
                        title = stringResource(Loc.string.api_bridge_unavailable),
                        description = stringResource(state.error),
                        icon = R.drawable.ic_popup_alert_56
                    )
                    state.rows.isEmpty() -> EmptyState(
                        modifier = Modifier.padding(top = 48.dp).widthIn(max = contentWidthDp()),
                        title = stringResource(Loc.string.api_bridge_empty_title),
                        description = stringResource(Loc.string.api_bridge_empty_description),
                        icon = R.drawable.ic_popup_lock_56
                    )
                    else -> LazyColumn(
                        Modifier
                            .widthIn(max = contentWidthDp())
                            .fillMaxSize()
                            .padding(horizontal = 16.dp)
                    ) {
                        item {
                            Section(title = stringResource(Loc.string.api_bridge_apps_with_access), textPaddingStart = 0.dp)
                        }
                        items(state.rows, key = { it.approval.packageName }) { row ->
                            ApprovalCard(row, busy = row.approval.packageName in state.busy, onOpen)
                            Spacer(Modifier.height(8.dp))
                        }
                        item {
                            Text(
                                stringResource(Loc.string.api_bridge_footer),
                                Modifier.padding(top = 8.dp, bottom = 24.dp),
                                style = Caption1Regular,
                                color = colorResource(R.color.text_secondary)
                            )
                        }
                    }
                }
            }
        }
    }

    /** A neutral card: a key that is still alive is worth a Retry, not an alarm. */
    @Composable
    private fun RevokeNotice(retrying: Boolean, onRetry: () -> Unit) {
        Column(
            Modifier
                .widthIn(max = contentWidthDp())
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .border(
                    shape = RoundedCornerShape(16.dp),
                    width = 0.5.dp,
                    color = colorResource(id = R.color.shape_primary)
                )
                .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 4.dp)
        ) {
            Text(
                stringResource(Loc.string.api_bridge_disconnect_notice),
                style = BodyCalloutRegular,
                color = colorResource(R.color.text_primary)
            )
            Text(
                stringResource(Loc.string.api_bridge_retry),
                Modifier
                    .align(Alignment.End)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = !retrying, role = Role.Button, onClick = onRetry)
                    .padding(horizontal = 8.dp, vertical = 12.dp)
                    .testTag(RETRY_TAG),
                style = BodyCalloutMedium,
                color = colorResource(if (retrying) R.color.text_tertiary else R.color.text_primary)
            )
        }
    }

    /** One app, drawn as a bordered settings item like the ones in space settings. */
    @Composable
    private fun ApprovalCard(row: AppRow, busy: Boolean, onOpen: (AppRow) -> Unit) {
        val a = row.approval
        val shape = RoundedCornerShape(16.dp)
        Row(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .border(shape = shape, width = 0.5.dp, color = colorResource(id = R.color.shape_primary))
                .clickable(enabled = !busy, role = Role.Button) { onOpen(row) }
                .testTag(appTag(a.packageName))
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            row.icon?.let {
                Image(it, contentDescription = null, modifier = Modifier.size(ICON_DP.dp))
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(row.label, style = PreviewTitle1Regular, color = colorResource(R.color.text_primary))
                Text(
                    status(row),
                    style = Caption1Regular,
                    color = colorResource(R.color.text_secondary)
                )
                Text(
                    joinParts(a.packageName, ConsentState.shortCert(a.certSha256)),
                    style = Caption1Regular,
                    color = colorResource(R.color.text_secondary)
                )
            }
            Spacer(Modifier.width(8.dp))
            // While its revoke runs, progress takes the chevron's place.
            if (busy) {
                CircularProgressIndicator(
                    Modifier.size(20.dp).testTag(busyTag(a.packageName)),
                    color = colorResource(R.color.glyph_active),
                    strokeWidth = 2.dp
                )
            } else {
                Image(
                    painter = painterResource(R.drawable.ic_arrow_forward),
                    contentDescription = null,
                    modifier = Modifier.testTag(chevronTag(a.packageName))
                )
            }
        }
    }

    /**
     * "Read and edit · All channels · Last used today"; Last used is left out while unknown.
     * Not remembered: "today" is read against the clock at each composition.
     */
    @Composable
    private fun status(row: AppRow): String {
        val res = LocalContext.current.resources
        val now = clock.instant()
        val lastUsed = lastUsedLabel(row.lastUsedAt, now, clock.zone, res, LocalConfiguration.current.locales[0])
        return joinParts(accessSummary(row.approval), lastUsed)
    }

    companion object {
        private const val TAG = "ConnectedApps"
        private const val KEY_DETAIL = "detail_for"
        private const val ICON_DP = 40

        internal const val RETRY_TAG = "retry"

        internal fun appTag(pkg: String) = "app:$pkg"
        internal fun detailTag(pkg: String) = "detail:$pkg"
        internal fun revokeTag(pkg: String) = "revoke:$pkg"
        internal fun busyTag(pkg: String) = "busy:$pkg"
        internal fun chevronTag(pkg: String) = "chevron:$pkg"
        internal const val CHANGE_TAG = "change"
        internal const val CHANGE_PROGRESS_TAG = "change-progress"
        internal const val SAVE_TAG = "save"

        /** How long a Save that widens access waits; see [com.anytypeio.anytype.apibridge.consent.ArmAfterDelay]. */
        @VisibleForTesting
        @Volatile
        internal var armDelayMs: Long = ARM_DELAY_MS

        /** Reads "today" for Last used. */
        @VisibleForTesting
        @Volatile
        internal var clock: Clock = Clock.systemDefaultZone()

        @VisibleForTesting
        internal fun resetForTest() {
            armDelayMs = ARM_DELAY_MS
            clock = Clock.systemDefaultZone()
        }
    }
}

/** "Read and edit · All channels", or "Only read · 2 channels". */
@Composable
internal fun accessSummary(a: Approval): String {
    val access = stringResource(
        if (a.access == Access.READ_WRITE) Loc.string.api_bridge_access_read_write
        else Loc.string.api_bridge_access_read_only
    )
    val grant = if (a.grant.allSpaces) {
        stringResource(Loc.string.api_bridge_all_channels)
    } else {
        val n = a.grant.spaceIds.size
        pluralStringResource(Loc.plurals.api_bridge_channel_count, n, n)
    }
    return joinParts(access, grant)
}

/** The bridge screens' top bar: Back on the start, the title centered. */
@Composable
internal fun BridgeTopBar(title: String, onBack: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .height(48.dp)
    ) {
        Box(
            Modifier
                .width(56.dp)
                .fillMaxHeight()
                .noRippleThrottledClickable { onBack() },
            contentAlignment = Alignment.Center
        ) {
            Image(
                painter = painterResource(R.drawable.ic_default_top_back),
                contentDescription = stringResource(Loc.string.content_desc_back_button)
            )
        }
        Text(
            title,
            Modifier.align(Alignment.Center).padding(horizontal = 56.dp),
            style = Title1,
            color = colorResource(id = R.color.text_primary),
            maxLines = 1
        )
    }
}

/**
 * "Last used today", "Last used yesterday", "Last used <medium date>" or "Not used yet", by the
 * calendar days of [zone]; null when the last use is unknown ([lastUsedAtSec] null). A last use
 * after [now] (another clock ahead) reads as today. The date follows [locale].
 */
internal fun lastUsedLabel(
    lastUsedAtSec: Long?,
    now: Instant,
    zone: ZoneId,
    res: Resources,
    locale: Locale = res.configuration.locales[0]
): String? {
    if (lastUsedAtSec == null) return null
    if (lastUsedAtSec <= 0) return res.getString(Loc.string.api_bridge_not_used_yet)
    val today = now.atZone(zone).toLocalDate()
    val day = Instant.ofEpochSecond(lastUsedAtSec).atZone(zone).toLocalDate()
    return when {
        !day.isBefore(today) -> res.getString(Loc.string.api_bridge_last_used_today)
        day == today.minusDays(1) -> res.getString(Loc.string.api_bridge_last_used_yesterday)
        else -> res.getString(
            Loc.string.api_bridge_last_used_on,
            DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(day)
        )
    }
}
