package com.anytypeio.anytype.apibridge.access

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.anytypeio.anytype.apibridge.Access
import com.anytypeio.anytype.apibridge.AccountStartException
import com.anytypeio.anytype.apibridge.ApiBridge
import com.anytypeio.anytype.apibridge.AppApprovals
import com.anytypeio.anytype.apibridge.ApprovalsRule
import com.anytypeio.anytype.apibridge.BlockingApprovals
import com.anytypeio.anytype.apibridge.Approval
import com.anytypeio.anytype.apibridge.FlakyDataStore
import com.anytypeio.anytype.apibridge.GatewayApp
import com.anytypeio.anytype.apibridge.Grant
import com.anytypeio.anytype.apibridge.KeyNames
import com.anytypeio.anytype.apibridge.MAX_LABEL_CHARS
import com.anytypeio.anytype.localization.R as Loc
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ConnectedAppsActivityTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val files = ApprovalsRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var approvals: BlockingApprovals

    private val gateway = FakeGateway()

    @Before
    fun setUp() {
        ApiBridge.resetForTest()
        ApiBridge.approvalsOverride = files.approvals
        approvals = BlockingApprovals(files.approvals)
        shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
            .grantPermissions(android.Manifest.permission.HIDE_OVERLAY_WINDOWS)
    }

    @After
    fun tearDown() {
        ApiBridge.resetForTest()
        ConnectedAppsActivity.resetForTest()
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_UNSPECIFIED)
    }

    private fun approval(pkg: String, account: String = "A", grant: Grant = Grant.ALL) =
        Approval(account, pkg, CERT, Access.READ_WRITE, grant, APPROVED_AT)

    private fun app(pkg: String, hash: String) = GatewayApp(hash, KeyNames.name(pkg, CERT), "k", 1, 0)

    private fun launch(): ActivityScenario<ConnectedAppsActivity> =
        ActivityScenario.launch(Intent(context, ConnectedAppsActivity::class.java))

    private fun awaitText(text: String) = compose.waitUntil(5_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitGone(text: String) = compose.waitUntil(5_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isEmpty()
    }

    private fun awaitCond(cond: () -> Boolean) = compose.waitUntil(5_000) {
        shadowOf(Looper.getMainLooper()).idle()
        cond()
    }

    @Test
    fun listsApprovalsOfRunningAccount() {
        approvals.approve(approval("com.one"))
        approvals.approve(approval("com.two", grant = Grant(false, listOf("s1", "s2"))))
        approvals.approve(approval("com.other", account = "B"))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText("com.one")
        awaitText("com.two")
        val readWrite = str(Loc.string.api_bridge_access_read_write)
        val never = str(Loc.string.api_bridge_not_used_yet)
        awaitExact("$readWrite · ${str(Loc.string.api_bridge_all_channels)} · $never")
        val twoSpaces = context.resources.getQuantityString(Loc.plurals.api_bridge_channel_count, 2, 2)
        awaitExact("$readWrite · $twoSpaces · $never")
        awaitText("0123 4567 89ab cdef")
        assertTrue(compose.onAllNodes(hasText("com.other", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun startsAccountWhenNotRunning() {
        approvals.approve(approval("com.one"))
        val launcher = FakeLauncher(running = null)
        ApiBridge.install(gateway, launcher, NoSpaces)
        launch()
        awaitText("com.one")
        assertEquals(1, launcher.started)
    }

    @Test
    fun emptyState() {
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText(str(Loc.string.api_bridge_empty_title))
        awaitText(str(Loc.string.api_bridge_empty_description))
    }

    @Test
    fun notSignedInShowsGenericError() {
        val launcher = FakeLauncher(running = null).apply {
            fail = AccountStartException(AccountStartException.NOT_LOGGED_IN, "secret detail")
        }
        ApiBridge.install(gateway, launcher, NoSpaces)
        launch()
        awaitText(str(Loc.string.api_bridge_sign_in_first))
        assertTrue(compose.onAllNodes(hasText("secret detail", substring = true)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun bridgeNotInstalledDoesNotCrash() {
        launch()
        awaitText(str(Loc.string.api_bridge_not_ready))
    }

    @Test
    fun revokeRemovesApprovalAndKeys() {
        approvals.approve(approval("com.one"))
        approvals.approve(approval("com.two"))
        // com.two's key was minted after its approval: nothing of it is pending revocation.
        approvals.clearPendingRevoke("A", "com.two")
        gateway.apps.add(app("com.one", "h1"))
        gateway.apps.add(app("com.one", "h1b").copy(appName = KeyNames.prefix("com.one") + "old"))
        gateway.apps.add(app("com.two", "h2"))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText("com.one")
        disconnect("com.one")
        awaitGone("com.one")
        awaitCond { "com.one" !in approvals.pendingRevokes("A") }
        assertNull(approvals.find("A", "com.one"))
        assertEquals(setOf("h1", "h1b"), gateway.revoked.toSet())
        assertTrue(compose.onAllNodes(hasText(notice)).fetchSemanticsNodes().isEmpty())
        assertEquals("com.two", approvals.find("A", "com.two")?.packageName)
        assertTrue(gateway.apps.any { it.appHash == "h2" })
    }

    @Test
    fun revokeWhileGatewayFailsKeepsPending() {
        approvals.approve(approval("com.one"))
        approvals.clearPendingRevoke("A", "com.one")
        gateway.apps.add(app("com.one", "h1"))
        gateway.failRevoke = true
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText("com.one")
        disconnect("com.one")
        awaitGone("com.one")
        awaitText(notice)
        assertNull(approvals.find("A", "com.one"))
        assertEquals(setOf("com.one"), approvals.pendingRevokes("A"))
    }

    @Test
    fun revokeWhenAccountNotRunningKeepsPendingAndSkipsGateway() {
        approvals.approve(approval("com.one"))
        approvals.clearPendingRevoke("A", "com.one")
        gateway.apps.add(app("com.one", "h1"))
        val launcher = FakeLauncher()
        ApiBridge.install(gateway, launcher, NoSpaces)
        launch()
        awaitText("com.one")
        launcher.running = null
        disconnect("com.one")
        awaitGone("com.one")
        assertTrue(gateway.revoked.isEmpty())
        assertEquals(setOf("com.one"), approvals.pendingRevokes("A"))
        // No key is usable while the account is stopped: nothing to warn about.
        assertTrue(compose.onAllNodes(hasText(notice)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun uninstalledPackageShowsPackageNameAndInstalledShowsLabel() {
        val pm = shadowOf(context.packageManager)
        pm.installPackage(android.content.pm.PackageInfo().apply {
            packageName = "com.one"
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = "com.one"
                labelRes = 0
                nonLocalizedLabel = "App One"
            }
        })
        approvals.approve(approval("com.one"))
        approvals.approve(approval("com.gone"))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText("App One")
        awaitText("com.gone")
        assertTrue(compose.onAllNodes(hasTestTag(ConnectedAppsActivity.appTag("com.gone"))).fetchSemanticsNodes().size == 1)
    }

    /**
     * Back or a rotation right after the tap must not skip the revoke: the approval goes and the
     * key is revoked although the screen is gone before the revoke is done.
     */
    @Test
    fun revokeCompletesAfterLeavingTheScreen() {
        approvals.approve(approval("com.one"))
        // Only the screen's revoke may revoke h1: nothing is pending before it.
        approvals.clearPendingRevoke("A", "com.one")
        gateway.apps.add(app("com.one", "h1"))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        val scenario = launch()
        awaitText("com.one")
        // The key revoke cannot finish before the screen is gone.
        val listing = java.util.concurrent.CountDownLatch(1)
        gateway.listGate = listing
        disconnect("com.one")
        scenario.close()
        listing.countDown()
        val deadline = System.currentTimeMillis() + 5_000
        while (approvals.find("A", "com.one") != null || "h1" !in gateway.revoked) {
            check(System.currentTimeMillis() < deadline) { "the revoke was dropped" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    /** Without a controller (bridge not installed) leaving the screen still drops the approval. */
    @Test
    fun revokeWithoutControllerCompletesAfterLeavingTheScreen() {
        approvals.approve(approval("com.one"))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        val scenario = launch()
        awaitText("com.one")
        // The controller only exists once the bridge is installed; drop it after loading.
        ApiBridge.resetForTest()
        disconnect("com.one")
        scenario.close()
        val deadline = System.currentTimeMillis() + 5_000
        while (approvals.find("A", "com.one") != null) {
            check(System.currentTimeMillis() < deadline) { "the revoke was dropped" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    /** A later revoke that completes sweeps the earlier one too, and clears the notice. */
    @Test
    fun noticeClearsWhenALaterRevokeCompletes() {
        approvals.approve(approval("com.one"))
        approvals.approve(approval("com.two"))
        approvals.clearPendingRevoke("A", "com.one")
        approvals.clearPendingRevoke("A", "com.two")
        gateway.apps.add(app("com.one", "h1"))
        gateway.apps.add(app("com.two", "h2"))
        gateway.failRevoke = true
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText("com.one")
        disconnect("com.one")
        awaitText(notice)
        gateway.failRevoke = false
        disconnect("com.two")
        awaitGone("com.two")
        awaitGone(notice)
    }

    @Test
    fun rowShowsStatusWithLastUsed() {
        // A fixed clock: "today" must not turn into "yesterday" at midnight during the test.
        val now = java.time.Instant.parse("2026-06-15T12:00:00Z")
        val zone = java.time.ZoneOffset.UTC
        ConnectedAppsActivity.clock = java.time.Clock.fixed(now, zone)
        approvals.approve(approval("com.one"))
        approvals.approve(approval("com.two", grant = Grant(false, listOf("s1"))).copy(access = Access.READ_ONLY))
        // Keys minted after the approvals: nothing is pending revocation.
        approvals.clearPendingRevoke("A", "com.one")
        approvals.clearPendingRevoke("A", "com.two")
        gateway.apps.add(app("com.one", "h1").copy(lastUsedAt = now.epochSecond - 3_600))
        gateway.apps.add(app("com.two", "h2").copy(lastUsedAt = 1_700_000_000))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        val readWrite = str(Loc.string.api_bridge_access_read_write)
        awaitExact("$readWrite · ${str(Loc.string.api_bridge_all_channels)} · ${str(Loc.string.api_bridge_last_used_today)}")
        val oneSpace = context.resources.getQuantityString(Loc.plurals.api_bridge_channel_count, 1, 1)
        val date = java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
            .format(java.time.Instant.ofEpochSecond(1_700_000_000).atZone(zone))
        awaitExact("${str(Loc.string.api_bridge_access_read_only)} · $oneSpace · ${str(Loc.string.api_bridge_last_used_on, date)}")
    }

    /** While its revoke runs, the row shows progress in place of the chevron. */
    @Test
    fun rowShowsProgressWhileRevoking() {
        approvals.approve(approval("com.one"))
        approvals.clearPendingRevoke("A", "com.one")
        gateway.apps.add(app("com.one", "h1"))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText("com.one")
        // Inside the clickable card: only the unmerged tree has the tags.
        fun tagged(tag: String) = compose.onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        awaitCond { tagged(ConnectedAppsActivity.chevronTag("com.one")) }
        assertTrue(!tagged(ConnectedAppsActivity.busyTag("com.one")))
        val listing = java.util.concurrent.CountDownLatch(1)
        gateway.listGate = listing
        disconnect("com.one")
        awaitCond { tagged(ConnectedAppsActivity.busyTag("com.one")) }
        assertTrue(!tagged(ConnectedAppsActivity.chevronTag("com.one")))
        listing.countDown()
        awaitGone("com.one")
    }

    /** A rotation keeps the detail open. */
    @Test
    fun detailSurvivesRecreation() {
        approvals.approve(approval("com.one"))
        approvals.approve(approval("com.two"))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        val scenario = launch()
        awaitText("com.one")
        compose.onNodeWithTag(ConnectedAppsActivity.appTag("com.one")).performClick()
        awaitTag(ConnectedAppsActivity.detailTag("com.one"))
        scenario.recreate()
        awaitTag(ConnectedAppsActivity.detailTag("com.one"))
        awaitTagGone(ConnectedAppsActivity.appTag("com.two"))
    }

    /** When the keys can't be listed, the row leaves Last used out rather than guess. */
    @Test
    fun rowOmitsLastUsedWhenUnknown() {
        approvals.approve(approval("com.one"))
        gateway.failList = true
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitExact("${str(Loc.string.api_bridge_access_read_write)} · ${str(Loc.string.api_bridge_all_channels)}")
    }

    @Test
    fun introShown() {
        approvals.approve(approval("com.one"))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText("com.one")
        awaitText(str(Loc.string.api_bridge_intro))
    }

    @Test
    fun introShownWhenEmpty() {
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText(str(Loc.string.api_bridge_empty_title))
        awaitText(str(Loc.string.api_bridge_intro))
    }

    @Test
    fun tappingRowOpensDetail() {
        installApp("com.one", "App One")
        approvals.approve(approval("com.one"))
        approvals.approve(approval("com.two"))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        val scenario = launch()
        awaitText("App One")
        compose.onNodeWithTag(ConnectedAppsActivity.appTag("com.one")).performClick()
        awaitTag(ConnectedAppsActivity.detailTag("com.one"))
        awaitText("App One")
        // The list is gone while the detail shows.
        awaitTagGone(ConnectedAppsActivity.appTag("com.two"))
        assertTrue(compose.onAllNodes(hasText(str(Loc.string.api_bridge_intro))).fetchSemanticsNodes().isEmpty())
        // System Back returns to the list rather than leaving the screen.
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        awaitTag(ConnectedAppsActivity.appTag("com.two"))
        awaitTagGone(ConnectedAppsActivity.detailTag("com.one"))
        scenario.onActivity { assertTrue(!it.isFinishing) }
    }

    /**
     * Disconnecting from the detail while the key revoke fails: the detail closes and the list
     * shows the notice with Retry. Retry, with the gateway working again, sweeps the key and
     * hides the notice.
     */
    @Test
    fun disconnectFailureShowsNoticeWithRetry() {
        approvals.approve(approval("com.one"))
        approvals.clearPendingRevoke("A", "com.one")
        gateway.apps.add(app("com.one", "h1"))
        gateway.failRevoke = true
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText("com.one")
        disconnect("com.one")
        awaitTagGone(ConnectedAppsActivity.detailTag("com.one"))
        awaitText(notice)
        awaitText(str(Loc.string.api_bridge_retry))
        assertEquals(setOf("com.one"), approvals.pendingRevokes("A"))
        gateway.failRevoke = false
        compose.onNodeWithTag(ConnectedAppsActivity.RETRY_TAG).performClick()
        awaitGone(notice)
        assertEquals(emptySet(), approvals.pendingRevokes("A"))
        assertEquals(listOf("h1"), gateway.revoked.toList())
    }

    /** A key still queued for revocation shows the notice as soon as the screen opens. */
    @Test
    fun noticeShowsOnOpenWhileARevokeIsPending() {
        approvals.approve(approval("com.one"))
        approvals.revoke("A", "com.one")
        gateway.apps.add(app("com.one", "h1"))
        gateway.failRevoke = true
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText(notice)
        assertEquals(setOf("com.one"), approvals.pendingRevokes("A"))
    }

    /** Opening the screen sweeps what is queued; a sweep that works shows no notice. */
    @Test
    fun openingSweepsPendingRevokes() {
        approvals.approve(approval("com.one"))
        approvals.revoke("A", "com.one")
        gateway.apps.add(app("com.one", "h1"))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitCond { approvals.pendingRevokes("A").isEmpty() }
        assertEquals(listOf("h1"), gateway.revoked.toList())
        assertTrue(compose.onAllNodes(hasText(notice)).fetchSemanticsNodes().isEmpty())
    }

    /** Once the account stops, its keys are unusable: Retry clears the notice. */
    @Test
    fun retryWithAccountStoppedClearsNotice() {
        approvals.approve(approval("com.one"))
        approvals.clearPendingRevoke("A", "com.one")
        gateway.apps.add(app("com.one", "h1"))
        gateway.failRevoke = true
        val launcher = FakeLauncher()
        ApiBridge.install(gateway, launcher, NoSpaces)
        launch()
        awaitText("com.one")
        disconnect("com.one")
        awaitText(notice)
        launcher.running = null
        compose.onNodeWithTag(ConnectedAppsActivity.RETRY_TAG).performClick()
        awaitGone(notice)
        assertEquals(setOf("com.one"), approvals.pendingRevokes("A"))
    }

    /**
     * The approval is gone but the revoke threw after that: the app is disconnected, so the
     * toast says so, and the queued revoke shows the notice.
     */
    @Test
    fun disconnectThatThrowsAfterRemovalStillSaysDisconnected() {
        val flaky = FlakyDataStore(files.dataStore)
        val store = AppApprovals(flaky)
        ApiBridge.approvalsOverride = store
        val blocking = BlockingApprovals(store)
        blocking.approve(approval("com.one"))
        blocking.clearPendingRevoke("A", "com.one")
        gateway.apps.add(app("com.one", "h1"))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText("com.one")
        flaky.failReadsAfterUpdate = 1
        disconnect("com.one")
        awaitCond { ShadowToast.getTextOfLatestToast() == str(Loc.string.api_bridge_disconnected, "com.one") }
        awaitGone("com.one")
        assertNull(blocking.find("A", "com.one"))
        // The revoke did throw after the approval was removed.
        assertEquals(1, flaky.failedReads.get())
    }

    /** The approval could not be removed: the toast says it failed, and the app stays. */
    @Test
    fun disconnectThatCannotRemoveTheApprovalSaysItFailed() {
        val flaky = FlakyDataStore(files.dataStore)
        val store = AppApprovals(flaky)
        ApiBridge.approvalsOverride = store
        val blocking = BlockingApprovals(store)
        blocking.approve(approval("com.one"))
        blocking.clearPendingRevoke("A", "com.one")
        gateway.apps.add(app("com.one", "h1"))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText("com.one")
        flaky.failUpdates = true
        disconnect("com.one")
        awaitCond { ShadowToast.getTextOfLatestToast() == str(Loc.string.api_bridge_something_went_wrong) }
        awaitTag(ConnectedAppsActivity.appTag("com.one"))
        assertEquals("com.one", blocking.find("A", "com.one")?.packageName)
        assertTrue(gateway.revoked.isEmpty())
    }

    /** A Retry that fails again keeps the notice. */
    @Test
    fun retryThatFailsKeepsNotice() {
        approvals.approve(approval("com.one"))
        approvals.clearPendingRevoke("A", "com.one")
        gateway.apps.add(app("com.one", "h1"))
        gateway.failRevoke = true
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText("com.one")
        disconnect("com.one")
        awaitText(notice)
        val sweeps = gateway.listCalls.get()
        compose.onNodeWithTag(ConnectedAppsActivity.RETRY_TAG).performClick()
        // The sweep ran (it lists the keys) and failed again.
        awaitCond { gateway.listCalls.get() > sweeps && compose.onAllNodes(hasTestTag(ConnectedAppsActivity.RETRY_TAG)).fetchSemanticsNodes().isNotEmpty() }
        awaitText(notice)
        assertEquals(setOf("com.one"), approvals.pendingRevokes("A"))
    }

    @Test
    fun windowIsSecureWithOverlaysHidden() {
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch().onActivity {
            val attrs = it.window.attributes
            assertTrue(attrs.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
            // Hidden APIs: the flag that setHideOverlayWindows(true) sets.
            val params = android.view.WindowManager.LayoutParams::class.java
            val hide = params.getField("SYSTEM_FLAG_HIDE_NON_SYSTEM_OVERLAY_WINDOWS").getInt(null)
            assertTrue(params.getField("privateFlags").getInt(attrs) and hide != 0)
        }
    }

    /** Anytype's in-app Light/Dark setting goes through AppCompatDelegate. */
    @Test
    fun followsTheAppNightMode() {
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES)
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch().onActivity {
            val night = it.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
            assertEquals(android.content.res.Configuration.UI_MODE_NIGHT_YES, night)
        }
    }

    /** The label is the other app's: only its first line shows, trimmed, and only a bounded length of it. */
    @Test
    fun labelIsSanitized() {
        // Read as HTML, as the system reads app labels: a raw newline is whitespace, and the
        // label ends at its first line break.
        installApp("com.one", "  Evil\nApp<br>Injected line")
        installApp("com.two", "L".repeat(5_000))
        approvals.approve(approval("com.one"))
        approvals.approve(approval("com.two"))
        ApiBridge.install(gateway, FakeLauncher(), NoSpaces)
        launch()
        awaitText("Evil App")
        assertTrue(compose.onAllNodes(hasText("Evil App")).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(hasText("Injected", substring = true)).fetchSemanticsNodes().isEmpty())
        awaitText("LLLL")
        val long = compose.onAllNodes(hasText("LLLL", substring = true)).fetchSemanticsNodes()
            .flatMap { it.config[androidx.compose.ui.semantics.SemanticsProperties.Text] }
            .map { it.text }
        assertTrue(long.isNotEmpty() && long.all { it.length <= MAX_LABEL_CHARS }, "label not bounded: ${long.map { it.length }}")
    }

    private fun installApp(pkg: String, label: String) {
        shadowOf(context.packageManager).installPackage(android.content.pm.PackageInfo().apply {
            packageName = pkg
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = pkg
                labelRes = 0
                nonLocalizedLabel = label
            }
        })
    }

    private fun str(id: Int, vararg args: Any): String = context.getString(id, *args)

    private val notice get() = str(Loc.string.api_bridge_disconnect_notice)

    private fun awaitExact(text: String) = compose.waitUntil(5_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitTag(tag: String) = compose.waitUntil(5_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitTagGone(tag: String) = compose.waitUntil(5_000) {
        shadowOf(Looper.getMainLooper()).idle()
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty()
    }

    /** Opens the app's detail, taps Disconnect there, and confirms. */
    private fun disconnect(pkg: String) {
        compose.onNodeWithTag(ConnectedAppsActivity.appTag(pkg)).performClick()
        awaitTag(ConnectedAppsActivity.revokeTag(pkg))
        compose.onNodeWithTag(ConnectedAppsActivity.revokeTag(pkg)).performScrollTo().performClick()
        val confirm = str(Loc.string.api_bridge_disconnect)
        awaitExact(confirm)
        compose.onNodeWithText(confirm).performClick()
    }

    private companion object {
        const val CERT = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        const val APPROVED_AT = 1_700_000_000_000
    }
}
