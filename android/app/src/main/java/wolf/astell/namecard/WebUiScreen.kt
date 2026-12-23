package wolf.astell.namecard

import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** WebUI 配置页：开关、端口、访问密码、监听范围与安全提示 */
class WebUiScreen(
    private val hostContext: Context,
    initialConfig: WebUiConfig,
    initialStatus: WebUiStatus,
    initialLanIp: String?,
    private val callbacks: Callbacks,
) : FrameLayout(hostContext) {

    interface Callbacks {
        fun onWebUiOpenHome()
        fun onWebUiOpenAllCards()
        fun onWebUiOpenContacts()
        fun onWebUiOpenTransfer()
        fun onWebUiOpenSettings()
        fun onWebUiSave(config: WebUiConfig)
    }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private var saved = initialConfig
    private var status = initialStatus
    private var lanIp: String? = initialLanIp
    private var draftEnabled = initialConfig.enabled
    private var draftBindAll = initialConfig.bindAll
    private var draftPort = initialConfig.port.toString()
    private var draftPassword = initialConfig.password
    private var confirmDialog: View? = null
    private lateinit var drawer: SideDrawer

    private var contentList: LinearLayout? = null
    private var statusCardView: View? = null
    private var portInput: EditText? = null
    private var portError: TextView? = null
    private var passwordWrap: LinearLayout? = null
    private var passwordError: TextView? = null
    private val saveHandler = Handler(Looper.getMainLooper())
    private var pendingSave: Runnable? = null
    private var suppressAutoSave = false

    init {
        drawer = SideDrawer(
            this,
            hostContext,
            onOpenHome = { callbacks.onWebUiOpenHome() },
            onOpenAllCards = { callbacks.onWebUiOpenAllCards() },
            onOpenContacts = { callbacks.onWebUiOpenContacts() },
            onOpenTransfer = { callbacks.onWebUiOpenTransfer() },
            onOpenWebUi = {},
            onOpenSettings = { callbacks.onWebUiOpenSettings() },
        )
        rebuild()
    }

    fun setState(config: WebUiConfig, newStatus: WebUiStatus, newLanIp: String?) {
        saved = config
        status = newStatus
        lanIp = newLanIp
        // 自动保存回传时只刷新状态卡片，避免重建导致输入框失焦
        refreshStatusCard()
    }

    override fun onDetachedFromWindow() {
        cancelPendingSave()
        super.onDetachedFromWindow()
    }

    private fun portValue(): Int? =
        draftPort.trim().toIntOrNull()?.takeIf { it in WebUiConfig.MIN_PORT..WebUiConfig.MAX_PORT }

    private fun isPortValid(): Boolean = portValue() != null

    private fun isPasswordValid(): Boolean = draftPassword.isNotBlank()

    /** 端口 / 密码校验并高亮异常输入框 */
    private fun applyValidationUi() {
        val portOk = isPortValid()
        portInput?.background = Ui.rounded(
            Ui.SURFACE_ALT,
            dp(12f).toFloat(),
            dp(1.2f).toFloat(),
            if (portOk) Ui.BORDER else Ui.DANGER,
        )
        portError?.apply {
            text = if (portOk) "" else "端口号需在 ${WebUiConfig.MIN_PORT} - ${WebUiConfig.MAX_PORT} 之间"
            visibility = if (portOk) View.GONE else View.VISIBLE
        }
        val pwOk = isPasswordValid()
        passwordWrap?.background = Ui.rounded(
            Ui.SURFACE_ALT,
            dp(12f).toFloat(),
            dp(1.2f).toFloat(),
            if (pwOk) Ui.BORDER else Ui.DANGER,
        )
        passwordError?.apply {
            text = if (pwOk) "" else "请填写访问密码"
            visibility = if (pwOk) View.GONE else View.VISIBLE
        }
    }

    private fun cancelPendingSave() {
        pendingSave?.let { saveHandler.removeCallbacks(it) }
        pendingSave = null
    }

    /** 输入合法时自动保存；开启状态下的有效修改会直接重启/停止服务 */
    private fun autoSave(immediate: Boolean = false) {
        applyValidationUi()
        val port = portValue()
        if (port == null || !isPasswordValid()) {
            cancelPendingSave()
            return
        }
        val config = WebUiConfig(
            enabled = draftEnabled,
            port = port,
            password = draftPassword,
            bindAll = draftBindAll,
        )
        if (config == saved) {
            cancelPendingSave()
            return
        }
        cancelPendingSave()
        if (immediate) {
            callbacks.onWebUiSave(config)
            return
        }
        val runnable = Runnable {
            pendingSave = null
            callbacks.onWebUiSave(config)
        }
        pendingSave = runnable
        saveHandler.postDelayed(runnable, 500L)
    }

    private fun refreshStatusCard() {
        val list = contentList ?: return
        val old = statusCardView ?: return
        val index = list.indexOfChild(old)
        if (index < 0) return
        val updated = buildStatusCard()
        list.removeViewAt(index)
        list.addView(
            updated,
            index,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        statusCardView = updated
    }

    fun dismissDrawer(): Boolean = drawer.dismiss()

    fun dismissDialog(immediate: Boolean = false): Boolean {
        val d = confirmDialog ?: return false
        confirmDialog = null
        if (immediate) {
            removeView(d)
        } else {
            Ui.animateOverlayOut(d) { removeView(d) }
        }
        return true
    }

    fun onOrientationChanged() {
        rebuild()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (drawer.onTouchEvent(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    private fun rebuild() {
        suppressAutoSave = true
        confirmDialog = null
        // 主题色可能在页内切换，重建时同步刷新涂鸦背景
        background = DoodleBackgroundDrawable(hostContext)
        removeAllViews()

        val root = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        val header = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20f), dp(16f), dp(18f), dp(4f))
        }
        header.addView(Ui.tv(hostContext, "WebUI", 20f, Ui.TEXT, bold = true))
        root.addView(header)

        val scroll = ScrollView(hostContext).apply { isVerticalScrollBarEnabled = false }
        val list = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(6f), dp(18f), dp(24f))
        }
        contentList = list

        val statusCard = buildStatusCard()
        statusCardView = statusCard
        list.addView(statusCard, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        list.addView(
            buildEnableCard(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) },
        )
        list.addView(
            buildPortCard(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) },
        )
        list.addView(
            buildPasswordCard(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) },
        )
        list.addView(
            buildListenScopeCard(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) },
        )
        list.addView(
            buildInfoCard(),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10f) },
        )

        scroll.addView(list, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(root, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        drawer.attach()
        suppressAutoSave = false
        applyValidationUi()
    }

    private data class StatusStyle(
        val label: String,
        val color: Int,
        val bg: Int,
        val border: Int,
        val pillBg: Int,
        val pillText: Int,
    )

    private fun currentStatusStyle(): StatusStyle {
        val running = status.running
        val failed = saved.enabled && status.error != null
        return when {
            running -> if (Ui.isNight) {
                StatusStyle("运行中", 0xFF4ADE80.toInt(), 0xFF13271B.toInt(), 0xFF2F6B45.toInt(), 0xFF22C55E.toInt(), 0xFF052E16.toInt())
            } else {
                StatusStyle("运行中", 0xFF15803D.toInt(), 0xFFE7F7ED.toInt(), 0xFF9CD9B2.toInt(), 0xFF15803D.toInt(), 0xFFFFFFFF.toInt())
            }
            failed -> if (Ui.isNight) {
                StatusStyle("启动失败", 0xFFF87171.toInt(), 0xFF2B1718.toInt(), 0xFF7A3232.toInt(), 0xFFDC2626.toInt(), 0xFFFFFFFF.toInt())
            } else {
                StatusStyle("启动失败", Ui.DANGER, 0xFFFDECEC.toInt(), 0xFFF3B4B4.toInt(), Ui.DANGER, 0xFFFFFFFF.toInt())
            }
            else -> if (Ui.isNight) {
                StatusStyle("已关闭", 0xFFFBBF24.toInt(), 0xFF2A2214.toInt(), 0xFF6B5425.toInt(), 0xFFF59E0B.toInt(), 0xFF2B1A02.toInt())
            } else {
                StatusStyle("已关闭", 0xFFB45309.toInt(), 0xFFFFF6E5.toInt(), 0xFFEBC98E.toInt(), 0xFFB45309.toInt(), 0xFFFFFFFF.toInt())
            }
        }
    }

    private fun buildStatusCard(): View {
        val style = currentStatusStyle()
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            background = Ui.rounded(style.bg, dp(16f).toFloat(), dp(1.2f).toFloat(), style.border)
            clipToOutline = true
        }
        val headRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headRow.addView(
            Ui.tv(hostContext, "服务状态", 11.5f, style.color, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        headRow.addView(
            Ui.pill(hostContext, "● ${style.label}", style.pillText, style.pillBg, 11f).apply {
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        card.addView(headRow)
        val running = status.running
        val failed = saved.enabled && status.error != null
        val ipHint = lanIp?.let { "当前局域网地址：$it" } ?: "未检测到局域网地址"
        val detail = when {
            running -> buildString {
                append("监听地址：${status.bindHost ?: "-"}:${status.port}")
                append("\n访问地址：${status.accessUrl ?: "-"}")
            }
            failed -> "启动失败：${status.error}\n$ipHint"
            else -> "$ipHint\n开启后可在局域网内的电脑浏览器访问"
        }
        card.addView(
            Ui.tv(hostContext, detail, 12f, if (running || failed) Ui.TEXT else Ui.TEXT_SECONDARY).apply {
                setPadding(0, dp(8f), 0, 0)
                setLineSpacing(dp(3f).toFloat(), 1.08f)
                setTextIsSelectable(true)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        return card
    }

    private fun buildEnableCard(): View {
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(12f), dp(12f), dp(10f))
            background = Ui.rounded(Ui.SURFACE, dp(16f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
        }
        card.addView(
            Ui.tv(hostContext, "服务开关", 12.5f, Ui.ACCENT, bold = true).apply {
                setPadding(dp(4f), 0, dp(4f), dp(6f))
            },
        )
        val row = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(8f), dp(8f), dp(8f))
        }
        val col = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        col.addView(Ui.tv(hostContext, "启用 WebUI", 13.5f, Ui.TEXT, bold = true))
        col.addView(
            Ui.tv(hostContext, "允许局域网内的电脑访问和编辑名片与联系人信息", 10.5f, Ui.TEXT_MUTED).apply {
                setPadding(0, dp(2f), 0, 0)
            },
        )
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        var toggle: SquareSwitchView? = null
        toggle = SquareSwitchView(hostContext, draftEnabled) { isChecked ->
            if (isChecked && (!isPortValid() || !isPasswordValid())) {
                // 配置无效时拒绝开启，保持关闭并高亮异常项
                draftEnabled = false
                toggle?.setCheckedSilently(false)
                applyValidationUi()
            } else {
                draftEnabled = isChecked
                autoSave(immediate = true)
            }
        }
        row.addView(toggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(row)
        return card
    }

    private fun buildPortCard(): View {
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(12f), dp(16f), dp(14f))
            background = Ui.rounded(Ui.SURFACE, dp(16f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
        }
        card.addView(Ui.tv(hostContext, "端口号", 12.5f, Ui.ACCENT, bold = true))
        val input = EditText(hostContext).apply {
            setText(draftPort)
            setHint("${WebUiConfig.DEFAULT_PORT}")
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            inputType = InputType.TYPE_CLASS_NUMBER
            filters = arrayOf(InputFilter.LengthFilter(5))
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1.2f).toFloat(), Ui.BORDER)
            setPadding(dp(12f), 0, dp(12f), 0)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    draftPort = s?.toString().orEmpty()
                    if (!suppressAutoSave) {
                        applyValidationUi()
                        autoSave()
                    }
                }
            })
        }
        portInput = input
        card.addView(
            input,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44f)).apply { topMargin = dp(8f) },
        )
        val error = Ui.tv(hostContext, "", 10.5f, Ui.DANGER, bold = true).apply {
            visibility = View.GONE
            setPadding(dp(2f), dp(6f), 0, 0)
        }
        portError = error
        card.addView(error)
        card.addView(
            Ui.tv(hostContext, "范围 ${WebUiConfig.MIN_PORT} - ${WebUiConfig.MAX_PORT}，默认 ${WebUiConfig.DEFAULT_PORT}", 10.5f, Ui.TEXT_MUTED).apply {
                setPadding(0, dp(6f), 0, 0)
            },
        )
        return card
    }

    private fun buildPasswordCard(): View {
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(12f), dp(16f), dp(14f))
            background = Ui.rounded(Ui.SURFACE, dp(16f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
        }
        card.addView(Ui.tv(hostContext, "访问密码", 12.5f, Ui.ACCENT, bold = true))
        val inputWrap = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.rounded(Ui.SURFACE_ALT, dp(12f).toFloat(), dp(1.2f).toFloat(), Ui.BORDER)
        }
        val input = EditText(hostContext).apply {
            setText(draftPassword)
            setHint("开启 WebUI 时必填")
            setHintTextColor(Ui.TEXT_MUTED)
            setTextColor(Ui.TEXT)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            isSingleLine = true
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            background = null
            setPadding(dp(12f), 0, dp(6f), 0)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    draftPassword = s?.toString().orEmpty()
                    if (!suppressAutoSave) {
                        applyValidationUi()
                        autoSave()
                    }
                }
            })
        }
        passwordWrap = inputWrap
        inputWrap.addView(input, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        var passwordVisible = false
        val eyeBtn = ImageView(hostContext).apply {
            setImageResource(R.drawable.ic_eye_off)
            setColorFilter(Ui.TEXT_SECONDARY)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "显示密码"
            setPadding(dp(11f), dp(11f), dp(11f), dp(11f))
            isClickable = true
            background = Ui.ripple(Ui.rounded(0x00000000, dp(10f).toFloat()))
            setOnClickListener {
                passwordVisible = !passwordVisible
                val selection = input.selectionEnd.coerceAtLeast(0)
                input.inputType = InputType.TYPE_CLASS_TEXT or (if (passwordVisible) {
                    InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                } else {
                    InputType.TYPE_TEXT_VARIATION_PASSWORD
                })
                input.gravity = Gravity.CENTER_VERTICAL or Gravity.START
                input.setSelection(selection.coerceAtMost(input.text.length))
                setImageResource(if (passwordVisible) R.drawable.ic_eye else R.drawable.ic_eye_off)
                contentDescription = if (passwordVisible) "隐藏密码" else "显示密码"
            }
        }
        inputWrap.addView(eyeBtn, LinearLayout.LayoutParams(dp(44f), LinearLayout.LayoutParams.MATCH_PARENT))
        card.addView(
            inputWrap,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44f)).apply { topMargin = dp(8f) },
        )
        val error = Ui.tv(hostContext, "", 10.5f, Ui.DANGER, bold = true).apply {
            visibility = View.GONE
            setPadding(dp(2f), dp(6f), 0, 0)
        }
        passwordError = error
        card.addView(error)
        card.addView(
            Ui.tv(hostContext, "电脑端网页登录和调用接口都需要这个密码", 10.5f, Ui.TEXT_MUTED).apply {
                setPadding(0, dp(6f), 0, 0)
            },
        )
        return card
    }

    private fun buildListenScopeCard(): View {
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12f), dp(12f), dp(12f), dp(10f))
            background = Ui.rounded(Ui.SURFACE, dp(16f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
        }
        card.addView(
            Ui.tv(hostContext, "监听范围", 12.5f, Ui.ACCENT, bold = true).apply {
                setPadding(dp(4f), 0, dp(4f), dp(6f))
            },
        )
        val ipLabel = lanIp ?: "未检测到局域网地址"
        card.addView(
            buildScopeRow("仅监听局域网（推荐）", "只绑定当前局域网 IP：$ipLabel", !draftBindAll) {
                if (draftBindAll) {
                    draftBindAll = false
                    rebuild()
                    autoSave(immediate = true)
                }
            },
        )
        card.addView(
            buildScopeRow("监听 0.0.0.0（所有网络接口）", "允许本机所有网络接口访问", draftBindAll) {
                if (!draftBindAll) showBindAllConfirm()
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4f)
            },
        )
        if (draftBindAll) {
            val warning = Ui.tv(hostContext, "⚠ ${WebUiConfig.WARNING_TEXT}", 12f, Ui.DANGER, bold = true).apply {
                setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
                setLineSpacing(dp(3f).toFloat(), 1.08f)
                background = Ui.rounded(Ui.DANGER_SOFT, dp(12f).toFloat(), dp(1f).toFloat(), Ui.DANGER_BORDER)
            }
            card.addView(
                warning,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(8f)
                    leftMargin = dp(4f)
                    rightMargin = dp(4f)
                },
            )
        }
        return card
    }

    private fun buildScopeRow(label: String, subtitle: String, selected: Boolean, onClick: () -> Unit): View {
        val row = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            isClickable = true
            background = if (selected) {
                Ui.ripple(Ui.rounded(Ui.ACCENT_SOFT, dp(11f).toFloat(), dp(1f).toFloat(), Ui.ACCENT_BORDER))
            } else {
                Ui.ripple(Ui.rounded(0x00000000, dp(11f).toFloat()))
            }
            setOnClickListener { onClick() }
        }
        val col = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        col.addView(Ui.tv(hostContext, label, 13.5f, if (selected) Ui.TEXT else Ui.TEXT_SECONDARY, bold = selected))
        col.addView(
            Ui.tv(hostContext, subtitle, 10.5f, Ui.TEXT_MUTED).apply {
                setPadding(0, dp(2f), 0, 0)
            },
        )
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (selected) {
            row.addView(Ui.tv(hostContext, "✓", 14f, Ui.ACCENT, bold = true).apply { setPadding(dp(6f), 0, 0, 0) })
        }
        return row
    }

    private fun buildInfoCard(): View {
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(12f), dp(16f), dp(14f))
            background = Ui.rounded(Ui.SURFACE, dp(16f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
        }
        card.addView(Ui.tv(hostContext, "使用说明", 12.5f, Ui.ACCENT, bold = true))
        val docsBase = status.accessUrl ?: lanIp?.let { "http://$it:${draftPort.toIntOrNull() ?: WebUiConfig.DEFAULT_PORT}" }
        val text = buildString {
            append("WebUI 用于局域网内的电脑设备访问和编辑名片信息、联系人信息，支持新建名片和联系人。")
            append("\n\n图片仅允许上传，不提供拍照功能。")
            if (docsBase != null) append("\n内置接口文档：$docsBase/docs")
        }
        card.addView(
            Ui.tv(hostContext, text, 12f, Ui.TEXT_SECONDARY).apply {
                setPadding(0, dp(6f), 0, 0)
                setLineSpacing(dp(3f).toFloat(), 1.08f)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )
        return card
    }

    private fun showBindAllConfirm() {
        dismissDialog(immediate = true)
        val scrim = FrameLayout(hostContext).apply {
            setBackgroundColor(Ui.SCRIM)
            isClickable = true
            setOnClickListener { dismissDialog() }
        }
        Ui.enableBackdropBlur(scrim)
        val box = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(16f), dp(18f), dp(14f))
            background = Ui.rounded(Ui.SURFACE, dp(20f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            isClickable = true
        }
        box.addView(Ui.tv(hostContext, "监听 0.0.0.0 的安全提示", 17f, Ui.TEXT, bold = true))
        box.addView(
            Ui.tv(hostContext, "⚠ ${WebUiConfig.WARNING_TEXT}", 13f, Ui.DANGER, bold = true).apply {
                setLineSpacing(dp(3f).toFloat(), 1.1f)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10f)
            },
        )
        box.addView(
            Ui.tv(hostContext, "选择「仍要监听」后，WebUI 会绑定到 0.0.0.0，本机所有网络接口都可以尝试访问。", 11.5f, Ui.TEXT_SECONDARY).apply {
                setLineSpacing(dp(3f).toFloat(), 1.08f)
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8f)
            },
        )
        val foot = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(14f), 0, 0)
        }
        foot.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        val cancel = Ui.button(hostContext, "取消", Ui.BtnStyle.SOFT, 13f).apply { setOnClickListener { dismissDialog() } }
        foot.addView(cancel, LinearLayout.LayoutParams(dp(84f), dp(38f)))
        val confirm = Ui.button(hostContext, "仍要监听", Ui.BtnStyle.DANGER, 13f).apply {
            setOnClickListener {
                dismissDialog(immediate = true)
                draftBindAll = true
                rebuild()
                autoSave(immediate = true)
            }
        }
        foot.addView(confirm, LinearLayout.LayoutParams(dp(104f), dp(38f)).apply { leftMargin = dp(8f) })
        box.addView(foot, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val cardW = kotlin.math.min(dp(430f), resources.displayMetrics.widthPixels - dp(40f))
        scrim.addView(box, FrameLayout.LayoutParams(cardW, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        confirmDialog = scrim
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        Ui.animateOverlayIn(scrim, box)
    }
}
