package com.anytypeio.anytype.apibridge.access

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.anytypeio.anytype.apibridge.Access
import com.anytypeio.anytype.apibridge.ApiBridge
import com.anytypeio.anytype.apibridge.ApprovalsRule
import com.anytypeio.anytype.apibridge.Approval
import com.anytypeio.anytype.apibridge.BlockingApprovals
import com.anytypeio.anytype.apibridge.GatewayApp
import com.anytypeio.anytype.apibridge.Grant
import com.anytypeio.anytype.apibridge.KeyNames
import com.anytypeio.anytype.apibridge.SpaceRef
import com.anytypeio.anytype.localization.R as Loc
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppDetailTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val files = ApprovalsRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var approvals: BlockingApprovals
    private val gateway = FakeGateway()
    private val spaces = FakeSpaces(listOf(SpaceRef("s1", "Work"), SpaceRef("s2", "Home")))

    @Before
    fun setUp() {
        ApiBridge.resetForTest()
        ConnectedAppsActivity.resetForTest()
        ConnectedAppsActivity.armDelayMs = 0
        ApiBridge.approvalsOverride = files.approvals
        approvals = BlockingApprovals(files.approvals)
        shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
            .grantPermissions(android.Manifest.permission.HIDE_OVERLAY_WINDOWS)
        shadowOf(context.packageManager).installPackage(android.content.pm.PackageInfo().apply {
            packageName = PKG
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = PKG
                labelRes = 0
                nonLocalizedLabel = "Foo"
            }
        })
    }

    @After
    fun tearDown() {
        ApiBridge.resetForTest()
        ConnectedAppsActivity.resetForTest()
    }

    // --- widens ---

    @Test
    fun widensTruthTable() {
        val s1s2 = Grant(false, listOf("s1", "s2"))
        val s1 = Grant(false, listOf("s1"))
        val rw = Access.READ_WRITE
        val ro = Access.READ_ONLY
        // Narrower channels.
        assertFalse(s1.widens(s1s2, rw, rw))
        assertFalse(s1.widens(Grant.ALL, rw, rw))
        // Adding a channel.
        assertTrue(s1s2.widens(s1, rw, rw))
        assertTrue(Grant(false, listOf("s2")).widens(s1, rw, rw))
        // All channels on.
        assertTrue(Grant.ALL.widens(s1s2, rw, rw))
        // Read only to read and edit, and back.
        assertTrue(s1.widens(s1, rw, ro))
        assertFalse(s1.widens(s1, ro, rw))
        // Nothing changed.
        assertFalse(Grant.ALL.widens(Grant.ALL, rw, rw))
        assertFalse(s1s2.widens(Grant(false, listOf("s2", "s1")), ro, ro))
    }

    // --- detail ---

    @Test
    fun detailShowsSummaryDatesAndCaption() {
        approve(Grant(false, listOf("s1")))
        gateway.apps.add(key(lastUsedAt = 0))
        val scenario = launch()
        openDetail()
        val oneChannel = context.resources.getQuantityString(Loc.plurals.api_bridge_channel_count, 1, 1)
        awaitExact("${str(Loc.string.api_bridge_access_read_write)} · $oneChannel")
        awaitExact(str(Loc.string.api_bridge_change))
        awaitExact(str(Loc.string.api_bridge_not_used_yet))
        val date = java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
            .format(java.time.Instant.ofEpochMilli(APPROVED_AT).atZone(java.time.ZoneId.systemDefault()))
        awaitExact(str(Loc.string.api_bridge_connected_on, date))
        awaitExact("$PKG · 0123 4567 89ab cdef")
        awaitExact(str(Loc.string.api_bridge_disconnect_app, "Foo"))
        scenario.onActivity {
            assertTrue(it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        }
    }

    // --- change access ---

    @Test
    fun changeAccessSavesAndToasts() {
        approve(Grant(false, listOf("s1", "s2")))
        gateway.apps.add(key())
        launch()
        openDetail()
        openChange()
        // Narrowing: drop Home, read only.
        channel("s2").performScrollTo().performClick()
        compose.onNodeWithText(str(Loc.string.api_bridge_access_read_only)).performScrollTo().performClick()
        clickSave()
        awaitCond { gateway.updates.isNotEmpty() }
        assertEquals(listOf(Triple("h1", false, listOf("s1"))), gateway.updates.toList())
        awaitCond { ShadowToast.getTextOfLatestToast() == str(Loc.string.api_bridge_access_updated) }
        val a = assertNotNull(approvals.find("A", PKG))
        assertEquals(Access.READ_ONLY, a.access)
        assertEquals(Grant(false, listOf("s1")), a.grant)
        // The sheet closed; the detail shows the new access.
        val oneChannel = context.resources.getQuantityString(Loc.plurals.api_bridge_channel_count, 1, 1)
        awaitExact("${str(Loc.string.api_bridge_access_read_only)} · $oneChannel")
        compose.onNodeWithTag(ConnectedAppsActivity.detailTag(PKG)).assertExists()
    }

    @Test
    fun saveDisabledWhenUnchanged() {
        approve(Grant(false, listOf("s1")))
        gateway.apps.add(key())
        launch()
        openDetail()
        openChange()
        save().performScrollTo().assertIsNotEnabled()
        // Changed and changed back is unchanged.
        channel("s2").performScrollTo().performClick()
        compose.waitUntil(5_000) { saveEnabled() }
        channel("s2").performScrollTo().performClick()
        compose.waitForIdle()
        save().performScrollTo().assertIsNotEnabled()
        // Nothing chosen: nothing to save either.
        channel("s1").performScrollTo().performClick()
        compose.waitForIdle()
        save().performScrollTo().assertIsNotEnabled()
        assertTrue(gateway.updates.isEmpty())
    }

    @Test
    fun wideningSaveIsArmedAfterDelay() {
        ConnectedAppsActivity.armDelayMs = 750
        approve(Grant(false, listOf("s1")), access = Access.READ_ONLY)
        gateway.apps.add(key())
        launch()
        openDetail()
        openChange()
        // Adding Home widens the grant: Save waits for the delay.
        channel("s2").performScrollTo().performClick()
        compose.waitForIdle()
        save().performScrollTo().assertIsNotEnabled()
        passArmDelay()
        compose.waitUntil(5_000) { saveEnabled() }
        clickSave()
        awaitCond { gateway.updates.isNotEmpty() }
        assertEquals(listOf(Triple("h1", false, listOf("s1", "s2"))), gateway.updates.toList())
    }

    @Test
    fun narrowingSaveNeedsNoDelay() {
        ConnectedAppsActivity.armDelayMs = 60_000
        approve(Grant(false, listOf("s1", "s2")))
        gateway.apps.add(key())
        launch()
        openDetail()
        openChange()
        channel("s2").performScrollTo().performClick()
        compose.waitUntil(5_000) { saveEnabled() }
        clickSave()
        awaitCond { gateway.updates.isNotEmpty() }
    }

    @Test
    fun obscuredTapOnWideningSaveIsIgnored() {
        approve(Grant(false, listOf("s1")))
        gateway.apps.add(key())
        launch()
        openDetail()
        openChange()
        channel("s2").performScrollTo().performClick()
        compose.waitUntil(5_000) { saveEnabled() }
        // Straight to the compose view, past the sheet root's filter: Save's own check must refuse.
        tapSave(sheetComposeView(), MotionEvent.FLAG_WINDOW_IS_OBSCURED)
        repeat(5) { idle(); Thread.sleep(10) }
        assertTrue(gateway.updates.isEmpty())
        assertEquals(Grant(false, listOf("s1")), approvals.find("A", PKG)?.grant)
        tapSave(sheetComposeView(), 0)
        awaitCond { gateway.updates.isNotEmpty() }
    }

    /**
     * Channels that fail to load are not an empty list: Change must not open a sheet with no
     * channel, where only "all channels" (wider access) could enable Save. It says so instead,
     * and a later tap loads them again.
     */
    @Test
    fun changeStaysClosedWhenChannelsFailToLoad() {
        approve(Grant(false, listOf("s1")))
        gateway.apps.add(key())
        val failing = FailingSpaces(listOf(SpaceRef("s1", "Work"), SpaceRef("s2", "Home")))
        ApiBridge.install(gateway, FakeLauncher(), failing)
        ActivityScenario.launch<ConnectedAppsActivity>(Intent(context, ConnectedAppsActivity::class.java))
        openDetail()
        awaitCond { failing.calls.get() >= 1 }
        compose.onNodeWithTag(ConnectedAppsActivity.CHANGE_TAG).performScrollTo().performClick()
        awaitCond { ShadowToast.getTextOfLatestToast() == str(Loc.string.api_bridge_something_went_wrong) }
        assertTrue(failing.calls.get() >= 2, "the tap did not load the channels again")
        assertTrue(compose.onAllNodes(hasTestTag(ConnectedAppsActivity.SAVE_TAG)).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodes(hasTestTag("all-channels")).fetchSemanticsNodes().isEmpty())
        // The directory works again: the next tap loads the channels and opens the sheet, pre-filled.
        failing.fail = false
        compose.onNodeWithTag(ConnectedAppsActivity.CHANGE_TAG).performScrollTo().performClick()
        awaitSheet()
        awaitTag(ConnectedAppsActivity.SAVE_TAG)
        // Unchanged at first; saving read only keeps Work, which proves the pre-fill.
        save().performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(str(Loc.string.api_bridge_access_read_only)).performScrollTo().performClick()
        clickSave()
        awaitCond { gateway.updates.isNotEmpty() }
        assertEquals(listOf(Triple("h1", false, listOf("s1"))), gateway.updates.toList())
    }

    /** Change waits for channels that are still loading: progress shows in its place until then. */
    @Test
    fun changeShowsProgressWhileChannelsLoad() {
        approve(Grant(false, listOf("s1")))
        gateway.apps.add(key())
        val gate = java.util.concurrent.CountDownLatch(1)
        val gated = object : com.anytypeio.anytype.apibridge.SpaceDirectory {
            override suspend fun activeSpaces(): List<SpaceRef> {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { gate.await(5, java.util.concurrent.TimeUnit.SECONDS) }
                return listOf(SpaceRef("s1", "Work"))
            }
        }
        ApiBridge.install(gateway, FakeLauncher(), gated)
        ActivityScenario.launch<ConnectedAppsActivity>(Intent(context, ConnectedAppsActivity::class.java))
        openDetail()
        compose.onNodeWithTag(ConnectedAppsActivity.CHANGE_TAG).performScrollTo().performClick()
        awaitTag(ConnectedAppsActivity.CHANGE_PROGRESS_TAG)
        compose.onNodeWithTag(ConnectedAppsActivity.revokeTag(PKG)).performScrollTo().assertIsNotEnabled()
        gate.countDown()
        awaitSheet()
        awaitTag(ConnectedAppsActivity.SAVE_TAG)
    }

    /** While a change runs, progress takes Change's place and Disconnect is disabled. */
    @Test
    fun changeShowsProgressWhileSaving() {
        approve(Grant(false, listOf("s1")))
        gateway.apps.add(key())
        launch()
        openDetail()
        openChange()
        compose.onNodeWithText(str(Loc.string.api_bridge_access_read_only)).performScrollTo().performClick()
        gateway.listGate = java.util.concurrent.CountDownLatch(1)
        clickSave()
        awaitTag(ConnectedAppsActivity.CHANGE_PROGRESS_TAG)
        compose.onNodeWithTag(ConnectedAppsActivity.revokeTag(PKG)).performScrollTo().assertIsNotEnabled()
        gateway.listGate?.countDown()
        awaitTag(ConnectedAppsActivity.CHANGE_TAG)
        awaitCond { gateway.updates.isNotEmpty() }
    }

    private class FailingSpaces(private val list: List<SpaceRef>) : com.anytypeio.anytype.apibridge.SpaceDirectory {
        @Volatile
        var fail = true
        val calls = java.util.concurrent.atomic.AtomicInteger()
        override suspend fun activeSpaces(): List<SpaceRef> {
            calls.incrementAndGet()
            if (fail) throw IllegalStateException("boom")
            return list
        }
    }

    @Test
    fun changeSheetIsSecure() {
        approve(Grant.ALL)
        launch()
        openDetail()
        openChange()
        assertTrue(sheet().window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        assertTrue(sheetRoot().filterTouchesWhenObscured)
    }

    @Test
    fun fallbackToastWhenReconnectRequired() {
        approve(Grant.ALL)
        gateway.apps.add(key())
        gateway.failUpdate = true
        launch()
        openDetail()
        openChange()
        compose.onNodeWithText(str(Loc.string.api_bridge_access_read_only)).performScrollTo().performClick()
        clickSave()
        awaitCond { ShadowToast.getTextOfLatestToast() == str(Loc.string.api_bridge_access_updated_reconnect, "Foo") }
        assertEquals(Access.READ_ONLY, approvals.find("A", PKG)?.access)
        // The old key is revoked: the app connects again under the new grant.
        awaitCond { "h1" in gateway.revoked }
    }

    /** The app was disconnected elsewhere while the sheet was open: back to the list, no toast. */
    @Test
    fun changeOfAppDisconnectedMeanwhileReturnsToList() {
        approve(Grant.ALL)
        ShadowToast.reset()
        launch()
        openDetail()
        openChange()
        compose.onNodeWithText(str(Loc.string.api_bridge_access_read_only)).performScrollTo().performClick()
        approvals.revoke("A", PKG)
        clickSave()
        awaitTagGone(ConnectedAppsActivity.detailTag(PKG))
        awaitText(str(Loc.string.api_bridge_empty_title))
        assertNull(approvals.find("A", PKG))
        assertEquals(0, ShadowToast.shownToastCount())
    }

    // --- disconnect ---

    @Test
    fun disconnectAsksForConfirmation() {
        approve(Grant.ALL)
        gateway.apps.add(key())
        launch()
        openDetail()
        tapDisconnect()
        awaitExact(str(Loc.string.api_bridge_disconnect_title, "Foo"))
        awaitExact(str(Loc.string.api_bridge_disconnect_body))
        assertTrue(sheet().window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        assertTrue(sheetRoot().filterTouchesWhenObscured)
        compose.onNodeWithText(str(Loc.string.cancel)).performClick()
        awaitGone(str(Loc.string.api_bridge_disconnect_title, "Foo"))
        compose.onNodeWithTag(ConnectedAppsActivity.detailTag(PKG)).assertExists()
        assertNotNull(approvals.find("A", PKG))
        assertTrue(gateway.revoked.isEmpty())
    }

    @Test
    fun disconnectSheetIsSecure() {
        approve(Grant.ALL)
        launch()
        openDetail()
        tapDisconnect()
        awaitExact(str(Loc.string.api_bridge_disconnect_title, "Foo"))
        assertTrue(sheet().window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
        assertTrue(sheetRoot().filterTouchesWhenObscured)
    }

    @Test
    fun confirmingDisconnectRevokesAndToasts() {
        approve(Grant.ALL)
        approvals.clearPendingRevoke("A", PKG)
        gateway.apps.add(key())
        launch()
        openDetail()
        tapDisconnect()
        awaitExact(str(Loc.string.api_bridge_disconnect))
        compose.onNodeWithText(str(Loc.string.api_bridge_disconnect)).performClick()
        awaitTagGone(ConnectedAppsActivity.detailTag(PKG))
        awaitCond { ShadowToast.getTextOfLatestToast() == str(Loc.string.api_bridge_disconnected, "Foo") }
        awaitText(str(Loc.string.api_bridge_empty_title))
        assertNull(approvals.find("A", PKG))
        assertEquals(listOf("h1"), gateway.revoked.toList())
    }

    /** An incomplete revoke still toasts: the approval is gone. The list shows the notice. */
    @Test
    fun incompleteDisconnectToastsAndShowsNotice() {
        approve(Grant.ALL)
        approvals.clearPendingRevoke("A", PKG)
        gateway.apps.add(key())
        gateway.failRevoke = true
        launch()
        openDetail()
        tapDisconnect()
        awaitExact(str(Loc.string.api_bridge_disconnect))
        compose.onNodeWithText(str(Loc.string.api_bridge_disconnect)).performClick()
        awaitText(str(Loc.string.api_bridge_disconnect_notice))
        awaitCond { ShadowToast.getTextOfLatestToast() == str(Loc.string.api_bridge_disconnected, "Foo") }
    }

    // --- helpers ---

    private fun approve(grant: Grant, access: Access = Access.READ_WRITE) {
        approvals.approve(Approval("A", PKG, CERT, access, grant, APPROVED_AT))
        // The key below was minted after the approval: nothing of it is pending revocation.
        approvals.clearPendingRevoke("A", PKG)
    }

    private fun key(lastUsedAt: Long = 0) = GatewayApp("h1", KeyNames.name(PKG, CERT), "k", 1, lastUsedAt)

    private fun launch(): ActivityScenario<ConnectedAppsActivity> {
        ApiBridge.install(gateway, FakeLauncher(), spaces)
        return ActivityScenario.launch(Intent(context, ConnectedAppsActivity::class.java))
    }

    private fun openDetail() {
        awaitTag(ConnectedAppsActivity.appTag(PKG))
        compose.onNodeWithTag(ConnectedAppsActivity.appTag(PKG)).performClick()
        awaitTag(ConnectedAppsActivity.detailTag(PKG))
    }

    /** Opens Change access and waits for its sheet, focused as the system would focus it. */
    private fun openChange() {
        awaitTag(ConnectedAppsActivity.CHANGE_TAG)
        compose.onNodeWithTag(ConnectedAppsActivity.CHANGE_TAG).performScrollTo().performClick()
        awaitSheet()
        awaitTag(ConnectedAppsActivity.SAVE_TAG)
    }

    private fun tapDisconnect() {
        compose.onNodeWithTag(ConnectedAppsActivity.revokeTag(PKG)).performScrollTo().performClick()
        awaitSheet()
    }

    private fun channel(id: String) = compose.onNodeWithTag("channel:$id")

    private fun save() = compose.onNodeWithTag(ConnectedAppsActivity.SAVE_TAG)

    private fun saveEnabled() = compose.onAllNodes(hasTestTag(ConnectedAppsActivity.SAVE_TAG) and isEnabled())
        .fetchSemanticsNodes().isNotEmpty()

    private fun clickSave() = save().performScrollTo().assertIsEnabled().performClick()

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun sheet(): ComponentDialog =
        assertNotNull(ShadowDialog.getLatestDialog() as? ComponentDialog, "no sheet")

    private fun sheetRoot(): ViewGroup = sheet().window!!.decorView as ViewGroup

    private fun sheetComposeView(): View {
        fun find(v: View): View? = when {
            v is ViewRootForTest -> v
            v is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
            else -> null
        }
        return assertNotNull(find(sheetRoot()), "no compose view in the sheet")
    }

    /** Robolectric never focuses the sheet window; this does what the system does. */
    private fun awaitSheet() {
        awaitCond { ShadowDialog.getLatestDialog()?.isShowing == true }
        sheetRoot().dispatchWindowFocusChanged(true)
        idle()
        compose.waitForIdle()
    }

    private fun passArmDelay() {
        compose.mainClock.advanceTimeBy(1_000)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
    }

    /** A tap at the centre of Save, delivered to [target] with the given MotionEvent flags. */
    private fun tapSave(target: View, flags: Int) {
        save().performScrollTo()
        val c = save().fetchSemanticsNode().boundsInRoot.center
        fun ev(action: Int, t: Long): MotionEvent {
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { x = c.x; y = c.y; pressure = 1f; size = 1f }
            return MotionEvent.obtain(
                100L, t, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
                android.view.InputDevice.SOURCE_TOUCHSCREEN, flags
            )
        }
        val down = ev(MotionEvent.ACTION_DOWN, 100L)
        val up = ev(MotionEvent.ACTION_UP, 150L)
        target.dispatchTouchEvent(down)
        target.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
        idle()
        compose.waitForIdle()
    }

    private fun str(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun awaitCond(cond: () -> Boolean) = compose.waitUntil(5_000) {
        idle()
        cond()
    }

    private fun awaitText(text: String) = awaitCond {
        compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitExact(text: String) = awaitCond {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitGone(text: String) = awaitCond {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isEmpty()
    }

    private fun awaitTag(tag: String) = awaitCond {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitTagGone(tag: String) = awaitCond {
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty()
    }

    private companion object {
        const val PKG = "com.foo"
        const val CERT = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        const val APPROVED_AT = 1_700_000_000_000
    }
}
