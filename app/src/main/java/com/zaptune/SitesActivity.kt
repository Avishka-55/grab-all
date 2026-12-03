package com.zaptune

import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.zaptune.youtube.YouTubeActivity
import java.text.NumberFormat
import java.util.Locale

/**
 * Modern Explore & More hub:
 * - Launches native Ad-Free YouTube, YouTube Web (for account sign-in/browsing),
 *   and WhatsApp Status Saver directly inside ZapTune.
 * - Clearly explains Share-to-ZapTune and Copy-&-Paste downloading from other
 *   apps (Facebook, Instagram, TikTok, X, etc.) without broken WebView login walls.
 * - Displays popular supported platforms + total yt-dlp extractor count.
 */
class SitesActivity : AppCompatActivity() {

    companion object {
        /** Extractors in the bundled yt-dlp, counted with --list-extractors. */
        const val TOTAL_EXTRACTORS = 1755
        private const val FEATURED_PLATFORM_COUNT = 9
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_sites)

        findViewById<View>(R.id.sitesBack).setOnClickListener { finish() }

        // Section 1: Quick Launch inside ZapTune
        findViewById<View>(R.id.moreCardYouTube).setOnClickListener {
            openWithTransition(Intent(this, YouTubeActivity::class.java))
        }
        findViewById<View>(R.id.moreCardYouTubeWeb).setOnClickListener {
            openWithTransition(
                Intent(this, BrowseActivity::class.java)
                    .putExtra("start_url", "https://m.youtube.com")
            )
        }
        findViewById<View>(R.id.moreCardWaStatus).setOnClickListener {
            openWithTransition(Intent(this, StatusActivity::class.java))
        }

        // Section 2: Copy & Paste quick jump back to Search
        val goToSearch = View.OnClickListener { finish() }
        findViewById<View>(R.id.morePasteLinkCard).setOnClickListener(goToSearch)
        findViewById<View>(R.id.morePasteLinkBtn).setOnClickListener(goToSearch)

        // Section 3: Supported Platforms grid (YouTube opens directly; others show clean Share/Paste guide)
        findViewById<View>(R.id.platYouTube).setOnClickListener {
            openWithTransition(Intent(this, YouTubeActivity::class.java))
        }
        val sharePlatforms = listOf(
            R.id.platTikTok to "TikTok",
            R.id.platInstagram to "Instagram",
            R.id.platFacebook to "Facebook",
            R.id.platX to "X (Twitter)",
            R.id.platReddit to "Reddit",
            R.id.platTwitch to "Twitch",
            R.id.platSoundCloud to "SoundCloud",
            R.id.platVimeo to "Vimeo"
        )
        for ((viewId, platformName) in sharePlatforms) {
            findViewById<View>(viewId).setOnClickListener {
                showPlatformGuideSheet(platformName)
            }
        }

        val nf = NumberFormat.getIntegerInstance(Locale.US)
        findViewById<TextView>(R.id.sitesCountBadge).text =
            "${nf.format(TOTAL_EXTRACTORS)} sites"
        val remaining = TOTAL_EXTRACTORS - FEATURED_PLATFORM_COUNT
        findViewById<TextView>(R.id.sitesMore).text =
            "Plus Dailymotion, Pinterest, LinkedIn & ${nf.format(remaining)}+ more sites via Share or Paste"
    }

    private fun openWithTransition(intent: Intent) {
        startActivity(intent)
        @Suppress("DEPRECATION")
        overridePendingTransition(R.anim.page_enter, R.anim.page_exit)
    }

    /**
     * Clean dark bottom sheet explaining the two effortless ways to download
     * from social/media apps without ever needing an in-app browser login.
     */
    private fun showPlatformGuideSheet(platformName: String) {
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val colorBg = Color.parseColor("#161726")
        val colorCard = Color.parseColor("#202236")
        val colorText = ContextCompat.getColor(this, R.color.zaptune_text)
        val colorSub = ContextCompat.getColor(this, R.color.zaptune_subtext)
        val colorOrange = ContextCompat.getColor(this, R.color.zaptune_orange)

        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val sheet = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadii = floatArrayOf(
                    dp(20).toFloat(), dp(20).toFloat(),
                    dp(20).toFloat(), dp(20).toFloat(),
                    0f, 0f, 0f, 0f
                )
                setColor(colorBg)
            }
            setPadding(dp(20), dp(12), dp(20), dp(22))
        }

        // Handle pill
        sheet.addView(
            View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(4)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = dp(16)
                }
                background = GradientDrawable().apply {
                    cornerRadius = dp(2).toFloat()
                    setColor(0x4DFFFFFF)
                }
            }
        )

        // Title
        sheet.addView(
            TextView(this).apply {
                text = "Download from $platformName"
                setTextColor(colorText)
                textSize = 18f
                setTypeface(typeface, Typeface.BOLD)
            }
        )
        sheet.addView(
            TextView(this).apply {
                text = "No login inside ZapTune required — use the official $platformName app:"
                setTextColor(colorSub)
                textSize = 12.5f
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(4)
                    bottomMargin = dp(14)
                }
            }
        )

        fun buildMethodCard(badge: String, title: String, detail: String, accented: Boolean): View {
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(colorCard)
                    setStroke(dp(1), if (accented) 0x55FF7A18 else 0x22FFFFFF)
                }
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }

                addView(
                    TextView(this@SitesActivity).apply {
                        text = "$badge  $title"
                        setTextColor(if (accented) colorOrange else colorText)
                        textSize = 13.5f
                        setTypeface(typeface, Typeface.BOLD)
                    }
                )
                addView(
                    TextView(this@SitesActivity).apply {
                        text = detail
                        setTextColor(Color.parseColor("#D4D8E8"))
                        textSize = 12f
                        setLineSpacing(dp(2).toFloat(), 1f)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = dp(4) }
                    }
                )
            }
        }

        sheet.addView(
            buildMethodCard(
                badge = "↗",
                title = "Share directly (Fastest)",
                detail = "Open any video in $platformName → tap Share → pick ZapTune to download HD video or MP3 audio.",
                accented = true
            )
        )
        sheet.addView(
            buildMethodCard(
                badge = "📋",
                title = "Copy & Paste link",
                detail = "Tap Copy Link in $platformName, then paste it into ZapTune's Search bar on the Home screen.",
                accented = false
            )
        )

        // Action row
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        val closeBtn = TextView(this).apply {
            text = "Close"
            gravity = Gravity.CENTER
            setTextColor(colorSub)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setBackgroundResource(R.drawable.yt_chip_bg)
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { dialog.dismiss() }
        }
        val pasteBtn = TextView(this).apply {
            text = "Go to Search & Paste →"
            gravity = Gravity.CENTER
            setTextColor(colorText)
            textSize = 13.5f
            setTypeface(typeface, Typeface.BOLD)
            setBackgroundResource(R.drawable.yt_chip_selected)
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1.8f)
            setOnClickListener {
                dialog.dismiss()
                finish()
            }
        }
        btnRow.addView(closeBtn)
        btnRow.addView(pasteBtn)
        sheet.addView(btnRow)

        dialog.setContentView(sheet)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(R.anim.page_pop_enter, R.anim.page_pop_exit)
    }
}
