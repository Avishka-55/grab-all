package com.zaptune.engine

/**
 * What a link is, from its shape alone — no network call, so the
 * Grab panel appears instantly.
 *
 * A /watch link that also carries a playlist address is still a
 * VIDEO: it is the video the user opened, and downloading "the
 * playlist" from it would be a surprise.
 */
enum class LinkKind { VIDEO, PLAYLIST, UNKNOWN }

object LinkDetector {

    fun detect(url: String, strictYouTube: Boolean = false): LinkKind {
        val lower = url.lowercase()
        if (lower.contains("youtube.com/playlist") ||
            lower.contains("music.youtube.com/playlist")
        ) {
            return LinkKind.PLAYLIST
        }
        if (lower.contains("youtube.com/watch") ||
            lower.contains("youtube.com/shorts/") ||
            lower.contains("youtube.com/embed/") ||
            lower.contains("youtube.com/live/") ||
            lower.contains("music.youtube.com/watch") ||
            lower.contains("youtu.be/")
        ) {
            return LinkKind.VIDEO
        }
        // Main screen: any other http(s) link is still a single
        // download (yt-dlp handles many sites) — the video panel.
        // Browser (strict): anything else is "not detected".
        return if (!strictYouTube && lower.startsWith("http")) {
            LinkKind.VIDEO
        } else {
            LinkKind.UNKNOWN
        }
    }

    /**
     * Strict heuristic used ONLY for the automatic clipboard banner so random
     * non-video URLs (GitHub, Google, shopping links, homepages, etc.) never
     * trigger a false "Video link on clipboard" popup. Manual paste and Share
     * still accept any http(s) URL for all 1,755 yt-dlp extractors.
     */
    fun isLikelyMediaUrl(url: String): Boolean {
        val uri = try {
            android.net.Uri.parse(url.trim())
        } catch (_: Exception) {
            return false
        }
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.lowercase()?.removePrefix("www.")?.removePrefix("m.") ?: return false
        val path = uri.path?.lowercase().orEmpty()
        val query = uri.query?.lowercase().orEmpty()

        // Direct media file URLs
        val directExts = listOf(".mp4", ".m3u8", ".mp3", ".m4a", ".webm", ".mkv", ".mov")
        if (directExts.any { path.endsWith(it) }) return true

        // YouTube (only actual videos, shorts, live streams, or playlists — not homepage)
        if (host == "youtu.be") {
            return path.trim('/').length >= 11
        }
        if (host == "youtube.com" || host == "music.youtube.com") {
            return path.startsWith("/watch") ||
                path.startsWith("/shorts/") ||
                path.startsWith("/live/") ||
                path.startsWith("/embed/") ||
                path.startsWith("/playlist")
        }

        // TikTok
        if (host == "vm.tiktok.com" || host == "vt.tiktok.com") {
            return path.trim('/').isNotEmpty()
        }
        if (host == "tiktok.com") {
            return path.contains("/video/") ||
                path.contains("/photo/") ||
                path.startsWith("/t/")
        }

        // Instagram
        if (host == "instagram.com" || host == "instagr.am") {
            return path.startsWith("/reel/") ||
                path.startsWith("/reels/") ||
                path.startsWith("/p/") ||
                path.startsWith("/tv/") ||
                path.startsWith("/stories/") ||
                path.startsWith("/share/")
        }

        // Facebook
        if (host == "fb.watch") {
            return path.trim('/').isNotEmpty()
        }
        if (host == "facebook.com" || host == "web.facebook.com") {
            return path.startsWith("/watch") ||
                path.startsWith("/reel/") ||
                path.contains("/videos/") ||
                path.startsWith("/share/v/") ||
                path.startsWith("/share/r/") ||
                query.contains("v=") ||
                query.contains("story_fbid=")
        }

        // X / Twitter
        if (host == "x.com" || host == "twitter.com") {
            return path.contains("/status/") || path.contains("/i/broadcasts/")
        }

        // Reddit
        if (host == "v.redd.it") return path.trim('/').isNotEmpty()
        if (host == "reddit.com") return path.contains("/comments/") || path.startsWith("/r/") && path.contains("/s/")

        // Twitch
        if (host == "clips.twitch.tv") return path.trim('/').isNotEmpty()
        if (host == "twitch.tv") return path.contains("/videos/") || path.contains("/clip/")

        // Vimeo
        if (host == "vimeo.com") return Regex("^/\\d+").containsMatchIn(path)
        if (host == "player.vimeo.com") return path.startsWith("/video/")

        // Dailymotion
        if (host == "dai.ly") return path.trim('/').isNotEmpty()
        if (host == "dailymotion.com") return path.startsWith("/video/")

        // SoundCloud (needs at least /artist/track)
        if (host == "on.soundcloud.com") return path.trim('/').isNotEmpty()
        if (host == "soundcloud.com") {
            val segs = path.trim('/').split('/').filter { it.isNotBlank() }
            return segs.size >= 2
        }

        // Pinterest / Streamable / Rumble / Bilibili / Loom / Threads
        if (host == "pin.it") return path.trim('/').isNotEmpty()
        if (host.endsWith("pinterest.com")) return path.startsWith("/pin/")
        if (host == "streamable.com") return path.trim('/').isNotEmpty()
        if (host == "rumble.com") return path.endsWith(".html") || path.startsWith("/v")
        if (host == "bilibili.com" || host == "b23.tv") return path.contains("/video/") || host == "b23.tv" && path.trim('/').isNotEmpty()
        if (host == "loom.com") return path.startsWith("/share/")
        if (host == "threads.net" || host == "threads.com") return path.contains("/post/")

        return false
    }

    /** Short preview for a panel header ("youtube.com/watch?v=…"). */
    fun preview(url: String): String {
        val stripped = url.removePrefix("https://").removePrefix("http://")
        return if (stripped.length > 48) stripped.take(48) + "…" else stripped
    }
}
