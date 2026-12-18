package dev.abhi.riff.youtube

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Keeps non-music videos (podcasts, interviews, reactions, trailers, long compilations, shorts…)
 * and children's content out of everything Encore suggests: Home, mixes, radio/autoplay,
 * Trending, New releases, recents and Android Auto. Search results are never filtered, so the
 * user can still find anything on purpose — and a song they pick there still plays.
 *
 * Rules are deliberately conservative; tweak the word lists below.
 */
object ContentFilter {
    private const val PREFS = "content_filter"
    private const val KEY = "hide_non_music_kids"

    /** Longest track treated as a song (longer is usually a mix, album or podcast). */
    const val MAX_SONG_SEC = 12 * 60L
    /** Shorter than this (when known) is usually a Short or a clip. */
    const val MIN_SONG_SEC = 50L

    private val _enabled = MutableStateFlow(true)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _enabled.value = prefs!!.getBoolean(KEY, true)
    }

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        prefs?.edit()?.putBoolean(KEY, on)?.apply()
    }

    private fun words(vararg w: String) =
        Regex("(?i)(^|[^\\p{L}])(" + w.joinToString("|") { Regex.escape(it) } + ")($|[^\\p{L}])")

    private val kids = words(
        "nursery rhyme", "nursery rhymes", "kids song", "kids songs", "songs for kids", "song for kids",
        "for kids", "for children", "for toddlers", "for babies", "children's songs", "childrens songs",
        "baby songs", "baby song", "lullaby for babies", "toddler", "toddlers", "kindergarten", "preschool",
        "cocomelon", "pinkfong", "baby shark", "little baby bum", "chuchu tv", "chu chu tv", "super simple songs",
        "kids tv", "bounce patrol", "blippi", "dave and ava", "infobells", "hooplakidz", "babybus", "kidzone",
        "abc song", "phonics song", "wheels on the bus", "johny johny", "twinkle twinkle",
        "bal geet", "balgeet", "बाल गीत", 
    )

    private val nonMusic = words(
        "podcast", "interview", "reaction", "reacts", "reacting", "trailer", "teaser trailer",
        "behind the scenes", "making of", "vlog", "unboxing", "review", "explained", "tutorial", "guitar lesson", "piano tutorial", "karaoke", "live stream", "livestream",
        "full movie", "full episode", "prank", "#shorts",
        "audiobook", "documentary", "analysis", "press conference", "sermon",
        "asmr", "gameplay", "walkthrough", "jukebox", "nonstop", "non-stop", "non stop", "mashup mix",
        "1 hour", "2 hours", "3 hours", "10 hours", "hour loop", "hours loop", "full album", "compilation",
    )

    fun isKids(title: String, artist: String = ""): Boolean = kids.containsMatchIn("$title  $artist")

    fun isNonMusic(title: String, artist: String = "", durationSec: Long = 0): Boolean {
        if (durationSec > MAX_SONG_SEC) return true
        if (durationSec in 1 until MIN_SONG_SEC) return true
        return nonMusic.containsMatchIn("$title  $artist")
    }

    /** True if this track may appear in suggestions. Always true when the filter is off. */
    fun allows(t: Track): Boolean =
        !_enabled.value || (!isKids(t.title, t.artist) && !isNonMusic(t.title, t.artist, t.durationSec))

    /** Mixes, playlists and channels: only the kids rule applies (titles say little about music). */
    fun allowsCollection(title: String, subtitle: String): Boolean = !_enabled.value || !isKids(title, subtitle)

    fun filter(list: List<Track>): List<Track> = if (!_enabled.value) list else list.filter(::allows)
}

/** Suggestion lists only — never apply this to search results. */
fun List<Track>.musicOnly(): List<Track> = ContentFilter.filter(this)
