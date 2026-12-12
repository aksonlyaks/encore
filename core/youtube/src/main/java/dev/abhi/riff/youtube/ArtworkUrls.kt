package dev.abhi.riff.youtube

/**
 * Thumbnails from search/feeds are often 60–480 px. These helpers rewrite them to large versions:
 * Google image URLs take a size suffix; i.ytimg video thumbnails have fixed larger variants, some of
 * which don't exist for every video, so callers walk [candidates] until one loads.
 */
object ArtworkUrls {
    private val googleSize = Regex("=(?:[wsh]\\d+)[^/]*$")
    private val ytVideo = Regex("i\\d?\\.ytimg\\.com/vi(?:_webp)?/([\\w-]{11})/")

    fun candidates(url: String?, px: Int = 1080): List<String?> {
        url ?: return listOf(null)
        if (url.contains("googleusercontent.com") || url.contains("ggpht.com")) {
            val big = if (googleSize.containsMatchIn(url)) url.replace(googleSize, "=w$px-h$px-l90-rj") else url
            return listOf(big, url).distinct()
        }
        val id = ytVideo.find(url)?.groupValues?.get(1) ?: return listOf(url)
        return listOf(
            "https://i.ytimg.com/vi/$id/maxresdefault.jpg",
            "https://i.ytimg.com/vi/$id/hq720.jpg",
            "https://i.ytimg.com/vi/$id/sddefault.jpg",
            url,
        ).distinct()
    }

    fun hiRes(url: String?, px: Int = 1080): String? = candidates(url, px).first()
}
