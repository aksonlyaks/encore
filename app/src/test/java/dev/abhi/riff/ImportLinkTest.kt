package dev.abhi.riff

import dev.abhi.riff.playback.PlaylistImport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportLinkTest {
    @Test fun linkFromSharedText() {
        val shared = "Listen to Daily Mix 3 on JioSaavn. - https://www.saavn.com/s/mix/daily_mix_3/gqr026sjjg5EycPt65hWSsQXoWogKiNQDSykqnPk2zRFipJ62lbsgb89Smx8Tjb8CqMlFNvpAeCBbIlj9WBm8hDMHJS7uKKz"
        assertEquals("https://www.saavn.com/s/mix/daily_mix_3/gqr026sjjg5EycPt65hWSsQXoWogKiNQDSykqnPk2zRFipJ62lbsgb89Smx8Tjb8CqMlFNvpAeCBbIlj9WBm8hDMHJS7uKKz", PlaylistImport.linkIn(shared))
        assertTrue(PlaylistImport.looksImportable(shared))
        assertEquals("https://open.spotify.com/playlist/abc?si=1", PlaylistImport.linkIn("Check this out! https://open.spotify.com/playlist/abc?si=1."))
    }
}
