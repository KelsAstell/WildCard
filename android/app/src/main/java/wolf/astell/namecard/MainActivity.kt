package wolf.astell.namecard

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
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
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
        private const val QQ_PACKAGE = "com.tencent.mobileqq"
        private const val BILIBILI_PACKAGE = "tv.danmaku.bili"
        private const val COUNTDOWN_SHORT_URL = "https://bot.q.qq.com/s/uck4L17Uli"
        private const val COUNTDOWN_SCHEME = "mqqapi://trooprobot/show_card?uin=3889014775&robot_appid=102097712&biz_type=0&external_share=1"
    }

    private enum class Stage { HOME, SCANNER, REVIEW, PROMPT, SETTINGS, ALL_CARDS }

    private lateinit var root: FrameLayout
    private lateinit var store: CardStore
    private lateinit var settingsStore: SettingsStore
    private var settings = AppSettings()
    private var customStatusTags: List<String> = emptyList()
    private var customEventTags: List<String> = emptyList()
    private lateinit var toastView: TextView
    private var screenView: View? = null

    private var stage = Stage.HOME
    private var homeScreen: HomeScreen? = null
    private var scannerScreen: ScannerScreen? = null
    private var reviewScreen: ReviewScreen? = null
    private var promptScreen: PromptScreen? = null
    private var settingsScreen: SettingsScreen? = null
    private var allCardsScreen: AllCardsScreen? = null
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
        applyOrientation(settings.followSystemRotation)
        if (!OpenCVLoader.initLocal()) {
            Log.e(TAG, "OpenCV initLocal failed")
        }
        store = CardStore(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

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
        // 跟随系统明暗主题切换：按新色板重建当前界面
        if (Ui.applyTheme(newConfig)) {
            rebuildForTheme()
            applyImmersive()
            return
        }
        applyImmersive()
        // 窗口跟随设备方向旋转后，按新宽高重建/自适应各页面布局
        when (stage) {
            Stage.HOME -> refreshHomeView()
            Stage.REVIEW -> reviewScreen?.onOrientationChanged()
            Stage.PROMPT -> frontResult?.let { promptScreen?.setData(it, saving) }
            Stage.SETTINGS -> settingsScreen?.onOrientationChanged()
            else -> Unit
        }
        updateNicknameDialogWidth()
    }

    /** 主题切换后：关闭基于旧主题构建的浮层，并按当前状态重建所在页面 */
    private fun rebuildForTheme() {
        hideToast()
        dismissNicknameDialog()
        val reopenCard = if (viewerOverlay != null) viewerCard else null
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
        }
        if (reopenCard != null) openViewer(reopenCard)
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
        enhanceToken++
        pendingSaveContactId = null
        clearLinkMatch()
    }

    private fun showHome() {
        clearScanState()
        closeViewer()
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

            override fun onHomeOpenCard(card: CardRecord) {
                openViewer(card)
            }

            override fun onHomeOpenLink(url: String, appUrl: String?) {
                openExternalLink(url, appUrl)
            }
        })
        homeScreen = screen
        screen.setCards(cards.toList(), highlightId)
        setScreen(screen)
        applyImmersive()
    }

    private fun showSettings() {
        clearScanState()
        closeViewer()
        stage = Stage.SETTINGS
        val screen = SettingsScreen(this, settings, object : SettingsScreen.Callbacks {
            override fun onSettingsUpdate(newSettings: AppSettings) {
                settingsStore.save(newSettings)
                settings = newSettings
                Ui.themeMode = newSettings.theme
                Ui.applyTheme(resources.configuration)
                applyOrientation(newSettings.followSystemRotation)
                applyImmersive()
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
        })
        settingsScreen = screen
        setScreen(screen)
        applyImmersive()
    }

    private fun showAllCards() {
        clearScanState()
        closeViewer()
        stage = Stage.ALL_CARDS
        val screen = AllCardsScreen(this, cards.toList(), object : AllCardsScreen.Callbacks {
            override fun onAllCardsOpen(card: CardRecord) {
                openViewer(card)
            }

            override fun onAllCardsOpenHome() {
                showHome()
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
                val rotate = { prev: ScanResult? -> prev?.copy(rotation = (prev.rotation + 90) % 360, qrHits = emptyList(), qrChecked = false) }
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
                val rebuilt = buildScanResult(base.scene, corners, side, settings.enhanceStrength).copy(rotation = base.rotation)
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
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpi(12f), dpi(8f), dpi(12f), dpi(8f))
            background = Ui.rounded(Ui.SURFACE, dpi(18f).toFloat(), dpi(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            isClickable = true
        }
        card.addView(Ui.pill(this, "昵称", Ui.ACCENT, Ui.ACCENT_SOFT, 11f))
        val input = EditText(this).apply {
            hint = "输入昵称"
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            maxLines = 1
            // 强制关闭横屏输入法全屏提取模式，保证浮层与按钮始终可见可点
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = Ui.rounded(Ui.SURFACE_ALT, dpi(12f).toFloat(), dpi(1.2f).toFloat(), Ui.BORDER)
            setPadding(dpi(12f), dpi(8f), dpi(12f), dpi(8f))
            filters = arrayOf(InputFilter.LengthFilter(24))
        }
        card.addView(input, LinearLayout.LayoutParams(0, dpi(42f), 1f).apply {
            leftMargin = dpi(10f)
            rightMargin = dpi(10f)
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
            setPadding(dpi(10f), dpi(4f), dpi(10f), dpi(4f))
            setOnClickListener { submit() }
        }
        card.addView(confirmBtn, LinearLayout.LayoutParams(dpi(92f), dpi(42f)))
        val cancelBtn = Ui.button(this, "取消", Ui.BtnStyle.SOFT, 13.5f).apply {
            setPadding(dpi(10f), dpi(4f), dpi(10f), dpi(4f))
            setOnClickListener { dismiss() }
        }
        card.addView(cancelBtn, LinearLayout.LayoutParams(dpi(68f), dpi(42f)).apply { leftMargin = dpi(8f) })

        dismiss = { dismissNicknameDialog() }

        val cardW = min(Ui.dpI(this, 580f), resources.displayMetrics.widthPixels - Ui.dpI(this, 32f))
        scrim.addView(
            card,
            FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dpi(12f)
            },
        )
        nicknameCard = card
        nicknameOverlay = scrim
        root.addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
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
        lp.topMargin = Ui.dpI(this, 12f)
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
        root.removeView(view)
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
        }
    }

    // -----------------------------------------------------------------------
    // 名片详情浮层
    // -----------------------------------------------------------------------

    private fun closeEditOverlay() {
        editOverlay?.let { root.removeView(it) }
        editOverlay = null
        editCard = null
    }

    private fun closeViewer() {
        closeEditOverlay()
        viewerOverlay?.let { root.removeView(it) }
        viewerOverlay = null
        viewerCard = null
    }

    private fun refreshCardViews(list: List<CardRecord>) {
        cards.clear()
        cards.addAll(list)
        if (stage == Stage.HOME) refreshHomeView()
        if (stage == Stage.ALL_CARDS) allCardsScreen?.setCards(list)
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
        when {
            nicknameOverlay != null -> dismissNicknameDialog()
            editOverlay != null -> {
                if (editOverlay?.dismissModal() != true) closeEditOverlay()
            }
            viewerOverlay != null -> {
                if (viewerOverlay?.dismissDialog() != true) closeViewer()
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
            stage == Stage.SETTINGS -> showHome()
            stage == Stage.ALL_CARDS -> showHome()
            stage == Stage.HOME && homeScreen?.dismissDrawer() == true -> Unit
            else -> super.onBackPressed()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        cancelRevealMask()
        scannerScreen?.stopCamera()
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
