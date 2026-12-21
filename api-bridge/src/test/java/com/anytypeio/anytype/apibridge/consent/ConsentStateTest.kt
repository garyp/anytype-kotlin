package com.anytypeio.anytype.apibridge.consent

import com.anytypeio.anytype.apibridge.Access
import com.anytypeio.anytype.apibridge.Grant
import com.anytypeio.anytype.apibridge.SpaceRef
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConsentStateTest {

    private val loaded = ConsentState(
        appLabel = "Client",
        packageName = "com.client",
        certShort = "aabb ccdd eeff 0011",
        accountName = "Alice",
        spaces = listOf(SpaceRef("s1", "Work"), SpaceRef("s2", "Home"), SpaceRef("s3", "Club"))
    )

    /** More channels than fit without a search field. */
    private val many = loaded.copy(
        spaces = listOf(
            SpaceRef("a", "Alpha"), SpaceRef("b", "Bravo"), SpaceRef("c", "Charlie"),
            SpaceRef("d", "Delta"), SpaceRef("w", "Work")
        )
    )

    @Test
    fun defaultsToReadAndEditWithNothingChosen() {
        assertFalse(loaded.allSpaces)
        assertEquals(Access.READ_WRITE, loaded.access)
        assertTrue(loaded.selected.isEmpty())
        assertEquals("", loaded.query)
        assertFalse(loaded.canAllow)
        assertEquals(0, loaded.selectedCount)
        assertEquals(Grant.ALL, loaded.setAllSpaces(true).grant())
    }

    @Test
    fun allChannelsTogglePreservesSelection() {
        val s = loaded.toggleSpace("s1").setAllSpaces(true)
        assertEquals(setOf("s1"), s.selected)
        assertEquals(Grant.ALL, s.grant())
        val off = s.setAllSpaces(false)
        assertEquals(setOf("s1"), off.selected)
        assertEquals(Grant(allSpaces = false, spaceIds = listOf("s1")), off.grant())
    }

    @Test
    fun selectionSurvivesSearchFilter() {
        val s = many.toggleSpace("a").setQuery("b")
        assertEquals(listOf("b"), s.visibleSpaces.map { it.id })
        assertEquals(1, s.selectedCount)
        assertEquals(Grant(allSpaces = false, spaceIds = listOf("a")), s.grant())
        assertEquals(ConsentState.Reach.Spaces(1), s.reach)
    }

    @Test
    fun queryMatchesCaseInsensitively() {
        assertEquals(listOf("w"), many.setQuery("wOrK").visibleSpaces.map { it.id })
        assertEquals(listOf("w"), many.setQuery("  ork ").visibleSpaces.map { it.id })
        assertEquals(many.spaces, many.setQuery("").visibleSpaces)
        assertTrue(many.setQuery("zzz").visibleSpaces.isEmpty())
    }

    /** With few channels there is no search field, so a query left over from before filters nothing. */
    @Test
    fun queryIgnoredWithoutSearch() {
        assertFalse(loaded.searchable)
        assertTrue(many.searchable)
        assertEquals(loaded.spaces, loaded.setQuery("work").visibleSpaces)
    }

    /** While all channels is on, every channel counts. */
    @Test
    fun selectedCountWithAllChannels() {
        assertEquals(3, loaded.toggleSpace("s1").setAllSpaces(true).selectedCount)
    }

    @Test
    fun allowDisabledWithEmptySelection() {
        val s = loaded.setAllSpaces(false)
        assertFalse(s.canAllow)
        // Selecting then unselecting leaves it disabled again.
        val again = s.toggleSpace("s1").toggleSpace("s1")
        assertFalse(again.canAllow)
    }

    @Test
    fun grantFromSelection() {
        val s = loaded.setAllSpaces(false).toggleSpace("s3").toggleSpace("s1").setAccess(Access.READ_ONLY)
        assertTrue(s.canAllow)
        assertEquals(Access.READ_ONLY, s.access)
        // In the order the spaces are listed, not the order they were tapped.
        assertEquals(Grant(allSpaces = false, spaceIds = listOf("s1", "s3")), s.grant())
        // Back to all spaces: the selection no longer narrows the grant.
        assertEquals(Grant.ALL, s.setAllSpaces(true).grant())
    }

    @Test
    fun toggleIgnoresUnknownSpace() {
        val s = loaded.setAllSpaces(false).toggleSpace("nope")
        assertTrue(s.selected.isEmpty())
        assertFalse(s.canAllow)
    }

    @Test
    fun certShortFormatting() {
        val hex = "0123456789abcdef" + "ff".repeat(24)
        assertEquals("0123 4567 89ab cdef", ConsentState.shortCert(hex))
        assertEquals("abc", ConsentState.shortCert("abc"))
    }

    @Test
    fun reach() {
        assertEquals(ConsentState.Reach.NoSpaceChosen, loaded.reach)
        assertEquals(ConsentState.Reach.AllSpaces, loaded.setAllSpaces(true).reach)
        val narrow = loaded.setAllSpaces(false).toggleSpace("s1").toggleSpace("s2")
        assertEquals(ConsentState.Reach.Spaces(2), narrow.reach)
        assertEquals(ConsentState.Reach.Spaces(1), narrow.toggleSpace("s2").reach)
        // No space ticked yet: the body asks for a choice instead of describing "0 spaces".
        assertEquals(ConsentState.Reach.NoSpaceChosen, narrow.toggleSpace("s1").toggleSpace("s2").reach)
    }

    @Test
    fun choicesRoundTrip() {
        val narrow = loaded.setAllSpaces(false).toggleSpace("s3").toggleSpace("s1").setAccess(Access.READ_ONLY)
        assertEquals(ConsentChoices(false, listOf("s1", "s3"), Access.READ_ONLY), narrow.choices)
        assertEquals(narrow, loaded.withChoices(narrow.choices))
        assertEquals(loaded, loaded.withChoices(null))
        // The selection under all channels and the search query come back too.
        val wide = many.toggleSpace("b").setAllSpaces(true).setQuery("al")
        assertEquals(ConsentChoices(true, listOf("b"), Access.READ_WRITE, "al"), wide.choices)
        assertEquals(wide, many.withChoices(wide.choices))
    }

    @Test
    fun choicesDropSpacesNoLongerListed() {
        val restored = loaded.withChoices(ConsentChoices(false, listOf("gone", "s2"), Access.READ_WRITE))
        assertFalse(restored.allSpaces)
        assertEquals(setOf("s2"), restored.selected)
    }
}
