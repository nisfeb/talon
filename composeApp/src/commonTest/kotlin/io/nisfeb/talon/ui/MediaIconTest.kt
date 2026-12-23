package io.nisfeb.talon.ui

import io.nisfeb.talon.ui.screens.mediaIcon
import io.nisfeb.talon.urbit.MediaCategory
import kotlin.test.Test
import kotlin.test.assertEquals

class MediaIconTest {
    @Test
    fun `mediaIcon covers every category and no two share an icon`() {
        val icons = MediaCategory.entries.map { mediaIcon(it) }
        assertEquals(MediaCategory.entries.size, icons.size)
        assertEquals(icons.size, icons.map { it.name }.toSet().size, "each kind has its own icon: ${icons.map { it.name }}")
    }
}
