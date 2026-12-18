package dev.abhi.riff.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import dev.abhi.riff.youtube.Track

fun Track.toMediaItem(): MediaItem = MediaItem.Builder()
    .setMediaId(videoId)
    .setUri(PlaybackService.trackUri(videoId))
    .setMediaMetadata(
        MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(artist)
            .setArtworkUri(thumbnailUrl?.let(Uri::parse))
            .setDurationMs(durationSec * 1000)
            .setIsPlayable(true)
            .setIsBrowsable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .apply {
                if (artist.isNotBlank()) setExtras(android.os.Bundle().apply {
                    putString(AutoBrowser.SUBTITLE_LINK, AutoBrowser.artistLink(artist))
                })
            }
            .build(),
    )
    .build()

fun MediaItem.toTrack(): Track = Track(
    videoId = mediaId,
    title = mediaMetadata.title?.toString().orEmpty(),
    artist = mediaMetadata.artist?.toString().orEmpty(),
    durationSec = (mediaMetadata.durationMs ?: 0L) / 1000,
    thumbnailUrl = mediaMetadata.artworkUri?.toString(),
)
