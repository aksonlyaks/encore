package dev.abhi.riff

import dev.abhi.riff.youtube.Track
import dev.abhi.riff.youtube.Versions
import org.junit.Assert.assertEquals
import org.junit.Test

class VersionsTest {
    private fun t(id: String, title: String, artist: String = "Arijit Singh") = Track(id, title, artist, 240, null)

    @Test fun kinds() {
        assertEquals(emptySet<String>(), Versions.kinds("Tum Hi Ho (Official Video) | Aashiqui 2"))
        assertEquals(setOf("slowed", "reverb"), Versions.kinds("Tum Hi Ho [Slowed + Reverb]"))
        assertEquals(setOf("live"), Versions.kinds("Kesariya - Live at Mumbai"))
        assertEquals(setOf("cover"), Versions.kinds("Perfect (Cover)"))
        assertEquals(emptySet<String>(), Versions.kinds("Alive"))
        assertEquals(emptySet<String>(), Versions.kinds("Live Your Life"))
    }

    @Test fun clean() {
        val list = listOf(
            t("a", "Tum Hi Ho"), t("b", "Kesariya (Official Video)"), t("c", "Kesariya - Lyrical | Brahmastra"),
            t("d", "Channa Mereya Slowed Reverb"), t("e", "Raabta"), t("f", "Ilahi"), t("g", "Agar Tum Saath Ho"),
            t("h", "Tum Hi Ho (Lyric Video)"),
        )
        val out = Versions.clean(list, t("a", "Tum Hi Ho")).map { it.videoId }
        println(out)
        assertEquals(listOf("a", "b", "e", "f", "g"), out)
    }
}
