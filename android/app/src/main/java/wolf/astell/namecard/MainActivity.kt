package wolf.astell.namecard

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputFilter
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.opencv.android.OpenCVLoader
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

class MainActivity : Activity() {

    companion object {
        private const val TAG = "ShikaMain"
        private const val REQ_CAMERA = 101
        private const val REQ_PICK_IMAGE = 102
        private const val REQ_CREATE_DOC = 103
        private const val REQ_REPLACE_IMAGE = 104
        private const val REQ_CONTACT_PHOTO = 105
        private const val REQ_EXPORT_BACKUP = 106
        private const val REQ_IMPORT_BACKUP = 107
        private const val QQ_PACKAGE = "com.tencent.mobileqq"
        private const val BILIBILI_PACKAGE = "tv.danmaku.bili"
        private const val COUNTDOWN_SHORT_URL = "https://bot.q.qq.com/s/uck4L17Uli"
        private const val COUNTDOWN_SCHEME = "mqqapi://trooprobot/show_card?uin=3889014775&robot_appid=102097712&biz_type=0&external_share=1"
    }

    private enum class Stage { HOME, SCANNER, REVIEW, PROMPT, SETTINGS, ALL_CARDS, CONTACTS, TRANSFER, WEBUI, ABOUT }

    private data class PendingContactPhoto(val contactId: String, val title: String, val date: Long, val story: String)

    private lateinit var root: FrameLayout
    private lateinit var store: CardStore
    private lateinit var settingsStore: SettingsStore
    private lateinit var webUiConfigStore: WebUiConfigStore
    private lateinit var webUiServer: WebUiServer
    private var webUiConfig = WebUiConfig()
    private var webUiStatus = WebUiStatus(running = false)
    private var settings = AppSettings()
    private var customStatusTags: List<String> = emptyList()
    private var customEventTags: List<String> = emptyList()
    private lateinit var toastView: TextView
    private var screenView: View? = null

    private var stage = Stage.HOME
    private var lastOrientation = Configuration.ORIENTATION_UNDEFINED
    private var homeScreen: HomeScreen? = null
    private var scannerScreen: ScannerScreen? = null
    private var reviewScreen: ReviewScreen? = null
    private var promptScreen: PromptScreen? = null
    private var settingsScreen: SettingsScreen? = null
    private var allCardsScreen: AllCardsScreen? = null
    private var contactsScreen: ContactsScreen? = null
    private var transferScreen: TransferScreen? = null
    private var webUiScreen: WebUiScreen? = null
    private var aboutScreen: AboutScreen? = null
    private var contactOverlay: ContactDetailOverlay? = null
    private var contactOverlayId: String? = null
    private var pendingContactPhoto: PendingContactPhoto? = null
    private var viewerOverlay: CardViewerOverlay? = null
    private var viewerCard: CardRecord? = null
    private var editOverlay: CardEditOverlay? = null
    private var editCard: CardRecord? = null
    private var pendingReplaceCardId: String? = null
    private var pendingReplaceSide = Side.FRONT

    private val cards = ArrayList<CardRecord>()
    private var highlightId: String? = null
    private var highlightRunnable: Runnable? = null

    private var scanSide = Side.FRONT
    private var frontResult: ScanResult? = null
    private var backResult: ScanResult? = null
    private var needsAdjust = false
    private var saving = false

    private val linkIndex = QrLinkIndex()
    private var linkMatch: LinkMatch? = null
    private var revealMask: CircularRevealMask? = null
    private var revealAnimator: ValueAnimator? = null
    private var revealRetracting = false
    private var themeMask: CircularRevealMask? = null
    private var themeMaskAnimator: ValueAnimator? = null
    private val revealTimeout = Runnable { retractRevealMask() }
    private val revealReadyRetract = Runnable { retractRevealMask() }
    /** 扫描确认页选择“归为同一联系人”后，保存新名片时使用的联系人 ID */
    private var pendingSaveContactId: String? = null
    private var qrHitsToken = 0
    private var enhanceToken = 0
    private var nicknameOverlay: View? = null
    private var nicknameCard: View? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var pendingGrantAction: (() -> Unit)? = null
    private var pendingDocBitmap: Bitmap? = null
    private var toastHideRunnable: Runnable? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsStore = SettingsStore(this)
        settings = settingsStore.load()
        customStatusTags = settingsStore.loadStatusTags()
        customEventTags = settingsStore.loadEventTags()
        Ui.themeMode = settings.theme
        Ui.applyTheme(resources.configuration)
        lastOrientation = resources.configuration.orientation
        applyOrientation(settings.followSystemRotation)
        if (!OpenCVLoader.initLocal()) {
            Log.e(TAG, "OpenCV initLocal failed")
        }
        store = CardStore(this)
        webUiConfigStore = WebUiConfigStore(this)
        webUiConfig = webUiConfigStore.load()
        webUiServer = WebUiServer(applicationContext, store) { handleWebUiDataChanged() }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyHighRefreshRate()

        root = FrameLayout(this).apply { setBackgroundColor(Ui.BG) }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        }
        applyImmersive()

        toastView = TextView(this).apply {
            setTextColor(Ui.TOAST_TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(Ui.dpI(this@MainActivity, 18f), Ui.dpI(this@MainActivity, 11f), Ui.dpI(this@MainActivity, 18f), Ui.dpI(this@MainActivity, 11f))
            visibility = View.GONE
            elevation = Ui.dp(this@MainActivity, 8f)
            isClickable = true
            setOnClickListener { hideToast() }
        }
        root.addView(
            toastView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
            ).apply { bottomMargin = Ui.dpI(this@MainActivity, 42f) },
        )

        loadCards()
        showHome()
        if (webUiConfig.enabled) {
            val cfg = webUiConfig
            worker.execute {
                val lanIp = WebUiNetwork.findLanAddress()
                val st = webUiServer.start(cfg, lanIp)
                mainHandler.post {
                    webUiStatus = st
                    if (stage == Stage.WEBUI) webUiScreen?.setState(webUiConfig, st, lanIp)
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    override fun onResume() {
        super.onResume()
        // 应用在后台期间系统切换了深浅色时，回到前台后补一次主题同步
        if (Ui.applyTheme(resources.configuration)) {
            rebuildForTheme()
            applyImmersive()
            return
        }
        when (stage) {
            Stage.SCANNER -> scannerScreen?.onHostResume()
            Stage.SETTINGS -> settingsScreen?.onHostResume()
            else -> Unit
        }
    }

    override fun onPause() {
        super.onPause()
        when (stage) {
            Stage.SCANNER -> scannerScreen?.onHostPause()
            Stage.SETTINGS -> settingsScreen?.onHostPause()
            else -> Unit
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val orientationChanged = newConfig.orientation != lastOrientation
        lastOrientation = newConfig.orientation
        // 跟随系统明暗主题切换：按新色板重建当前界面
        if (Ui.applyTheme(newConfig)) {
            rebuildForTheme()
            applyImmersive()
            return
        }
        applyImmersive()
        // 仅在方向确实变化时重建对应页面，避免同方向配置回调造成画面抽动
        when (stage) {
            Stage.HOME -> refreshHomeView()
            Stage.REVIEW -> if (orientationChanged) reviewScreen?.onOrientationChanged()
            Stage.PROMPT -> if (orientationChanged) frontResult?.let { promptScreen?.setData(it, saving) }
            Stage.SETTINGS -> if (orientationChanged) settingsScreen?.onOrientationChanged()
            Stage.WEBUI -> if (orientationChanged) webUiScreen?.onOrientationChanged()
            else -> Unit
        }
        updateNicknameDialogWidth()
    }

    /** 主题切换后：关闭基于旧主题构建的浮层，并按当前状态重建所在页面 */
    private fun rebuildForTheme() {
        hideToast()
        dismissNicknameDialog()
        val reopenCard = if (viewerOverlay != null) viewerCard else null
        val reopenContactId = contactOverlayId
        when (stage) {
            Stage.HOME -> showHome()
            Stage.SCANNER -> showScanner()
            Stage.REVIEW -> {
                reviewScreen = null
                showReview()
            }
            Stage.PROMPT -> {
                promptScreen = null
                showPrompt()
            }
            Stage.SETTINGS -> {
                settingsScreen = null
                showSettings()
            }
            Stage.ALL_CARDS -> {
                allCardsScreen = null
                showAllCards()
            }
            Stage.CONTACTS -> {
                contactsScreen = null
                showContacts()
            }
            Stage.TRANSFER -> {
                transferScreen = null
                showTransfer()
            }
            Stage.WEBUI -> {
                webUiScreen = null
                showWebUi()
            }
            Stage.ABOUT -> {
                aboutScreen = null
                showAbout()
            }
        }
        if (reopenContactId != null) openContactById(reopenContactId)
        if (reopenCard != null) openViewer(reopenCard)
    }

    /** 启动时向系统请求屏幕支持的最高刷新率，让滚动与过渡动画更顺滑 */
    @Suppress("DEPRECATION")
    private fun applyHighRefreshRate() {
        try {
            val d = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else windowManager.defaultDisplay) ?: return
            val modes = d.supportedModes ?: return
            val current = d.mode
            val candidates = modes.filter {
                it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
            }.ifEmpty { modes.toList() }
            val best = candidates.maxByOrNull { it.refreshRate } ?: return
            val lp = window.attributes
            if (lp.preferredRefreshRate != best.refreshRate) {
                lp.preferredRefreshRate = best.refreshRate
                window.attributes = lp
            }
        } catch (_: Exception) {
        }
    }

    private fun applyImmersive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val controller = window.decorView.windowInsetsController
            if (controller != null) {
                controller.hide(WindowInsets.Type.systemBars())
                controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                val lightMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                controller.setSystemBarsAppearance(if (Ui.isNight) 0 else lightMask, lightMask)
            }
        } else {
            @Suppress("DEPRECATION")
            var flags = (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_FULLSCREEN
                    or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
            if (!Ui.isNight) {
                flags = flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            }
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }
    }

    private fun setScreen(view: View?) {
        screenView?.let { root.removeView(it) }
        screenView = view
        if (view != null) {
            root.addView(view, 0, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        // 保证 toast 在最上层
        root.removeView(toastView)
        root.addView(toastView)
    }

    // -----------------------------------------------------------------------
    // Toast
    // -----------------------------------------------------------------------

    private fun notify(message: String, isError: Boolean = false) {
        toastView.text = message
        toastView.background = Ui.rounded(if (isError) Ui.DANGER else Ui.TOAST_BG, Ui.dp(this, 22f))
        toastView.visibility = View.VISIBLE
        toastView.alpha = 0f
        toastView.animate().alpha(1f).setDuration(160).start()
        toastHideRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable { hideToast() }
        toastHideRunnable = r
        mainHandler.postDelayed(r, if (isError) 3600L else 2800L)
    }

    private fun hideToast() {
        if (toastView.visibility != View.VISIBLE) return
        toastView.animate().alpha(0f).setDuration(180).withEndAction { toastView.visibility = View.GONE }.start()
    }

    // -----------------------------------------------------------------------
    // 名片列表
    // -----------------------------------------------------------------------

    private fun loadCards() {
        worker.execute {
            val list = store.list()
            linkIndex.rebuild(list)
            mainHandler.post {
                cards.clear()
                cards.addAll(list)
                if (stage == Stage.HOME) refreshHomeView()
            }
        }
    }

    private fun refreshHomeView() {
        homeScreen?.setCards(cards.toList(), highlightId)
    }

    // -----------------------------------------------------------------------
    // 页面切换
    // -----------------------------------------------------------------------

    private fun clearScanState() {
        cancelRevealMask()
        scannerScreen?.stopCamera()
        scannerScreen = null
        reviewScreen = null
        promptScreen = null
        settingsScreen = null
        allCardsScreen = null
        contactsScreen = null
        transferScreen = null
        webUiScreen = null
        aboutScreen = null
        enhanceToken++
        pendingSaveContactId = null
        clearLinkMatch()
    }

    private fun showHome() {
        clearScanState()
        closeViewer()
        closeContactOverlay()
        stage = Stage.HOME
        val screen = HomeScreen(this, object : HomeScreen.Callbacks {
            override fun onHomeStartScan(originX: Float, originY: Float) {
                ensureCamera {
                    frontResult = null
                    backResult = null
                    needsAdjust = false
                    scanSide = Side.FRONT
                    showScanner(originX, originY)
                }
            }

            override fun onHomeOpenSettings() {
                showSettings()
            }

            override fun onHomeOpenAllCards() {
                showAllCards()
            }

            override fun onHomeOpenContacts() {
                showContacts()
            }

            override fun onHomeOpenTransfer() {
                showTransfer()
            }

            override fun onHomeOpenWebUi() {
                showWebUi()
            }

            override fun onHomeOpenCard(card: CardRecord) {
                openViewer(card)
            }

            override fun onHomeOpenLink(url: String, appUrl: String?) {
                openExternalLink(url, appUrl)
            }

            override fun onHomeOpenAbout() {
                showAbout()
            }

            override fun onHomeRefresh() {
                loadCards()
            }
        })
        homeScreen = screen
        screen.setCards(cards.toList(), highlightId)
        setScreen(screen)
        applyImmersive()
    }

    private fun showAbout() {
        clearScanState()
        closeViewer()
        closeContactOverlay()
        stage = Stage.ABOUT
        val screen = AboutScreen(this, object : AboutScreen.Callbacks {
            override fun onAboutBack() {
                showHome()
            }

            override fun onAboutOpenLink(url: String, appUrl: String?) {
                openExternalLink(url, appUrl)
            }
        })
        aboutScreen = screen
        setScreen(screen)
        applyImmersive()
    }

    private fun showSettings() {
        clearScanState()
        closeViewer()
        closeContactOverlay()
        stage = Stage.SETTINGS
        val screen = SettingsScreen(this, settings, object : SettingsScreen.Callbacks {
            override fun onSettingsUpdate(newSettings: AppSettings) {
                applySettingsChange(newSettings)
            }

            override fun onSettingsThemeChange(newSettings: AppSettings, originX: Float, originY: Float) {
                if (Ui.wouldThemeChange(resources.configuration, newSettings.theme)) {
                    expandThemeMask(originX, originY) {
                        applySettingsChange(newSettings)
                        settingsScreen?.onThemeApplied()
                    }
                } else {
                    applySettingsChange(newSettings)
                    settingsScreen?.onThemeApplied()
                }
            }

            override fun onSettingsRequestCamera(onReady: () -> Unit) {
                ensureCamera(onReady)
            }

            override fun onSettingsOpenHome() {
                showHome()
            }

            override fun onSettingsOpenAllCards() {
                showAllCards()
            }

            override fun onSettingsOpenContacts() {
                showContacts()
            }

            override fun onSettingsOpenTransfer() {
                showTransfer()
            }

            override fun onSettingsOpenWebUi() {
                showWebUi()
            }
        })
        settingsScreen = screen
        setScreen(screen)
        applyImmersive()
    }

    /** 保存设置并同步主题、方向与系统栏；页面重建由调用方决定 */
    private fun applySettingsChange(newSettings: AppSettings) {
        settingsStore.save(newSettings)
        settings = newSettings
        Ui.themeMode = newSettings.theme
        Ui.applyTheme(resources.configuration)
        applyOrientation(newSettings.followSystemRotation)
        applyImmersive()
    }

    private fun showAllCards() {
        clearScanState()
        closeViewer()
        closeContactOverlay()
        stage = Stage.ALL_CARDS
        val screen = AllCardsScreen(this, cards.toList(), object : AllCardsScreen.Callbacks {
            override fun onAllCardsOpen(card: CardRecord) {
                openViewer(card)
            }

            override fun onAllCardsOpenHome() {
                showHome()
            }

            override fun onAllCardsOpenContacts() {
                showContacts()
            }

            override fun onAllCardsOpenTransfer() {
                showTransfer()
            }

            override fun onAllCardsOpenWebUi() {
                showWebUi()
            }

            override fun onAllCardsOpenSettings() {
                showSettings()
            }

            override fun onAllCardsGetContacts(): List<ContactRecord> = try {
                store.contacts()
            } catch (_: Exception) {
                emptyList()
            }
        })
        allCardsScreen = screen
        setScreen(screen)
        applyImmersive()
        worker.execute {
            val list = try {
                store.list()
            } catch (_: Exception) {
                emptyList()
            }
            linkIndex.rebuild(list)
            mainHandler.post {
                if (stage == Stage.ALL_CARDS) {
                    cards.clear()
                    cards.addAll(list)
                    allCardsScreen?.setCards(list)
                }
            }
        }
    }

    private fun loadContactsNow(): List<ContactRecord> = try {
        store.contacts()
    } catch (_: Exception) {
        emptyList()
    }

    private fun showContacts() {
        clearScanState()
        closeViewer()
        closeContactOverlay()
        stage = Stage.CONTACTS
        val screen = ContactsScreen(this, cards.toList(), loadContactsNow(), object : ContactsScreen.Callbacks {
            override fun onContactsOpenHome() {
                showHome()
            }

            override fun onContactsOpenAllCards() {
                showAllCards()
            }

            override fun onContactsOpenSettings() {
                showSettings()
            }

            override fun onContactsOpenTransfer() {
                showTransfer()
            }

            override fun onContactsOpenWebUi() {
                showWebUi()
            }

            override fun onContactsOpenContact(contact: ContactRecord) {
                openContactById(contact.id)
            }
        })
        contactsScreen = screen
        setScreen(screen)
        applyImmersive()
        worker.execute {
            val list = try {
                store.list()
            } catch (_: Exception) {
                emptyList()
            }
            linkIndex.rebuild(list)
            mainHandler.post {
                if (stage == Stage.CONTACTS) {
                    cards.clear()
                    cards.addAll(list)
                    contactsScreen?.setData(list, loadContactsNow())
                }
            }
        }
    }

    private fun showTransfer() {
        clearScanState()
        closeViewer()
        closeContactOverlay()
        stage = Stage.TRANSFER
        val screen = TransferScreen(this, loadContactsNow().size, cards.size, object : TransferScreen.Callbacks {
            override fun onTransferOpenHome() {
                showHome()
            }

            override fun onTransferOpenAllCards() {
                showAllCards()
            }

            override fun onTransferOpenContacts() {
                showContacts()
            }

            override fun onTransferOpenWebUi() {
                showWebUi()
            }

            override fun onTransferOpenSettings() {
                showSettings()
            }

            override fun onTransferExport() {
                launchExportBackup()
            }

            override fun onTransferImport() {
                launchImportBackup()
            }
        })
        transferScreen = screen
        setScreen(screen)
        applyImmersive()
    }

    private fun launchExportBackup() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = ContactBackup.MIME_TYPE
            putExtra(Intent.EXTRA_TITLE, ContactBackup.suggestedFileName())
        }
        try {
            startActivityForResult(intent, REQ_EXPORT_BACKUP)
        } catch (e: Exception) {
            notify("无法打开文件选择器", true)
        }
    }

    private fun launchImportBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = ContactBackup.MIME_TYPE
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(ContactBackup.MIME_TYPE, "application/x-zip-compressed"))
        }
        try {
            startActivityForResult(intent, REQ_IMPORT_BACKUP)
        } catch (e: Exception) {
            notify("无法打开文件选择器", true)
        }
    }

    private fun showWebUi() {
        clearScanState()
        closeViewer()
        closeContactOverlay()
        stage = Stage.WEBUI
        val lanIp = WebUiNetwork.findLanAddress()
        val serverStatus = webUiServer.status()
        val st = if (serverStatus.port == 0) serverStatus.copy(port = webUiConfig.port) else serverStatus
        webUiStatus = st
        val screen = WebUiScreen(this, webUiConfig, st, lanIp, object : WebUiScreen.Callbacks {
            override fun onWebUiOpenHome() {
                showHome()
            }

            override fun onWebUiOpenAllCards() {
                showAllCards()
            }

            override fun onWebUiOpenContacts() {
                showContacts()
            }

            override fun onWebUiOpenTransfer() {
                showTransfer()
            }

            override fun onWebUiOpenSettings() {
                showSettings()
            }

            override fun onWebUiSave(config: WebUiConfig) {
                saveWebUiConfig(config)
            }
        })
        webUiScreen = screen
        setScreen(screen)
        applyImmersive()
    }

    private fun saveWebUiConfig(config: WebUiConfig) {
        val previous = webUiConfig
        webUiConfigStore.save(config)
        webUiConfig = config
        worker.execute {
            val lanIp = WebUiNetwork.findLanAddress()
            val st = webUiServer.start(config, lanIp)
            mainHandler.post {
                webUiStatus = st
                webUiScreen?.setState(config, st, lanIp)
                when {
                    config.enabled && !st.running -> notify(st.error ?: "WebUI 启动失败", true)
                    !previous.enabled && config.enabled && st.running -> notify("WebUI 已开启：${st.accessUrl}")
                    previous.enabled && !config.enabled -> notify("WebUI 已关闭")
                    config.enabled && st.running && previous.port != config.port -> notify("WebUI 端口已更新：${st.accessUrl}")
                }
            }
        }
    }

    /** WebUI 接口修改数据后，刷新应用内页面、搜索索引与已打开的联系人浮层 */
    private fun handleWebUiDataChanged() {
        mainHandler.post {
            worker.execute {
                val list = try {
                    store.list()
                } catch (_: Exception) {
                    emptyList()
                }
                linkIndex.rebuild(list)
                mainHandler.post {
                    refreshCardViews(list)
                    refreshContactData()
                }
            }
        }
    }

    private fun closeContactOverlay() {
        val overlay = contactOverlay ?: return
        contactOverlay = null
        contactOverlayId = null
        Ui.animateOverlayOut(overlay, overlay.getChildAt(0)) { root.removeView(overlay) }
    }

    /** 联系人数据变化后刷新联系人列表与已打开的联系人详情浮层 */
    private fun refreshContactData(contactId: String? = contactOverlayId) {
        val contacts = loadContactsNow()
        contactsScreen?.setData(cards.toList(), contacts)
        val id = contactId ?: contactOverlayId ?: return
        val overlay = contactOverlay ?: return
        val updated = contacts.firstOrNull { it.id == id }
        if (updated == null) {
            closeContactOverlay()
            return
        }
        overlay.setData(updated, cards.filter { it.contactId == id })
    }

    private fun openContactById(contactId: String) {
        val fresh = loadContactsNow().firstOrNull { it.id == contactId }
        if (fresh == null) {
            notify("联系人不存在或已被删除", true)
            return
        }
        closeContactOverlay()
        contactOverlayId = contactId
        val contactCards = cards.filter { it.contactId == contactId }
        val overlay = ContactDetailOverlay(this, fresh, contactCards, object : ContactDetailOverlay.Callbacks {
            override fun onContactClose() {
                closeContactOverlay()
            }

            override fun onContactOpenLink(url: String) {
                openExternalLink(url)
            }

            override fun onContactOpenCard(card: CardRecord) {
                openViewer(card)
            }

            override fun onContactAddAnniversary(contactId: String, title: String, date: Long, story: String) {
                worker.execute {
                    try {
                        val saved = store.addMilestone(contactId, title, date, ContactMilestone.KIND_ANNIVERSARY, story = story)
                        mainHandler.post {
                            if (saved == null) {
                                notify("联系人不存在或已被删除", true)
                            } else {
                                refreshContactData(contactId)
                                notify("已添加纪念日")
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "add anniversary failed", e)
                        mainHandler.post { notify("保存失败，请重试", true) }
                    }
                }
            }

            override fun onContactAddPhoto(contactId: String, title: String, date: Long, story: String) {
                pendingContactPhoto = PendingContactPhoto(contactId, title, date, story)
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
                try {
                    startActivityForResult(Intent.createChooser(intent, "选择纪念图片"), REQ_CONTACT_PHOTO)
                } catch (e: Exception) {
                    pendingContactPhoto = null
                    notify("无法打开相册", true)
                }
            }

            override fun onContactEditMilestone(contactId: String, milestoneId: String, title: String, date: Long, story: String) {
                worker.execute {
                    try {
                        val saved = store.updateMilestone(contactId, milestoneId, title, date, story)
                        mainHandler.post {
                            if (saved == null) {
                                notify("节点不存在或已被删除", true)
                            } else {
                                refreshContactData(contactId)
                                notify("纪念节点已更新")
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "update milestone failed", e)
                        mainHandler.post { notify("保存失败，请重试", true) }
                    }
                }
            }

            override fun onContactEditNodeDate(contactId: String, node: TimelineNode, date: Long) {
                worker.execute {
                    try {
                        when (node.type) {
                            TimelineNodeType.CARD -> {
                                val target = node.card ?: return@execute
                                val saved = store.updateCardCreatedAt(target.id, date)
                                if (saved == null) {
                                    mainHandler.post { notify("名片不存在或已被删除", true) }
                                    return@execute
                                }
                                linkIndex.put(saved)
                                val list = store.list()
                                mainHandler.post {
                                    publishCardChange(saved, list, notifyText = "日期已更新")
                                }
                            }

                            TimelineNodeType.FRIEND -> {
                                val saved = store.updateContactExpandedAt(contactId, date)
                                mainHandler.post {
                                    if (saved == null) {
                                        notify("联系人不存在或已被删除", true)
                                    } else {
                                        refreshContactData(contactId)
                                        notify("日期已更新")
                                    }
                                }
                            }

                            TimelineNodeType.ANNIVERSARY, TimelineNodeType.PHOTO -> {
                                val target = node.milestone ?: return@execute
                                val saved = store.updateMilestoneDate(contactId, target.id, date)
                                mainHandler.post {
                                    if (saved == null) {
                                        notify("节点不存在或已被删除", true)
                                    } else {
                                        refreshContactData(contactId)
                                        notify("日期已更新")
                                    }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "update timeline date failed", e)
                        mainHandler.post { notify("保存失败，请重试", true) }
                    }
                }
            }

            override fun onContactDeleteMilestone(contactId: String, milestoneId: String) {
                worker.execute {
                    try {
                        val saved = store.deleteMilestone(contactId, milestoneId)
                        mainHandler.post {
                            if (saved == null) {
                                notify("节点不存在或已删除", true)
                            } else {
                                refreshContactData(contactId)
                                notify("已删除")
                            }
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "delete milestone failed", e)
                        mainHandler.post { notify("删除失败，请重试", true) }
                    }
                }
            }

            override fun onContactShare(contactId: String) {
                shareContactTimeline(contactId)
            }
        })
        contactOverlay = overlay
        root.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        Ui.animateOverlayIn(overlay, overlay.getChildAt(0))
        root.removeView(toastView)
        root.addView(toastView)
    }

    /** 生成时间线长图并调起系统分享（Android 10+ 写入相册后分享 content:// URI） */
    private fun shareContactTimeline(contactId: String) {
        worker.execute {
            try {
                val contact = store.contacts().firstOrNull { it.id == contactId }
                if (contact == null) {
                    mainHandler.post { notify("联系人不存在或已被删除", true) }
                    return@execute
                }
                val list = store.list()
                val bmp = TimelineShareRenderer.render(this, contact, list)
                val filename = TimelineShareRenderer.shareFileName(contact.name)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val uri = saveTimelineToMediaStore(bmp, filename)
                    bmp.recycle()
                    mainHandler.post {
                        if (uri == null) {
                            notify("保存时间线图片失败，请重试", true)
                        } else {
                            launchShareImage(uri)
                        }
                    }
                } else {
                    val legacyName = filename.removeSuffix(".png") + ".jpg"
                    mainHandler.post {
                        pendingDocBitmap = bmp
                        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "image/jpeg"
                            putExtra(Intent.EXTRA_TITLE, legacyName)
                        }
                        try {
                            startActivityForResult(intent, REQ_CREATE_DOC)
                        } catch (e: Exception) {
                            pendingDocBitmap = null
                            bmp.recycle()
                            notify("无法保存时间线图片", true)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "share timeline failed", e)
                mainHandler.post { notify("生成时间线图片失败，请重试", true) }
            }
        }
    }

    private fun saveTimelineToMediaStore(bitmap: Bitmap, filename: String): Uri? {
        return try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, filename)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/WildCard")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = contentResolver
            val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val uri = resolver.insert(collection, values) ?: return null
            val written = resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            } ?: false
            if (!written) {
                runCatching { resolver.delete(uri, null, null) }
                return null
            }
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            uri
        } catch (e: Exception) {
            Log.w(TAG, "save timeline to MediaStore failed", e)
            null
        }
    }

    private fun launchShareImage(uri: Uri) {
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(share, "分享时间线图片")
        try {
            startActivity(chooser)
            notify("时间线图片已生成，可保存或分享")
        } catch (e: Exception) {
            notify("无法打开分享面板", true)
        }
    }

    private fun ensureCamera(action: () -> Unit) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            action()
        } else {
            pendingGrantAction = action
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_CAMERA) {
            val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
            val action = pendingGrantAction
            pendingGrantAction = null
            if (granted && action != null) {
                action()
            } else if (!granted) {
                notify("需要摄像头权限才能扫描", true)
            }
        }
    }

    private fun showScanner(originX: Float? = null, originY: Float? = null) {
        if (originX != null && originY != null) {
            expandRevealMask(originX, originY) { showScannerScreen() }
        } else {
            cancelRevealMask()
            showScannerScreen()
        }
    }

    private fun showScannerScreen() {
        stage = Stage.SCANNER
        reviewScreen = null
        promptScreen = null
        clearLinkMatch()
        scannerScreen?.stopCamera()
        val screen = ScannerScreen(this, scanSide, linkIndex, settings, object : ScannerScreen.Callbacks {
            override fun onScannerClose() {
                handleScannerClose()
            }

            override fun onScannerResult(result: ScanResult, needsAdjust: Boolean) {
                handleScanResult(scanSide, result, needsAdjust)
            }

            override fun onScannerNotify(message: String, isError: Boolean) {
                notify(message, isError)
            }

            override fun onScannerPickImage() {
                pickImage()
            }

            override fun onScannerOpenCard(card: CardRecord) {
                openViewer(card)
            }

            override fun onScannerRevealReady() {
                // 相机就绪后再等 0.5 秒，避免收回时预览首帧尚未渲染出白框
                mainHandler.removeCallbacks(revealReadyRetract)
                mainHandler.postDelayed(revealReadyRetract, 500L)
            }
        })
        scannerScreen = screen
        setScreen(screen)
        applyImmersive()
    }

    /** 从右下角相机按钮位置展开圆形遮罩，盖住首页后再切换到扫描页 */
    private fun expandRevealMask(originX: Float, originY: Float, onCovered: () -> Unit) {
        cancelRevealMask()
        hideToast()
        val vw = (if (root.width > 0) root.width else resources.displayMetrics.widthPixels).toFloat()
        val vh = (if (root.height > 0) root.height else resources.displayMetrics.heightPixels).toFloat()
        val mask = CircularRevealMask(this, Ui.ACCENT).apply {
            this.originX = originX
            this.originY = originY
            radius = 0f
            isClickable = true
        }
        root.addView(
            mask,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        root.removeView(toastView)
        root.addView(toastView)
        revealMask = mask
        val ox = originX.toDouble()
        val oy = originY.toDouble()
        val fullRadius = maxOf(
            kotlin.math.hypot(ox, oy),
            kotlin.math.hypot(vw.toDouble() - ox, oy),
            kotlin.math.hypot(ox, vh.toDouble() - oy),
            kotlin.math.hypot(vw.toDouble() - ox, vh.toDouble() - oy),
        ).toFloat()
        val anim = ValueAnimator.ofFloat(0f, fullRadius)
        anim.duration = 240L
        anim.interpolator = DecelerateInterpolator()
        anim.addUpdateListener { mask.radius = it.animatedValue as Float }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (revealMask !== mask) return
                revealAnimator = null
                onCovered()
                mainHandler.removeCallbacks(revealTimeout)
                mainHandler.postDelayed(revealTimeout, 2400L)
            }
        })
        revealAnimator = anim
        anim.start()
    }

    /** 主题切换：从点击位置展开圆形遮罩，盖住界面后切换主题并直接露出新界面（不收回） */
    private fun expandThemeMask(originX: Float, originY: Float, onCovered: () -> Unit) {
        cancelThemeMask()
        hideToast()
        val vw = (if (root.width > 0) root.width else resources.displayMetrics.widthPixels).toFloat()
        val vh = (if (root.height > 0) root.height else resources.displayMetrics.heightPixels).toFloat()
        val mask = CircularRevealMask(this, Ui.ACCENT).apply {
            this.originX = originX
            this.originY = originY
            radius = 0f
            isClickable = true
        }
        root.addView(
            mask,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        root.removeView(toastView)
        root.addView(toastView)
        themeMask = mask
        val fullRadius = maxOf(
            kotlin.math.hypot(originX.toDouble(), originY.toDouble()),
            kotlin.math.hypot((vw - originX).toDouble(), originY.toDouble()),
            kotlin.math.hypot(originX.toDouble(), (vh - originY).toDouble()),
            kotlin.math.hypot((vw - originX).toDouble(), (vh - originY).toDouble()),
        ).toFloat()
        val anim = ValueAnimator.ofFloat(0f, fullRadius)
        anim.duration = 240L
        anim.interpolator = DecelerateInterpolator()
        anim.addUpdateListener { mask.radius = it.animatedValue as Float }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (themeMask !== mask) return
                themeMask = null
                themeMaskAnimator = null
                onCovered()
                root.removeView(mask)
            }
        })
        themeMaskAnimator = anim
        anim.start()
    }

    private fun cancelThemeMask() {
        val mask = themeMask
        themeMask = null
        themeMaskAnimator?.cancel()
        themeMaskAnimator = null
        if (mask != null) root.removeView(mask)
    }

    /** 相机就绪后圆形遮罩收回，露出取景画面 */
    private fun retractRevealMask() {
        mainHandler.removeCallbacks(revealReadyRetract)
        val mask = revealMask ?: return
        if (revealRetracting) return
        revealRetracting = true
        mainHandler.removeCallbacks(revealTimeout)
        revealAnimator?.cancel()
        revealAnimator = null
        mask.isClickable = false
        val current = mask.radius
        if (current <= 0f) {
            root.removeView(mask)
            revealMask = null
            revealRetracting = false
            return
        }
        val anim = ValueAnimator.ofFloat(current, 0f)
        anim.duration = 280L
        anim.interpolator = DecelerateInterpolator()
        anim.addUpdateListener { mask.radius = it.animatedValue as Float }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (revealMask === mask) {
                    root.removeView(mask)
                    revealMask = null
                }
                if (revealAnimator === animation) revealAnimator = null
                revealRetracting = false
            }
        })
        revealAnimator = anim
        anim.start()
    }

    private fun cancelRevealMask() {
        mainHandler.removeCallbacks(revealTimeout)
        mainHandler.removeCallbacks(revealReadyRetract)
        val mask = revealMask
        revealMask = null
        revealRetracting = false
        revealAnimator?.cancel()
        revealAnimator = null
        if (mask != null) root.removeView(mask)
    }

    private fun handleScannerClose() {
        if (scanSide == Side.BACK && frontResult != null) {
            backResult = null
            needsAdjust = false
            scanSide = Side.FRONT
            showPrompt()
        } else {
            goHome()
        }
    }

    private fun handleScanResult(side: Side, result: ScanResult, adjust: Boolean) {
        if (side == Side.FRONT) {
            frontResult = result
            pendingSaveContactId = null
        } else {
            backResult = result
        }
        scanSide = side
        needsAdjust = adjust
        clearLinkMatch()
        showReview()
    }

    private fun activeResult(): ScanResult? = if (scanSide == Side.FRONT) frontResult else backResult

    private fun showReview() {
        val active = activeResult() ?: run {
            goHome()
            return
        }
        stage = Stage.REVIEW
        promptScreen = null
        val screen = reviewScreen ?: ReviewScreen(this, object : ReviewScreen.Callbacks {
            override fun onReviewRotate() {
                val rotate = { prev: ScanResult? ->
                    prev?.let { r ->
                        val oldRotation = ((r.rotation % 360) + 360) % 360
                        val oldW = if (oldRotation % 180 == 0) r.raw.width.toFloat() else r.raw.height.toFloat()
                        val oldH = if (oldRotation % 180 == 0) r.raw.height.toFloat() else r.raw.width.toFloat()
                        val newW = oldH
                        val newH = oldW
                        // 顺时针旋转 90° 后同步换算已有二维码框（含手动补识别结果）
                        val movedHits = r.qrHits.map { hit ->
                            val rc = hit.rect
                            val l = (oldH - rc.bottom).coerceIn(0f, newW)
                            val t = rc.left.coerceIn(0f, newH)
                            val rr = (oldH - rc.top).coerceIn(l, newW)
                            val b = rc.right.coerceIn(t, newH)
                            hit.copy(rect = RectF(l, t, maxOf(l + 1f, rr), maxOf(t + 1f, b)))
                        }
                        r.copy(rotation = (r.rotation + 90) % 360, qrHits = movedHits)
                    }
                }
                if (scanSide == Side.FRONT) frontResult = rotate(frontResult) else backResult = rotate(backResult)
                refreshReview()
            }

            override fun onReviewEditLink(index: Int, url: String) {
                val active = activeResult() ?: return
                val hit = active.qrHits.getOrNull(index) ?: return
                val hits = active.qrHits.toMutableList()
                hits[index] = hit.copy(link = QrLink(QrLinks.classify(url), url))
                val updated = active.copy(qrHits = hits, qrChecked = true)
                if (scanSide == Side.FRONT) frontResult = updated else backResult = updated
                refreshReview()
            }

            override fun onReviewEnhanceStrength(strength: Float) {
                applyEnhanceStrength(strength)
            }

            override fun onReviewAdjustCorners(corners: List<PointF>) {
                applyCorners(corners)
            }

            override fun onReviewRetake() {
                ensureCamera {
                    if (scanSide == Side.FRONT) {
                        frontResult = null
                        pendingSaveContactId = null
                    } else {
                        backResult = null
                    }
                    needsAdjust = false
                    showScanner()
                }
            }

            override fun onReviewNext() {
                needsAdjust = false
                scanSide = Side.FRONT
                showPrompt()
            }

            override fun onReviewConfirm() {
                askNicknameAndSave(includeBack = true)
            }

            override fun onReviewBack() {
                needsAdjust = false
                scanSide = Side.FRONT
                showPrompt()
            }

            override fun onReviewClose() {
                goHome()
            }

            override fun onReviewNotify(message: String, isError: Boolean) {
                notify(message, isError)
            }

            override fun onReviewManualQrPick(normX: Float, normY: Float) {
                manualQrDetect(normX, normY)
            }

            override fun onReviewManualQrRegion(normLeft: Float, normTop: Float, normRight: Float, normBottom: Float) {
                manualQrDetectRegion(normLeft, normTop, normRight, normBottom)
            }

            override fun onReviewAttachLinkMatch() {
                val record = linkMatch?.record ?: return
                val contactId = record.contactId
                if (contactId.isBlank()) return
                pendingSaveContactId = contactId
                val name = try {
                    store.contacts().firstOrNull { it.id == contactId }?.name
                } catch (_: Exception) {
                    null
                } ?: record.name.ifBlank { "未命名联系人" }
                clearLinkMatch()
                notify("将归入联系人「$name」")
            }
        }).also { reviewScreen = it }
        if (root.getChildAt(0) !== screen) {
            setScreen(screen)
        }
        val initialAdjust = needsAdjust
        needsAdjust = false
        screen.setData(active, scanSide, frontResult, initialAdjust, saving)
        screen.setLinkMatch(linkMatch)
        applyImmersive()
        refreshLinkMatch()
        refreshQrHits()
    }

    private fun refreshReview() {
        val active = activeResult() ?: return
        reviewScreen?.setData(active, scanSide, frontResult, false, saving)
        refreshLinkMatch()
        if (!active.qrChecked) refreshQrHits()
    }

    /** 后台检测校正图中的二维码网址与位置，供确认页在预览图上标框与编辑 */
    private fun refreshQrHits() {
        val active = activeResult() ?: return
        if (active.qrChecked) return
        val side = scanSide
        val token = ++qrHitsToken
        val rawSource = Vision.rotateBitmap(active.raw, active.rotation)
        val enhancedSource = Vision.rotateBitmap(active.enhanced, active.rotation)
        worker.execute {
            val hits = LinkedHashMap<String, QrHit>()
            try {
                // 先在未经画质增强的原图上检测，再叠加增强图结果（坐标同为旋转后的校正图坐标系）
                for (hit in QrLinks.detectLinks(rawSource)) {
                    val key = hit.link.category + "|" + hit.link.url
                    if (!hits.containsKey(key)) hits[key] = hit
                }
                if (hits.size < 2) {
                    for (hit in QrLinks.detectLinks(enhancedSource)) {
                        val key = hit.link.category + "|" + hit.link.url
                        if (!hits.containsKey(key)) hits[key] = hit
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "qr detect failed", e)
            } finally {
                if (rawSource !== active.raw) runCatching { rawSource.recycle() }
                if (enhancedSource !== active.enhanced && enhancedSource !== rawSource) {
                    runCatching { enhancedSource.recycle() }
                }
            }
            mainHandler.post {
                if (token != qrHitsToken || stage != Stage.REVIEW || scanSide != side) return@post
                val current = activeResult() ?: return@post
                if (current.qrChecked) return@post
                val updated = current.copy(qrHits = hits.values.toList(), qrChecked = true)
                if (side == Side.FRONT) frontResult = updated else backResult = updated
                reviewScreen?.setData(updated, side, frontResult, false, saving)
                refreshLinkMatch()
            }
        }
    }

    /** 用户在确认页手动点选二维码位置后，在后台裁剪该区域重试识别并补上标记 */
    private fun manualQrDetect(normX: Float, normY: Float) {
        manualQrDetectInternal { bitmap ->
            QrLinks.detectLinkNear(bitmap, normX, normY)
        }
    }

    /** 用户在精确框选模式下拖选二维码区域后重试识别并补上标记 */
    private fun manualQrDetectRegion(normLeft: Float, normTop: Float, normRight: Float, normBottom: Float) {
        manualQrDetectInternal { bitmap ->
            QrLinks.detectLinkInRect(bitmap, normLeft, normTop, normRight, normBottom)
        }
    }

    private fun manualQrDetectInternal(block: (Bitmap) -> QrHit?) {
        val active = activeResult() ?: return
        val side = scanSide
        val token = ++qrHitsToken
        val rawSource = Vision.rotateBitmap(active.raw, active.rotation)
        val enhancedSource = Vision.rotateBitmap(active.enhanced, active.rotation)
        worker.execute {
            var hit: QrHit? = null
            try {
                hit = block(rawSource) ?: block(enhancedSource)
            } catch (e: Exception) {
                Log.w(TAG, "manual qr detect failed", e)
            } finally {
                if (rawSource !== active.raw) runCatching { rawSource.recycle() }
                if (enhancedSource !== active.enhanced && enhancedSource !== rawSource) {
                    runCatching { enhancedSource.recycle() }
                }
            }
            mainHandler.post {
                if (token != qrHitsToken || stage != Stage.REVIEW || scanSide != side) return@post
                val current = activeResult() ?: return@post
                val found = hit
                if (found == null) {
                    notify("该位置没有识别到二维码，请靠近二维码中心或精确框选后再试", true)
                    return@post
                }
                val foundKey = QrLinkIndex.linkKey(found.link.url)
                if (current.qrHits.any { QrLinkIndex.linkKey(it.link.url) == foundKey }) {
                    notify("这个二维码已经识别过了")
                    return@post
                }
                val updated = current.copy(qrHits = current.qrHits + found, qrChecked = true)
                if (side == Side.FRONT) frontResult = updated else backResult = updated
                reviewScreen?.setData(updated, side, frontResult, false, saving)
                refreshLinkMatch()
                notify("已识别：${found.link.category}")
            }
        }
    }

    private fun clearLinkMatch() {
        linkMatch = null
        reviewScreen?.setLinkMatch(null)
    }

    /** 汇总本次扫描已识别出的二维码链接，按规范化链接做哈希检索 */
    private fun collectScannedLinks(): List<QrLink> {
        val out = LinkedHashMap<String, QrLink>()
        for (result in listOfNotNull(frontResult, backResult)) {
            if (!result.qrChecked) continue
            for (hit in result.qrHits) {
                val key = QrLinkIndex.linkKey(hit.link.url)
                if (!out.containsKey(key)) out[key] = hit.link
            }
        }
        return out.values.toList()
    }

    /** 用二维码链接倒排索引检测已建档名片：查询只与链接数量相关，与名片总量无关 */
    private fun refreshLinkMatch() {
        val links = collectScannedLinks()
        val match = if (links.isEmpty()) null else linkIndex.findMatch(links)
        linkMatch = match
        reviewScreen?.setLinkMatch(match)
    }

    private fun applyCorners(corners: List<PointF>) {
        val base = activeResult() ?: return
        val side = scanSide
        worker.execute {
            try {
                val rebuilt = buildScanResult(base.scene, corners, side, settings.enhanceStrength).copy(
                    rotation = base.rotation,
                    qrHits = base.qrHits,
                    qrChecked = base.qrChecked,
                )
                mainHandler.post {
                    if (side == Side.FRONT) frontResult = rebuilt else backResult = rebuilt
                    refreshReview()
                }
            } catch (e: Exception) {
                mainHandler.post { notify("重新校正失败，请再试一次", true) }
            }
        }
    }

    /** 按滑块强度从校正原图重新生成增强图，并持久化供后续扫描使用 */
    private fun applyEnhanceStrength(strength: Float) {
        val active = activeResult() ?: return
        val target = active
        val side = scanSide
        val value = strength.coerceIn(0f, 1f)
        val token = ++enhanceToken
        worker.execute {
            val enhanced = Vision.enhanceCard(target.raw, value)
            mainHandler.post {
                if (token != enhanceToken || stage != Stage.REVIEW || scanSide != side) {
                    enhanced.recycle()
                    return@post
                }
                val current = activeResult()
                if (current == null || current.raw !== target.raw) {
                    enhanced.recycle()
                    return@post
                }
                val updated = current.copy(enhanced = enhanced, enhanceStrength = value)
                if (side == Side.FRONT) frontResult = updated else backResult = updated
                settings = settings.copy(enhanceStrength = value)
                settingsStore.save(settings)
                refreshReview()
            }
        }
    }

    private fun showPrompt() {
        val front = frontResult ?: run {
            goHome()
            return
        }
        stage = Stage.PROMPT
        scanSide = Side.FRONT
        val screen = PromptScreen(this, object : PromptScreen.Callbacks {
            override fun onPromptBack() {
                needsAdjust = false
                scanSide = Side.FRONT
                showReview()
            }

            override fun onPromptScanBack() {
                ensureCamera {
                    backResult = null
                    needsAdjust = false
                    scanSide = Side.BACK
                    showScanner()
                }
            }

            override fun onPromptSkip() {
                askNicknameAndSave(includeBack = false)
            }
        })
        promptScreen = screen
        setScreen(screen)
        screen.setData(front, saving)
        applyImmersive()
    }

    private fun goHome() {
        frontResult = null
        backResult = null
        needsAdjust = false
        scanSide = Side.FRONT
        showHome()
    }

    // -----------------------------------------------------------------------
    // 昵称输入
    // -----------------------------------------------------------------------

    private fun askNicknameAndSave(includeBack: Boolean) {
        if (saving) return
        showNicknameDialog { nickname ->
            saveCurrent(includeBack, nickname)
        }
    }

    /** 横屏顶部紧凑单行昵称输入浮层：横屏软键盘很高，单行置顶可保证输入框与按钮始终可见 */
    private fun showNicknameDialog(onConfirm: (String) -> Unit) {
        if (nicknameOverlay != null) return
        hideToast()
        fun dpi(v: Float): Int = Ui.dpI(this, v)

        val scrim = FrameLayout(this).apply {
            setBackgroundColor(Ui.SCRIM)
            isClickable = true
            setOnClickListener { }
        }
        Ui.enableBackdropBlur(scrim)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(10f), dpi(7f), dpi(8f), dpi(7f))
            background = Ui.rounded(Ui.SURFACE, dpi(18f).toFloat(), dpi(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            isClickable = true
        }
        val input = EditText(this).apply {
            hint = "输入昵称"
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            isSingleLine = true
            maxLines = 1
            // 强制关闭横屏输入法全屏提取模式，保证浮层与按钮始终可见可点
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = Ui.rounded(Ui.SURFACE_ALT, dpi(12f).toFloat(), dpi(1.2f).toFloat(), Ui.BORDER)
            setPadding(dpi(12f), 0, dpi(12f), 0)
            filters = arrayOf(InputFilter.LengthFilter(24))
        }
        card.addView(input, LinearLayout.LayoutParams(0, dpi(36f), 1f).apply {
            rightMargin = dpi(8f)
        })

        var dismiss: () -> Unit = {}
        val submit = {
            val nickname = input.text.toString().trim()
            if (nickname.isEmpty()) {
                input.hint = "请输入昵称"
                input.setHintTextColor(Ui.DANGER)
                input.requestFocus()
            } else {
                dismiss()
                onConfirm(nickname)
            }
        }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_NULL) {
                submit()
                true
            } else false
        }
        val confirmBtn = Ui.button(this, "✓  建档", Ui.BtnStyle.PRIMARY, 13.5f).apply {
            setPadding(dpi(10f), 0, dpi(10f), 0)
            setOnClickListener { submit() }
        }
        card.addView(confirmBtn, LinearLayout.LayoutParams(dpi(92f), dpi(36f)))
        val cancelBtn = Ui.button(this, "取消", Ui.BtnStyle.SOFT, 13.5f).apply {
            setPadding(dpi(10f), 0, dpi(10f), 0)
            setOnClickListener { dismiss() }
        }
        card.addView(cancelBtn, LinearLayout.LayoutParams(dpi(68f), dpi(36f)).apply { leftMargin = dpi(8f) })

        dismiss = { dismissNicknameDialog() }

        val cardW = min(Ui.dpI(this, 580f), resources.displayMetrics.widthPixels - Ui.dpI(this, 32f))
        scrim.addView(
            card,
            FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        nicknameCard = card
        nicknameOverlay = scrim
        root.addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        Ui.animateOverlayIn(scrim, card)
        root.removeView(toastView)
        root.addView(toastView)
        input.requestFocus()
        input.postDelayed({
            try {
                val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            } catch (_: Exception) {
            }
        }, 120)
    }

    private fun updateNicknameDialogWidth() {
        val card = nicknameCard ?: return
        val lp = card.layoutParams as? FrameLayout.LayoutParams ?: return
        lp.width = min(Ui.dpI(this, 580f), resources.displayMetrics.widthPixels - Ui.dpI(this, 32f))
        lp.gravity = Gravity.CENTER
        card.layoutParams = lp
    }

    private fun dismissNicknameDialog() {
        val view = nicknameOverlay ?: return
        nicknameOverlay = null
        nicknameCard = null
        try {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            val focus = view.findFocus()
            if (focus != null) imm.hideSoftInputFromWindow(focus.windowToken, 0)
        } catch (_: Exception) {
        }
        Ui.animateOverlayOut(view) { root.removeView(view) }
    }

    // -----------------------------------------------------------------------
    // 建档
    // -----------------------------------------------------------------------

    private fun saveCurrent(includeBack: Boolean, nickname: String) {
        val front = frontResult ?: return
        if (saving) return
        saving = true
        refreshBusyUi()
        worker.execute {
            try {
                val frontBmp = Vision.rotateBitmap(front.enhanced, front.rotation)
                val back = if (includeBack) backResult else null
                val backBmp = back?.let { Vision.rotateBitmap(it.enhanced, it.rotation) }
                val links = try {
                    collectLinks(front, frontBmp, back, backBmp)
                } catch (e: Exception) {
                    Log.w(TAG, "qr extract failed", e)
                    emptyList()
                }
                Log.i(TAG, "qr links=$links")
                val record = store.saveCard(frontBmp, backBmp, nickname, links, pendingSaveContactId)
                pendingSaveContactId = null
                linkIndex.put(record)
                val list = store.list()
                mainHandler.post {
                    saving = false
                    cards.clear()
                    cards.addAll(list)
                    highlightId = record.id
                    highlightRunnable?.let { mainHandler.removeCallbacks(it) }
                    val r = Runnable {
                        highlightId = null
                        if (stage == Stage.HOME) refreshHomeView()
                    }
                    highlightRunnable = r
                    mainHandler.postDelayed(r, 4600)
                    goHome()
                    val qrPart = when {
                        links.isEmpty() -> ""
                        links.size == 1 -> "，识别到${links[0].category}链接"
                        else -> "，识别到 ${links.size} 个二维码链接"
                    }
                    notify("已建档「$nickname」" + qrPart)
                }
            } catch (e: Exception) {
                Log.e(TAG, "save failed", e)
                mainHandler.post {
                    saving = false
                    refreshBusyUi()
                    notify("保存失败，请重试", true)
                }
            }
        }
    }

    /** 优先使用确认页里检测/编辑后的二维码链接，未检测完成的一侧实时解码兜底 */
    private fun collectLinks(front: ScanResult, frontBmp: Bitmap, back: ScanResult?, backBmp: Bitmap?): List<QrLink> {
        val out = LinkedHashMap<String, QrLink>()
        fun add(result: ScanResult?, bmp: Bitmap?) {
            if (result == null) return
            val links = if (result.qrChecked) {
                result.qrHits.map { it.link }
            } else {
                bmp?.let { QrLinks.extract(it) } ?: emptyList()
            }
            for (link in links) {
                val key = link.category + "|" + link.url
                if (!out.containsKey(key)) out[key] = link
            }
        }
        add(front, frontBmp)
        add(back, backBmp)
        return out.values.toList()
    }

    private fun refreshBusyUi() {
        when (stage) {
            Stage.HOME -> refreshHomeView()
            Stage.REVIEW -> refreshReview()
            Stage.PROMPT -> frontResult?.let { promptScreen?.setData(it, saving) }
            else -> Unit
        }
    }

    // -----------------------------------------------------------------------
    // 相册选图
    // -----------------------------------------------------------------------

    private fun pickImage() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try {
            startActivityForResult(Intent.createChooser(intent, "选择名片照片"), REQ_PICK_IMAGE)
        } catch (e: Exception) {
            notify("无法打开相册", true)
        }
    }

    private fun decodePickedImage(uri: Uri): Bitmap? {
        return try {
            val cr = contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            val maxDim = max(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > 2200) sample *= 2
            val bmp = cr.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            } ?: return null
            val orientation = try {
                cr.openInputStream(uri)?.use { input ->
                    ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                } ?: ExifInterface.ORIENTATION_NORMAL
            } catch (_: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> Vision.rotateBitmap(bmp, 90)
                ExifInterface.ORIENTATION_ROTATE_180 -> Vision.rotateBitmap(bmp, 180)
                ExifInterface.ORIENTATION_ROTATE_270 -> Vision.rotateBitmap(bmp, 270)
                else -> bmp
            }
        } catch (e: Exception) {
            Log.w(TAG, "decode picked image failed", e)
            null
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PICK_IMAGE) {
            if (resultCode != RESULT_OK) return
            val uri = data?.data ?: return
            worker.execute {
                val bmp = decodePickedImage(uri)
                mainHandler.post {
                    if (bmp == null) {
                        notify("图片读取失败，请重试", true)
                    } else if (stage == Stage.SCANNER) {
                        scannerScreen?.processPickedImage(bmp)
                    }
                }
            }
        } else if (requestCode == REQ_REPLACE_IMAGE) {
            val cardId = pendingReplaceCardId
            val side = pendingReplaceSide
            pendingReplaceCardId = null
            if (resultCode != RESULT_OK) return
            val uri = data?.data ?: return
            if (cardId == null) return
            worker.execute {
                val bmp = decodePickedImage(uri)
                if (bmp == null) {
                    mainHandler.post { notify("图片读取失败，请重试", true) }
                    return@execute
                }
                try {
                    val saved = store.replaceImage(cardId, side, bmp)
                    if (saved == null) {
                        mainHandler.post { notify("名片不存在或已被删除", true) }
                        return@execute
                    }
                    val list = store.list()
                    mainHandler.post {
                        publishCardChange(saved, list, reloadImages = true, notifyText = "图片已更换")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "replace image failed", e)
                    mainHandler.post { notify("更换图片失败，请重试", true) }
                } finally {
                    runCatching { bmp.recycle() }
                }
            }
        } else if (requestCode == REQ_CONTACT_PHOTO) {
            val pending = pendingContactPhoto
            pendingContactPhoto = null
            if (resultCode != RESULT_OK) return
            val uri = data?.data ?: return
            if (pending == null) return
            worker.execute {
                val bmp = decodePickedImage(uri)
                if (bmp == null) {
                    mainHandler.post { notify("图片读取失败，请重试", true) }
                    return@execute
                }
                try {
                    val saved = store.addMilestone(pending.contactId, pending.title, pending.date, ContactMilestone.KIND_PHOTO, bmp, pending.story)
                    if (saved == null) {
                        mainHandler.post { notify("联系人不存在或已被删除", true) }
                        return@execute
                    }
                    mainHandler.post {
                        refreshContactData(pending.contactId)
                        notify("已添加纪念图片")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "add contact photo failed", e)
                    mainHandler.post { notify("保存纪念图片失败，请重试", true) }
                } finally {
                    runCatching { bmp.recycle() }
                }
            }
        } else if (requestCode == REQ_CREATE_DOC) {
            val bmp = pendingDocBitmap
            pendingDocBitmap = null
            if (resultCode != RESULT_OK || data?.data == null || bmp == null) return
            val uri = data.data!!
            worker.execute {
                try {
                    contentResolver.openOutputStream(uri)?.use { out ->
                        bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
                    }
                    mainHandler.post { notify("图片已保存") }
                } catch (e: Exception) {
                    mainHandler.post { notify("保存图片失败，请重试", true) }
                }
            }
        } else if (requestCode == REQ_EXPORT_BACKUP) {
            if (resultCode != RESULT_OK) return
            val uri = data?.data ?: return
            worker.execute {
                try {
                    val result = contentResolver.openOutputStream(uri)?.use { out ->
                        ContactBackup.exportTo(store, out)
                    } ?: throw IllegalStateException("无法写入备份文件")
                    mainHandler.post {
                        val msg = "已导出 ${result.contactCount} 个联系人、${result.cardCount} 张名片（含 ${result.imageCount} 张图片）"
                        transferScreen?.setStatus(msg)
                        notify("导出成功")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "export backup failed", e)
                    mainHandler.post {
                        transferScreen?.setStatus("导出失败：${e.message ?: "请重试"}", true)
                        notify("导出失败，请重试", true)
                    }
                }
            }
        } else if (requestCode == REQ_IMPORT_BACKUP) {
            if (resultCode != RESULT_OK) return
            val uri = data?.data ?: return
            worker.execute {
                try {
                    val result = contentResolver.openInputStream(uri)?.use { input ->
                        ContactBackup.importFrom(this@MainActivity, store, input)
                    } ?: throw IllegalStateException("无法读取备份文件")
                    val list = store.list()
                    linkIndex.rebuild(list)
                    val contacts = store.contacts()
                    mainHandler.post {
                        refreshCardViews(list)
                        transferScreen?.setSummary(contacts.size, list.size)
                        val m = result.merge
                        val msg = "已导入 ${result.contactCount} 个联系人、${result.cardCount} 张名片：新增联系人 ${m.contactsAdded}、名片 ${m.cardsAdded}，更新联系人 ${m.contactsUpdated}、名片 ${m.cardsUpdated}"
                        transferScreen?.setStatus(msg)
                        notify("导入完成")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "import backup failed", e)
                    mainHandler.post {
                        transferScreen?.setStatus("导入失败：${e.message ?: "备份文件格式不正确"}", true)
                        notify("导入失败，请检查备份文件", true)
                    }
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // 名片详情浮层
    // -----------------------------------------------------------------------

    private fun closeEditOverlay() {
        val overlay = editOverlay ?: return
        editOverlay = null
        editCard = null
        Ui.animateOverlayOut(overlay, overlay.getChildAt(0)) { root.removeView(overlay) }
    }

    private fun closeViewer() {
        closeEditOverlay()
        val overlay = viewerOverlay ?: return
        viewerOverlay = null
        viewerCard = null
        Ui.animateOverlayOut(overlay, overlay.getChildAt(0)) { root.removeView(overlay) }
    }

    private fun refreshCardViews(list: List<CardRecord>) {
        cards.clear()
        cards.addAll(list)
        if (stage == Stage.HOME) refreshHomeView()
        if (stage == Stage.ALL_CARDS) allCardsScreen?.setCards(list)
        if (stage == Stage.CONTACTS) contactsScreen?.setData(list, loadContactsNow())
    }

    /** 主线程：把保存后的名片同步到列表、详情浮层和编辑浮层 */
    private fun publishCardChange(
        saved: CardRecord,
        list: List<CardRecord>,
        reloadImages: Boolean = false,
        notifyText: String? = null,
    ) {
        linkIndex.put(saved)
        refreshCardViews(list)
        if (viewerCard?.id == saved.id) {
            viewerCard = saved
            viewerOverlay?.setCard(saved, reloadImages)
        }
        if (editCard?.id == saved.id) {
            editCard = saved
            editOverlay?.setCard(saved)
        }
        refreshContactData(saved.contactId)
        if (notifyText != null) notify(notifyText)
    }

    private fun updateStoredCard(
        updated: CardRecord,
        notifyText: String? = null,
        contactName: String? = null,
        after: (() -> Unit)? = null,
    ) {
        worker.execute {
            try {
                val saved = store.update(updated, contactName)
                if (saved == null) {
                    mainHandler.post { notify("名片不存在或已被删除", true) }
                    return@execute
                }
                val list = store.list()
                mainHandler.post {
                    publishCardChange(saved, list, false, notifyText)
                    after?.invoke()
                }
            } catch (e: Exception) {
                Log.e(TAG, "update card failed", e)
                mainHandler.post { notify("保存失败，请重试", true) }
            }
        }
    }

    private fun openCardEditor(card: CardRecord) {
        closeEditOverlay()
        editCard = card
        val overlay = CardEditOverlay(this, card, object : CardEditOverlay.Callbacks {
            override fun onEditClose() {
                closeEditOverlay()
            }

            override fun onEditSave(updated: CardRecord, contactName: String) {
                rememberEventTag(updated.event)
                updateStoredCard(updated, "已保存", contactName) { closeEditOverlay() }
            }

            override fun onEditPickImage(side: Side) {
                val id = editCard?.id ?: return
                launchReplaceImage(id, side)
            }

            override fun onEditGetEventTags(): List<String> = customEventTags

            override fun onEditEventTagSelected(tag: String) {
                rememberEventTag(tag)
            }

            override fun onEditGetContacts(): List<ContactRecord> = try {
                store.contacts()
            } catch (_: Exception) {
                emptyList()
            }

            override fun onEditGetContactCardCounts(): Map<String, Int> =
                cards.groupingBy { it.contactId }.eachCount()
        })
        editOverlay = overlay
        root.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        Ui.animateOverlayIn(overlay, overlay.getChildAt(0))
        root.removeView(toastView)
        root.addView(toastView)
    }

    /** 把名片上用到的展会名称保存为全局可复用标签，最近使用的排在最前 */
    private fun rememberEventTag(event: String) {
        val tag = event.trim()
        if (tag.isEmpty()) return
        if (customEventTags.firstOrNull() == tag) return
        customEventTags = listOf(tag) + customEventTags.filter { it != tag }
        settingsStore.saveEventTags(customEventTags)
    }

    private fun launchReplaceImage(cardId: String, side: Side) {
        pendingReplaceCardId = cardId
        pendingReplaceSide = side
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        try {
            startActivityForResult(Intent.createChooser(intent, "选择名片图片"), REQ_REPLACE_IMAGE)
        } catch (e: Exception) {
            pendingReplaceCardId = null
            notify("无法打开相册", true)
        }
    }

    private fun openViewer(card: CardRecord) {
        closeViewer()
        viewerCard = card
        hideToast()
        val overlay = CardViewerOverlay(this, card, object : CardViewerOverlay.Callbacks {
            override fun onViewerClose() {
                closeViewer()
            }

            override fun onViewerDelete() {
                worker.execute {
                    try {
                        store.delete(card.id)
                        linkIndex.remove(card.id)
                        val list = store.list()
                        mainHandler.post {
                            if (highlightId == card.id) highlightId = null
                            closeViewer()
                            refreshCardViews(list)
                            refreshContactData(card.contactId)
                            notify("名片已删除")
                        }
                    } catch (e: Exception) {
                        mainHandler.post { notify("删除失败，请重试", true) }
                    }
                }
            }

            override fun onViewerSave(bitmap: Bitmap, name: String) {
                pendingDocBitmap = bitmap
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_TITLE, name)
                }
                try {
                    startActivityForResult(intent, REQ_CREATE_DOC)
                } catch (e: Exception) {
                    pendingDocBitmap = null
                    notify("无法保存图片", true)
                }
            }

            override fun onViewerOpenLink(url: String) {
                openExternalLink(url)
            }

            override fun onViewerEdit(card: CardRecord) {
                openCardEditor(card)
            }

            override fun onViewerGetStatusTags(): List<String> = customStatusTags

            override fun onViewerAddStatusTag(tag: String) {
                if (tag !in customStatusTags) {
                    customStatusTags = customStatusTags + tag
                    settingsStore.saveStatusTags(customStatusTags)
                }
            }

            override fun onViewerRemoveStatusTag(tag: String) {
                if (tag in customStatusTags) {
                    customStatusTags = customStatusTags - tag
                    settingsStore.saveStatusTags(customStatusTags)
                }
            }

            override fun onViewerGetContactName(contactId: String): String {
                if (contactId.isBlank()) return ""
                return try {
                    store.contacts().firstOrNull { it.id == contactId }?.name.orEmpty()
                } catch (_: Exception) {
                    ""
                }
            }

            override fun onViewerGetContactCards(contactId: String): List<CardRecord> {
                val current = viewerCard ?: card
                if (contactId.isBlank()) return listOf(current)
                return cards.filter { it.contactId == contactId }.ifEmpty { listOf(current) }
            }

            override fun onViewerGetContactStatus(contactId: String): String {
                if (contactId.isBlank()) return ""
                return try {
                    store.contacts().firstOrNull { it.id == contactId }?.status.orEmpty()
                } catch (_: Exception) {
                    ""
                }
            }

            override fun onViewerSetContactStatus(contactId: String, status: String) {
                if (contactId.isBlank()) return
                worker.execute {
                    try {
                        val saved = store.updateContactStatus(contactId, status)
                        if (saved == null) {
                            mainHandler.post { notify("联系人不存在或已被删除", true) }
                            return@execute
                        }
                        val list = store.list()
                        mainHandler.post {
                            refreshCardViews(list)
                            refreshContactData(contactId)
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "update contact status failed", e)
                        mainHandler.post { notify("保存失败，请重试", true) }
                    }
                }
            }

            override fun onViewerOpenCard(card: CardRecord) {
                openViewer(card)
            }
        })
        viewerOverlay = overlay
        root.addView(overlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        Ui.animateOverlayIn(overlay, overlay.getChildAt(0))
        root.removeView(toastView)
        root.addView(toastView)
    }

    private fun applyOrientation(followSystem: Boolean) {
        val target = if (followSystem) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        if (requestedOrientation != target) requestedOrientation = target
    }

    private fun openExternalLink(url: String, appUrl: String? = null) {
        // 兽聚倒计时卡片：直接以隐式 Intent 打开 QQ 机器人卡片深链
        if (url == COUNTDOWN_SHORT_URL) {
            if (!startExternal(Intent(Intent.ACTION_VIEW, Uri.parse(COUNTDOWN_SCHEME)))) {
                notify("未找到可打开该链接的应用", true)
            }
            return
        }
        // bot.q.qq.com/s/xxx 短链先跟踪 302，再转成 QQ 机器人卡片深链打开
        if (QrLinks.isQqBotShortLink(url)) {
            worker.execute {
                val finalUrl = try {
                    QrLinks.resolveFinalUrl(url)
                } catch (_: Exception) {
                    null
                }
                val scheme = finalUrl?.let { QrLinks.qqBotCardScheme(it) }
                mainHandler.post {
                    if (isFinishing || isDestroyed) return@post
                    if (scheme != null && startExternal(Intent(Intent.ACTION_VIEW, Uri.parse(scheme)))) {
                        return@post
                    }
                    openExternalLinkDirect(finalUrl ?: url, appUrl)
                }
            }
            return
        }
        // qm.qq.com/q/xxx 短链需先联网解析跳转拿到 k，再转成手Q组件深链
        if (QrLinks.isQqShortLink(url)) {
            worker.execute {
                val scheme = try {
                    QrLinks.resolveQqJoinScheme(url)
                } catch (_: Exception) {
                    null
                }
                mainHandler.post {
                    if (!isFinishing && !isDestroyed && scheme != null && startExternal(Intent(Intent.ACTION_VIEW, scheme))) {
                        return@post
                    }
                    openExternalLinkDirect(url, appUrl)
                }
            }
            return
        }
        openExternalLinkDirect(url, appUrl)
    }

    private fun startExternal(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }

    private fun openExternalLinkDirect(url: String, appUrl: String? = null) {
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            null
        }
        if (uri == null) {
            notify("无法打开该链接", true)
            return
        }
        val candidates = ArrayList<Intent>()
        if (!appUrl.isNullOrEmpty()) {
            try {
                candidates.add(Intent(Intent.ACTION_VIEW, Uri.parse(appUrl)))
            } catch (_: Exception) {
            }
        }
        QrLinks.appUri(url)?.let { candidates.add(Intent(Intent.ACTION_VIEW, it)) }
        // 优先交给对应 App 处理该网页链接（如 qm.qq.com、b23.tv 等 App Links）
        when (QrLinks.classify(url)) {
            "QQ" -> candidates.add(Intent(Intent.ACTION_VIEW, uri).setPackage(QQ_PACKAGE))
            "哔哩哔哩" -> candidates.add(Intent(Intent.ACTION_VIEW, uri).setPackage(BILIBILI_PACKAGE))
        }
        candidates.add(Intent(Intent.ACTION_VIEW, uri))
        for (intent in candidates) {
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
        notify("无法打开该链接", true)
    }

    // -----------------------------------------------------------------------
    // 返回键
    // -----------------------------------------------------------------------

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (themeMask != null) return
        when {
            nicknameOverlay != null -> dismissNicknameDialog()
            editOverlay != null -> {
                if (editOverlay?.dismissModal() != true) closeEditOverlay()
            }
            viewerOverlay != null -> {
                if (viewerOverlay?.dismissDialog() != true) closeViewer()
            }
            contactOverlay != null -> {
                if (contactOverlay?.dismissDialog() != true) closeContactOverlay()
            }
            stage == Stage.SCANNER -> handleScannerClose()
            stage == Stage.REVIEW -> {
                if (scanSide == Side.BACK) {
                    needsAdjust = false
                    scanSide = Side.FRONT
                    showPrompt()
                } else {
                    goHome()
                }
            }
            stage == Stage.PROMPT -> {
                needsAdjust = false
                scanSide = Side.FRONT
                showReview()
            }
            stage == Stage.SETTINGS && settingsScreen?.dismissDrawer() == true -> Unit
            stage == Stage.ALL_CARDS && allCardsScreen?.dismissDrawer() == true -> Unit
            stage == Stage.CONTACTS && contactsScreen?.dismissDrawer() == true -> Unit
            stage == Stage.TRANSFER && transferScreen?.dismissDrawer() == true -> Unit
            stage == Stage.WEBUI && webUiScreen?.dismissDialog() == true -> Unit
            stage == Stage.WEBUI && webUiScreen?.dismissDrawer() == true -> Unit
            stage == Stage.SETTINGS -> showHome()
            stage == Stage.ALL_CARDS -> showHome()
            stage == Stage.CONTACTS -> showHome()
            stage == Stage.TRANSFER -> showHome()
            stage == Stage.WEBUI -> showHome()
            stage == Stage.ABOUT -> showHome()
            stage == Stage.HOME && homeScreen?.dismissDrawer() == true -> Unit
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelRevealMask()
        cancelThemeMask()
        scannerScreen?.stopCamera()
        webUiServer.stop()
        worker.shutdownNow()
        mainHandler.removeCallbacksAndMessages(null)
    }
}

/** 圆形遮罩：以指定原点为圆心绘制实心圆，用于扫描页入场的展开/收回动画 */
private class CircularRevealMask(context: Context, color: Int) : View(context) {
    var originX = 0f
    var originY = 0f
    var radius = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (radius <= 0f) return
        canvas.drawCircle(originX, originY, radius, paint)
    }
}
