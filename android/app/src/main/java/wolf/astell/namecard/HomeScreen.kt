package wolf.astell.namecard

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** 首页：名片统计、最近名片、设备信息；右滑打开菜单，下拉回弹进入所有名片 */
class HomeScreen(
    private val hostContext: Context,
    private val callbacks: Callbacks,
) : FrameLayout(hostContext) {

    interface Callbacks {
        fun onHomeStartScan(originX: Float, originY: Float)
        fun onHomeOpenSettings()
        fun onHomeOpenAllCards()
        fun onHomeOpenContacts()
        fun onHomeOpenTransfer()
        fun onHomeOpenWebUi()
        fun onHomeOpenCard(card: CardRecord)
        fun onHomeOpenLink(url: String, appUrl: String? = null)
    }

    private data class InfoRow(val label: String, val value: String, val url: String? = null, val appUrl: String? = null)

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * density).toInt()

    private val content = LinearLayout(hostContext).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18f), dp(18f), dp(18f), dp(112f))
    }

    private var currentCards: List<CardRecord> = emptyList()
    private var highlightId: String? = null

    private lateinit var drawer: SideDrawer
    private lateinit var scroll: PullToAllScrollView
    private var transitioningToAllCards = false

    init {
        background = DoodleBackgroundDrawable(hostContext)
        scroll = PullToAllScrollView(hostContext, dp(78f).toFloat(), dp(102f).toFloat()) {
            startAllCardsTransition()
        }
        scroll.addView(content, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(buildScanButton(), LayoutParams(dp(62f), dp(62f), Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = dp(22f)
            bottomMargin = dp(28f)
        })
        drawer = SideDrawer(
            this,
            hostContext,
            onOpenHome = {},
            onOpenAllCards = { callbacks.onHomeOpenAllCards() },
            onOpenContacts = { callbacks.onHomeOpenContacts() },
            onOpenTransfer = { callbacks.onHomeOpenTransfer() },
            onOpenWebUi = { callbacks.onHomeOpenWebUi() },
            onOpenSettings = { callbacks.onHomeOpenSettings() },
        )
        drawer.attach()
    }

    fun setCards(cards: List<CardRecord>, highlightId: String?) {
        currentCards = cards
        this.highlightId = highlightId
        buildBase()
    }

    /** 返回键先关闭侧滑菜单 */
    fun dismissDrawer(): Boolean = drawer.dismiss()

    private fun buildBase() {
        content.removeAllViews()
        val cards = currentCards

        // 顶部标题
        val header = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logo = ImageView(hostContext).apply {
            setImageResource(R.drawable.app_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "WildCard"
        }
        header.addView(logo, LinearLayout.LayoutParams(dp(48f), dp(48f)).apply { rightMargin = dp(12f) })
        val titleCol = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(Ui.tv(hostContext, "WildCard", 25f, Ui.TEXT, bold = true))
        titleCol.addView(
            Ui.tv(hostContext, "斯宝名片 · ${appVersionName()}", 11.5f, Ui.TEXT_MUTED),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3f)
            },
        )
        header.addView(titleCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        content.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // 主视觉统计卡片
        content.addView(buildHeroCard(cards), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(16f)
        })

        // 兽聚倒计时入口
        content.addView(buildCountdownCard(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12f)
        })

        // 名片档案
        val archiveHead = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        archiveHead.addView(Ui.tv(hostContext, "最近名片", 17f, Ui.TEXT, bold = true))
        archiveHead.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f))
        archiveHead.addView(
            Ui.tv(hostContext, "全部名片 ›", 12f, Ui.ACCENT, bold = true).apply {
                isClickable = true
                setPadding(dp(10f), dp(6f), dp(2f), dp(6f))
                setOnClickListener { callbacks.onHomeOpenAllCards() }
            },
        )
        content.addView(archiveHead, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(22f)
            bottomMargin = dp(10f)
        })

        if (cards.isEmpty()) {
            content.addView(buildEmptyArchive())
        } else {
            val latest = cards.take(4)
            var i = 0
            while (i < latest.size) {
                val row = LinearLayout(hostContext).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                }
                row.addView(
                    buildTile(latest[i], latest[i].id == highlightId),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                )
                if (i + 1 < latest.size) {
                    row.addView(
                        buildTile(latest[i + 1], latest[i + 1].id == highlightId),
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(10f) },
                    )
                } else {
                    row.addView(View(hostContext), LinearLayout.LayoutParams(0, 1, 1f).apply { leftMargin = dp(10f) })
                }
                content.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(12f)
                })
                i += 2
            }
            val pullHint = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(8f), dp(6f), dp(8f), dp(8f))
            }
            pullHint.addView(Ui.tv(hostContext, "⌄  下拉查看全部名片", 10.5f, Ui.TEXT_MUTED))
            content.addView(pullHint, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        // 开发者与系统信息
        content.addView(
            buildInfoCard(
                "✦",
                "开发者",
                listOf(
                    InfoRow("开发者", "大以巴狼艾斯"),
                    InfoRow("QQ", "435570123", "https://qm.qq.com/q/ejvsMWUCmQ", "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=435570123&card_type=person&source=qrcode"),
                    InfoRow("哔哩哔哩", "大以巴狼艾斯", "https://space.bilibili.com/65394319"),
                    InfoRow("GitHub", "@KelsAstell", "https://github.com/KelsAstell"),
                    InfoRow("爱发电", "点击前往", "https://ifdian.net/a/xxsrk"),
                ),
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(22f)
            },
        )
        val metrics = resources.displayMetrics
        content.addView(
            buildInfoCard(
                "◎",
                "系统信息",
                listOf(
                    InfoRow("Android 版本", "${Build.VERSION.RELEASE}（API ${Build.VERSION.SDK_INT}）"),
                    InfoRow("设备型号", "${Build.MANUFACTURER} ${Build.MODEL}"),
                    InfoRow("屏幕分辨率", "${metrics.widthPixels} × ${metrics.heightPixels}"),
                    InfoRow("屏幕密度", "${metrics.densityDpi} dpi"),
                    InfoRow("相机", if (hasFeature(PackageManager.FEATURE_CAMERA_ANY)) "可用" else "不可用"),
                    InfoRow("自动对焦", if (hasFeature(PackageManager.FEATURE_CAMERA_AUTOFOCUS)) "支持" else "不支持"),
                    InfoRow("闪光灯", if (hasFeature(PackageManager.FEATURE_CAMERA_FLASH)) "支持" else "不支持"),
                    InfoRow("识别引擎", "OpenCV 4.12.0"),
                    InfoRow("二维码", "ZXing 3.5.3"),
                ),
            ),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12f)
            },
        )

        
    }

    private fun buildCountdownCard(): View {
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), dp(14f), dp(14f), dp(14f))
            background = Ui.ripple(Ui.rounded(Ui.SURFACE, dp(18f).toFloat(), dp(1f).toFloat(), Ui.BORDER))
            clipToOutline = true
            isClickable = true
            setOnClickListener { callbacks.onHomeOpenLink(COUNTDOWN_URL) }
        }
        val marker = View(hostContext).apply {
            background = Ui.rounded(Ui.ACCENT, dp(4f).toFloat())
        }
        card.addView(marker, LinearLayout.LayoutParams(dp(4f), dp(38f)).apply { rightMargin = dp(12f) })
        val col = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        col.addView(Ui.tv(hostContext, "艾斯的另一个项目", 11.5f, Ui.TEXT_SECONDARY))
        col.addView(
            Ui.tv(hostContext, "一千万以内最好的兽聚倒计时..之一！", 14.5f, Ui.TEXT, bold = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3f)
            },
        )
        card.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(
            Ui.tv(hostContext, "›", 18f, Ui.ACCENT, bold = true),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8f)
            },
        )
        return card
    }

    private fun buildHeroCard(cards: List<CardRecord>): View {
        val hero = FrameLayout(hostContext).apply {
            background = Ui.rounded(Ui.ACCENT_DEEP, dp(24f).toFloat())
            clipToOutline = true
        }
        // 背景插画层
        val bg = ImageView(hostContext).apply {
            setImageResource(R.drawable.card_bg)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        hero.addView(bg, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // 左侧渐变遮罩，保证文字在插画上可读
        val scrim = View(hostContext).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x99000000.toInt(), 0x33000000, 0x00000000),
            )
        }
        hero.addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val inner = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22f), dp(20f), dp(22f), dp(20f))
        }
        inner.addView(
            Ui.tv(hostContext, "已收录名片", 12f, Color.WHITE, bold = true, letterSpacing = 0.12f).apply { alpha = 0.9f },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT),
        )

        val countRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        countRow.addView(
            Ui.tv(hostContext, cards.size.toString(), 64f, Color.WHITE, bold = true).apply {
                includeFontPadding = false
                letterSpacing = -0.04f
            },
        )
        countRow.addView(
            Ui.tv(hostContext, " 张", 15f, Color.WHITE, bold = true, letterSpacing = 0.08f).apply {
                setPadding(0, 0, 0, dp(11f))
                alpha = 0.92f
            },
        )
        inner.addView(countRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4f)
        })

        val linkCount = cards.sumOf { it.links.size }
        val eventCount = cards.map { it.event.trim() }.filter { it.isNotEmpty() }.distinct().size
        val statsRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statsRow.addView(buildHeroStat("联系信息", linkCount.toString(), "条"))
        val dividerColor = 0x4DFFFFFF
        statsRow.addView(
            View(hostContext).apply { setBackgroundColor(dividerColor) },
            LinearLayout.LayoutParams(dp(1f), dp(28f)).apply {
                leftMargin = dp(18f)
                rightMargin = dp(18f)
            },
        )
        statsRow.addView(buildHeroStat("展会", eventCount.toString(), "个"))
        inner.addView(
            statsRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12f)
            },
        )

        val latestText = if (cards.isEmpty()) {
            "还没有收录名片捏"
        } else {
            "最近收录 · ${formatFullTime(cards.first().createdAt)}"
        }
        inner.addView(
            Ui.tv(hostContext, latestText, 10.5f, Color.WHITE, letterSpacing = 0.02f).apply {
                alpha = 0.8f
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12f)
            },
        )
        hero.addView(inner, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        return hero
    }

    private fun buildHeroStat(label: String, value: String, unit: String): View {
        val col = LinearLayout(hostContext).apply { orientation = LinearLayout.VERTICAL }
        col.addView(
            Ui.tv(hostContext, label, 10.5f, Color.WHITE, bold = true, letterSpacing = 0.08f).apply { alpha = 0.78f },
        )
        val valueRow = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        valueRow.addView(
            Ui.tv(hostContext, value, 21f, Color.WHITE, bold = true).apply { includeFontPadding = false },
        )
        valueRow.addView(
            Ui.tv(hostContext, " $unit", 10.5f, Color.WHITE, bold = true).apply {
                setPadding(0, 0, 0, dp(2f))
                alpha = 0.85f
            },
        )
        col.addView(
            valueRow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3f)
            },
        )
        return col
    }

    private fun buildEmptyArchive(): View {
        val box = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20f), dp(26f), dp(20f), dp(24f))
            background = Ui.rounded(Ui.SURFACE, dp(20f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
        }
        val art = FrameLayout(hostContext)
        val backCard = View(hostContext).apply {
            background = Ui.rounded(Ui.SURFACE_ALT, dp(10f).toFloat())
            rotation = -8f
        }
        art.addView(backCard, FrameLayout.LayoutParams(dp(74f), dp(48f)))
        val frontCard = View(hostContext).apply {
            background = Ui.rounded(Ui.SURFACE, dp(10f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
        }
        art.addView(frontCard, FrameLayout.LayoutParams(dp(74f), dp(48f)).apply {
            leftMargin = dp(10f)
            topMargin = dp(6f)
        })
        val plus = TextView(hostContext).apply {
            text = "+"
            gravity = Gravity.CENTER
            setTextColor(Ui.ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            includeFontPadding = false
        }
        art.addView(plus, FrameLayout.LayoutParams(dp(74f), dp(48f)).apply {
            leftMargin = dp(10f)
            topMargin = dp(6f)
        })
        box.addView(art, LinearLayout.LayoutParams(dp(110f), dp(70f)))
        box.addView(Ui.tv(hostContext, "名片夹还是空的", 17f, Ui.TEXT, bold = true).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(12f)
        })
        box.addView(Ui.tv(hostContext, "点击右下角相机，扫描第一张名片。", 12.5f, Ui.TEXT_MUTED).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(6f), 0, 0)
        })
        return box
    }

    private fun buildTile(card: CardRecord, highlighted: Boolean): View {
        val tile = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setOnClickListener { callbacks.onHomeOpenCard(card) }
        }
        val frame = FrameLayout(hostContext).apply {
            background = Ui.rounded(Ui.SURFACE_ALT, dp(18f).toFloat())
            clipToOutline = true
            foreground = Ui.rounded(0x00000000, dp(18f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
        }
        val hasBack = card.backPath != null
        val img = ImageView(hostContext).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(decodeThumb(card.frontPath))
        }
        frame.addView(img, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(102f)))
        val badge = Ui.pill(hostContext, if (hasBack) "双面" else "单面", Color.WHITE, Ui.IMAGE_BADGE_BG, 9.5f)
        frame.addView(badge, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(8f)
            rightMargin = dp(8f)
        })
        if (highlighted) {
            val flag = Ui.pill(hostContext, "新建档", Ui.ON_ACCENT, Ui.ACCENT, 9.5f)
            frame.addView(flag, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
                topMargin = dp(8f)
                leftMargin = dp(8f)
            })
        }
        tile.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val named = card.name.isNotBlank()
        tile.addView(
            Ui.tv(hostContext, card.name.ifBlank { "未命名名片" }, 13.5f, if (named) Ui.TEXT else Ui.TEXT_MUTED, bold = named).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8f)
                leftMargin = dp(2f)
                rightMargin = dp(2f)
            },
        )

        val meta = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2f), dp(4f), dp(2f), 0)
        }
        meta.addView(
            Ui.tv(hostContext, formatCardTime(card.createdAt), 11f, Ui.TEXT_SECONDARY),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        for (cat in card.links.map { it.category }.distinct().take(3)) {
            val icon = ImageView(hostContext).apply {
                setImageResource(Ui.categoryIcon(cat))
                setColorFilter(Ui.ACCENT)
            }
            meta.addView(icon, LinearLayout.LayoutParams(dp(13f), dp(13f)).apply { leftMargin = dp(4f) })
        }
        tile.addView(meta, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return tile
    }

    private fun buildInfoCard(icon: String, title: String, rows: List<InfoRow>): View {
        val card = LinearLayout(hostContext).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(Ui.SURFACE, dp(18f).toFloat(), dp(1f).toFloat(), Ui.BORDER)
            clipToOutline = true
            setPadding(dp(14f), dp(14f), dp(12f), dp(8f))
        }
        val head = LinearLayout(hostContext).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val badge = TextView(hostContext).apply {
            text = icon
            gravity = Gravity.CENTER
            includeFontPadding = false
            setTextColor(Ui.ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            background = Ui.rounded(Ui.ACCENT_SOFT, dp(8f).toFloat())
        }
        head.addView(badge, LinearLayout.LayoutParams(dp(26f), dp(26f)))
        head.addView(
            Ui.tv(hostContext, title, 12.5f, Ui.ACCENT, bold = true, letterSpacing = 0.04f),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = dp(8f)
            },
        )
        card.addView(head)
        card.addView(
            View(hostContext).apply { setBackgroundColor(Ui.BORDER_LIGHT) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1f)).apply {
                topMargin = dp(10f)
                bottomMargin = dp(2f)
            },
        )
        rows.forEachIndexed { index, row ->
            val rowView = LinearLayout(hostContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(4f), dp(11f), dp(4f), dp(11f))
                if (row.url != null) {
                    isClickable = true
                    background = Ui.ripple(Ui.rounded(0x00000000, dp(8f).toFloat()))
                    setOnClickListener { callbacks.onHomeOpenLink(row.url, row.appUrl) }
                }
            }
            rowView.addView(Ui.tv(hostContext, row.label, 12.5f, Ui.TEXT_SECONDARY))
            rowView.addView(
                Ui.tv(hostContext, row.value, 12.5f, if (row.url != null) Ui.ACCENT else Ui.TEXT, bold = row.url != null).apply {
                    gravity = Gravity.END
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12f) },
            )
            if (row.url != null) {
                rowView.addView(
                    Ui.tv(hostContext, "›", 15f, Ui.TEXT_MUTED),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        leftMargin = dp(4f)
                    },
                )
            }
            card.addView(rowView, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            if (index != rows.lastIndex) {
                card.addView(
                    View(hostContext).apply { setBackgroundColor(Ui.BORDER_LIGHT) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1f)).apply {
                        leftMargin = dp(4f)
                        rightMargin = dp(4f)
                    },
                )
            }
        }
        return card
    }

    private fun buildScanButton(): View = ImageView(hostContext).apply {
        setImageResource(R.drawable.ic_camera)
        setColorFilter(if (Ui.isNight) Ui.ON_ACCENT else Color.WHITE)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(17f), dp(17f), dp(17f), dp(17f))
        contentDescription = "扫描新名片"
        isClickable = true
        isFocusable = true
        elevation = Ui.dp(hostContext, 6f)
        background = Ui.ripple(
            Ui.rounded(Ui.ACCENT, dp(31f).toFloat(), dp(1f).toFloat(), Ui.ACCENT_DEEP),
            if (Ui.isNight) 0x33000000 else 0x33FFFFFF,
        )
        setOnClickListener {
            val loc = IntArray(2)
            getLocationInWindow(loc)
            callbacks.onHomeStartScan(loc[0] + width / 2f, loc[1] + height / 2f)
        }
    }

    /** 下拉超过阈值后平滑过渡到所有名片页 */
    private fun startAllCardsTransition() {
        if (transitioningToAllCards) return
        transitioningToAllCards = true
        scroll.animate()
            .translationY(-dp(26f).toFloat())
            .alpha(0f)
            .setDuration(200)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { callbacks.onHomeOpenAllCards() }
            .start()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (transitioningToAllCards) return true
        if (drawer.onTouchEvent(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    // -----------------------------------------------------------------------
    // 下拉回弹进入所有名片
    // -----------------------------------------------------------------------

    private class PullToAllScrollView(
        context: Context,
        private val thresholdPx: Float,
        private val maxPullPx: Float,
        private val onTriggered: () -> Unit,
    ) : ScrollView(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var downY = 0f
        private var pulling = false
        private var triggered = false

        init {
            isVerticalScrollBarEnabled = false
            isFillViewport = true
            overScrollMode = OVER_SCROLL_NEVER
        }

        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = ev.y
                    pulling = false
                    triggered = false
                    return super.dispatchTouchEvent(ev)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (triggered) return true
                    if (pulling) {
                        val dy = ev.y - downY
                        if (dy > 0f) {
                            val pull = min(maxPullPx, dy * 0.45f)
                            translationY = pull
                            if (pull >= thresholdPx && !triggered) {
                                triggered = true
                                onTriggered()
                            }
                        } else {
                            translationY = 0f
                        }
                        return true
                    }
                    if (scrollY <= 0) {
                        val dy = ev.y - downY
                        if (dy > touchSlop) {
                            pulling = true
                            val cancel = MotionEvent.obtain(ev)
                            cancel.action = MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                            val pull = min(maxPullPx, dy * 0.45f)
                            translationY = pull
                            if (pull >= thresholdPx) {
                                triggered = true
                                onTriggered()
                            }
                            return true
                        }
                    }
                    return super.dispatchTouchEvent(ev)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasPulling = pulling
                    pulling = false
                    val wasTriggered = triggered
                    triggered = false
                    if (wasTriggered) return true
                    if (translationY != 0f) {
                        animate().translationY(0f).setDuration(220).setInterpolator(OvershootInterpolator(0.9f)).start()
                    }
                    if (wasPulling) return true
                    return super.dispatchTouchEvent(ev)
                }
            }
            return super.dispatchTouchEvent(ev)
        }
    }

    private fun hasFeature(name: String): Boolean = hostContext.packageManager.hasSystemFeature(name)

    @Suppress("DEPRECATION")
    private fun appVersionName(): String = try {
        hostContext.packageManager.getPackageInfo(hostContext.packageName, 0).versionName ?: "1.0"
    } catch (_: Exception) {
        "1.0"
    }

    private fun decodeThumb(path: String?, targetPx: Int = 420): Bitmap? {
        if (path == null) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            val maxDim = max(bounds.outWidth, bounds.outHeight)
            while (maxDim / sample > targetPx) sample *= 2
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val COUNTDOWN_URL = "https://bot.q.qq.com/s/uck4L17Uli"

        fun formatCardTime(timestamp: Long): String {
            val d = Date(timestamp)
            val now = Date()
            val fmt = SimpleDateFormat(
                if (SimpleDateFormat("yyyy", Locale.CHINA).format(d) == SimpleDateFormat("yyyy", Locale.CHINA).format(now)) "M月d日 HH:mm"
                else "yyyy年M月d日",
                Locale.CHINA,
            )
            return fmt.format(d)
        }

        fun formatFileStamp(timestamp: Long): String = SimpleDateFormat("yyyyMMdd-HHmm", Locale.CHINA).format(Date(timestamp))

        fun formatFullTime(timestamp: Long): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(Date(timestamp))
    }
}
