package dev.abhi.riff.youtube

/**
 * Picks the right version of a song in suggestions: the original rather than covers, live takes,
 * "slowed + reverb" edits or lyric-video re-uploads, and never the same song twice in one list.
 * Variants are kept when the seed song is itself that kind of variant (a lofi seed gets lofi).
 */
object Versions {
    private val variantWords = listOf(
        "cover", "unplugged", "acoustic", "slowed", "reverb", "sped up", "speed up", "nightcore",
        "lofi", "lo-fi", "lo fi", "8d", "16d", "remix", "mashup", "karaoke", "instrumental", "reprise",
        "female version", "male version", "bass boosted",
    )
    private val variantRegex = Regex(
        "(?i)(?:^|[\\s(\\[|\\-–])(" + variantWords.joinToString("|") { Regex.escape(it.trim()) } + ")(?:$|[\\s)\\]|\\-–,])",
    )
    private val noise = Regex(
        "(?i)[(\\[](?:[^)\\]]*?(?:official|video|audio|lyric|lyrics|lyrical|visualizer|hd|4k|full song|full video|from|feat\\.?|ft\\.?)[^)\\]]*)[)\\]]",
    )
    private val tail = Regex("(?i)\\s*[|｜].*$")

    /** "Live" only as a label ("(Live)", "- Live", "Live at …"), so "Live Your Life" stays an original. */
    private val liveRegex = Regex("(?i)[(\\[]\\s*live\\b|[-–|]\\s*live\\b|\\blive (?:at|from|in|on|session|version|performance|concert)\\b")

    /** Which variant kinds a title is ("live", "slowed"…); empty = original. */
    fun kinds(title: String): Set<String> =
        variantRegex.findAll(title).map { it.groupValues[1].lowercase().replace("-", " ").replace("lo fi", "lofi") }.toSet() +
            (if (liveRegex.containsMatchIn(title)) setOf("live") else emptySet())

    /** Title reduced to the song name: no "(Official Video)", no "| Movie | Singer" tail. */
    fun core(title: String): String =
        title.replace(noise, " ").replace(tail, "").substringBefore(" - ").let { it.ifBlank { title } }
            .lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** Key for "same song": core title plus first artist word. */
    fun key(t: Track): String = core(t.title) + "|" + t.artist.lowercase().removeSuffix(" - topic").split(',', '&', ' ').firstOrNull().orEmpty()

    /** Drops variants the seed isn't, the seed itself in another upload, and duplicates. */
    fun clean(list: List<Track>, seed: Track? = null): List<Track> {
        val allowed = seed?.let { kinds(it.title) }.orEmpty()
        val seedKey = seed?.let(::key)
        val seen = HashSet<String>()
        val out = list.filter { t ->
            val extra = kinds(t.title) - allowed
            extra.isEmpty() && key(t).let { k -> (seed == null || t.videoId == seed.videoId || k != seedKey) && seen.add(k) }
        }
        // Never empty a radio entirely just because everything was a variant.
        return if (out.size >= minOf(5, list.size)) out else list.distinctBy(::key)
    }
}
