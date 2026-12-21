package com.anytypeio.anytype.apibridge.consent

import android.os.Bundle
import com.anytypeio.anytype.apibridge.Access
import com.anytypeio.anytype.apibridge.Grant
import com.anytypeio.anytype.apibridge.SpaceRef

/**
 * What the consent screen shows once it has loaded, and what the user has chosen so far.
 * Immutable. It holds no text: the screen picks the strings from [reach].
 *
 * It starts with Read and edit and no channel chosen, so Allow waits for an explicit choice.
 * [selected] is kept while [allSpaces] is on, and while [query] filters the list: turning all
 * channels off or clearing the search brings the individual choice back.
 */
data class ConsentState(
    val appLabel: String,
    val packageName: String,
    val certShort: String,
    /** The running account's name; blank when it could not be read. */
    val accountName: String,
    val spaces: List<SpaceRef>,
    val allSpaces: Boolean = false,
    val selected: Set<String> = emptySet(),
    val access: Access = Access.READ_WRITE,
    /** The search text over the channel list; it filters only the rows shown, see [visibleSpaces]. */
    val query: String = ""
) {
    /** What the approval would cover, as the body sentence describes it. */
    sealed interface Reach {
        data object AllSpaces : Reach
        data class Spaces(val count: Int) : Reach
        /** Specific spaces, none ticked yet: Allow is disabled, and the body asks for a choice. */
        data object NoSpaceChosen : Reach
    }

    /** A narrowed grant must name at least one space: [Grant] refuses an empty one. */
    val canAllow: Boolean
        get() = allSpaces || selected.isNotEmpty()

    val reach: Reach
        get() = when {
            allSpaces -> Reach.AllSpaces
            selected.isEmpty() -> Reach.NoSpaceChosen
            else -> Reach.Spaces(selected.size)
        }

    /** The search field shows only when the list is long. */
    val searchable: Boolean
        get() = spaces.size > SEARCH_THRESHOLD

    /** The rows to show: [spaces] whose name holds [query], ignoring case. */
    val visibleSpaces: List<SpaceRef>
        get() {
            val q = query.trim()
            if (!searchable || q.isEmpty()) return spaces
            return spaces.filter { it.name.contains(q, ignoreCase = true) }
        }

    /** The "N selected" count: the whole selection, never only the rows the search leaves. */
    val selectedCount: Int
        get() = if (allSpaces) spaces.size else spaces.count { it.id in selected }

    val choices: ConsentChoices
        get() = ConsentChoices(allSpaces, spaces.map { it.id }.filter { it in selected }, access, query)

    /** Ids that are not among [spaces] are ignored. */
    fun toggleSpace(id: String): ConsentState {
        if (spaces.none { it.id == id }) return this
        return copy(selected = if (id in selected) selected - id else selected + id)
    }

    /** Leaves [selected] as it is, so turning all channels off again restores it. */
    fun setAllSpaces(b: Boolean) = copy(allSpaces = b)

    fun setQuery(q: String) = copy(query = q)

    fun setAccess(a: Access) = copy(access = a)

    /** Applies choices from before a recreation; spaces that are no longer listed are dropped. */
    fun withChoices(c: ConsentChoices?): ConsentState {
        if (c == null) return this
        return c.selected.fold(copy(allSpaces = c.allSpaces, selected = emptySet(), access = c.access, query = c.query)) { s, id ->
            s.toggleSpace(id)
        }
    }

    /** Throws when [canAllow] is false for the selection, which callers check first. */
    fun grant(): Grant =
        if (allSpaces) Grant.ALL
        else Grant(allSpaces = false, spaceIds = spaces.map { it.id }.filter { it in selected })

    companion object {
        /** First 16 hex chars, in groups of 4 separated by spaces. */
        fun shortCert(hex: String): String = hex.take(16).chunked(4).joinToString(" ")

        /** More channels than this, and the list gets a search field. */
        const val SEARCH_THRESHOLD = 4
    }
}

/** The user's choices on the consent screen, kept in the saved instance state across a recreation. */
data class ConsentChoices(
    val allSpaces: Boolean,
    val selected: List<String>,
    val access: Access,
    val query: String = ""
) {
    fun writeTo(outState: Bundle) {
        outState.putBundle(KEY, Bundle().apply {
            putBoolean(KEY_ALL_SPACES, allSpaces)
            putStringArrayList(KEY_SELECTED, ArrayList(selected))
            putString(KEY_ACCESS, access.name)
            putString(KEY_QUERY, query)
        })
    }

    companion object {
        private const val KEY = "consent_choices"
        private const val KEY_ALL_SPACES = "all_spaces"
        private const val KEY_SELECTED = "selected"
        private const val KEY_ACCESS = "access"
        private const val KEY_QUERY = "query"

        /** Null when [savedInstanceState] holds no choices. */
        fun readFrom(savedInstanceState: Bundle?): ConsentChoices? {
            val b = savedInstanceState?.getBundle(KEY) ?: return null
            return ConsentChoices(
                allSpaces = b.getBoolean(KEY_ALL_SPACES, false),
                selected = b.getStringArrayList(KEY_SELECTED).orEmpty(),
                access = b.getString(KEY_ACCESS)?.let { n -> Access.entries.find { it.name == n } }
                    ?: Access.READ_WRITE,
                query = b.getString(KEY_QUERY).orEmpty()
            )
        }
    }
}
