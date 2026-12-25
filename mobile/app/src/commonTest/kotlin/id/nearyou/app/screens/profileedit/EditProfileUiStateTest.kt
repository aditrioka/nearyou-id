package id.nearyou.app.screens.profileedit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `profile-edit` D6 — the pure save gate + code-point counters. */
class EditProfileUiStateTest {
    private fun state(
        displayName: String = "Raka Pratama",
        bio: String = "Penyuka kopi",
        phase: EditProfilePhase = EditProfilePhase.Editing,
        isSaving: Boolean = false,
        saved: Boolean = false,
    ) = editProfileUiState(
        phase = phase,
        username = "raka.jkt",
        displayName = displayName,
        bio = bio,
        loadedDisplayName = "Raka Pratama",
        loadedBio = "Penyuka kopi",
        isSaving = isSaving,
        saved = saved,
    )

    @Test
    fun countersCountCodePoints() {
        val s = state(displayName = "😀".repeat(50), bio = "😀".repeat(161))
        assertEquals(50, s.displayNameCount)
        assertEquals(161, s.bioCount)
        assertFalse(s.displayNameOverLimit)
        assertTrue(s.bioOverLimit)
        assertEquals(12, state().displayNameCount)
        assertEquals(12, state().bioCount)
    }

    // The server trims before it measures, so edge whitespace never counts toward the limit.
    @Test
    fun countersCountTheTrimmedText() {
        val s = state(displayName = "a".repeat(50) + "  ", bio = " " + "b".repeat(160) + "\n")
        assertEquals(50, s.displayNameCount)
        assertEquals(160, s.bioCount)
        assertFalse(s.displayNameOverLimit)
        assertFalse(s.bioOverLimit)
        assertTrue(s.saveEnabled, "a 50-code-point name with a trailing space is savable")
    }

    @Test
    fun saveIsGatedOnBlankOverLimitAndUnchangedInput() {
        assertFalse(state().saveEnabled, "unchanged")
        assertFalse(state(displayName = "").saveEnabled, "cleared")
        assertFalse(state(displayName = "   ").saveEnabled, "blank")
        assertFalse(state(displayName = "a".repeat(51)).saveEnabled, "51 code points")
        assertTrue(state(displayName = "a".repeat(50)).saveEnabled, "50 code points")
        assertFalse(state(bio = "b".repeat(161)).saveEnabled, "bio over limit")
        assertTrue(state(bio = "").saveEnabled, "clearing the bio is a change")
        assertTrue(state(displayName = "Raka P").saveEnabled, "a real change")
        assertFalse(state(displayName = "Raka Pratama  ", bio = " Penyuka kopi").saveEnabled, "edge whitespace only")
    }

    @Test
    fun saveIsClosedWhileSavingAfterACommittedSaveAndOutsideTheEditor() {
        assertFalse(state(displayName = "Raka P", isSaving = true).saveEnabled)
        assertFalse(state(displayName = "Raka P", saved = true).saveEnabled)
        assertFalse(state(displayName = "Raka P", phase = EditProfilePhase.Loading).saveEnabled)
        assertFalse(state(displayName = "Raka P", phase = EditProfilePhase.LoadError).saveEnabled)
    }

    // Leaving asks exactly while this is true.
    @Test
    fun aChangeIsUnsaved_unlessItIsEdgeWhitespace_orASaveMayAlreadyHaveIt() {
        assertFalse(state().hasUnsavedChange, "unchanged")
        assertFalse(state(displayName = "Raka Pratama  ", bio = " Penyuka kopi").hasUnsavedChange, "edge whitespace only")
        assertTrue(state(displayName = "Raka P").hasUnsavedChange, "name")
        assertTrue(state(displayName = "").hasUnsavedChange, "emptied name")
        assertTrue(state(bio = "").hasUnsavedChange, "emptied bio")
        assertTrue(state(bio = "b".repeat(161)).hasUnsavedChange, "over the limit")
        assertFalse(state(displayName = "Raka P", isSaving = true).hasUnsavedChange, "save in flight")
        assertFalse(state(displayName = "Raka P", saved = true).hasUnsavedChange, "saved")
    }
}
