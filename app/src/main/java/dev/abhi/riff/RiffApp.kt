package dev.abhi.riff

import android.app.Application
import dev.abhi.riff.account.Accounts
import dev.abhi.riff.library.Library
import dev.abhi.riff.playback.Downloads
import dev.abhi.riff.youtube.YouTubeMusic

class RiffApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLogs.install(this)
        Updater.init(this)
        YouTubeMusic.init(this)
        dev.abhi.riff.youtube.LyricsRepo.init(filesDir)
        Accounts.init(this)
        Library.init(this)
        dev.abhi.riff.playback.Sound.init(this)
        Downloads.init(this)
        dev.abhi.riff.youtube.ContentFilter.init(this)
        dev.abhi.riff.playback.GenreResolver.init(this)
        dev.abhi.riff.playback.CarLyrics.init(this)
        dev.abhi.riff.account.TvPersonal.init(this)
        dev.abhi.riff.account.JioSaavnAccount.init(this)
        dev.abhi.riff.account.AmazonMusicAccount.init(this)
        dev.abhi.riff.playback.ExternalHistory.init(this)
        SearchHistory.init(this)
        AmazonSync.init(this)
        AmazonSync.syncIfDue()
        dev.abhi.riff.playback.JioSaavnSync.init(this)
        dev.abhi.riff.playback.JioSaavnSync.syncIfDue()
        dev.abhi.riff.playback.Signals.install()
        dev.abhi.riff.youtube.Browse.personalRadio = { id -> dev.abhi.riff.account.TvPersonal.radio(id) }
        dev.abhi.riff.playback.DriveDetector.init(this)
        AiMix.init(this)
        dev.abhi.riff.playback.LockscreenPlayer.init(this)
    }
}
