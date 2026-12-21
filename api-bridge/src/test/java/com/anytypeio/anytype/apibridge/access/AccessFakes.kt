package com.anytypeio.anytype.apibridge.access

import com.anytypeio.anytype.apibridge.AccountLauncher
import com.anytypeio.anytype.apibridge.AccountRef
import com.anytypeio.anytype.apibridge.GatewayApp
import com.anytypeio.anytype.apibridge.LocalApiGateway
import com.anytypeio.anytype.apibridge.SpaceDirectory
import com.anytypeio.anytype.apibridge.SpaceRef
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** The local API, in memory: keys live in [apps]; revokes and updates are recorded. */
internal class FakeGateway(var failRevoke: Boolean = false, var failList: Boolean = false) : LocalApiGateway {
    val apps = CopyOnWriteArrayList<GatewayApp>()
    val revoked = CopyOnWriteArrayList<String>()
    val updates = CopyOnWriteArrayList<Triple<String, Boolean, List<String>?>>()
    @Volatile
    var failUpdate = false
    override fun setListenAddr(addr: String): String? = null
    /** When set, listApps blocks until it opens. */
    @Volatile
    var listGate: CountDownLatch? = null
    val listCalls = AtomicInteger()
    override fun listApps(): List<GatewayApp> {
        listCalls.incrementAndGet()
        listGate?.await(5, TimeUnit.SECONDS)
        if (failList) throw IllegalStateException("boom")
        return apps.toList()
    }
    override fun createApp(name: String, readWrite: Boolean, spaceIds: List<String>?) =
        throw UnsupportedOperationException()
    override fun updateApp(appHash: String, readWrite: Boolean, spaceIds: List<String>?) {
        if (failUpdate) throw IllegalStateException("boom")
        updates.add(Triple(appHash, readWrite, spaceIds))
    }
    override fun revokeApp(appHash: String) {
        if (failRevoke) throw IllegalStateException("boom")
        revoked.add(appHash)
        apps.removeAll { it.appHash == appHash }
    }
}

internal class FakeLauncher(@Volatile var running: AccountRef? = AccountRef("A", "Alice")) : AccountLauncher {
    @Volatile
    var started = 0
    var fail: Exception? = null
    override fun runningAccount(): AccountRef? = running
    override suspend fun ensureStarted(): AccountRef {
        started++
        fail?.let { throw it }
        return AccountRef("A", "Alice").also { running = it }
    }
    override val accountStops: Flow<Unit> = emptyFlow()
}

internal class FakeSpaces(private val list: List<SpaceRef> = emptyList()) : SpaceDirectory {
    override suspend fun activeSpaces() = list
}

internal val NoSpaces = FakeSpaces()
