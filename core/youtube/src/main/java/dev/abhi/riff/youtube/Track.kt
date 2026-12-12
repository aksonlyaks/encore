package dev.abhi.riff.youtube

/** A playable song, independent of NewPipeExtractor types so the UI never depends on them. */
data class Track(
    val videoId: String,
    val title: String,
    val artist: String,
    val durationSec: Long,
    val thumbnailUrl: String?,
)

/** A resolved, short-lived audio stream URL (googlevideo URLs expire after roughly 6 hours). */
data class AudioSource(
    val url: String,
    val mimeType: String?,
    val bitrateKbps: Int,
    val contentLength: Long,
    val resolvedAtMs: Long,
    /** YouTube's measured loudness relative to its reference; positive = louder than reference. */
    val loudnessDb: Double? = null,
    val quality: AudioQuality = AudioQuality.HIGH,
) {
    /** "Opus" / "AAC" / … for display. */
    val codec: String get() = when {
        mimeType == null -> "Audio"
        mimeType.contains("webm") || mimeType.contains("opus") -> "Opus"
        mimeType.contains("mp4") || mimeType.contains("m4a") -> "AAC"
        else -> mimeType.substringAfter('/').uppercase()
    }
}

/** Stream quality tiers YouTube actually serves for audio-only formats. */
enum class AudioQuality(val label: String, val detail: String) {
    HIGH("High", "Best available: Opus ~160 kbps, or AAC 256 kbps when offered"),
    NORMAL("Normal", "About 128 kbps"),
    LOW("Data saver", "About 50–70 kbps"),
}

enum class CollectionType { ALBUM, PLAYLIST, ARTIST }

/** An album, playlist or artist shown as a card or row; [url] opens its detail page. */
data class MusicCollection(
    val url: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val type: CollectionType,
)

data class PlaylistDetail(
    val url: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String?,
    val tracks: List<Track>,
)

data class ArtistDetail(
    val url: String,
    val name: String,
    val avatarUrl: String?,
    val bannerUrl: String?,
    val subscribers: Long,
    val songs: List<Track>,
    val albums: List<MusicCollection>,
)
