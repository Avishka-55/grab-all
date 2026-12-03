package com.zaptune.youtube

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.zaptune.BrowseActivity
import com.zaptune.ZapTuneApp
import com.zaptune.LoginActivity
import com.zaptune.R
import com.zaptune.engine.WebViewCookieSync
import java.util.concurrent.Executors

/**
 * Lightweight, 100% ad-free NewPipe-style YouTube hub:
 * - Fast InnerTube search (All / Videos / Playlists / Music)
 * - Explore / Trending feed
 * - In-app Playlist viewer with Play All + Download Playlist
 * - Local Bookmarks, Watch History, and live Background Play Queue
 * - Docked in-app mini-player bar (works on Android 5 through Android 16)
 */
class YouTubeActivity : AppCompatActivity() {

    private enum class Tab { EXPLORE, BOOKMARKS, HISTORY, QUEUE }
    private enum class SignedInFeedMode { NONE, SUBSCRIPTIONS, WATCH_LATER }
    private enum class PagingMode { NONE, HOME, MUSIC, SUBSCRIPTIONS, WATCH_LATER, SEARCH, LIKED, PLAYLISTS }
    private enum class MeSection(val label: String) {
        SAVED("☆ Saved"),
        HISTORY("🕘 History"),
        LIKED("👍 Liked"),
        WATCH_LATER("⏰ Watch Later"),
        PLAYLISTS("📚 Playlists"),
        SUBS("📺 Subscriptions")
    }

    private lateinit var collapsibleHeader: LinearLayout
    private var baseHeaderHeightPx: Int = 0
    private var lastScrollDy: Int = 0
    private lateinit var searchInput: EditText
    private lateinit var searchClear: TextView
    private lateinit var accountBtn: FrameLayout
    private lateinit var accountAvatar: ImageView
    private lateinit var suggestionsBox: LinearLayout
    private lateinit var recentRow: HorizontalScrollView
    private lateinit var recentContainer: LinearLayout
    private lateinit var filterRow: HorizontalScrollView
    private lateinit var chipSubscriptions: TextView
    private lateinit var chipWatchLater: TextView
    private lateinit var topicRow: HorizontalScrollView
    private lateinit var topicContainer: LinearLayout
    private lateinit var syncProgress: ProgressBar
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var skeletonList: LinearLayout
    private lateinit var playlistBanner: LinearLayout
    private lateinit var playlistTitle: TextView
    private lateinit var playlistMeta: TextView
    private lateinit var playlistPlayAllBtn: TextView
    private lateinit var playlistDownloadBtn: TextView
    private lateinit var recycler: RecyclerView
    private lateinit var loading: ProgressBar
    private lateinit var emptyView: TextView
    private var skeletonPulseAnim: ValueAnimator? = null
    private var skeletonIsLarge: Boolean? = null
    private var loadedAvatarUrl: String? = null
    private var isFetchingAccountAvatar = false
    private var isOpeningPlaylist = false

    // Mini-player views
    private lateinit var miniBar: LinearLayout
    private lateinit var miniThumb: ImageView
    private lateinit var miniTitle: TextView
    private lateinit var miniSub: TextView
    private lateinit var miniPlayPause: TextView

    private lateinit var tabViews: Map<Tab, TextView>
    private lateinit var filterChips: Map<YouTubeInnerTube.SearchFilter, TextView>
    private lateinit var adapter: YtItemAdapter

    private val io = Executors.newFixedThreadPool(2)
    private val suggestIo = Executors.newSingleThreadExecutor()
    private var lastSeenNetGen = ZapTuneApp.networkGeneration
    private val mainHandler = Handler(Looper.getMainLooper())
    private var suggestRunnable: Runnable? = null
    private var suppressSuggestions = false
    private var currentTab = Tab.EXPLORE
    private var currentFilter = YouTubeInnerTube.SearchFilter.ALL
    private var signedInFeedMode = SignedInFeedMode.NONE
    private var pagingMode = PagingMode.NONE
    private var currentQuery: String? = null
    private var openPlaylist: PlaylistDetails? = null
    private var lastExploreItems: MutableList<YtItem> = mutableListOf()
    private var exploreContinuation: String? = null
    private var isLoadingMoreExplore = false
    private var homeTopicChips: List<YouTubeInnerTube.FeedChip> = emptyList()
    private var selectedTopicLabel: String? = null
    private var requestGen = 0
    private var meSection = MeSection.SAVED
    private var meItems: MutableList<YtItem> = mutableListOf()
    private var meContinuation: String? = null
    private var mePagingMode = PagingMode.NONE
    private var isLoadingMoreMe = false
    private var lastAccountFingerprint: String? = null
    private var skipNextResumeRefresh = true

    private val playbackListener: (YouTubePlaybackState) -> Unit = { state ->
        updateMiniPlayer(state)
        adapter.setActiveVideoId(state.currentItem?.id)
        if (currentTab == Tab.QUEUE) {
            renderQueue(state)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_youtube)

        collapsibleHeader = findViewById(R.id.ytCollapsibleHeader)
        searchInput = findViewById(R.id.ytSearchInput)
        searchClear = findViewById(R.id.ytSearchClear)
        accountBtn = findViewById(R.id.ytAccountBtn)
        accountAvatar = findViewById(R.id.ytAccountAvatar)
        accountAvatar.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        accountAvatar.clipToOutline = true
        suggestionsBox = findViewById(R.id.ytSuggestionsBox)
        recentRow = findViewById(R.id.ytRecentRow)
        recentContainer = findViewById(R.id.ytRecentContainer)
        filterRow = findViewById(R.id.ytFilterRow)
        chipSubscriptions = findViewById(R.id.chipSubscriptions)
        chipWatchLater = findViewById(R.id.chipWatchLater)
        topicRow = findViewById(R.id.ytTopicRow)
        topicContainer = findViewById(R.id.ytTopicContainer)
        syncProgress = findViewById(R.id.ytSyncProgress)
        swipeRefresh = findViewById(R.id.ytSwipeRefresh)
        skeletonList = findViewById(R.id.ytSkeletonList)
        playlistBanner = findViewById(R.id.ytPlaylistBanner)
        playlistTitle = findViewById(R.id.ytPlaylistTitle)
        playlistMeta = findViewById(R.id.ytPlaylistMeta)
        playlistPlayAllBtn = findViewById(R.id.ytPlaylistPlayAll)
        playlistDownloadBtn = findViewById(R.id.ytPlaylistDownload)
        recycler = findViewById(R.id.ytList)
        loading = findViewById(R.id.ytLoading)
        emptyView = findViewById(R.id.ytEmpty)
        ThumbnailLoader.init(this)

        miniBar = findViewById(R.id.miniPlayerBar)
        miniThumb = findViewById(R.id.miniThumb)
        miniTitle = findViewById(R.id.miniTitle)
        miniSub = findViewById(R.id.miniSub)
        miniPlayPause = findViewById(R.id.miniPlayPause)

        findViewById<TextView>(R.id.ytBack).setOnClickListener {
            handleBackNavigation()
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val text = s?.toString().orEmpty()
                searchClear.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
                if (text.isNotEmpty()) {
                    recentRow.visibility = View.GONE
                } else if (searchInput.hasFocus()) {
                    updateRecentChipsVisibility(true)
                }
                if (suppressSuggestions) return
                scheduleSuggestions(text)
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        searchInput.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) showCollapsibleHeader(animate = true)
            updateRecentChipsVisibility(hasFocus)
        }
        searchInput.setOnClickListener {
            showCollapsibleHeader(animate = true)
            updateRecentChipsVisibility(true)
        }
        searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                triggerSearch()
                true
            } else {
                false
            }
        }
        searchClear.setOnClickListener {
            hideSuggestions()
            searchInput.setText("")
            searchInput.clearFocus()
            hideKeyboard()
            recentRow.visibility = View.GONE
            currentQuery = null
            openPlaylist = null
            playlistBanner.visibility = View.GONE
            updateFilterChipStyles()
            if (currentTab == Tab.EXPLORE) {
                loadExploreForCurrentFilter()
            }
        }
        findViewById<TextView>(R.id.ytSearchGo).setOnClickListener {
            triggerSearch()
        }
        accountBtn.setOnClickListener { onAccountButtonTapped() }
        lastAccountFingerprint = currentAccountFingerprint()
        refreshAccountButton()
        // Silently pre-warm the ~165ms native V8 base.js solver while browsing
        // so VPN playback resolves full 144p-1080p HLS immediately on tap.
        YouTubeJsSolver.prewarmInBackground(applicationContext)

        tabViews = mapOf(
            Tab.EXPLORE to findViewById(R.id.ytTabExplore),
            Tab.BOOKMARKS to findViewById(R.id.ytTabBookmarks),
            Tab.HISTORY to findViewById(R.id.ytTabHistory),
            Tab.QUEUE to findViewById(R.id.ytTabQueue)
        )
        tabViews.forEach { (tab, view) ->
            view.setOnClickListener {
                showCollapsibleHeader(animate = true)
                if (tab == Tab.EXPLORE && currentTab == Tab.EXPLORE && openPlaylist == null) {
                    recycler.smoothScrollToPosition(0)
                    refreshCurrentExploreFeed()
                } else {
                    selectTab(tab)
                }
            }
        }
        findViewById<TextView>(R.id.ytTabWeb).setOnClickListener {
            startActivity(
                Intent(this, com.zaptune.BrowseActivity::class.java)
                    .putExtra("start_url", "https://m.youtube.com")
            )
        }

        filterChips = mapOf(
            YouTubeInnerTube.SearchFilter.ALL to findViewById(R.id.chipAll),
            YouTubeInnerTube.SearchFilter.VIDEOS to findViewById(R.id.chipVideos),
            YouTubeInnerTube.SearchFilter.PLAYLISTS to findViewById(R.id.chipPlaylists),
            YouTubeInnerTube.SearchFilter.MUSIC to findViewById(R.id.chipMusic)
        )
        filterChips.forEach { (filter, chip) ->
            chip.setOnClickListener {
                signedInFeedMode = SignedInFeedMode.NONE
                selectedTopicLabel = null
                currentFilter = filter
                updateFilterChipStyles()
                val q = currentQuery
                if (!q.isNullOrBlank()) {
                    runSearch(q)
                } else {
                    loadExploreForCurrentFilter()
                }
            }
        }
        chipSubscriptions.setOnClickListener {
            signedInFeedMode = SignedInFeedMode.SUBSCRIPTIONS
            selectedTopicLabel = null
            currentQuery = null
            updateFilterChipStyles()
            loadSignedInSpecialFeed(SignedInFeedMode.SUBSCRIPTIONS)
        }
        chipWatchLater.setOnClickListener {
            signedInFeedMode = SignedInFeedMode.WATCH_LATER
            selectedTopicLabel = null
            currentQuery = null
            updateFilterChipStyles()
            loadSignedInSpecialFeed(SignedInFeedMode.WATCH_LATER)
        }

        playlistPlayAllBtn.setOnClickListener {
            val pl = openPlaylist ?: return@setOnClickListener
            if (pl.items.isNotEmpty()) {
                YouTubePlaybackService.withService(this) { svc ->
                    svc.playQueue(pl.items, startIndex = 0, audioOnly = false)
                }
                openPlayerScreen()
            }
        }
        playlistDownloadBtn.setOnClickListener {
            val pl = openPlaylist ?: return@setOnClickListener
            PlaylistPickerDialog.show(this, pl, initialSelectMode = false)
        }
        findViewById<TextView>(R.id.ytPlaylistClose).setOnClickListener {
            closePlaylistView()
        }

        // Mini-player controls
        miniBar.setOnClickListener { openPlayerScreen() }
        miniPlayPause.setOnClickListener {
            YouTubePlaybackService.instance?.togglePlayPause()
        }
        findViewById<TextView>(R.id.miniNext).setOnClickListener {
            val moved = YouTubePlaybackService.instance?.playNext() == true
            if (!moved) {
                Toast.makeText(this, "End of queue", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<TextView>(R.id.miniClose).setOnClickListener {
            YouTubePlaybackService.instance?.stopPlayback()
        }

        adapter = YtItemAdapter(
            context = this,
            onClick = { item, pos -> onItemTapped(item, pos) },
            onDownload = { item -> DownloadSheetHelper.show(this, item) },
            onQueue = { item, pos ->
                if (currentTab == Tab.QUEUE) {
                    YouTubePlaybackService.instance?.removeFromQueue(pos)
                } else {
                    YouTubePlaybackService.withService(this) { svc ->
                        svc.addToQueue(item)
                    }
                    Toast.makeText(this, "Added to queue", Toast.LENGTH_SHORT).show()
                }
            },
            onBookmarkChanged = { _, nowBookmarked ->
                Toast.makeText(
                    this,
                    if (nowBookmarked) "Saved to bookmarks" else "Removed from bookmarks",
                    Toast.LENGTH_SHORT
                ).show()
                if (currentTab == Tab.BOOKMARKS && meSection == MeSection.SAVED) {
                    renderBookmarks()
                }
            },
            isQueueMode = { currentTab == Tab.QUEUE },
            onChannelClick = { item -> openChannelForItem(item) },
            onAudioPlay = { item, pos -> onItemAudioTapped(item, pos) }
        )
        val layoutManager = LinearLayoutManager(this)
        recycler.layoutManager = layoutManager
        recycler.adapter = adapter
        setupCollapsibleHeader(layoutManager)
        recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                updateCollapsibleHeaderOnScroll(rv, dy)
                if (dy <= 0) return
                if (openPlaylist != null) return
                if (currentTab == Tab.BOOKMARKS) {
                    if (mePagingMode == PagingMode.NONE || isLoadingMoreMe || meContinuation.isNullOrBlank()) return
                } else {
                    if (currentTab != Tab.EXPLORE) return
                    if (pagingMode == PagingMode.NONE) return
                    if (isLoadingMoreExplore || exploreContinuation.isNullOrBlank()) return
                }
                val total = layoutManager.itemCount
                val lastVisible = layoutManager.findLastVisibleItemPosition()
                if (total > 0 && lastVisible >= total - 6) {
                    loadMoreCurrentFeed()
                }
            }

            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    snapCollapsibleHeader(rv)
                }
            }
        })
        setupPullToRefresh()

        refreshRecentChips()
        updateForYouTabLabel()
        updateFilterChipStyles()
        val startPlaylistId = intent.getStringExtra("start_playlist_id")?.trim()
        val startQuery = intent.getStringExtra("start_query")?.trim()
        val startMode = intent.getStringExtra("start_mode")
        if (!startPlaylistId.isNullOrBlank()) {
            openPlaylistItems(
                YtItem(id = startPlaylistId, title = "Playlist", channel = "", isPlaylist = true)
            )
        } else if (!startQuery.isNullOrBlank()) {
            suppressSuggestions = true
            searchInput.setText(startQuery)
            searchInput.setSelection(startQuery.length)
            suppressSuggestions = false
            YouTubeStore.recordSearch(this, startQuery)
            refreshRecentChips()
            currentQuery = startQuery
            runSearch(startQuery)
        } else if (startMode == "music") {
            currentFilter = YouTubeInnerTube.SearchFilter.MUSIC
            updateFilterChipStyles()
            loadExplore(musicMode = true)
        } else if (startMode == "history") {
            meSection = MeSection.HISTORY
            selectTab(Tab.BOOKMARKS)
        } else {
            loadExplore(musicMode = false)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val plId = intent.getStringExtra("start_playlist_id")?.trim()
        if (!plId.isNullOrBlank()) {
            if (currentTab != Tab.EXPLORE) selectTab(Tab.EXPLORE)
            openPlaylistItems(YtItem(id = plId, title = "Playlist", channel = "", isPlaylist = true))
            return
        }
        val startMode = intent.getStringExtra("start_mode")
        if (startMode == "history") {
            meSection = MeSection.HISTORY
            selectTab(Tab.BOOKMARKS)
            return
        }
        val q = intent.getStringExtra("start_query")?.trim()
        if (!q.isNullOrBlank()) {
            suppressSuggestions = true
            searchInput.setText(q)
            searchInput.setSelection(q.length)
            suppressSuggestions = false
            YouTubeStore.recordSearch(this, q)
            refreshRecentChips()
            currentQuery = q
            if (currentTab != Tab.EXPLORE) selectTab(Tab.EXPLORE)
            runSearch(q)
        }
    }

    private fun updateForYouTabLabel() {
        val hasPersonalSeeds = isSignedInToYouTube() ||
            YouTubeStore.getHistory(this).isNotEmpty() ||
            YouTubeStore.getBookmarks(this).isNotEmpty() ||
            YouTubeStore.getRecentSearches(this).isNotEmpty()
        tabViews[Tab.EXPLORE]?.text = if (hasPersonalSeeds) "For You" else "Explore"
    }

    private fun currentAccountFingerprint(): String =
        WebViewCookieSync.getAccountFingerprintFast(this)

    override fun onResume() {
        super.onResume()
        val netGenNow = ZapTuneApp.networkGeneration
        if (netGenNow != lastSeenNetGen) {
            lastSeenNetGen = netGenNow
            if (accountAvatar.drawable == null) {
                loadedAvatarUrl = null
            }
            ThumbnailLoader.retryMissingImagesIn(recycler)
            ThumbnailLoader.retryMissingImagesIn(miniBar, defaultTargetWidthPx = 160)
        }
        if (skipNextResumeRefresh) {
            skipNextResumeRefresh = false
            YouTubePlaybackService.addListener(playbackListener)
            return
        }
        WebViewCookieSync.invalidateSessionCache()
        refreshAccountButton()
        val fp = currentAccountFingerprint()
        if (lastAccountFingerprint != null && fp != lastAccountFingerprint) {
            lastAccountFingerprint = fp
            signedInFeedMode = SignedInFeedMode.NONE
            homeTopicChips = emptyList()
            selectedTopicLabel = null
            updateForYouTabLabel()
            updateFilterChipStyles()
            updateTopicChipsVisibility()
            if (currentTab == Tab.EXPLORE && currentQuery.isNullOrBlank() && openPlaylist == null) {
                loadExploreForCurrentFilter()
            }
        } else {
            lastAccountFingerprint = fp
            updateFilterChipStyles()
        }
        YouTubePlaybackService.addListener(playbackListener)
    }

    private fun isSignedInToYouTube(): Boolean =
        WebViewCookieSync.isSignedInFast(this)

    private fun refreshAccountButton() {
        val signedIn = isSignedInToYouTube()
        if (!signedIn) {
            loadedAvatarUrl = null
            accountBtn.setBackgroundResource(R.drawable.yt_chip_bg)
            accountAvatar.setImageResource(R.drawable.ic_account_circle)
            return
        }
        accountBtn.setBackgroundResource(R.drawable.yt_avatar_ring)
        val fp = currentAccountFingerprint()
        val cachedUrl = YouTubeStore.getCachedAccountAvatar(this, fp)
        if (!cachedUrl.isNullOrBlank()) {
            if (loadedAvatarUrl != cachedUrl) {
                loadedAvatarUrl = cachedUrl
                ThumbnailLoader.load(cachedUrl, accountAvatar, targetWidthPx = 128)
            }
            return
        }
        accountAvatar.setImageResource(R.drawable.ic_account_circle)
        if (isFetchingAccountAvatar) return
        isFetchingAccountAvatar = true
        suggestIo.execute {
            val url = YouTubeInnerTube.fetchSignedInAccountAvatar(applicationContext)
            runOnUiThread {
                isFetchingAccountAvatar = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (!url.isNullOrBlank() && currentAccountFingerprint() == fp) {
                    YouTubeStore.saveCachedAccountAvatar(applicationContext, fp, url)
                    loadedAvatarUrl = url
                    ThumbnailLoader.load(url, accountAvatar, targetWidthPx = 128)
                }
            }
        }
    }

    private fun onAccountButtonTapped() {
        if (!isSignedInToYouTube()) {
            startActivity(LoginActivity.createSignInIntent(this))
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Signed in to YouTube ✓")
            .setItems(
                arrayOf(
                    "Open YouTube Web (Ad-Free)",
                    "Switch account",
                    "Sign out"
                )
            ) { _, which ->
                when (which) {
                    0 -> startActivity(
                        Intent(this, BrowseActivity::class.java)
                            .putExtra("start_url", "https://m.youtube.com")
                    )
                    1 -> startActivity(LoginActivity.createSwitchAccountIntent(this))
                    2 -> startActivity(LoginActivity.createLogoutIntent(this))
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onPause() {
        YouTubePlaybackService.removeListener(playbackListener)
        super.onPause()
    }

    override fun onDestroy() {
        suggestRunnable?.let { mainHandler.removeCallbacks(it) }
        skeletonPulseAnim?.cancel()
        skeletonPulseAnim = null
        io.shutdownNow()
        suggestIo.shutdownNow()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (!handleBackNavigation()) {
            super.onBackPressed()
        }
    }

    private fun handleBackNavigation(): Boolean {
        if (openPlaylist != null || isOpeningPlaylist) {
            closePlaylistView()
            return true
        }
        if (currentTab != Tab.EXPLORE) {
            selectTab(Tab.EXPLORE)
            return true
        }
        if (!currentQuery.isNullOrBlank()) {
            searchClear.performClick()
            return true
        }
        // If YouTubeActivity became the task root (e.g. after returning from
        // background/notification), bring MainActivity back instead of exiting!
        if (isTaskRoot) {
            startActivity(
                Intent(this, com.zaptune.MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
            )
        }
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(com.zaptune.R.anim.page_pop_enter, com.zaptune.R.anim.page_pop_exit)
        return true
    }

    private fun selectTab(tab: Tab) {
        showCollapsibleHeader(animate = true)
        currentTab = tab
        isOpeningPlaylist = false
        openPlaylist = null
        setPlaylistSkeletonVisible(false)
        playlistBanner.visibility = View.GONE
        updateSwipeRefreshEnabled()
        tabViews.forEach { (t, view) ->
            val selected = t == tab
            view.setBackgroundResource(
                if (selected) R.drawable.yt_chip_selected else R.drawable.yt_chip_bg
            )
            view.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (selected) R.color.zaptune_text else R.color.zaptune_subtext
                )
            )
        }
        updateFilterRowVisibility()
        updateTopicChipsVisibility()
        syncCardStyleForCurrentView()
        when (tab) {
            Tab.EXPLORE -> {
                if (lastExploreItems.isNotEmpty()) {
                    showItems(lastExploreItems, "No videos found")
                } else {
                    loadExplore(currentFilter == YouTubeInnerTube.SearchFilter.MUSIC)
                }
            }
            Tab.BOOKMARKS -> renderMe()
            Tab.HISTORY -> renderHistory()
            Tab.QUEUE -> renderQueue(YouTubePlaybackService.currentState)
        }
    }

    /**
     * Full-width 16:9 YouTube-style cards on Home / Topic / Subscriptions / Music feeds;
     * compact side-by-side rows for Search, Playlists, Watch Later, Saved, History & Queue.
     */
    private fun shouldUseLargeCards(): Boolean {
        return currentTab == Tab.EXPLORE &&
            openPlaylist == null &&
            currentQuery.isNullOrBlank() &&
            signedInFeedMode != SignedInFeedMode.WATCH_LATER &&
            currentFilter != YouTubeInnerTube.SearchFilter.PLAYLISTS
    }

    private fun syncCardStyleForCurrentView() {
        adapter.setLargeCardMode(shouldUseLargeCards())
    }

    private fun setupPullToRefresh() {
        swipeRefresh.setProgressBackgroundColorSchemeColor(Color.parseColor("#22243A"))
        swipeRefresh.setColorSchemeColors(
            ContextCompat.getColor(this, R.color.zaptune_orange),
            Color.parseColor("#FF9E75")
        )
        swipeRefresh.setOnRefreshListener {
            refreshCurrentExploreFeed()
        }
        recycler.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN && searchInput.hasFocus()) {
                searchInput.clearFocus()
                hideKeyboard()
                recentRow.visibility = View.GONE
            }
            false
        }
    }

    private fun setupCollapsibleHeader(layoutManager: LinearLayoutManager) {
        val dp = resources.displayMetrics.density
        val baseTopPad = (8 * dp).toInt()
        val refreshTravel = (56 * dp).toInt()
        val syncHeaderPadding = {
            // Exclude the floating autocomplete dropdown from list top-padding so
            // typing in search overlays the feed without jumping list items.
            val suggH = if (suggestionsBox.visibility == View.VISIBLE) suggestionsBox.height else 0
            val newHeaderH = (collapsibleHeader.height - suggH).coerceAtLeast(0)
            if (newHeaderH > 0 && newHeaderH != baseHeaderHeightPx) {
                val oldHeaderH = baseHeaderHeightPx
                val wasAtTop = !recycler.canScrollVertically(-1) ||
                    (layoutManager.findFirstVisibleItemPosition() == 0 &&
                        (layoutManager.findViewByPosition(0)?.top ?: 0) >= oldHeaderH)
                baseHeaderHeightPx = newHeaderH
                val targetPad = newHeaderH + baseTopPad
                if (recycler.paddingTop != targetPad) {
                    recycler.setPadding(
                        recycler.paddingLeft,
                        targetPad,
                        recycler.paddingRight,
                        recycler.paddingBottom
                    )
                    if (wasAtTop && oldHeaderH > 0) {
                        recycler.scrollToPosition(0)
                    }
                }
                skeletonList.setPadding(
                    skeletonList.paddingLeft,
                    targetPad,
                    skeletonList.paddingRight,
                    skeletonList.paddingBottom
                )
                emptyView.setPadding(
                    emptyView.paddingLeft,
                    newHeaderH + (24 * dp).toInt(),
                    emptyView.paddingRight,
                    emptyView.paddingBottom
                )
                swipeRefresh.setProgressViewOffset(false, newHeaderH, newHeaderH + refreshTravel)
                // Keep translation clamped if header shrank (e.g. closing playlist banner)
                val minT = -newHeaderH.toFloat()
                if (collapsibleHeader.translationY < minT) {
                    collapsibleHeader.translationY = minT
                }
            }
        }
        collapsibleHeader.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if ((bottom - top) != (oldBottom - oldTop)) {
                syncHeaderPadding()
            }
        }
        collapsibleHeader.post { syncHeaderPadding() }
    }

    /**
     * Pure GPU-composited (`translationY` only, zero layout passes) YouTube-style
     * quick-return scroll handler: hides search + tabs + chips pixel-for-pixel
     * on downward scroll for maximum full-screen visibility, and glides them
     * straight back on upward scroll.
     */
    private fun updateCollapsibleHeaderOnScroll(rv: RecyclerView, dy: Int) {
        if (dy == 0) return
        val h = baseHeaderHeightPx.toFloat()
        if (h <= 0f) return
        if (searchInput.hasFocus() || suggestionsBox.visibility == View.VISIBLE) {
            if (collapsibleHeader.translationY != 0f) {
                collapsibleHeader.animate().cancel()
                collapsibleHeader.translationY = 0f
            }
            return
        }
        if (!rv.canScrollVertically(-1)) {
            if (collapsibleHeader.translationY != 0f) {
                collapsibleHeader.animate().cancel()
                collapsibleHeader.translationY = 0f
            }
            lastScrollDy = 0
            return
        }
        // Don't collapse when the feed has too few items to meaningfully scroll.
        if (dy > 0 && rv.computeVerticalScrollRange() <= rv.height + (h * 0.5f).toInt()) {
            return
        }
        lastScrollDy = dy
        collapsibleHeader.animate().cancel()
        val nextY = (collapsibleHeader.translationY - dy).coerceIn(-h, 0f)
        if (nextY != collapsibleHeader.translationY) {
            collapsibleHeader.translationY = nextY
        }
    }

    private fun snapCollapsibleHeader(rv: RecyclerView) {
        val h = baseHeaderHeightPx.toFloat()
        if (h <= 0f) return
        val cur = collapsibleHeader.translationY
        if (cur == 0f || cur == -h) return
        val shouldShow = !rv.canScrollVertically(-1) ||
            searchInput.hasFocus() ||
            suggestionsBox.visibility == View.VISIBLE ||
            lastScrollDy < 0 ||
            (-cur) < h * 0.4f
        val target = if (shouldShow) 0f else -h
        collapsibleHeader.animate()
            .translationY(target)
            .setDuration(160L)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()
    }

    private fun showCollapsibleHeader(animate: Boolean = true) {
        if (!::collapsibleHeader.isInitialized) return
        collapsibleHeader.animate().cancel()
        if (collapsibleHeader.translationY == 0f) return
        if (animate) {
            collapsibleHeader.animate()
                .translationY(0f)
                .setDuration(180L)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .start()
        } else {
            collapsibleHeader.translationY = 0f
        }
    }

    private fun updateSwipeRefreshEnabled() {
        if (!::swipeRefresh.isInitialized) return
        val enabled = (currentTab == Tab.EXPLORE || currentTab == Tab.BOOKMARKS) &&
            openPlaylist == null &&
            !isOpeningPlaylist
        swipeRefresh.isEnabled = enabled
        if (!enabled && swipeRefresh.isRefreshing) {
            swipeRefresh.isRefreshing = false
        }
    }

    private fun buildSkeletonRows(largeCards: Boolean) {
        val dp = resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()
        fun block(colorHex: String, radiusDp: Float) = GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = radiusDp * dp
        }
        skeletonList.removeAllViews()
        skeletonIsLarge = largeCards
        if (largeCards) {
            val contentWidthPx = (resources.displayMetrics.widthPixels - d(24)).coerceAtLeast(d(280))
            val thumbHeightPx = (contentWidthPx * 9) / 16
            repeat(3) {
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.card_bg)
                    setPadding(0, 0, 0, d(10))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = d(14) }
                }
                val thumb = View(this).apply {
                    background = block("#212338", 10f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        thumbHeightPx
                    )
                }
                val body = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(d(12), d(10), d(12), 0)
                }
                val infoRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                val avatar = View(this).apply {
                    background = block("#2A2D45", 20f)
                    layoutParams = LinearLayout.LayoutParams(d(38), d(38)).apply {
                        marginEnd = d(10)
                    }
                }
                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val title1 = View(this).apply {
                    background = block("#2B2E48", 5f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        d(13)
                    ).apply { topMargin = d(2) }
                }
                val title2 = View(this).apply {
                    background = block("#252840", 5f)
                    layoutParams = LinearLayout.LayoutParams(d(180), d(12)).apply {
                        topMargin = d(7)
                    }
                }
                val metaLine = View(this).apply {
                    background = block("#1F2238", 4f)
                    layoutParams = LinearLayout.LayoutParams(d(130), d(10)).apply {
                        topMargin = d(7)
                    }
                }
                textCol.addView(title1)
                textCol.addView(title2)
                textCol.addView(metaLine)
                infoRow.addView(avatar)
                infoRow.addView(textCol)

                val pillsRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = d(10) }
                }
                listOf(d(66), d(74), d(68)).forEach { w ->
                    pillsRow.addView(View(this).apply {
                        background = block("#23253B", 14f)
                        layoutParams = LinearLayout.LayoutParams(w, d(26)).apply {
                            marginEnd = d(8)
                        }
                    })
                }
                body.addView(infoRow)
                body.addView(pillsRow)
                card.addView(thumb)
                card.addView(body)
                skeletonList.addView(card)
            }
        } else {
            repeat(6) {
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(d(8), d(8), d(8), d(8))
                    setBackgroundResource(R.drawable.card_bg)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = d(10) }
                }
                val thumb = View(this).apply {
                    background = block("#24263B", 8f)
                    layoutParams = LinearLayout.LayoutParams(d(120), d(68)).apply {
                        marginEnd = d(10)
                    }
                }
                val textCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val line1 = View(this).apply {
                    background = block("#2B2E48", 5f)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        d(13)
                    ).apply { topMargin = d(2) }
                }
                val line2 = View(this).apply {
                    background = block("#24263B", 5f)
                    layoutParams = LinearLayout.LayoutParams(d(135), d(10)).apply {
                        topMargin = d(7)
                    }
                }
                val pillsRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = d(8) }
                }
                listOf(d(52), d(58), d(50)).forEach { w ->
                    pillsRow.addView(View(this).apply {
                        background = block("#212338", 12f)
                        layoutParams = LinearLayout.LayoutParams(w, d(22)).apply {
                            marginEnd = d(6)
                        }
                    })
                }
                textCol.addView(line1)
                textCol.addView(line2)
                textCol.addView(pillsRow)
                card.addView(thumb)
                card.addView(textCol)
                skeletonList.addView(card)
            }
        }
    }

    private fun setFeedSkeletonVisible(visible: Boolean, largeCards: Boolean = false) {
        if (!::skeletonList.isInitialized) return
        if (visible) {
            if (skeletonList.childCount == 0 || skeletonIsLarge != largeCards) {
                buildSkeletonRows(largeCards)
            }
            recycler.animate().cancel()
            recycler.visibility = View.INVISIBLE
            loading.visibility = View.GONE
            emptyView.visibility = View.GONE
            skeletonList.visibility = View.VISIBLE
            skeletonPulseAnim?.cancel()
            // Smooth staggered shimmer wave gliding top-to-bottom (YouTube-style, zero allocations)
            skeletonPulseAnim = ValueAnimator.ofFloat(0f, (2.0 * Math.PI).toFloat()).apply {
                duration = 1150L
                interpolator = android.view.animation.LinearInterpolator()
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { anim ->
                    val phase = anim.animatedValue as Float
                    val count = skeletonList.childCount
                    for (i in 0 until count) {
                        val wave = (0.5f + 0.5f * kotlin.math.sin((phase - i * 0.72f).toDouble()).toFloat())
                        skeletonList.getChildAt(i)?.alpha = 0.40f + 0.54f * wave
                    }
                }
                start()
            }
        } else {
            val wasVisible = skeletonList.visibility == View.VISIBLE
            skeletonPulseAnim?.cancel()
            skeletonPulseAnim = null
            for (i in 0 until skeletonList.childCount) {
                skeletonList.getChildAt(i)?.alpha = 1f
            }
            skeletonList.visibility = View.GONE
            if (wasVisible) {
                recycler.alpha = 0f
                recycler.visibility = View.VISIBLE
                recycler.animate().alpha(1f).setDuration(140L).start()
            } else {
                recycler.alpha = 1f
                recycler.visibility = View.VISIBLE
            }
        }
    }

    private fun setPlaylistSkeletonVisible(visible: Boolean) {
        setFeedSkeletonVisible(visible, largeCards = false)
        if (::syncProgress.isInitialized) {
            syncProgress.visibility = if (visible) View.VISIBLE else View.GONE
        }
    }

    private fun refreshCurrentExploreFeed() {
        if (currentTab == Tab.BOOKMARKS) {
            renderMe()
            return
        }
        val q = currentQuery
        if (!q.isNullOrBlank()) {
            runSearch(q)
            return
        }
        if (signedInFeedMode != SignedInFeedMode.NONE) {
            loadSignedInSpecialFeed(signedInFeedMode)
            return
        }
        val activeChip = homeTopicChips.firstOrNull {
            it.label == selectedTopicLabel && !it.continuationToken.isNullOrBlank()
        }
        if (currentFilter == YouTubeInnerTube.SearchFilter.ALL && activeChip != null) {
            loadHomeTopicChip(activeChip)
        } else {
            loadExploreForCurrentFilter(forceNetworkRefresh = true)
        }
    }

    private fun updateFilterRowVisibility() {
        val showSearchFilters = currentTab == Tab.EXPLORE &&
            openPlaylist == null &&
            !currentQuery.isNullOrBlank()
        filterRow.visibility = if (showSearchFilters) View.VISIBLE else View.GONE
    }

    private fun updateFilterChipStyles() {
        chipSubscriptions.visibility = View.GONE
        chipWatchLater.visibility = View.GONE
        signedInFeedMode = SignedInFeedMode.NONE
        updateFilterRowVisibility()
        filterChips.forEach { (filter, chip) ->
            val selected = filter == currentFilter
            chip.setBackgroundResource(
                if (selected) R.drawable.yt_chip_selected else R.drawable.yt_chip_bg
            )
            chip.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (selected) R.color.zaptune_text else R.color.zaptune_subtext
                )
            )
        }
        updateTopicChipsVisibility()
    }

    private fun updateTopicChipsVisibility() {
        // Home stays clutter-free; the row is only used for the "Me" sections.
        topicRow.visibility = if (currentTab == Tab.BOOKMARKS && openPlaylist == null) View.VISIBLE else View.GONE
    }

    private fun renderMe() {
        renderMeChips()
        updateTopicChipsVisibility()
        when (meSection) {
            MeSection.SAVED -> {
                mePagingMode = PagingMode.NONE
                meContinuation = null
                renderBookmarks()
            }
            MeSection.HISTORY -> {
                mePagingMode = PagingMode.NONE
                meContinuation = null
                renderHistory()
            }
            else -> loadMeAccountSection(meSection)
        }
    }

    private fun renderMeChips() {
        topicContainer.removeAllViews()
        val dp = resources.displayMetrics.density
        MeSection.values().forEach { section ->
            val isSelected = section == meSection
            val chipView = TextView(this).apply {
                text = section.label
                textSize = 12f
                setTextColor(
                    ContextCompat.getColor(
                        this@YouTubeActivity,
                        if (isSelected) R.color.zaptune_text else R.color.zaptune_subtext
                    )
                )
                setBackgroundResource(if (isSelected) R.drawable.yt_chip_selected else R.drawable.yt_chip_bg)
                setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = (6 * dp).toInt() }
                setOnClickListener {
                    if (section == meSection) return@setOnClickListener
                    meSection = section
                    renderMe()
                }
            }
            topicContainer.addView(chipView)
        }
    }

    private fun fetchMePage(section: MeSection, token: String?): YouTubeInnerTube.FeedPage = when (section) {
        MeSection.LIKED -> YouTubeInnerTube.fetchLikedVideosPage(applicationContext, token)
        MeSection.WATCH_LATER -> YouTubeInnerTube.fetchWatchLaterPage(applicationContext, token)
        MeSection.PLAYLISTS -> YouTubeInnerTube.fetchMyPlaylistsPage(applicationContext, token)
        MeSection.SUBS -> YouTubeInnerTube.fetchSubscriptionsPage(applicationContext, token)
        else -> YouTubeInnerTube.FeedPage(emptyList(), null)
    }

    private fun loadMeAccountSection(section: MeSection) {
        meItems = mutableListOf()
        meContinuation = null
        isLoadingMoreMe = false
        if (!isSignedInToYouTube()) {
            mePagingMode = PagingMode.NONE
            setLoading(false)
            showItems(emptyList(), "Sign in with 👤 (top right) to see your ${section.label.substring(2).trim()}")
            return
        }
        mePagingMode = when (section) {
            MeSection.LIKED -> PagingMode.LIKED
            MeSection.WATCH_LATER -> PagingMode.WATCH_LATER
            MeSection.PLAYLISTS -> PagingMode.PLAYLISTS
            else -> PagingMode.SUBSCRIPTIONS
        }
        val gen = ++requestGen
        showItems(emptyList(), "")
        setLoading(true)
        io.execute {
            val page = fetchMePage(section, null)
            runOnUiThread {
                if (gen != requestGen || isFinishing || currentTab != Tab.BOOKMARKS || meSection != section) {
                    return@runOnUiThread
                }
                setLoading(false)
                meItems = page.items.toMutableList()
                meContinuation = page.continuationToken
                showItems(page.items, "Nothing here yet — ${section.label.substring(2).trim()} is empty")
            }
        }
    }

    private fun renderHomeTopicChips() {
        if (currentTab == Tab.BOOKMARKS) return
        topicContainer.removeAllViews()
        if (homeTopicChips.isEmpty()) {
            topicRow.visibility = View.GONE
            return
        }
        val activeLabel = selectedTopicLabel
            ?: homeTopicChips.firstOrNull { it.selected }?.label
            ?: homeTopicChips.firstOrNull()?.label
        val dp = resources.displayMetrics.density
        homeTopicChips.forEach { chipData ->
            val isSelected = chipData.label == activeLabel
            val chipView = TextView(this).apply {
                text = chipData.label
                textSize = 11.5f
                setTextColor(
                    ContextCompat.getColor(
                        this@YouTubeActivity,
                        if (isSelected) R.color.zaptune_text else R.color.zaptune_subtext
                    )
                )
                setBackgroundResource(
                    if (isSelected) R.drawable.yt_chip_selected else R.drawable.yt_chip_bg
                )
                setPadding((11 * dp).toInt(), (5 * dp).toInt(), (11 * dp).toInt(), (5 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = (6 * dp).toInt() }
                setOnClickListener {
                    if (chipData.label == selectedTopicLabel) return@setOnClickListener
                    if (chipData.continuationToken.isNullOrBlank()) {
                        selectedTopicLabel = chipData.label
                        renderHomeTopicChips()
                        loadExplore(musicMode = false)
                    } else {
                        selectedTopicLabel = chipData.label
                        renderHomeTopicChips()
                        loadHomeTopicChip(chipData)
                    }
                }
            }
            topicContainer.addView(chipView)
        }
        updateTopicChipsVisibility()
    }

    private fun triggerSearch() {
        val q = searchInput.text.toString().trim()
        if (q.isEmpty()) return
        hideSuggestions()
        searchInput.clearFocus()
        recentRow.visibility = View.GONE
        hideKeyboard()
        // If the user pasted a YouTube video or playlist link directly into
        // the search box, open it immediately instead of running a text search.
        extractPlaylistId(q)?.let { plId ->
            if (!q.contains("watch?v=")) {
                openPlaylistItems(YtItem(id = plId, title = "Playlist", channel = "", isPlaylist = true))
                return
            }
        }
        extractVideoId(q)?.let { vid ->
            val item = YtItem(
                id = vid,
                title = "YouTube Video",
                channel = "",
                thumbnailUrl = "https://i.ytimg.com/vi/$vid/hqdefault.jpg"
            )
            YouTubePlaybackService.withService(this) { svc ->
                svc.playItem(item, audioOnly = false)
            }
            openPlayerScreen()
            return
        }
        YouTubeStore.recordSearch(this, q)
        refreshRecentChips()
        currentQuery = q
        if (currentTab != Tab.EXPLORE) {
            selectTab(Tab.EXPLORE)
        }
        runSearch(q)
    }

    // ---- Debounced Search Autocomplete & Recent Search Chips ----

    private fun scheduleSuggestions(raw: String) {
        suggestRunnable?.let { mainHandler.removeCallbacks(it) }
        val q = raw.trim()
        if (q.length < 2 || q.startsWith("http", ignoreCase = true)) {
            hideSuggestions()
            return
        }
        val task = Runnable {
            suggestIo.execute {
                val list = YouTubeInnerTube.fetchSearchSuggestions(q)
                runOnUiThread {
                    if (isFinishing || searchInput.text.toString().trim() != q) return@runOnUiThread
                    renderSuggestions(list)
                }
            }
        }
        suggestRunnable = task
        mainHandler.postDelayed(task, 250L)
    }

    private fun renderSuggestions(suggestions: List<String>) {
        suggestionsBox.removeAllViews()
        if (suggestions.isEmpty()) {
            suggestionsBox.visibility = View.GONE
            return
        }
        val dp = resources.displayMetrics.density
        suggestions.forEach { text ->
            val row = TextView(this).apply {
                this.text = "🔍  $text"
                textSize = 13f
                setTextColor(ContextCompat.getColor(this@YouTubeActivity, R.color.zaptune_text))
                setPadding((8 * dp).toInt(), (9 * dp).toInt(), (8 * dp).toInt(), (9 * dp).toInt())
                setOnClickListener {
                    suppressSuggestions = true
                    searchInput.setText(text)
                    searchInput.setSelection(text.length)
                    suppressSuggestions = false
                    triggerSearch()
                }
            }
            suggestionsBox.addView(row)
        }
        suggestionsBox.visibility = View.VISIBLE
    }

    private fun hideSuggestions() {
        suggestRunnable?.let { mainHandler.removeCallbacks(it) }
        suggestionsBox.visibility = View.GONE
    }

    private fun updateRecentChipsVisibility(focused: Boolean) {
        val show = focused && searchInput.text.isNullOrBlank()
        if (!show) {
            recentRow.visibility = View.GONE
            return
        }
        refreshRecentChips(showRow = true)
    }

    private fun refreshRecentChips(showRow: Boolean = false) {
        val recents = YouTubeStore.getRecentSearches(this).take(8)
        recentContainer.removeAllViews()
        if (recents.isEmpty()) {
            recentRow.visibility = View.GONE
            return
        }
        val dp = resources.displayMetrics.density
        recents.forEach { q ->
            val chip = TextView(this).apply {
                text = "↺ $q"
                textSize = 11f
                setTextColor(ContextCompat.getColor(this@YouTubeActivity, R.color.zaptune_subtext))
                setBackgroundResource(R.drawable.yt_chip_bg)
                setPadding((10 * dp).toInt(), (4 * dp).toInt(), (10 * dp).toInt(), (4 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = (6 * dp).toInt() }
                setOnClickListener {
                    suppressSuggestions = true
                    searchInput.setText(q)
                    searchInput.setSelection(q.length)
                    suppressSuggestions = false
                    triggerSearch()
                }
            }
            recentContainer.addView(chip)
        }
        recentRow.visibility = if (showRow && searchInput.hasFocus() && searchInput.text.isNullOrBlank()) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun extractVideoId(input: String): String? {
        val regex = Regex("""(?:youtube\.com/(?:watch\?.*v=|shorts/|embed/|live/)|youtu\.be/)([A-Za-z0-9_-]{11})""")
        return regex.find(input)?.groupValues?.getOrNull(1)
    }

    private fun extractPlaylistId(input: String): String? {
        if (!input.contains("youtube.com") && !input.contains("youtu.be")) return null
        val regex = Regex("""[?&]list=([A-Za-z0-9_-]+)""")
        return regex.find(input)?.groupValues?.getOrNull(1)
    }

    private fun runSearch(query: String) {
        val gen = ++requestGen
        openPlaylist = null
        signedInFeedMode = SignedInFeedMode.NONE
        pagingMode = PagingMode.SEARCH
        exploreContinuation = null
        isLoadingMoreExplore = false
        playlistBanner.visibility = View.GONE
        syncProgress.visibility = View.GONE
        updateSwipeRefreshEnabled()
        updateFilterChipStyles()
        syncCardStyleForCurrentView()
        setLoading(!swipeRefresh.isRefreshing)
        val filter = currentFilter
        io.execute {
            val page = YouTubeInnerTube.searchPaged(query, filter, continuationToken = null)
            runOnUiThread {
                if (gen != requestGen || isFinishing) return@runOnUiThread
                setLoading(false)
                swipeRefresh.isRefreshing = false
                lastExploreItems = page.items.toMutableList()
                exploreContinuation = page.continuationToken
                showItems(page.items, "No results for \"$query\"")
                recycler.scrollToPosition(0)
            }
        }
    }

    private fun loadExploreForCurrentFilter(forceNetworkRefresh: Boolean = false) {
        if (signedInFeedMode != SignedInFeedMode.NONE) {
            loadSignedInSpecialFeed(signedInFeedMode)
            return
        }
        if (currentFilter == YouTubeInnerTube.SearchFilter.PLAYLISTS) {
            val gen = ++requestGen
            pagingMode = PagingMode.NONE
            exploreContinuation = null
            isLoadingMoreExplore = false
            syncProgress.visibility = View.GONE
            updateSwipeRefreshEnabled()
            updateTopicChipsVisibility()
            syncCardStyleForCurrentView()
            setLoading(!swipeRefresh.isRefreshing)
            io.execute {
                val results = YouTubeInnerTube.explorePlaylists()
                runOnUiThread {
                    if (gen != requestGen || isFinishing) return@runOnUiThread
                    setLoading(false)
                    swipeRefresh.isRefreshing = false
                    lastExploreItems = results.toMutableList()
                    if (currentTab == Tab.EXPLORE && openPlaylist == null) {
                        showItems(results, "Search above to find any YouTube playlist")
                    }
                }
            }
        } else {
            loadExplore(
                musicMode = (currentFilter == YouTubeInnerTube.SearchFilter.MUSIC),
                forceNetworkRefresh = forceNetworkRefresh
            )
        }
    }

    private fun loadExplore(musicMode: Boolean, forceNetworkRefresh: Boolean = false) {
        val gen = ++requestGen
        pagingMode = when {
            musicMode -> PagingMode.MUSIC
            isSignedInToYouTube() -> PagingMode.HOME
            else -> PagingMode.NONE
        }
        exploreContinuation = null
        isLoadingMoreExplore = false
        updateForYouTabLabel()
        updateFilterChipStyles()
        syncCardStyleForCurrentView()

        val accountKey = currentAccountFingerprint()
        updateSwipeRefreshEnabled()
        if (forceNetworkRefresh && lastExploreItems.isNotEmpty()) {
            syncProgress.visibility = View.GONE
            swipeRefresh.isRefreshing = true
            setLoading(false)
        } else if (lastExploreItems.isNotEmpty() && !musicMode) {
            syncProgress.visibility = View.VISIBLE
            setLoading(false)
        } else {
            syncProgress.visibility = View.GONE
            setLoading(true)
        }

        val knownMusicToken = homeTopicChips.firstOrNull {
            it.label.equals("Music", ignoreCase = true)
        }?.continuationToken
        val previousTopIds = if (forceNetworkRefresh) {
            lastExploreItems.take(15).map { it.id }.toSet()
        } else {
            emptySet()
        }
        val previousContinuation = if (forceNetworkRefresh) exploreContinuation else null

        io.execute {
            // Load disk-cached Home feed off the main thread so Activity opens with 0ms disk I/O stall
            var showedCache = false
            if (!musicMode && !forceNetworkRefresh && lastExploreItems.isEmpty()) {
                val cached = YouTubeStore.loadHomeFeedCache(applicationContext, accountKey)
                if (cached != null && cached.items.isNotEmpty()) {
                    showedCache = true
                    runOnUiThread {
                        if (gen != requestGen || isFinishing) return@runOnUiThread
                        lastExploreItems = cached.items.toMutableList()
                        if (cached.chips.isNotEmpty()) {
                            homeTopicChips = cached.chips
                            if (selectedTopicLabel == null) {
                                selectedTopicLabel = cached.chips.firstOrNull { it.selected }?.label
                                    ?: cached.chips.firstOrNull()?.label
                            }
                            renderHomeTopicChips()
                        }
                        if (currentTab == Tab.EXPLORE && openPlaylist == null) {
                            showItems(lastExploreItems, "Search above to find any YouTube video or playlist")
                        }
                        setLoading(false)
                        syncProgress.visibility = View.VISIBLE
                    }
                }
            }
            var page = if (musicMode) {
                YouTubeInnerTube.fetchPersonalizedMusicPage(
                    context = applicationContext,
                    continuationToken = null,
                    knownMusicChipToken = knownMusicToken
                )
            } else {
                YouTubeInnerTube.exploreForYouPaged(
                    context = applicationContext,
                    musicMode = false,
                    forceRefresh = forceNetworkRefresh
                )
            }
            // When the user pulls to refresh, YouTube's desktop FEwhat_to_watch
            // often serves the same top grid for a few minutes. If >= 50% of the
            // top cards overlap with what's already on screen, advance to the next
            // signed-in continuation page so pull-to-refresh ALWAYS reveals fresh
            // recommendations from your YouTube account!
            if (forceNetworkRefresh && !musicMode && previousTopIds.isNotEmpty()) {
                val topBatch = page.items.take(12)
                val overlap = topBatch.count { it.id in previousTopIds }
                if (topBatch.isNotEmpty() && overlap * 2 >= topBatch.size) {
                    val nextTok = previousContinuation?.takeIf { it.isNotBlank() }
                        ?: page.continuationToken
                    if (!nextTok.isNullOrBlank()) {
                        val nextPage = YouTubeInnerTube.fetchSignedInHomePage(
                            context = applicationContext,
                            continuationToken = nextTok
                        )
                        val unseen = nextPage.items.filter { it.id !in previousTopIds }
                        if (unseen.size >= 6) {
                            page = YouTubeInnerTube.FeedPage(
                                items = unseen,
                                continuationToken = nextPage.continuationToken ?: page.continuationToken,
                                chips = page.chips
                            )
                        }
                    } else if (page.items.size > 12) {
                        val unseen = page.items.filter { it.id !in previousTopIds }
                        if (unseen.size >= 6) {
                            page = page.copy(items = unseen + page.items.filter { it.id in previousTopIds })
                        }
                    }
                }
            }
            if (!musicMode && page.items.isNotEmpty()) {
                YouTubeStore.saveHomeFeedCache(
                    context = applicationContext,
                    accountKey = accountKey,
                    items = page.items,
                    chips = page.chips
                )
            }
            runOnUiThread {
                if (gen != requestGen || isFinishing) return@runOnUiThread
                setLoading(false)
                syncProgress.visibility = View.GONE
                swipeRefresh.isRefreshing = false
                if (page.items.isNotEmpty() || !showedCache) {
                    lastExploreItems = page.items.toMutableList()
                    exploreContinuation = page.continuationToken
                    if (!musicMode && page.chips.isNotEmpty()) {
                        homeTopicChips = page.chips
                        if (selectedTopicLabel == null) {
                            selectedTopicLabel = page.chips.firstOrNull { it.selected }?.label
                                ?: page.chips.firstOrNull()?.label
                        }
                        renderHomeTopicChips()
                    } else {
                        updateTopicChipsVisibility()
                    }
                    if (currentTab == Tab.EXPLORE && openPlaylist == null) {
                        showItems(lastExploreItems, "Search above to find any YouTube video or playlist")
                    }
                } else {
                    exploreContinuation = page.continuationToken
                }
            }
        }
    }

    private fun loadHomeTopicChip(chip: YouTubeInnerTube.FeedChip) {
        val token = chip.continuationToken ?: return
        val gen = ++requestGen
        pagingMode = PagingMode.HOME
        exploreContinuation = null
        isLoadingMoreExplore = false
        syncProgress.visibility = View.GONE
        syncCardStyleForCurrentView()
        setLoading(!swipeRefresh.isRefreshing)
        io.execute {
            val page = YouTubeInnerTube.fetchSignedInHomePage(applicationContext, continuationToken = token)
            runOnUiThread {
                if (gen != requestGen || isFinishing) return@runOnUiThread
                setLoading(false)
                swipeRefresh.isRefreshing = false
                lastExploreItems = page.items.toMutableList()
                exploreContinuation = page.continuationToken
                if (currentTab == Tab.EXPLORE && openPlaylist == null) {
                    showItems(lastExploreItems, "No videos in ${chip.label}")
                }
            }
        }
    }

    private fun loadSignedInSpecialFeed(mode: SignedInFeedMode) {
        val gen = ++requestGen
        openPlaylist = null
        playlistBanner.visibility = View.GONE
        syncProgress.visibility = View.GONE
        updateSwipeRefreshEnabled()
        pagingMode = when (mode) {
            SignedInFeedMode.SUBSCRIPTIONS -> PagingMode.SUBSCRIPTIONS
            SignedInFeedMode.WATCH_LATER -> PagingMode.WATCH_LATER
            SignedInFeedMode.NONE -> PagingMode.NONE
        }
        exploreContinuation = null
        isLoadingMoreExplore = false
        syncCardStyleForCurrentView()
        setLoading(!swipeRefresh.isRefreshing)
        io.execute {
            val page = when (mode) {
                SignedInFeedMode.SUBSCRIPTIONS -> YouTubeInnerTube.fetchSubscriptionsPage(applicationContext)
                SignedInFeedMode.WATCH_LATER -> YouTubeInnerTube.fetchWatchLaterPage(applicationContext)
                SignedInFeedMode.NONE -> YouTubeInnerTube.FeedPage(emptyList(), null)
            }
            runOnUiThread {
                if (gen != requestGen || isFinishing) return@runOnUiThread
                setLoading(false)
                swipeRefresh.isRefreshing = false
                lastExploreItems = page.items.toMutableList()
                exploreContinuation = page.continuationToken
                val emptyMsg = when (mode) {
                    SignedInFeedMode.SUBSCRIPTIONS -> "No subscription videos found"
                    SignedInFeedMode.WATCH_LATER -> "Your Watch Later list is empty"
                    SignedInFeedMode.NONE -> "No videos found"
                }
                if (currentTab == Tab.EXPLORE && openPlaylist == null) {
                    showItems(lastExploreItems, emptyMsg)
                }
            }
        }
    }

    private fun loadMoreCurrentFeed() {
        if (currentTab == Tab.BOOKMARKS) {
            loadMoreMe()
            return
        }
        val token = exploreContinuation ?: return
        val mode = pagingMode
        if (isLoadingMoreExplore || mode == PagingMode.NONE) return
        val gen = requestGen
        val activeQuery = currentQuery
        val activeFilter = currentFilter
        isLoadingMoreExplore = true
        io.execute {
            val page = when (mode) {
                PagingMode.HOME -> YouTubeInnerTube.fetchSignedInHomePage(applicationContext, continuationToken = token)
                PagingMode.MUSIC -> YouTubeInnerTube.fetchPersonalizedMusicPage(applicationContext, continuationToken = token)
                PagingMode.SUBSCRIPTIONS -> YouTubeInnerTube.fetchSubscriptionsPage(applicationContext, continuationToken = token)
                PagingMode.WATCH_LATER -> YouTubeInnerTube.fetchWatchLaterPage(applicationContext, continuationToken = token)
                PagingMode.SEARCH -> if (!activeQuery.isNullOrBlank()) {
                    YouTubeInnerTube.searchPaged(activeQuery, activeFilter, continuationToken = token)
                } else {
                    YouTubeInnerTube.FeedPage(emptyList(), null)
                }
                PagingMode.NONE, PagingMode.LIKED, PagingMode.PLAYLISTS -> YouTubeInnerTube.FeedPage(emptyList(), null)
            }
            runOnUiThread {
                if (gen != requestGen || isFinishing) {
                    isLoadingMoreExplore = false
                    return@runOnUiThread
                }
                isLoadingMoreExplore = false
                val existingIds = lastExploreItems.map { it.id }.toHashSet()
                val fresh = page.items.filter { existingIds.add(it.id) }
                exploreContinuation = if (page.continuationToken != token && fresh.isNotEmpty()) {
                    page.continuationToken
                } else {
                    null
                }
                if (fresh.isNotEmpty()) {
                    lastExploreItems.addAll(fresh)
                    if (currentTab == Tab.EXPLORE && openPlaylist == null) {
                        adapter.appendItems(fresh)
                    }
                }
            }
        }
    }

    private fun loadMoreMe() {
        val token = meContinuation ?: return
        if (isLoadingMoreMe || mePagingMode == PagingMode.NONE) return
        val gen = requestGen
        val section = meSection
        isLoadingMoreMe = true
        io.execute {
            val page = fetchMePage(section, token)
            runOnUiThread {
                isLoadingMoreMe = false
                if (gen != requestGen || isFinishing || currentTab != Tab.BOOKMARKS || meSection != section) {
                    return@runOnUiThread
                }
                val existing = meItems.map { it.id }.toHashSet()
                val fresh = page.items.filter { existing.add(it.id) }
                meContinuation = if (page.continuationToken != token && fresh.isNotEmpty()) {
                    page.continuationToken
                } else {
                    null
                }
                if (fresh.isNotEmpty()) {
                    meItems.addAll(fresh)
                    adapter.appendItems(fresh)
                }
            }
        }
    }

    private fun openPlaylistItems(playlistItem: YtItem) {
        val gen = ++requestGen
        isOpeningPlaylist = true
        openPlaylist = null
        filterRow.visibility = View.GONE
        topicRow.visibility = View.GONE
        syncProgress.visibility = View.GONE
        swipeRefresh.isRefreshing = false
        updateSwipeRefreshEnabled()

        // Instant optimistic open: show Playlist Header immediately + pulsing skeleton cards
        showCollapsibleHeader(animate = false)
        playlistBanner.visibility = View.VISIBLE
        playlistTitle.text = playlistItem.title.ifBlank { "Playlist" }
        playlistMeta.text = listOf(playlistItem.channel, playlistItem.videoCount.ifBlank { "Loading tracks…" })
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        playlistPlayAllBtn.isEnabled = false
        playlistDownloadBtn.isEnabled = false
        playlistPlayAllBtn.alpha = 0.45f
        playlistDownloadBtn.alpha = 0.45f
        setPlaylistSkeletonVisible(true)

        io.execute {
            val details = YouTubeInnerTube.fetchPlaylist(playlistItem.id)
            runOnUiThread {
                if (gen != requestGen || isFinishing) return@runOnUiThread
                isOpeningPlaylist = false
                setPlaylistSkeletonVisible(false)
                if (details == null || details.items.isEmpty()) {
                    Toast.makeText(this, "Couldn't load playlist", Toast.LENGTH_SHORT).show()
                    closePlaylistView()
                    return@runOnUiThread
                }
                openPlaylist = details
                syncCardStyleForCurrentView()
                playlistBanner.visibility = View.VISIBLE
                playlistTitle.text = details.title
                playlistMeta.text = listOf(details.channel, "${details.items.size} videos")
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                playlistPlayAllBtn.isEnabled = true
                playlistDownloadBtn.isEnabled = true
                playlistPlayAllBtn.alpha = 1f
                playlistDownloadBtn.alpha = 1f
                showItems(details.items, "Playlist is empty")
            }
        }
    }

    private fun closePlaylistView() {
        showCollapsibleHeader(animate = true)
        ++requestGen
        isOpeningPlaylist = false
        openPlaylist = null
        setPlaylistSkeletonVisible(false)
        playlistBanner.visibility = View.GONE
        updateSwipeRefreshEnabled()
        if (currentTab == Tab.EXPLORE) {
            updateFilterRowVisibility()
            updateTopicChipsVisibility()
            syncCardStyleForCurrentView()
            showItems(lastExploreItems, "Search YouTube to find videos or playlists")
        } else {
            selectTab(currentTab)
        }
    }

    private fun onItemTapped(item: YtItem, pos: Int) {
        if (item.isPlaylist) {
            openPlaylistItems(item)
            return
        }
        val pl = openPlaylist
        if (pl != null) {
            YouTubePlaybackService.withService(this) { svc ->
                svc.playQueue(pl.items, startIndex = pos, audioOnly = false)
            }
        } else if (currentTab == Tab.QUEUE) {
            val q = YouTubePlaybackService.currentState.queue
            if (pos in q.indices) {
                YouTubePlaybackService.withService(this) { svc ->
                    svc.playQueue(q, startIndex = pos, audioOnly = YouTubePlaybackService.currentState.isAudioOnly)
                }
            }
        } else {
            YouTubePlaybackService.withService(this) { svc ->
                svc.playItem(item, audioOnly = false)
            }
        }
        openPlayerScreen()
    }

    private fun onItemAudioTapped(item: YtItem, pos: Int) {
        if (item.isPlaylist) return
        val pl = openPlaylist
        if (pl != null) {
            YouTubePlaybackService.withService(this) { svc ->
                svc.playQueue(pl.items, startIndex = pos, audioOnly = true)
            }
        } else if (currentTab == Tab.QUEUE) {
            val q = YouTubePlaybackService.currentState.queue
            if (pos in q.indices) {
                YouTubePlaybackService.withService(this) { svc ->
                    svc.playQueue(q, startIndex = pos, audioOnly = true)
                }
            }
        } else {
            YouTubePlaybackService.withService(this) { svc ->
                svc.playItem(item, audioOnly = true)
            }
        }
        Toast.makeText(this, "🎧 Playing in Audio Mode", Toast.LENGTH_SHORT).show()
    }

    private fun openChannelForItem(item: YtItem) {
        if (item.channelId.isBlank()) return
        startActivity(
            YouTubeChannelActivity.createIntent(
                context = this,
                channelId = item.channelId,
                channelName = item.channel,
                channelAvatar = item.channelAvatarUrl
            )
        )
    }

    private fun openPlayerScreen() {
        startActivity(
            Intent(this, YouTubePlayerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
        )
        @Suppress("DEPRECATION")
        overridePendingTransition(R.anim.slide_in_up, R.anim.fade_out)
    }

    private fun renderBookmarks() {
        setLoading(false)
        showItems(YouTubeStore.getBookmarks(this), "No saved videos or playlists yet — tap ☆ on any item")
    }

    private fun renderHistory() {
        setLoading(false)
        val items = YouTubeStore.getHistory(this).map { it.item }
        showItems(items, "Watch history is empty")
    }

    private fun renderQueue(state: YouTubePlaybackState) {
        setLoading(false)
        showItems(state.queue, "Queue is empty — tap + Queue on any video")
    }

    private fun showItems(items: List<YtItem>, emptyMsg: String) {
        adapter.submitList(items, YouTubePlaybackService.currentState.currentItem?.id)
        if (items.isEmpty()) {
            emptyView.text = emptyMsg
            emptyView.visibility = View.VISIBLE
        } else {
            emptyView.visibility = View.GONE
        }
    }

    private fun setLoading(busy: Boolean) {
        loading.visibility = View.GONE
        if (busy) {
            showCollapsibleHeader(animate = false)
            if (::syncProgress.isInitialized) {
                syncProgress.visibility = View.VISIBLE
            }
            setFeedSkeletonVisible(true, largeCards = shouldUseLargeCards())
            emptyView.visibility = View.GONE
        } else {
            if (::syncProgress.isInitialized) {
                syncProgress.visibility = View.GONE
            }
            setFeedSkeletonVisible(false)
            if (::swipeRefresh.isInitialized && swipeRefresh.isRefreshing) {
                swipeRefresh.isRefreshing = false
            }
        }
    }

    private fun updateMiniPlayer(state: YouTubePlaybackState) {
        val current = state.currentItem
        // When background/audio-only mode is active, our draggable FloatingAudioController
        // bubble handles playback controls cleanly without taking bottom bar space.
        if (current == null || state.isAudioOnly || state.isVideoDisabled) {
            miniBar.visibility = View.GONE
            return
        }
        miniBar.visibility = View.VISIBLE
        miniTitle.text = current.title
        miniSub.text = when {
            state.isLoading -> "Loading stream…"
            state.isVideoDisabled -> "🎧 BG Audio · ${current.channel}"
            state.isPlaying -> "Playing · ${current.channel}"
            else -> "Paused · ${current.channel}"
        }
        miniPlayPause.text = if (state.isPlaying) "⏸" else "▶"
        ThumbnailLoader.load(current.thumbnailUrl, miniThumb, targetWidthPx = 160)
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(searchInput.windowToken, 0)
    }
}
