package dev.abhi.riff.youtube

import java.util.concurrent.ConcurrentHashMap

/**
 * Curated playlists per music language (JioSaavn-style "Top Hindi", "Punjabi Party"…), found by
 * searching YouTube Music's playlists and preferring YouTube Music's own editorial ones.
 */
object Editorial {
    val languages = listOf(
        "Hindi", "Punjabi", "English", "Tamil", "Telugu", "Bengali", "Marathi", "Kannada", "Malayalam", "Gujarati", "Bhojpuri",
    )

    private val cache = ConcurrentHashMap<String, Pair<Long, List<MusicCollection>>>()

    suspend fun playlists(language: String): List<MusicCollection> {
        cache[language]?.takeIf { System.currentTimeMillis() - it.first < 6 * 60 * 60_000 }?.let { return it.second }
        val queries = listOf("Top $language songs", "$language hits", "$language romantic", "$language party", "new $language songs")
        val found = queries.flatMap { q ->
            runCatching { Browse.searchCollections(q, CollectionType.PLAYLIST) }.getOrDefault(emptyList()).take(6)
        }
        val list = found.distinctBy { it.url }
            .filter { ContentFilter.allowsCollection(it.title, it.subtitle) }
            .sortedByDescending { it.subtitle.contains("YouTube Music", ignoreCase = true) }
            .take(14)
        if (list.isNotEmpty()) cache[language] = System.currentTimeMillis() to list
        return list
    }
}
