package com.anytypeio.anytype.apibridge

import androidx.datastore.core.DataStore
import kotlinx.coroutines.flow.first

/**
 * Persistent approvals, pending key revocations and denial cooldowns, in an
 * [ApprovalsState] [DataStore] (see [ApprovalsSerializer] for the file format).
 *
 * Every change is one [DataStore.updateData], which serializes read-modify-write across all
 * callers, so no lock is needed here. The store does its own I/O off the caller's thread; reads
 * after the first come from memory.
 */
class AppApprovals(
    private val store: DataStore<ApprovalsState>,
    private val clock: () -> Long = System::currentTimeMillis
) {

    suspend fun find(accountId: String, pkg: String): Approval? =
        state().approvals.firstOrNull { it.accountId == accountId && it.packageName == pkg }

    suspend fun all(): List<Approval> = state().approvals

    /** Replaces the package's approval; its earlier keys are queued for revocation. */
    suspend fun approve(a: Approval) = update {
        copy(
            approvals = approvals.filterNot { it.accountId == a.accountId && it.packageName == a.packageName } + a,
            pending = pending + PendingRevoke(a.accountId, a.packageName)
        )
    }

    /** Removes the package's approval and queues its keys for revocation. */
    suspend fun revoke(accountId: String, pkg: String) = update {
        copy(
            approvals = approvals.filterNot { it.accountId == accountId && it.packageName == pkg },
            pending = pending + PendingRevoke(accountId, pkg)
        )
    }

    /**
     * Sets [access] and [grant] on [pkg]'s approval for [accountId], keeping its pin and
     * approval date, and returns the updated approval; null when there is none.
     *
     * Queues a revoke of [pkg]'s keys in the same write, as [approve] does: the keys still carry
     * the old grant, so a crash or cancellation before they are updated must leave them to the
     * next sweep, never handed out under the new approval. The caller clears the entry with
     * [confirmGrant] once every key carries the new grant.
     */
    suspend fun replaceGrant(accountId: String, pkg: String, access: Access, grant: Grant): Approval? {
        var replaced: Approval? = null
        update {
            replaced = null
            val i = approvals.indexOfFirst { it.accountId == accountId && it.packageName == pkg }
            if (i < 0) return@update this
            val next = approvals[i].copy(access = access, grant = grant)
            replaced = next
            copy(
                approvals = approvals.toMutableList().also { it[i] = next },
                pending = pending + PendingRevoke(accountId, pkg)
            )
        }
        return replaced
    }

    /**
     * Clears the revoke [replaceGrant] queued for [approval]'s keys, in one write, only while
     * [approval] is still stored unchanged: a revoke or re-approval since then queued its own
     * revoke, which must stay. Returns true when it cleared the entry.
     */
    suspend fun confirmGrant(approval: Approval): Boolean {
        var cleared = false
        update {
            cleared = false
            val current = approvals.firstOrNull {
                it.accountId == approval.accountId && it.packageName == approval.packageName
            }
            if (current != approval) return@update this
            cleared = true
            copy(pending = pending - PendingRevoke(approval.accountId, approval.packageName))
        }
        return cleared
    }

    /** Queues every key of [pkg] under [accountId] for revocation; the approval stays. */
    suspend fun queueRevoke(accountId: String, pkg: String) = update {
        copy(pending = pending + PendingRevoke(accountId, pkg))
    }

    suspend fun pendingRevokes(accountId: String): Set<String> =
        state().pending.filter { it.accountId == accountId }.map { it.packageName }.toSet()

    suspend fun clearPendingRevoke(accountId: String, pkg: String) = update {
        copy(pending = pending - PendingRevoke(accountId, pkg))
    }

    /** Starts [pkg]'s cooldown, and drops the cooldowns that have ended. */
    suspend fun deny(pkg: String) {
        val now = clock()
        update { copy(deniedUntil = deniedUntil.filterValues { it > now } + (pkg to now + DENIAL_COOLDOWN_MS)) }
    }

    suspend fun isInDenialCooldown(pkg: String): Boolean {
        val until = state().deniedUntil[pkg] ?: return false
        return until > clock()
    }

    private suspend fun state(): ApprovalsState = store.data.first()

    private suspend fun update(change: ApprovalsState.() -> ApprovalsState) {
        store.updateData { it.change() }
    }

    companion object {
        const val DENIAL_COOLDOWN_MS = 30_000L
    }
}
