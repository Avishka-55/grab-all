package com.zaptune

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.zaptune.youtube.YouTubeActivity

/**
 * Supported sites hub: popular sites tappable to open directly inside ZapTune,
 * plus concise Share-to-ZapTune and Open-&-Grab guidance cards and extractor count.
 */
class SitesActivity : AppCompatActivity() {

    companion object {
        /** Extractors in the bundled yt-dlp, counted with --list-extractors. */
        const val TOTAL_EXTRACTORS = 1755
    }

    private val sites = listOf(
        "YouTube" to "https://www.youtube.com",
        "YouTube Web (Ad-Free)" to "https://m.youtube.com",
        "TikTok" to "https://www.tiktok.com",
        "Instagram" to "https://www.instagram.com",
        "Facebook" to "https://www.facebook.com",
        "X (Twitter)" to "https://x.com",
        "Twitch" to "https://www.twitch.tv",
        "Vimeo" to "https://vimeo.com",
        "Dailymotion" to "https://www.dailymotion.com",
        "SoundCloud" to "https://soundcloud.com",
        "Reddit" to "https://www.reddit.com"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sites)

        findViewById<TextView>(R.id.sitesBack).setOnClickListener { finish() }

        val listView = findViewById<ListView>(R.id.sitesList)
        val inflater = LayoutInflater.from(this)
        listView.adapter = object : BaseAdapter() {
            override fun getCount(): Int = sites.size
            override fun getItem(position: Int): Pair<String, String> = sites[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView ?: inflater.inflate(R.layout.item_site_row, parent, false)
                val (name, url) = sites[position]
                row.findViewById<TextView>(R.id.siteRowName).text = name
                val host = Uri.parse(url).host?.removePrefix("www.") ?: url
                row.findViewById<TextView>(R.id.siteRowHost).text = host
                return row
            }
        }
        listView.setOnItemClickListener { _, _, position, _ ->
            val (name, url) = sites[position]
            if (name == "YouTube") {
                startActivity(Intent(this, YouTubeActivity::class.java))
            } else {
                startActivity(
                    Intent(this, BrowseActivity::class.java).putExtra("start_url", url)
                )
            }
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.page_enter, R.anim.page_exit)
        }
        val more = TOTAL_EXTRACTORS - sites.size
        findViewById<TextView>(R.id.sitesMore).text = getString(
            R.string.sites_more, more, TOTAL_EXTRACTORS
        )
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(R.anim.page_pop_enter, R.anim.page_pop_exit)
    }
}
