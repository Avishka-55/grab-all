package com.zaptune

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.SuperscriptSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.zaptune.engine.FastYouTubeDownloader
import com.zaptune.engine.LinkDetector
import com.zaptune.engine.LinkKind
import com.zaptune.engine.WebViewCookieSync
import com.zaptune.youtube.DownloadSheetHelper
import com.zaptune.youtube.YouTubeActivity
import com.zaptune.youtube.YouTubePlaybackService
import com.zaptune.youtube.YouTubePlayerActivity
import com.zaptune.youtube.YtItem

/**
 * Grab Home tab hosted inside [MainActivity]'s single-activity bottom-nav shell.
 */
class ZapFragment : Fragment(), MainActivity.TabFragment {

    private lateinit var linkInput: EditText
    private lateinit var clearLinkButton: TextView
    private lateinit var linkActionCard: LinearLayout
    private lateinit var linkActionTitle: TextView
    private lateinit var linkActionPreview: TextView
    private lateinit var linkPlayNowBtn: TextView
    private lateinit var linkDownloadBtn: TextView
    private lateinit var clipboardBanner: LinearLayout
    private lateinit var clipboardLabel: TextView
    private lateinit var clipboardPreview: TextView
    private lateinit var clipboardActionBtn: TextView
    private lateinit var clipboardDismissBtn: TextView
    private lateinit var mainTabs: List<TextView>

    private var detectedClipboardUrl: String? = null
    private var dismissedClipboardUrl: String? = null
    private var pendingShareIntent: Intent? = null
    private var tabActive = true

    private val hintHandler = Handler(Looper.getMainLooper())
    private val rotatingHints = listOf(
        "Search or paste a link…",
        "Paste any video URL…",
        "Search YouTube…"
    )
    private var hintIdx = 0
    private val hintCycler = object : Runnable {
        override fun run() {
            if (tabActive && isResumed && ::linkInput.isInitialized &&
                linkInput.text.isNullOrEmpty() && !linkInput.hasFocus()
            ) {
                hintIdx = (hintIdx + 1) % rotatingHints.size
                linkInput.animate().alpha(0.35f).setDuration(140L).withEndAction {
                    if (!isAdded) return@withEndAction
                    linkInput.hint = rotatingHints[hintIdx]
                    linkInput.animate().alpha(1f).setDuration(180L).start()
                }.start()
            }
            if (tabActive && isResumed) {
                hintHandler.postDelayed(this, 3200L)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_grab, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val ctx = requireContext()
        val density = resources.displayMetrics.density

        // Minimalist Option 1 ambient mesh spotlight synced smoothly to the search pill center
        val backdrop = view.findViewById<View>(R.id.grabCosmosBackdrop)
        val searchGlowWrap = view.findViewById<FrameLayout>(R.id.searchGlowWrap)
        val meshDrawable = ZapChromeDrawables.AmbientMeshBackdropDrawable()
        backdrop.background = meshDrawable
        fun syncSpotlight() {
            if (backdrop.height <= 0 || searchGlowWrap.height <= 0) return
            val rootLoc = IntArray(2)
            val searchLoc = IntArray(2)
            backdrop.getLocationInWindow(rootLoc)
            searchGlowWrap.getLocationInWindow(searchLoc)
            meshDrawable.focusYPx = (searchLoc[1] - rootLoc[1]) + searchGlowWrap.height * 0.5f
        }
        searchGlowWrap.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncSpotlight() }
        searchGlowWrap.post { syncSpotlight() }

        // Top nav bar: Option A midnight-indigo with flush 32dp curved bottom & subtle glow
        view.findViewById<FrameLayout>(R.id.header).background =
            ZapChromeDrawables.TopBarGlowDrawable(density)
        ZapChromeDrawables.getTightBrandLogo(ctx)?.let { tightLogo ->
            view.findViewById<ImageView>(R.id.headerBrandIcon).setImageBitmap(tightLogo)
        }
        val brandText = view.findViewById<TextView>(R.id.headerBrandText)
        val orangeColor = ContextCompat.getColor(ctx, R.color.zaptune_orange)
        brandText.text = SpannableStringBuilder("ZapTune®").apply {
            setSpan(ForegroundColorSpan(Color.WHITE), 0, 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(orangeColor), 3, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(SuperscriptSpan(), 7, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(RelativeSizeSpan(0.54f), 7, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }

        // Smoked-glass search capsule with subtle silver-white rim + softened orange flares
        searchGlowWrap.background =
            ZapChromeDrawables.SearchPillGlowDrawable(density, glowInsetYDp = 12f)

        linkInput = view.findViewById(R.id.linkInput)
        clearLinkButton = view.findViewById(R.id.clearLinkButton)
        linkActionCard = view.findViewById(R.id.linkActionCard)
        linkActionTitle = view.findViewById(R.id.linkActionTitle)
        linkActionPreview = view.findViewById(R.id.linkActionPreview)
        linkPlayNowBtn = view.findViewById(R.id.linkPlayNowBtn)
        linkDownloadBtn = view.findViewById(R.id.linkDownloadBtn)
        clipboardBanner = view.findViewById(R.id.clipboardBanner)
        clipboardLabel = view.findViewById(R.id.clipboardLabel)
        clipboardPreview = view.findViewById(R.id.clipboardPreview)
        clipboardActionBtn = view.findViewById(R.id.clipboardActionBtn)
        clipboardDismissBtn = view.findViewById(R.id.clipboardDismissBtn)

        fun triggerDetectedClipboardLink() {
            val url = detectedClipboardUrl ?: return
            dismissedClipboardUrl = url
            clipboardBanner.visibility = View.GONE
            val kind = LinkDetector.detect(url)
            if (kind == LinkKind.UNKNOWN) return
            openUnifiedDownloadSheet(url, kind, clearInputOnAction = false)
        }
        clipboardBanner.setOnClickListener { triggerDetectedClipboardLink() }
        clipboardActionBtn.setOnClickListener { triggerDetectedClipboardLink() }
        clipboardDismissBtn.setOnClickListener {
            dismissedClipboardUrl = detectedClipboardUrl
            clipboardBanner.visibility = View.GONE
        }

        clearLinkButton.setOnClickListener {
            linkInput.setText("")
            updateLinkActionState("")
        }

        linkInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val raw = s?.toString().orEmpty()
                clearLinkButton.visibility = if (raw.isNotEmpty()) View.VISIBLE else View.GONE
                updateLinkActionState(raw.trim())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        linkPlayNowBtn.setOnClickListener {
            val url = linkInput.text?.toString()?.trim().orEmpty()
            if (url.isEmpty()) return@setOnClickListener
            val kind = LinkDetector.detect(url)
            val plId = FastYouTubeDownloader.extractPlaylistId(url)
            val vidId = FastYouTubeDownloader.extractVideoId(url)
            if (kind == LinkKind.PLAYLIST && !plId.isNullOrBlank()) {
                linkInput.setText("")
                launchWithSmoothTransition(
                    Intent(ctx, YouTubeActivity::class.java)
                        .putExtra("start_playlist_id", plId)
                )
            } else if (!vidId.isNullOrBlank()) {
                val item = YtItem(
                    id = vidId,
                    title = "YouTube Video",
                    channel = "",
                    thumbnailUrl = "https://i.ytimg.com/vi/$vidId/hqdefault.jpg"
                )
                linkInput.setText("")
                YouTubePlaybackService.withService(ctx) { svc ->
                    svc.playItem(item, audioOnly = false)
                }
                launchWithSmoothTransition(
                    Intent(ctx, YouTubePlayerActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra("restore_video", true)
                    }
                )
            } else {
                openUnifiedDownloadSheet(url, kind, clearInputOnAction = true)
            }
        }

        linkDownloadBtn.setOnClickListener {
            val url = linkInput.text?.toString()?.trim().orEmpty()
            val kind = LinkDetector.detect(url)
            if (url.isNotEmpty() && kind != LinkKind.UNKNOWN) {
                openUnifiedDownloadSheet(url, kind, clearInputOnAction = true)
            }
        }

        // Top category bar: Search | YouTube | Music | More with smooth page transitions
        mainTabs = listOf(
            view.findViewById(R.id.tabSearch),
            view.findViewById(R.id.tabYouTube),
            view.findViewById(R.id.tabMusic),
            view.findViewById(R.id.tabMore)
        )
        selectTopTab(mainTabs[0], animate = false)
        mainTabs[0].setOnClickListener {
            selectTopTab(mainTabs[0], animate = true)
        }
        mainTabs[1].setOnClickListener {
            selectTopTab(mainTabs[1], animate = false)
            launchWithSmoothTransition(Intent(ctx, YouTubeActivity::class.java))
        }
        mainTabs[2].setOnClickListener {
            selectTopTab(mainTabs[2], animate = false)
            launchWithSmoothTransition(
                Intent(ctx, YouTubeActivity::class.java).putExtra("start_mode", "music")
            )
        }
        mainTabs[3].setOnClickListener {
            selectTopTab(mainTabs[3], animate = false)
            launchWithSmoothTransition(Intent(ctx, SitesActivity::class.java))
        }

        // Quick Sites (3 compact cards): YouTube | WA Status | More
        view.findViewById<LinearLayout>(R.id.siteYoutube).setOnClickListener {
            launchWithSmoothTransition(Intent(ctx, YouTubeActivity::class.java))
        }
        view.findViewById<LinearLayout>(R.id.siteWhatsapp).setOnClickListener {
            launchWithSmoothTransition(Intent(ctx, StatusActivity::class.java))
        }
        view.findViewById<LinearLayout>(R.id.siteMore).setOnClickListener {
            launchWithSmoothTransition(Intent(ctx, SitesActivity::class.java))
        }

        fun handleSmartGrabOrSearch() {
            var input = linkInput.text.toString().trim()
            if (input.isEmpty()) {
                val clip = try {
                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                        ?.primaryClip
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: ""
                } catch (_: Exception) {
                    ""
                }
                val found = Regex("https?://\\S+").find(clip)?.value
                    ?.trimEnd('.', ',', ';', '!', '?', ')', ']')
                if (found != null) {
                    input = found
                    linkInput.setText(input)
                }
            }
            if (input.isEmpty()) {
                Toast.makeText(ctx, "Type a search or paste a video link", Toast.LENGTH_SHORT).show()
                return
            }
            val kind = LinkDetector.detect(input)
            if (kind != LinkKind.UNKNOWN) {
                dismissedClipboardUrl = input
                clipboardBanner.visibility = View.GONE
                openUnifiedDownloadSheet(input, kind, clearInputOnAction = true)
            } else {
                linkActionCard.visibility = View.GONE
                launchWithSmoothTransition(
                    Intent(ctx, YouTubeActivity::class.java).putExtra("start_query", input)
                )
            }
        }

        view.findViewById<View>(R.id.grabButton).setOnClickListener {
            handleSmartGrabOrSearch()
        }
        linkInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_DONE
            ) {
                handleSmartGrabOrSearch()
                true
            } else {
                false
            }
        }

        pendingShareIntent?.let {
            pendingShareIntent = null
            handleShareIntent(it)
        }

        // Pre-warm Chromium CookieManager & YouTube session snapshot off the main thread
        // right after Home draws its first frame so tapping YouTube / Music opens snappily.
        view.post {
            if (isAdded) {
                WebViewCookieSync.prewarmAsync(ctx.applicationContext)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::mainTabs.isInitialized) {
            selectTopTab(mainTabs[0], animate = false)
        }
        if (tabActive) {
            startHintCycler()
            if (activity?.hasWindowFocus() == true) {
                checkClipboardForLink()
            }
        }
    }

    override fun onPause() {
        stopHintCycler()
        super.onPause()
    }

    override fun onTabSelected() {
        tabActive = true
        if (::mainTabs.isInitialized) {
            selectTopTab(mainTabs[0], animate = false)
        }
        startHintCycler()
        checkClipboardForLink()
    }

    override fun onTabUnselected() {
        tabActive = false
        stopHintCycler()
    }

    override fun handleBackPressed(): Boolean {
        if (::linkInput.isInitialized && !linkInput.text.isNullOrEmpty() &&
            ::linkActionCard.isInitialized && linkActionCard.visibility == View.VISIBLE
        ) {
            linkInput.setText("")
            return true
        }
        return false
    }

    fun onHostWindowFocusGained() {
        if (tabActive && isResumed) {
            checkClipboardForLink()
        }
    }

    fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND && intent?.action != Intent.ACTION_VIEW) return
        if (!::linkInput.isInitialized) {
            pendingShareIntent = intent
            return
        }
        val url = when (intent.action) {
            Intent.ACTION_SEND -> {
                val shared = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                Regex("https?://\\S+").find(shared)?.value
                    ?.trimEnd('.', ',', ';', '!', '?', ')', ']')
            }
            Intent.ACTION_VIEW -> intent.dataString
            else -> return
        } ?: return
        dismissedClipboardUrl = url
        clipboardBanner.visibility = View.GONE
        val kind = LinkDetector.detect(url)
        if (kind == LinkKind.UNKNOWN) {
            linkInput.setText(url)
            return
        }
        linkInput.post {
            if (isAdded) {
                openUnifiedDownloadSheet(url, kind, clearInputOnAction = false)
            }
        }
    }

    private fun updateLinkActionState(trimmedInput: String) {
        if (!::linkActionCard.isInitialized) return
        if (trimmedInput.isEmpty()) {
            linkActionCard.visibility = View.GONE
            checkClipboardForLink()
            return
        }
        val kind = LinkDetector.detect(trimmedInput)
        if (kind == LinkKind.UNKNOWN) {
            linkActionCard.visibility = View.GONE
            return
        }
        dismissedClipboardUrl = trimmedInput
        clipboardBanner.visibility = View.GONE

        val isYt = FastYouTubeDownloader.isYouTubeUrl(trimmedInput)
        val platformName = describePlatform(trimmedInput)
        linkActionTitle.text = if (kind == LinkKind.PLAYLIST) {
            "$platformName playlist ready"
        } else {
            "$platformName link ready"
        }
        linkActionPreview.text = LinkDetector.preview(trimmedInput)

        if (isYt) {
            linkPlayNowBtn.visibility = View.VISIBLE
            linkPlayNowBtn.text = if (kind == LinkKind.PLAYLIST) "▶ Watch Playlist" else "▶ Play Now"
            linkDownloadBtn.text = "⬇ Download"
        } else {
            linkPlayNowBtn.visibility = View.GONE
            linkDownloadBtn.text = "⬇ Download Options"
        }
        linkActionCard.visibility = View.VISIBLE
    }

    private fun describePlatform(url: String): String {
        val lower = url.lowercase()
        return when {
            FastYouTubeDownloader.isYouTubeUrl(url) -> "YouTube"
            lower.contains("facebook.com") || lower.contains("fb.watch") || lower.contains("fb.com") -> "Facebook"
            lower.contains("tiktok.com") -> "TikTok"
            lower.contains("instagram.com") || lower.contains("instagr.am") -> "Instagram"
            lower.contains("x.com") || lower.contains("twitter.com") -> "X"
            lower.contains("reddit.com") || lower.contains("redd.it") -> "Reddit"
            else -> "Video"
        }
    }

    private fun startHintCycler() {
        hintHandler.removeCallbacks(hintCycler)
        hintHandler.postDelayed(hintCycler, 3200L)
    }

    private fun stopHintCycler() {
        hintHandler.removeCallbacks(hintCycler)
    }

    private fun launchWithSmoothTransition(intent: Intent) {
        val act = activity ?: return
        act.startActivity(intent)
        @Suppress("DEPRECATION")
        act.overridePendingTransition(R.anim.page_enter, R.anim.page_exit)
    }

    private fun openUnifiedDownloadSheet(
        url: String,
        kind: LinkKind,
        clearInputOnAction: Boolean
    ) {
        val ctx = context ?: return
        DownloadSheetHelper.showForUrl(
            context = ctx,
            url = url,
            kind = kind
        ) {
            if (clearInputOnAction && ::linkInput.isInitialized && !linkInput.text.isNullOrEmpty()) {
                linkInput.setText("")
            }
        }
    }

    private fun checkClipboardForLink() {
        val ctx = context ?: return
        if (!isAdded || !::clipboardBanner.isInitialized) return
        if (::linkActionCard.isInitialized && linkActionCard.visibility == View.VISIBLE) {
            clipboardBanner.visibility = View.GONE
            return
        }
        val clipText = try {
            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
                ?.primaryClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.coerceToText(ctx)
                ?.toString()
                .orEmpty()
        } catch (_: Exception) {
            ""
        }
        val url = Regex("https?://\\S+").find(clipText)?.value
            ?.trimEnd('.', ',', ';', '!', '?', ')', ']')
        if (url.isNullOrBlank()) {
            detectedClipboardUrl = null
            clipboardBanner.visibility = View.GONE
            return
        }
        val kind = LinkDetector.detect(url)
        val currentInput = linkInput.text?.toString()?.trim().orEmpty()
        if (kind == LinkKind.UNKNOWN ||
            !LinkDetector.isLikelyMediaUrl(url) ||
            url == dismissedClipboardUrl ||
            url == currentInput
        ) {
            clipboardBanner.visibility = View.GONE
            return
        }
        detectedClipboardUrl = url
        val isYt = FastYouTubeDownloader.isYouTubeUrl(url)
        val platform = describePlatform(url)
        clipboardLabel.text = if (kind == LinkKind.PLAYLIST) {
            "$platform playlist on clipboard"
        } else {
            "$platform link on clipboard"
        }
        clipboardPreview.text = LinkDetector.preview(url)
        clipboardActionBtn.text = if (isYt) "Grab / Play" else "Download"
        clipboardBanner.visibility = View.VISIBLE
    }

    private fun selectTopTab(selected: TextView, animate: Boolean) {
        mainTabs.forEach {
            it.setBackgroundResource(android.R.color.transparent)
            it.setTextColor(Color.parseColor("#EBFFFFFF"))
            it.setTypeface(null, Typeface.NORMAL)
        }
        selected.setBackgroundResource(R.drawable.tab_selected)
        selected.setTextColor(Color.BLACK)
        selected.setTypeface(null, Typeface.BOLD)
        if (animate) {
            selected.animate().cancel()
            selected.scaleX = 0.94f
            selected.scaleY = 0.94f
            selected.animate()
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(140L)
                .start()
        }
    }
}
