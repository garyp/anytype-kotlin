package com.anytypeio.anytype.apibridge

import io.anytype.apibridge.IApiBridge
import java.io.IOException
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import androidx.datastore.core.DataStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BridgeControllerTest {

    private class FakeGateway : LocalApiGateway {
        val listenCalls = mutableListOf<String>()
        val apps = mutableListOf<GatewayApp>()
        val revoked = mutableListOf<String>()
        val created = mutableListOf<Triple<String, Boolean, List<String>?>>()
        var nextPort = 40000
        var failBinds = 0
        var bindDelayMs = 0L
        var failRevoke = false
        val updates = mutableListOf<Triple<String, Boolean, List<String>?>>()
        var failUpdate = false
        private var seq = 0L

        @Synchronized
        override fun setListenAddr(addr: String): String? {
            listenCalls.add(addr)
            if (bindDelayMs > 0) Thread.sleep(bindDelayMs)
            if (addr.isEmpty()) return null
            if (failBinds > 0) {
                failBinds--
                throw IOException("bind failed")
            }
            return "127.0.0.1:${nextPort++}"
        }

        /** Runs after a listing is taken, before it is returned: the caller sees it stale. */
        @Volatile
        var onList: (() -> Unit)? = null

        override fun listApps(): List<GatewayApp> {
            val listed = apps.toList()
            onList?.invoke()
            return listed
        }

        @Volatile
        var onCreate: (() -> Unit)? = null

        override fun createApp(name: String, readWrite: Boolean, spaceIds: List<String>?): String {
            onCreate?.invoke()
            created.add(Triple(name, readWrite, spaceIds))
            return add(name).appKey.also { onCreated?.invoke() }
        }

        /** Runs before each key update. */
        @Volatile
        var onUpdate: (() -> Unit)? = null

        override fun updateApp(appHash: String, readWrite: Boolean, spaceIds: List<String>?) {
            onUpdate?.invoke()
            if (failUpdate) throw IOException("update failed")
            updates.add(Triple(appHash, readWrite, spaceIds))
        }

        /** Runs after the key exists, before the connect re-checks the approval. */
        @Volatile
        var onCreated: (() -> Unit)? = null

        override fun revokeApp(appHash: String) {
            if (failRevoke) throw IOException("revoke failed")
            revoked.add(appHash)
            apps.removeAll { it.appHash == appHash }
        }

        fun add(name: String, createdAt: Long = 100L + seq, lastUsedAt: Long = 0L): GatewayApp {
            seq++
            val app = GatewayApp("hash$seq", name, "key$seq", createdAt, lastUsedAt)
            apps.add(app)
            return app
        }
    }

    private class FakeLauncher(var account: AccountRef? = AccountRef("A", "Alice")) : AccountLauncher {
        var startCalls = 0
        var failure: AccountStartException? = null
        var accountOnStart = AccountRef("A", "Alice")

        override fun runningAccount(): AccountRef? = account

        override val accountStops: Flow<Unit> = emptyFlow()

        /** Real starts only: calls that found no running account. */
        var realStarts = 0
        var startDelayMs = 0L

        override suspend fun ensureStarted(): AccountRef {
            startCalls++
            failure?.let { throw it }
            account?.let { return it }
            realStarts++
            // A second caller racing here would start the account again.
            if (startDelayMs > 0) delay(startDelayMs)
            return accountOnStart.also { account = it }
        }
    }

    private lateinit var gateway: FakeGateway
    private lateinit var launcher: FakeLauncher
    private lateinit var approvals: AppApprovals
    private val approved = mutableMapOf<Pair<Int, String>, Approval>()

    /** False once the last client has unbound. */
    private var bound = true

    @Before
    fun setUp() {
        gateway = FakeGateway()
        launcher = FakeLauncher()
        // In memory: nothing in it dispatches, so virtual time stays deterministic, and a
        // gateway hook can block on it. AppApprovalsTest covers the file-backed store.
        approvals = AppApprovals(InMemoryDataStore(ApprovalsState()))
        approved.clear()
        bound = true
    }

    private fun approval(
        account: String = "A",
        pkg: String = "com.x",
        cert: String = "abcdef0123456789",
        access: Access = Access.READ_WRITE,
        grant: Grant = Grant.ALL
    ) = Approval(account, pkg, cert, access, grant, 5L)

    /** Approves in the store too, then clears the pending revoke so tests start clean. */
    private suspend fun approve(uid: Int, a: Approval) {
        approved[uid to a.accountId] = a
        approvals.approve(a)
        approvals.clearPendingRevoke(a.accountId, a.packageName)
    }

    /** The caller's approvals under every account, as [CallerVerifier] would verify them. */
    private val callerApprovals = CallerApprovals { uid ->
        approved.filterKeys { it.first == uid }.values.toList()
    }

    private fun TestScope.controller(dispatcher: kotlinx.coroutines.CoroutineDispatcher = StandardTestDispatcher(testScheduler)) =
        BridgeController(
            gateway = gateway,
            launcher = launcher,
            approvals = approvals,
            callerApprovals = callerApprovals,
            idle = { !bound },
            dispatcher = dispatcher,
            retryScope = backgroundScope
        )

    private val keyName = KeyNames.name("com.x", "abcdef0123456789")

    @Test
    fun revokeAppRemovesApprovalAndKeysAndClearsPending() = runTest {
        approve(1000, approval())
        gateway.add(keyName)
        gateway.add(KeyNames.prefix("com.x") + "old")
        gateway.add(KeyNames.name("com.y", "abcdef0123456789"))
        assertTrue(controller().revokeApp("A", "com.x"))
        assertEquals(listOf(KeyNames.name("com.y", "abcdef0123456789")), gateway.apps.map { it.appName })
        assertEquals(null, approvals.find("A", "com.x"))
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    @Test
    fun revokeAppKeepsPendingWhenRevokeFailsOrAccountStopped() = runTest {
        approve(1000, approval())
        gateway.add(keyName)
        gateway.failRevoke = true
        assertFalse(controller().revokeApp("A", "com.x"))
        assertEquals(setOf("com.x"), approvals.pendingRevokes("A"))
        gateway.failRevoke = false
        launcher.account = null
        // Complete: a stopped account's keys are unusable, and the next connect sweeps them.
        assertTrue(controller().revokeApp("A", "com.x"))
        assertEquals(1, gateway.apps.size)
        assertEquals(setOf("com.x"), approvals.pendingRevokes("A"))
    }

    private fun ioController() = BridgeController(
        gateway = gateway, launcher = launcher, approvals = approvals,
        callerApprovals = callerApprovals,
        idle = { false }, dispatcher = Dispatchers.IO,
        retryScope = CoroutineScope(Dispatchers.IO)
    )

    /**
     * A revoke does not wait for a connect. One that lands before the key exists is caught by
     * the connect's re-check of the approval, which revokes the new key.
     */
    @Test
    fun revokeBeforeKeyIsMintedDoesNotWaitAndLeavesNoKey() = runBlocking {
        approve(1000, approval())
        val inCreate = CountDownLatch(1)
        val release = CountDownLatch(1)
        gateway.onCreate = { inCreate.countDown(); release.await(5, TimeUnit.SECONDS) }
        val c = ioController()
        val connect = async(Dispatchers.Default) { c.connect(1000) }
        assertTrue(inCreate.await(5, TimeUnit.SECONDS))
        // Completes while the connect is still blocked minting the key.
        assertTrue(withTimeout(2_000) { c.revokeApp("A", "com.x") })
        release.countDown()
        assertEquals(BridgeController.ConnectResult.ApprovalRequired, connect.await())
        assertTrue(gateway.apps.none { it.appName.startsWith(KeyNames.prefix("com.x")) })
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    /** A revoke that lands after the key exists finds the key and revokes it itself. */
    @Test
    fun revokeAfterKeyIsMintedLeavesNoKey() = runBlocking {
        approve(1000, approval())
        val c = ioController()
        gateway.onCreated = {
            gateway.onCreated = null
            // A revoke that waited for the connect would never finish here.
            runBlocking { assertTrue(withTimeout(2_000) { c.revokeApp("A", "com.x") }) }
        }
        c.connect(1000)
        assertTrue(gateway.apps.none { it.appName.startsWith(KeyNames.prefix("com.x")) })
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    @Test
    fun approvalWithdrawnBeforeReadyRevokesKeyAndRequiresApproval() = runTest {
        // The caller check passes (stale), but the store no longer has the approval.
        approved[1000 to "A"] = approval()
        approvals.approve(approval())
        approvals.revoke("A", "com.x")
        val r = controller().connect(1000)
        assertEquals(BridgeController.ConnectResult.ApprovalRequired, r)
        // The connect's own sweep cleared the pending revoke before it minted the key; the
        // re-check queues it again, so the minted key is still revoked.
        assertEquals(1, gateway.created.size)
        assertTrue(gateway.apps.none { it.appName.startsWith(KeyNames.prefix("com.x")) })
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    @Test
    fun failedRevokeAfterWithdrawnApprovalIsRetried() = runTest {
        approve(1000, approval())
        gateway.onCreate = {
            gateway.onCreate = null
            runBlocking { approvals.revoke("A", "com.x") }
            gateway.failRevoke = true
        }
        assertEquals(BridgeController.ConnectResult.ApprovalRequired, controller().connect(1000))
        assertEquals(setOf("com.x"), approvals.pendingRevokes("A"))
        gateway.failRevoke = false
        advanceTimeBy(BridgeController.RETRY_START_MS + 1)
        runCurrent()
        assertTrue(gateway.apps.none { it.appName.startsWith(KeyNames.prefix("com.x")) })
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    @Test
    fun narrowerReapprovalDuringConnectDoesNotReturnBroaderKey() = runTest {
        approve(1000, approval())
        // While the key is minted under the broad approval, the user re-approves the same
        // package and cert with a narrower grant.
        gateway.onCreate = {
            gateway.onCreate = null
            runBlocking { approvals.approve(approval(access = Access.READ_ONLY, grant = Grant(false, listOf("s1")))) }
        }
        val r = controller().connect(1000)
        assertEquals(BridgeController.ConnectResult.ApprovalRequired, r)
        assertTrue(gateway.apps.none { it.appName.startsWith(KeyNames.prefix("com.x")) })
    }

    @Test
    fun sameApprovalWithNewDateDuringConnectStillReady() = runTest {
        approve(1000, approval())
        gateway.onCreate = {
            gateway.onCreate = null
            runBlocking { approvals.approve(approval().copy(approvedAt = 99L)) }
        }
        assertIs<BridgeController.ConnectResult.Ready>(controller().connect(1000))
    }

    @Test
    fun unapprovedCallerGetsApprovalRequiredAndNoKey() = runTest {
        val r = controller().connect(1000)
        assertEquals(BridgeController.ConnectResult.ApprovalRequired, r)
        assertTrue(gateway.created.isEmpty())
        assertTrue(gateway.listenCalls.isEmpty())
    }

    @Test
    fun coldStartStartsAccountThenBinds() = runTest {
        launcher.account = null
        approve(1000, approval())
        val r = controller().connect(1000)
        assertEquals(1, launcher.startCalls)
        assertEquals(BridgeController.ConnectResult.Ready("http://127.0.0.1:40000", "key1"), r)
        assertEquals(listOf(BridgeController.LISTEN), gateway.listenCalls)
    }

    @Test
    fun notLoggedInMapsToCode1() = runTest {
        // Only a caller approved under some account gets this far.
        approve(1000, approval())
        launcher.failure = AccountStartException(AccountStartException.NOT_LOGGED_IN, "no account")
        val r = controller().connect(1000)
        val e = assertIs<BridgeController.ConnectResult.Error>(r)
        assertEquals(IApiBridge.NOT_LOGGED_IN, e.code)
        assertTrue(gateway.listenCalls.isEmpty())
    }

    @Test
    fun liveListenerIsReused() = runTest {
        approve(1000, approval())
        val c = controller()
        val first = c.connect(1000)
        val second = c.connect(1000)
        assertEquals(first, second)
        assertEquals(1, gateway.listenCalls.size)
    }

    @Test
    fun concurrentConnectsShareOneListener() = runTest {
        approve(1000, approval())
        launcher.account = null
        launcher.startDelayMs = 200
        gateway.bindDelayMs = 300
        // Real threads so the slow bind genuinely overlaps the second connect.
        val c = controller(Dispatchers.IO)
        val a = async { c.connect(1000) }
        val b = async { c.connect(1000) }
        val ra = assertIs<BridgeController.ConnectResult.Ready>(a.await())
        val rb = assertIs<BridgeController.ConnectResult.Ready>(b.await())
        assertEquals(1, launcher.realStarts)
        assertEquals(1, gateway.listenCalls.size)
        assertEquals(ra.baseUrl, rb.baseUrl)
        assertEquals(1, gateway.created.size)
    }

    @Test
    fun failedBindClearsAddressAndRetries() = runTest {
        approve(1000, approval())
        val c = controller()
        assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        // After a logout the next connect binds again, and that bind fails.
        c.onAccountStopped()
        gateway.failBinds = 1
        val failed = assertIs<BridgeController.ConnectResult.Error>(c.connect(1000))
        assertEquals(IApiBridge.API_FAILED, failed.code)
        // Heart closed the old listener on the failed bind: the next connect binds again.
        val ok = assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        assertEquals(3, gateway.listenCalls.size)
        assertEquals("http://127.0.0.1:40001", ok.baseUrl)
    }

    @Test
    fun existingKeyIsReused() = runTest {
        approve(1000, approval())
        gateway.add(keyName)
        val r = assertIs<BridgeController.ConnectResult.Ready>(controller().connect(1000))
        assertEquals("key1", r.apiKey)
        assertTrue(gateway.created.isEmpty())
    }

    @Test
    fun duplicateKeysAreDeduped() = runTest {
        approve(1000, approval())
        gateway.add(keyName, createdAt = 10)
        gateway.add(keyName, createdAt = 30)
        gateway.add(keyName, createdAt = 20)
        val r = assertIs<BridgeController.ConnectResult.Ready>(controller().connect(1000))
        assertEquals("key2", r.apiKey)
        assertEquals(setOf("hash1", "hash3"), gateway.revoked.toSet())
        assertTrue(gateway.created.isEmpty())
    }

    @Test
    fun narrowGrantPassesSpaceIds() = runTest {
        approve(1000, approval(grant = Grant(false, listOf("s1", "s2"))))
        assertIs<BridgeController.ConnectResult.Ready>(controller().connect(1000))
        assertEquals<Any>(listOf(Triple(keyName, true, listOf("s1", "s2"))), gateway.created)
    }

    @Test
    fun readOnlyGrantPassesReadWriteFalse() = runTest {
        approve(1000, approval(access = Access.READ_ONLY))
        assertIs<BridgeController.ConnectResult.Ready>(controller().connect(1000))
        assertEquals(listOf<Triple<String, Boolean, List<String>?>>(Triple(keyName, false, null)), gateway.created)
    }

    @Test
    fun pendingRevokeSweepsOldKeys() = runTest {
        val a = approval()
        approve(1000, a)
        val oldCert = gateway.add(KeyNames.name("com.x", "0000000011111111"))
        val current = gateway.add(keyName)
        val other = gateway.add(KeyNames.name("com.xy", "abcdef0123456789"))
        val revokedPkg = gateway.add(KeyNames.name("com.gone", "abcdef0123456789"))
        approvals.approve(a) // re-approval queues a pending revoke for com.x
        approvals.approve(approval(pkg = "com.gone"))
        approvals.revoke("A", "com.gone")
        val r = assertIs<BridgeController.ConnectResult.Ready>(controller().connect(1000))
        // Every key of a pending package goes, the current name included; a fresh key is minted.
        assertEquals(setOf(oldCert.appHash, current.appHash, revokedPkg.appHash), gateway.revoked.toSet())
        assertEquals(1, gateway.created.size)
        val minted = gateway.apps.single { it.appName == keyName }
        assertEquals(minted.appKey, r.apiKey)
        assertTrue(r.apiKey != current.appKey)
        assertTrue(gateway.apps.contains(other))
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    @Test
    fun reapprovalWithNarrowerGrantMintsNewKey() = runTest {
        approve(1000, approval())
        val old = gateway.add(keyName) // minted under the READ_WRITE, all-spaces approval
        approvals.revoke("A", "com.x")
        val narrow = approval(access = Access.READ_ONLY, grant = Grant(false, listOf("s1")))
        approvals.approve(narrow)
        approved[1000 to "A"] = narrow
        val r = assertIs<BridgeController.ConnectResult.Ready>(controller().connect(1000))
        assertEquals(listOf(old.appHash), gateway.revoked)
        assertEquals<Any>(listOf(Triple(keyName, false, listOf("s1"))), gateway.created)
        assertEquals(gateway.apps.single { it.appName == keyName }.appKey, r.apiKey)
        assertTrue(r.apiKey != old.appKey)
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    @Test
    fun failedRevokeOfCallersOldKeyIsNotHandedOut() = runTest {
        approve(1000, approval())
        val old = gateway.add(keyName)
        approvals.approve(approval()) // queues a pending revoke for com.x
        gateway.failRevoke = true
        val e = assertIs<BridgeController.ConnectResult.Error>(controller().connect(1000))
        assertEquals(IApiBridge.API_FAILED, e.code)
        assertTrue(gateway.apps.contains(old))
        assertTrue(gateway.created.isEmpty())
        assertEquals(setOf("com.x"), approvals.pendingRevokes("A"))
    }

    @Test
    fun failedSweepRevokeKeepsPendingAndStillConnects() = runTest {
        approve(1000, approval())
        gateway.add(KeyNames.name("com.gone", "abcdef0123456789"))
        approvals.approve(approval(pkg = "com.gone"))
        approvals.revoke("A", "com.gone")
        gateway.failRevoke = true
        assertIs<BridgeController.ConnectResult.Ready>(controller().connect(1000))
        assertEquals(setOf("com.gone"), approvals.pendingRevokes("A"))
    }

    @Test
    fun otherAccountRequiresApproval() = runTest {
        approve(1000, approval(account = "A"))
        launcher.account = AccountRef("B", "Bob")
        val r = controller().connect(1000)
        assertEquals(BridgeController.ConnectResult.ApprovalRequired, r)
        assertTrue(gateway.listenCalls.isEmpty())
        assertTrue(gateway.created.isEmpty())
    }

    @Test
    fun unboundClosesListener() = runTest {
        approve(1000, approval())
        val c = controller()
        assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        bound = false
        c.onAllUnbound()
        assertEquals(listOf(BridgeController.LISTEN, ""), gateway.listenCalls)
        // Nothing cached any more: a second unbind is a no-op, the next connect binds afresh.
        c.onAllUnbound()
        assertEquals(2, gateway.listenCalls.size)
        bound = true
        assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        assertEquals(3, gateway.listenCalls.size)
    }

    @Test
    fun unbindWhileAnotherBindingRemainsKeepsListener() = runTest {
        approve(1000, approval())
        val c = controller()
        assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        // bound stays true: the idle check runs under the mutex and sees a live binding.
        c.onAllUnbound()
        assertEquals(listOf(BridgeController.LISTEN), gateway.listenCalls)
    }

    @Test
    fun connectFinishingAfterLastUnbindClosesListener() = runTest {
        approve(1000, approval())
        // The last client unbound while this connect was queued or running.
        bound = false
        assertIs<BridgeController.ConnectResult.Ready>(controller().connect(1000))
        assertEquals(listOf(BridgeController.LISTEN, ""), gateway.listenCalls)
    }

    @Test
    fun unapprovedCallerDoesNotStartAccount() = runTest {
        launcher.account = null
        launcher.failure = AccountStartException(AccountStartException.NOT_LOGGED_IN, "no account")
        val r = controller().connect(1000)
        assertEquals(BridgeController.ConnectResult.ApprovalRequired, r)
        assertEquals(0, launcher.startCalls)
        assertTrue(gateway.listenCalls.isEmpty())
    }

    @Test
    fun listAppsFailureMapsToApiFailed() = runTest {
        approve(1000, approval())
        val c = BridgeController(
            gateway = object : LocalApiGateway by gateway {
                override fun listApps(): List<GatewayApp> = throw IOException("down")
            },
            launcher = launcher,
            approvals = approvals,
            callerApprovals = callerApprovals,
            idle = { false },
            dispatcher = StandardTestDispatcher(testScheduler),
            retryScope = backgroundScope
        )
        val e = assertIs<BridgeController.ConnectResult.Error>(c.connect(1000))
        assertEquals(IApiBridge.API_FAILED, e.code)
    }

    @Test
    fun accountStopForgetsTheListener() = runTest {
        approve(1000, approval())
        val c = controller()
        val first = assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        assertEquals("http://127.0.0.1:40000", first.baseUrl)
        // Heart closed the listener when the account stopped, and another app may now hold the
        // old port. The old address must never be handed out.
        c.onAccountStopped()
        val second = assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        assertEquals("http://127.0.0.1:40001", second.baseUrl)
        assertEquals(listOf(BridgeController.LISTEN, BridgeController.LISTEN), gateway.listenCalls)
        // No stop since: the new address is reused.
        val third = assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        assertEquals(second.baseUrl, third.baseUrl)
        assertEquals(2, gateway.listenCalls.size)
    }

    /**
     * A re-approval with narrower access cuts off the key the app already holds at once, without
     * waiting for its next connect; the next connect mints a key under the new grant.
     */
    @Test
    fun narrowerReapprovalRevokesHeldKeyAtOnce() = runTest {
        approve(1000, approval())
        val c = controller()
        val held = assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        val narrow = approval(access = Access.READ_ONLY, grant = Grant(false, listOf("s1")))
        approvals.approve(narrow)
        approved[1000 to "A"] = narrow
        c.onApproved("A")
        runCurrent()
        assertTrue(gateway.apps.none { it.appKey == held.apiKey })
        assertTrue(approvals.pendingRevokes("A").isEmpty())
        val next = assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        assertEquals<Any>(Triple(keyName, false, listOf("s1")), gateway.created.last())
        assertTrue(next.apiKey != held.apiKey)
    }

    /** With the account stopped, the approval's queued revoke waits for the next connect. */
    @Test
    fun approvalWithAccountStoppedSweepsNothing() = runTest {
        approve(1000, approval())
        gateway.add(keyName)
        approvals.approve(approval())
        launcher.account = null
        controller().onApproved("A")
        runCurrent()
        assertTrue(gateway.revoked.isEmpty())
        assertEquals(setOf("com.x"), approvals.pendingRevokes("A"))
    }

    /** A failed sweep after an approval is retried in the background. */
    @Test
    fun failedSweepAfterApprovalIsRetried() = runTest {
        approve(1000, approval())
        gateway.add(keyName)
        approvals.approve(approval())
        gateway.failRevoke = true
        val c = controller()
        c.onApproved("A")
        runCurrent()
        assertEquals(setOf("com.x"), approvals.pendingRevokes("A"))
        gateway.failRevoke = false
        advanceTimeBy(BridgeController.RETRY_START_MS + 1)
        runCurrent()
        assertTrue(gateway.apps.none { it.appName == keyName })
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    @Test
    fun retryRevokesIsDoneWhenAccountStopped() = runTest {
        approve(1000, approval())
        gateway.add(keyName)
        approvals.revoke("A", "com.x")
        launcher.account = null
        assertTrue(controller().retryRevokes("A"))
        assertEquals(setOf("com.x"), approvals.pendingRevokes("A"))
        assertTrue(gateway.revoked.isEmpty())
    }

    @Test
    fun failedRevokeIsRetriedInBackgroundUntilDone() = runTest {
        approve(1000, approval())
        gateway.add(keyName)
        gateway.failRevoke = true
        val c = controller()
        assertFalse(c.revokeApp("A", "com.x"))
        advanceTimeBy(BridgeController.RETRY_START_MS + 1)
        runCurrent()
        assertEquals(setOf("com.x"), approvals.pendingRevokes("A"))
        gateway.failRevoke = false
        advanceTimeBy(2 * BridgeController.RETRY_START_MS + 1)
        runCurrent()
        assertTrue(gateway.apps.none { it.appName.startsWith(KeyNames.prefix("com.x")) })
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    @Test
    fun revokeRetryStopsWhenAccountStops() = runTest {
        approve(1000, approval())
        gateway.add(keyName)
        gateway.failRevoke = true
        val c = controller()
        assertFalse(c.revokeApp("A", "com.x"))
        launcher.account = null
        gateway.failRevoke = false
        advanceTimeBy(BridgeController.RETRY_MAX_MS * 4)
        runCurrent()
        // Nothing swept while the account was stopped; the entry waits for the next connect.
        assertEquals(1, gateway.apps.size)
        assertEquals(setOf("com.x"), approvals.pendingRevokes("A"))
    }

    @Test
    fun revokedAppConnectStartsNothingAndUnbindSweepsItsKeys() = runTest {
        gateway.add(keyName)
        approvals.approve(approval())
        approvals.revoke("A", "com.x") // approved nowhere now, key still valid
        val c = controller()
        assertEquals(BridgeController.ConnectResult.ApprovalRequired, c.connect(1000))
        assertEquals(0, launcher.startCalls)
        assertTrue(gateway.listenCalls.isEmpty())
        // The unbind that follows (or the retry loop) sweeps the key.
        bound = false
        c.onAllUnbound()
        assertTrue(gateway.apps.isEmpty())
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    @Test
    fun revokedAppConnectWithAccountStoppedTouchesNothing() = runTest {
        launcher.account = null
        gateway.add(keyName)
        approvals.approve(approval())
        approvals.revoke("A", "com.x")
        assertEquals(BridgeController.ConnectResult.ApprovalRequired, controller().connect(1000))
        assertEquals(0, launcher.startCalls)
        assertEquals(1, gateway.apps.size)
        assertEquals(setOf("com.x"), approvals.pendingRevokes("A"))
    }

    @Test
    fun callerUnapprovedForThisAccountStillSweeps() = runTest {
        approve(1000, approval(account = "B"))
        gateway.add(KeyNames.name("com.gone", "abcdef0123456789"))
        approvals.approve(approval(pkg = "com.gone"))
        approvals.revoke("A", "com.gone")
        assertEquals(BridgeController.ConnectResult.ApprovalRequired, controller().connect(1000))
        assertTrue(gateway.apps.isEmpty())
        assertTrue(approvals.pendingRevokes("A").isEmpty())
        assertTrue(gateway.listenCalls.isEmpty())
    }

    @Test
    fun unbindSweepsPending() = runTest {
        gateway.add(KeyNames.name("com.gone", "abcdef0123456789"))
        approvals.approve(approval(pkg = "com.gone"))
        approvals.revoke("A", "com.gone")
        bound = false
        controller().onAllUnbound()
        assertTrue(gateway.apps.isEmpty())
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    @Test
    fun failedSweepOfOtherPackageIsRetried() = runTest {
        approve(1000, approval())
        gateway.add(KeyNames.name("com.gone", "abcdef0123456789"))
        approvals.approve(approval(pkg = "com.gone"))
        approvals.revoke("A", "com.gone")
        gateway.failRevoke = true
        assertIs<BridgeController.ConnectResult.Ready>(controller().connect(1000))
        assertEquals(setOf("com.gone"), approvals.pendingRevokes("A"))
        gateway.failRevoke = false
        advanceTimeBy(BridgeController.RETRY_START_MS + 1)
        runCurrent()
        assertTrue(approvals.pendingRevokes("A").isEmpty())
        assertTrue(gateway.apps.none { it.appName.startsWith(KeyNames.prefix("com.gone")) })
    }

    @Test
    fun changeAccessCallsUpdateAppOnEveryKeyOfTheApp() = runTest {
        approve(1000, approval())
        val k1 = gateway.add(keyName)
        val k2 = gateway.add(KeyNames.prefix("com.x") + "old")
        gateway.add(KeyNames.name("com.xy", "abcdef0123456789"))
        val r = controller().changeAccess("A", "com.x", Access.READ_ONLY, Grant(false, listOf("s1")))
        assertEquals(BridgeController.ChangeResult.UPDATED, r)
        assertEquals<Any>(
            setOf(Triple(k1.appHash, false, listOf("s1")), Triple(k2.appHash, false, listOf("s1"))),
            gateway.updates.toSet()
        )
        assertEquals(2, gateway.updates.size)
        assertTrue(gateway.revoked.isEmpty())
        assertTrue(approvals.pendingRevokes("A").isEmpty())
        assertEquals(
            approval(access = Access.READ_ONLY, grant = Grant(false, listOf("s1"))),
            approvals.find("A", "com.x")
        )
    }

    @Test
    fun changeAccessToAllSpacesPassesNullSpaceIds() = runTest {
        approve(1000, approval(access = Access.READ_ONLY, grant = Grant(false, listOf("s1"))))
        val k = gateway.add(keyName)
        val r = controller().changeAccess("A", "com.x", Access.READ_WRITE, Grant.ALL)
        assertEquals(BridgeController.ChangeResult.UPDATED, r)
        assertEquals<Any>(listOf(Triple(k.appHash, true, null)), gateway.updates)
    }

    @Test
    fun narrowingFallsBackToRevokeWhenUpdateAppFails() = runTest {
        approve(1000, approval())
        val k = gateway.add(keyName)
        gateway.failUpdate = true
        val narrow = Grant(false, listOf("s1"))
        val r = controller().changeAccess("A", "com.x", Access.READ_ONLY, narrow)
        assertEquals(BridgeController.ChangeResult.REVOKED_FOR_RECONNECT, r)
        assertEquals(listOf(k.appHash), gateway.revoked)
        assertTrue(gateway.apps.none { it.appName.startsWith(KeyNames.prefix("com.x")) })
        assertTrue(approvals.pendingRevokes("A").isEmpty())
        assertEquals(approval(access = Access.READ_ONLY, grant = narrow), approvals.find("A", "com.x"))
    }

    @Test
    fun changeAccessWhenAccountNotRunningQueuesRevoke() = runTest {
        approve(1000, approval())
        gateway.add(keyName)
        launcher.account = null
        val narrow = Grant(false, listOf("s1"))
        val r = controller().changeAccess("A", "com.x", Access.READ_ONLY, narrow)
        assertEquals(BridgeController.ChangeResult.REVOKED_FOR_RECONNECT, r)
        assertEquals(0, launcher.startCalls)
        assertTrue(gateway.updates.isEmpty())
        assertEquals(setOf("com.x"), approvals.pendingRevokes("A"))
        assertEquals(approval(access = Access.READ_ONLY, grant = narrow), approvals.find("A", "com.x"))
    }

    @Test
    fun connectAfterChangeAccessReusesTheKey() = runTest {
        approve(1000, approval())
        val c = controller()
        val first = assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        val narrow = approval(access = Access.READ_ONLY, grant = Grant(false, listOf("s1")))
        assertEquals(
            BridgeController.ChangeResult.UPDATED,
            c.changeAccess("A", "com.x", narrow.access, narrow.grant)
        )
        // The caller verifier reads the stored approval; mirror it.
        approved[1000 to "A"] = narrow
        val second = assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        assertEquals(first.apiKey, second.apiKey)
        // The key itself now carries the narrower grant.
        val key = gateway.apps.single { it.appKey == first.apiKey }
        assertEquals<Any>(listOf(Triple(key.appHash, false, listOf("s1"))), gateway.updates)
        assertEquals(1, gateway.created.size)
        assertTrue(gateway.revoked.isEmpty())
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    @Test
    fun changeAccessForUnknownAppReturnsNotFound() = runTest {
        gateway.add(keyName)
        val r = controller().changeAccess("A", "com.x", Access.READ_ONLY, Grant.ALL)
        assertEquals(BridgeController.ChangeResult.NOT_FOUND, r)
        assertTrue(gateway.updates.isEmpty())
        assertTrue(gateway.revoked.isEmpty())
        assertTrue(approvals.pendingRevokes("A").isEmpty())
        assertEquals(null, approvals.find("A", "com.x"))
    }

    @Test
    fun lastUsedReturnsMaxOverAppKeys() = runTest {
        gateway.add(keyName, lastUsedAt = 300L)
        gateway.add(KeyNames.prefix("com.x") + "old", lastUsedAt = 700L)
        gateway.add(KeyNames.name("com.xy", "abcdef0123456789"), lastUsedAt = 900L)
        val c = controller()
        assertEquals(700L, c.lastUsed("A", "com.x"))
        assertEquals(0L, c.lastUsed("A", "com.none"))
        assertEquals(null, c.lastUsed("B", "com.x"))
        launcher.account = null
        assertEquals(null, c.lastUsed("A", "com.x"))
    }

    @Test
    fun lastUsedThrowsWhenKeysCannotBeListed() = runTest {
        val failing = object : LocalApiGateway by gateway {
            override fun listApps(): List<GatewayApp> = throw IOException("down")
        }
        val c = BridgeController(
            gateway = failing, launcher = launcher, approvals = approvals,
            callerApprovals = callerApprovals, idle = { !bound },
            dispatcher = StandardTestDispatcher(testScheduler), retryScope = backgroundScope
        )
        assertFailsWith<IOException> { c.lastUsed("A", "com.x") }
    }

    @Test
    fun retryRevokesClearsPendingAfterGatewayRecovers() = runTest {
        approve(1000, approval())
        gateway.add(keyName)
        gateway.failRevoke = true
        val c = controller()
        assertFalse(c.revokeApp("A", "com.x"))
        assertFalse(c.retryRevokes("A"))
        assertEquals(setOf("com.x"), approvals.pendingRevokes("A"))
        gateway.failRevoke = false
        assertTrue(c.retryRevokes("A"))
        assertTrue(gateway.apps.none { it.appName.startsWith(KeyNames.prefix("com.x")) })
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    @Test
    fun updatedChangeAccessLeavesNoPendingRevoke() = runTest {
        approve(1000, approval())
        val k = gateway.add(keyName)
        val r = controller().changeAccess("A", "com.x", Access.READ_ONLY, Grant.ALL)
        assertEquals(BridgeController.ChangeResult.UPDATED, r)
        assertEquals<Any>(listOf(Triple(k.appHash, false, null)), gateway.updates)
        assertTrue(approvals.pendingRevokes("A").isEmpty())
        assertTrue(gateway.apps.contains(k))
    }

    /** A crash right after the grant was stored, before any key was updated. */
    @Test
    fun crashAfterReplaceGrantRevokesOldKeyOnNextConnect() = runTest {
        approve(1000, approval())
        val c = controller()
        val wide = assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        val narrow = approval(access = Access.READ_ONLY, grant = Grant(false, listOf("s1")))
        approvals.replaceGrant("A", "com.x", narrow.access, narrow.grant)
        approved[1000 to "A"] = narrow
        val next = assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        assertTrue(next.apiKey != wide.apiKey)
        assertTrue(gateway.apps.none { it.appKey == wide.apiKey })
        assertEquals<Any>(
            listOf(Triple(keyName, true, null), Triple(keyName, false, listOf("s1"))),
            gateway.created
        )
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    /** A caller that leaves mid-change does not stop it half way. */
    @Test
    fun cancelledChangeAccessStillCompletes() = runBlocking {
        // A store that suspends on every write, as the file-backed one does, so a cancelled
        // caller would stop at the write that follows the key update.
        val inner = InMemoryDataStore(ApprovalsState())
        approvals = AppApprovals(object : DataStore<ApprovalsState> by inner {
            override suspend fun updateData(
                transform: suspend (t: ApprovalsState) -> ApprovalsState
            ): ApprovalsState {
                yield()
                return inner.updateData(transform)
            }
        })
        approve(1000, approval())
        val k = gateway.add(keyName)
        val inUpdate = CountDownLatch(1)
        val release = CountDownLatch(1)
        gateway.onUpdate = { inUpdate.countDown(); release.await(5, TimeUnit.SECONDS) }
        val c = ioController()
        val job = launch(Dispatchers.Default) {
            c.changeAccess("A", "com.x", Access.READ_ONLY, Grant(false, listOf("s1")))
        }
        assertTrue(inUpdate.await(5, TimeUnit.SECONDS))
        job.cancel()
        release.countDown()
        withTimeout(5_000) { job.join() }
        assertEquals<Any>(listOf(Triple(k.appHash, false, listOf("s1"))), gateway.updates)
        // Without NonCancellable the clear after the update would be skipped.
        assertTrue(approvals.pendingRevokes("A").isEmpty())
        assertTrue(gateway.apps.contains(k))
    }

    @Test
    fun changeAccessRevokesInsteadOfUpdatingKeysAlreadyPendingRevoke() = runTest {
        approve(1000, approval())
        val k = gateway.add(keyName)
        approvals.queueRevoke("A", "com.x") // e.g. an earlier failed revoke
        val r = controller().changeAccess("A", "com.x", Access.READ_ONLY, Grant.ALL)
        assertEquals(BridgeController.ChangeResult.REVOKED_FOR_RECONNECT, r)
        assertTrue(gateway.updates.isEmpty())
        assertEquals(listOf(k.appHash), gateway.revoked)
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    /**
     * revokeApp sweeps without the lock, from a listing that may be stale. It must not clear
     * another package's pending revoke from it: here a key of com.x is minted after the listing
     * and a change of com.x's access queues its revoke, then fails to update the key. The
     * change's fallback sweep must still find the revoke queued and cut the wide key off.
     */
    @Test
    fun revokeAppSweepLeavesOtherPackagesPendingRevokes() = runBlocking {
        approve(1000, approval())
        approve(2000, approval(pkg = "com.y"))
        val y = gateway.add(KeyNames.name("com.y", "abcdef0123456789"))
        gateway.failUpdate = true
        val inUpdate = CountDownLatch(1)
        val release = CountDownLatch(1)
        gateway.onUpdate = { inUpdate.countDown(); release.await(5, TimeUnit.SECONDS) }
        val c = ioController()
        var change: kotlinx.coroutines.Deferred<BridgeController.ChangeResult>? = null
        gateway.onList = {
            gateway.onList = null
            // After revokeApp's listing: a connect of com.x mints a key, then its access narrows.
            gateway.add(keyName)
            change = async(Dispatchers.Default) {
                c.changeAccess("A", "com.x", Access.READ_ONLY, Grant(false, listOf("s1")))
            }
            assertTrue(inUpdate.await(5, TimeUnit.SECONDS))
        }
        assertTrue(withTimeout(5_000) { c.revokeApp("A", "com.y") })
        assertEquals(listOf(y.appHash), gateway.revoked)
        assertTrue("com.x" in approvals.pendingRevokes("A"))
        release.countDown()
        assertEquals(BridgeController.ChangeResult.REVOKED_FOR_RECONNECT, withTimeout(5_000) { change!!.await() })
        assertTrue(gateway.apps.none { it.appName.startsWith(KeyNames.prefix("com.x")) })
        assertTrue(approvals.pendingRevokes("A").isEmpty())
    }

    /** The same for a re-approval, which the consent sheet stores without the lock. */
    @Test
    fun revokeAppSweepLeavesReapprovalsPendingRevoke() = runBlocking {
        approve(1000, approval())
        approve(2000, approval(pkg = "com.y"))
        gateway.add(KeyNames.name("com.y", "abcdef0123456789"))
        val c = ioController()
        gateway.onList = {
            gateway.onList = null
            gateway.add(keyName) // minted under the wide approval after the listing
            runBlocking { approvals.approve(approval(access = Access.READ_ONLY)) }
        }
        assertTrue(c.revokeApp("A", "com.y"))
        assertEquals(setOf("com.x"), approvals.pendingRevokes("A"))
        // The next connect sweeps the wide key and mints one under the new approval.
        approved[1000 to "A"] = approval(access = Access.READ_ONLY)
        assertIs<BridgeController.ConnectResult.Ready>(c.connect(1000))
        assertEquals(listOf(Triple(keyName, false, null)), gateway.created.toList())
        assertEquals(1, gateway.apps.count { it.appName.startsWith(KeyNames.prefix("com.x")) })
    }
}
