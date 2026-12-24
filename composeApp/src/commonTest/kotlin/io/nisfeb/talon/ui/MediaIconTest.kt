package io.nisfeb.talon.ui

import io.nisfeb.talon.ui.screens.mediaIcon
import io.nisfeb.talon.ui.icons.TalonIcons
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

    @Test
    fun `each kind of media is drawn with the icon that looks like it`() {
        assertEquals(TalonIcons.Image, mediaIcon(MediaCategory.Photo))
        assertEquals(TalonIcons.Videocam, mediaIcon(MediaCategory.Video))
        assertEquals(TalonIcons.Gif, mediaIcon(MediaCategory.Gif))
        assertEquals(TalonIcons.Mic, mediaIcon(MediaCategory.Voice))
        assertEquals(TalonIcons.MusicNote, mediaIcon(MediaCategory.Audio))
        assertEquals(TalonIcons.Description, mediaIcon(MediaCategory.File))
        assertEquals(TalonIcons.Link, mediaIcon(MediaCategory.Link))
    }
}
