package com.slawa99.pockettv

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private val app get() = application as PocketApplication
    private val ink = PocketColors.ink
    private val muted = PocketColors.muted
    private val mint = PocketColors.mint
    private val card = PocketColors.card
    private lateinit var content: FrameLayout
    private lateinit var status: TextView
    private lateinit var title: TextView
    private lateinit var moduleVersion: TextView
    private lateinit var remoteHint: TextView
    private val nav = mutableListOf<Button>()
    private val controls = mutableMapOf<String, Button>()
    private var page = 0
    private var pendingUpdateVersion = 0
    private val pageNames = listOf("Главная", "Стратегии", "Подбор", "Журнал", "О приложении", "Диагностика", "Настройки", "Обновление обхода", "Расширенные настройки")
    private val backStack = mutableListOf<Int>()
    private var moreTools = false
    private var followRepair = false
    private var followFeedback = false
    private val focusByPage = mutableMapOf<Int, String>()
    private val selectionByPage = mutableMapOf<Int, Int>()
    // A video-only retest reuses the network session ID and may elect the same winner.
    // Each completion produces a new immutable VideoRun, retained across status refreshes.
    private val shownVideoResultByPage = mutableMapOf<Int, VideoRun>()
    private val sections = listOf(0, 2, 5, 6)
    private fun navigationButton() = nav[sections.indexOf(page).takeIf { it >= 0 } ?: sections.lastIndex]
    private fun openSection(index: Int) {
        if (page != index) {
            rememberPosition()
            backStack.clear()
            showPage(index, remember = false)
        }
        focusContent()
    }
    private fun rememberPosition() {
        if (!nav.contains(currentFocus)) (currentFocus?.tag as? String)?.let { focusByPage[page] = it }
        list?.let { selectionByPage[page] = it.selectedItemPosition.coerceAtLeast(0) }
    }
    private fun focusNavigation() {
        followRepair = false
        followTv = false
        followFeedback = false
        rememberPosition()
        navigationButton().requestFocus()
    }
    private fun focusContent() {
        val remembered = focusByPage[page]?.let { window.decorView.findViewWithTag<View>(it) }
        if (remembered != null && remembered.visibility == View.VISIBLE && remembered.isEnabled && remembered.requestFocus()) return
        if (controls.values.firstOrNull { it.visibility == View.VISIBLE && it.isEnabled }?.requestFocus() == true) return
        if (list != null) { list?.requestFocus(); list?.setSelection(selectionByPage[page] ?: 0); return }
        window.decorView.findViewWithTag<View>("about_scroll")?.requestFocus()
    }
    private var health: View? = null
    private var info: TextView? = null
    private var heroEmblem: HeroEmblem? = null
    private var subtitle: TextView? = null
    private var progressTitle: TextView? = null
    private var progressCount: TextView? = null
    private var progress: ProgressBar? = null
    private var list: ListView? = null
    private var adapter: StrategyAdapter? = null
    private var journal: TextView? = null
    private val youtubeTvPackage = "com.google.android.youtube.tv"
    private var checkingClient: TvTrial? = null
    private var checkingTvPackage = false
    private var clientLeft = false
    // The last known "running" state can outlive a service restart. A refresh
    // can also be between the final progress update and module inspection.
    // SmartTube remains usable on devices where Pocket could not obtain root.
    private val clientReady: Boolean get() {
        if (app.checkingRepair || app.video.locksControls) return false
        if (app.connected) return app.canTickVideo
        return app.busy.isEmpty() && !app.cancelInFlight && !app.updateRequested &&
            !app.update.blocksChanges && !app.snapshot.active
    }
    private val tvTcpAvailable: Boolean get() = app.connected && app.module.run {
        versionCode == 74 && version == "v74-sv1" && selected in strategyNames &&
            (app.tvTcp == "on" || service == "running" && app.tvTcp == "off")
    }
    private val observer: () -> Unit = {
        render()
        if ((checkingClient != null && clientLeft) || app.pendingTv) app.main.post { askAboutClient() }
    }
    private var resumed = false
    private val probeRequests = mutableMapOf<Int,String>()
    private var probeCode = 0x5200
    private val videoTick = Runnable {
        if (resumed && !isFinishing) app.video.tick(app.snapshot,app.module,app.canTickVideo,hasWindowFocus(),videoNetwork())
    }
    private fun requestVideoTick() {
        if (resumed) { app.main.removeCallbacks(videoTick); app.main.post(videoTick) }
    }
    private fun showVideo(t: VideoTicket): Boolean {
        if (!resumed || !hasWindowFocus() || isFinishing) return false
        val applicationState = app
        val reply=object : android.os.ResultReceiver(app.main) {
            override fun onReceiveResult(resultCode:Int,data:Bundle?) {
                if (data!=null) applicationState.acceptVideoReply(data)
            }
        }
        val rc=probeCode++
        if(probeCode>0x6fff)probeCode=0x5200
        probeRequests[rc]=t.token
        return try {
            startActivityForResult(Intent(this,VideoProbeActivity::class.java)
                .putExtra("token",t.token).putExtra("candidate",t.name).putExtra("index",t.index).putExtra("count",t.total)
                .putExtra("finalCheck",t.finalCheck).putExtra("repair",t.repair).putExtra("observeOnly",t.observeOnly).putExtra("leader",t.leader)
                .putExtra("network",t.network).putExtra("clip",t.clip).putExtra("passes",t.passes).putExtra("reply",reply),rc)
            true
        } catch(e:Exception){ probeRequests.remove(rc);false }
    }
    @Deprecated("Framework activity result")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode !in 0x5200..0x6fff)return
        val expected=probeRequests.remove(requestCode)
        val reply=data?.extras
        if (reply!=null) app.acceptVideoReply(reply)
        else if(expected!=null) app.main.postDelayed({
            // A cancelled or delayed Activity result belongs to its own launch, never
            // to a new candidate. The process also replies through a ResultReceiver.
            val r=app.video.run
            if(r?.phase=="playing" && r.token==expected) app.video.result(expected,"pause",0,"Плеер был закрыт системой.")
        },600)
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) { requestVideoTick(); askAboutClient() }
    }
    private val ticker = object : Runnable {
        override fun run() {
            if (app.snapshot.active || app.update.installing) app.poll()
            app.expireFeedback()
            app.main.postDelayed(this, 3000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // TV has no software navigation bar. Immersive mode can put Android's
        // first-run confirmation above the app and intercept remote input.
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN
        val compact = resources.configuration.screenWidthDp < 850
        val root = LinearLayout(this).apply { background = AmbientBackground() }
        val rail = vertical().apply {
            clipChildren = false
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(15,27,42), PocketColors.rail, Color.rgb(8,14,25)))
            setPadding(dp(if (compact) 10 else 16), dp(24), dp(12), dp(20))
        }
        rail.addView(brandLogo().apply { tag = "app_name" }, LinearLayout.LayoutParams(-1, dp(25)).apply {
            marginStart = dp(8); marginEnd = dp(6)
        })
        rail.addView(label(getString(R.string.app_tagline), if (compact) 10 else 12, muted).apply {
            setPadding(dp(8), dp(5), 0, dp(if (compact) 14 else 26))
        })
        sections.forEach { index ->
            val icon = when (index) {
                0 -> PocketIcon.HOME
                2 -> PocketIcon.SEARCH
                5 -> PocketIcon.PULSE
                else -> PocketIcon.SETTINGS
            }
            val button = PocketButton(this, icon, navigation = true).apply {
                id = View.generateViewId()
                text = pageNames[index]
                if (compact) textSize = 14f
                setOnClickListener { openSection(index) }
                setOnKeyListener { _, key, event ->
                    if (key != KeyEvent.KEYCODE_DPAD_LEFT && key != KeyEvent.KEYCODE_DPAD_RIGHT) false
                    else {
                        if (event.action == KeyEvent.ACTION_DOWN) when {
                            key == KeyEvent.KEYCODE_DPAD_LEFT -> navigationButton().requestFocus()
                            this == navigationButton() -> focusContent()
                            else -> openSection(index)
                        }
                        true
                    }
                }
                tag = "nav_$index"; gravity = Gravity.CENTER_VERTICAL or Gravity.START
            }
            nav.add(button); rail.addView(button, rowParams().apply { bottomMargin = dp(4) })
        }
        rail.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        remoteHint = label("", 12, muted).apply {
            setLineSpacing(dp(5).toFloat(), 1f)
            setPadding(dp(9), 0, 0, 0)
        }
        rail.addView(remoteHint)
        rail.addView(label(getString(R.string.app_version, BuildConfig.VERSION_NAME), 11, PocketColors.disabled).apply {
            tag = "app_version"; setPadding(dp(9), dp(16), 0, 0)
        })
        root.addView(rail, LinearLayout.LayoutParams(dp(if (compact) 165 else 188), -1))
        root.addView(View(this).apply { setBackgroundColor(Color.argb(35, 155, 181, 216)) },
            LinearLayout.LayoutParams(1, -1))
        val inset = dp(if (compact) 15 else 24)
        val body = vertical().apply { clipChildren = false; setPadding(inset, dp(17), inset, dp(13)) }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        title = label("", if (compact) 22 else 26, ink, true).apply {
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        moduleVersion = label("", 13, muted)
        header.addView(moduleVersion)
        header.addView(TextClock(this).apply {
            format12Hour = "HH:mm"; format24Hour = "HH:mm"
            textSize = 17f; setTextColor(ink)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(18), 0, 0, 0)
        })
        body.addView(header, rowParams().apply { bottomMargin = dp(14) })
        status = label("", 14, muted).apply {
            maxLines = 3; ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = PocketSurface(resources.displayMetrics.density)
            setOnClickListener { if (app.error.isNotEmpty()) showError() }
        }
        body.addView(status, rowParams())
        content = FrameLayout(this).apply { clipChildren = false }
        body.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(body, LinearLayout.LayoutParams(0, -1, 1f))
        setContentView(root)
        savedInstanceState?.getIntArray("back_stack")?.let { backStack.addAll(it.toList()) }
        showPage(if (intent.getBooleanExtra("updates", false)) 7 else savedInstanceState?.getInt("page") ?: 0, remember = false)
        if (page == 0) focusContent() else navigationButton().requestFocus()
    }
    override fun onResume() {
        super.onResume(); resumed=true; app.refreshTvVersion(); app.video.attach(::showVideo)
        // Observe the refreshing state first. Otherwise a transient idle frame
        // can consume the pending return focus before the controls are ready.
        if (!app.video.locksControls || !app.connected) app.refresh()
        app.observe(observer)
        requestVideoTick()
        app.checkUpdates(automatic = true)
        app.main.postDelayed(ticker, 3000)
    }
    override fun onPause() { if (checkingClient != null) clientLeft = true; resumed=false; if (app.checkingRepair) app.cancelRepairCheck(); app.main.removeCallbacks(videoTick); app.video.detach(); app.remove(observer); app.main.removeCallbacks(ticker); super.onPause() }
    override fun onSaveInstanceState(outState: Bundle) { outState.putInt("page", page); outState.putIntArray("back_stack", backStack.toIntArray()); super.onSaveInstanceState(outState) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun vertical() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    private fun brandLogo() = ImageView(this).apply {
        setImageResource(R.drawable.sv_pocket_wordmark)
        contentDescription = getString(R.string.app_name)
        scaleType = ImageView.ScaleType.FIT_START
        adjustViewBounds = true
        isFocusable = false
    }
    private fun label(value: String, size: Int = 16, color: Int = ink, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size.toFloat(); setTextColor(color)
        typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
        includeFontPadding = false
        setLineSpacing(dp(3).toFloat(), 1f)
    }
    private fun shape(fill: Int, stroke: Int? = null) = GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(10).toFloat()
        if (stroke != null) setStroke(dp(2), stroke)
    }
    private fun focusBackground() = PocketSurface(resources.displayMetrics.density)
    private fun button(value: String, action: () -> Unit) = PocketButton(this).apply {
        id = View.generateViewId(); text = value; textSize = 15f; isAllCaps = false
        setOnClickListener { action() }
    }
    private fun rowParams() = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
    private fun addControl(parent: LinearLayout, key: String, caption: String, action: () -> Unit): Button {
        val b = PocketButton(this, controlIcon(key), prominent = key in setOf("install_update", "reboot_update", "video_yes", "smart_repair"),
            arrow = key.startsWith("home_") || key.startsWith("open_")).apply {
            id = View.generateViewId(); text = caption; tag = key
            setOnClickListener { action() }
        }
        controls[key] = b; parent.addView(b, rowParams()); return b
    }
    private fun controlIcon(key: String): PocketIcon = when (key) {
        "home_primary", "help_youtube", "tv_check" -> PocketIcon.YOUTUBE
        "home_smarttube", "help_smarttube" -> PocketIcon.SMARTTUBE
        "smart_repair", "home_help" -> PocketIcon.PULSE
        "repair_stop" -> PocketIcon.STOP
        "video_no" -> PocketIcon.HELP
        "tv_profile", "video_profile" -> PocketIcon.PROFILE
        "video_skip" -> PocketIcon.BACK
        "home_update", "open_updates", "install_update", "help_update" -> PocketIcon.DOWNLOAD
        "check_update", "refresh", "help_repair", "restart", "restart_youtube" -> PocketIcon.REFRESH
        "youtube_tcp" -> PocketIcon.GLOBE
        "start", "reboot_update" -> PocketIcon.POWER
        "stop" -> PocketIcon.STOP
        "video_yes" -> PocketIcon.CHECK
        "next_strategy", "tv_options" -> PocketIcon.CHEVRON
        "restore_strategy", "update_later" -> PocketIcon.BACK
        "help_home" -> PocketIcon.HOME
        "help_setup", "open_about" -> PocketIcon.INFO
        "open_log", "update_details", "tv_report" -> PocketIcon.LOG
        "open_strategies" -> PocketIcon.LIST
        "auto_update_check" -> PocketIcon.AUTO
        "open_advanced", "more_tools", "fast_start" -> PocketIcon.SETTINGS
        else -> PocketIcon.SEARCH
    }
    private fun hero(parent: LinearLayout, icon: PocketIcon? = null): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            val inset = if (icon == null) 18 else 12
            setPadding(dp(20), dp(inset), dp(18), dp(inset))
            background = PocketSurface(resources.displayMetrics.density, hero = true)
        }
        val text = vertical()
        row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        if (icon != null && resources.configuration.screenWidthDp >= 850) {
            heroEmblem = HeroEmblem(this, icon)
            row.addView(heroEmblem, LinearLayout.LayoutParams(dp(112), dp(96)).apply { marginStart = dp(12) })
        }
        parent.addView(row, rowParams().apply { bottomMargin = dp(12) })
        return text
    }
    private fun scrolling(parent: ViewGroup, inner: View): ScrollView = ScrollView(this).apply {
        // ScrollView clips its child to the child's own bounds. Keep the zoom gutter
        // inside that child so every side of the remote focus ring stays visible.
        val inset = dp((resources.configuration.screenWidthDp / 95).coerceIn(8, 24))
        isFillViewport = false
        clipToPadding = false
        inner.setPadding(inset, dp(3), inset, dp(4))
        defaultFocusHighlightEnabled = false
        addView(inner, FrameLayout.LayoutParams(-1, -2))
        parent.addView(this, FrameLayout.LayoutParams(-1, -1).apply {
            leftMargin = -inset
            rightMargin = -inset
        })
    }
    private fun showPage(index: Int, remember: Boolean = true) {
        if (remember && index != page) { rememberPosition(); backStack.add(page) }
        if (index != 5) { followRepair = false; followTv = false; followFeedback = false; moreTools = false }
        if (page == 5 && index != page && app.checkingRepair) app.cancelRepairCheck()
        page = index.coerceIn(0, 8)
        health = null
        controls.clear(); content.removeAllViews(); info = null; subtitle = null; heroEmblem = null
        progressTitle = null; progressCount = null; progress = null; list = null; adapter = null; journal = null
        title.text = pageNames[page]
        remoteHint.text = if (page == 1 || page == 2) "OK   Подробнее\n→    К началу списка\n←    Меню"
            else "OK   Выбрать\n←    Меню"
        nav.forEach { b ->
            val i = b.tag.toString().substringAfter('_').toInt()
            b.text = pageNames[i]; b.isSelected = b == navigationButton()
            b.nextFocusRightId = View.NO_ID
        }
        when (page) {
            0 -> buildHome()
            1 -> buildStrategies(false)
            2 -> buildStrategies(true)
            3 -> buildJournal()
            4 -> buildAbout()
            5 -> buildHelp()
            6 -> buildSettings()
            7 -> buildUpdates()
            else -> buildAdvanced()
        }
        render()
        val first = controls.values.firstOrNull { it.visibility == View.VISIBLE && it.isEnabled }
        navigationButton().nextFocusRightId = first?.id ?: list?.id ?: View.NO_ID
        list?.setSelection(selectionByPage[page] ?: 0)
        if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
            content.alpha = .55f
            content.translationX = dp(8).toFloat()
            content.animate().alpha(1f).translationX(0f).setDuration(175).start()
        }
    }

    private fun profileGuide() {
        if (!app.changesAllowed || !clientReady || app.pendingTv) return
        val ticket=app.feedbackTicket()
        if (ticket.network==0L) {
            Toast.makeText(this,"Для сравнения подключите приставку к интернету.",Toast.LENGTH_LONG).show()
            return
        }
        val known=app.profileHere
        val dialog=AlertDialog.Builder(this).setTitle(if (known) "Просмотр с аккаунтом" else "Видео не идёт без входа?")
            .setMessage(if (known)
                "Вы отметили, что с аккаунтом YouTube работает. Выберите свой профиль в YouTube. Для просмотра без входа можно попробовать SmartTube.\n\nЕсли ситуация изменилась, снимите отметку. Стратегия сохранится."
            else "Откройте в YouTube один и тот же обычный ролик дважды. Сначала как гость, затем со своим аккаунтом.\n\nЕсли видео идёт только после входа, отметьте это здесь. Стратегию и режим подключения менять не будем.")
            .setNegativeButton("Закрыть",null)
            .setNeutralButton("Открыть YouTube") { _,_ ->
                if (app.validFeedback(ticket)) openVideo(false,feedback=!known,tvOnly=true)
                else Toast.makeText(this,"Условия изменились. Откройте сравнение ещё раз.",Toast.LENGTH_LONG).show()
            }
        if (known) dialog.setPositiveButton("Снять отметку") { _,_ -> app.forgetProfile(ticket) }
        else dialog.setPositiveButton("С аккаунтом работает") { _,_ ->
            app.recordProfile(ticket)
            controls["help_youtube"]?.takeIf { it.isShown }?.requestFocus()
        }
        dialog.show()
    }

    private fun offerRepair() {
        if (page!=5) showPage(5)
        if (app.awaitingVideo || app.pendingTv || app.profileHere || app.tvFailedHere && app.tvAvailable) {
            val key = when {
                app.awaitingVideo -> "video_yes"
                app.profileHere -> "help_youtube"
                else -> "tv_profile"
            }
            if (controls[key]?.takeIf { it.isShown }?.requestFocus()!=true) focusContent()
            return
        }
        if (!app.connected) { app.diagnose(); focusContent(); return }
        val prior=app.module
        val dialog=AlertDialog.Builder(this).setTitle("Проверить сеть и видео?")
            .setMessage("Автопроверка запустит тестовый ролик. Если нужно, перезапустит обход и попробует сохранённые стратегии. Интернет может ненадолго прерваться." +
                if (prior.service=="running") "\n\nЕсли YouTube работает с аккаунтом, выберите «Сбой у гостя». Настройки останутся прежними."
                else "\n\nОбход сейчас выключен. Для проверки включим его.")
            .setPositiveButton("Начать проверку") { _,_ ->
                if (prior==app.module && app.changesAllowed) startRepair()
            }.setNegativeButton("Отмена",null)
        if (prior.service=="running") dialog.setNeutralButton("Сбой у гостя") { _,_ -> profileGuide() }
        focusContent()
        dialog.show()
    }

    private fun startRepair() {
        if (page != 5) showPage(5)
        if (!app.video.locksControls && !app.snapshot.active && !app.update.blocksChanges) app.repairYoutube()
        followRepair = app.checkingRepair || app.video.run?.repair == true
        focusContent()
    }
    private fun buildHome() {
        val body = vertical()
        val compact = resources.configuration.screenWidthDp < 850 || resources.configuration.screenHeightDp < 445
        val inset = dp(if (compact) 18 else 26)
        val cover = FrameLayout(this).apply {
            background = HomeCover(this@MainActivity)
            minimumHeight = dp((resources.configuration.screenHeightDp * .48f).toInt().coerceIn(190, 310))
            clipChildren = false
        }
        cover.addView(HeroGlow(this), FrameLayout.LayoutParams(-1,-1))
        val copy = vertical().apply {
            setPadding(inset,dp(if (compact) 14 else 22),dp(10),dp(if (compact) 14 else 22))
        }
        val heading = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        health = View(this)
        heading.addView(health,LinearLayout.LayoutParams(dp(14),dp(14)).apply { marginEnd = dp(11) })
        info = label("", if (compact) 23 else 31, ink, true).apply {
            letterSpacing = -.025f
            maxLines = 2
        }
        heading.addView(info,LinearLayout.LayoutParams(0,-2,1f))
        copy.addView(heading,rowParams().apply { bottomMargin = dp(12) })
        subtitle = label("", if (compact) 14 else 16, muted).apply {
            setLineSpacing(dp(6).toFloat(), 1f)
            ellipsize = TextUtils.TruncateAt.END
            maxLines = 3
        }
        copy.addView(subtitle, rowParams().apply { bottomMargin = dp(if (compact) 16 else 24) })
        val players = LinearLayout(this).apply { clipChildren=false; isBaselineAligned=false }
        fun player(key:String, caption:String, onPress:()->Unit) = PocketButton(this,controlIcon(key),prominent = key=="home_primary").apply {
            id = View.generateViewId()
            tag = key
            text = caption
            textSize = if (compact) 14f else 16f
            maxLines = 2
            setPadding(dp(44),dp(10),dp(9),dp(10))
            setOnClickListener { onPress() }
            controls[key]=this
            players.addView(this,LinearLayout.LayoutParams(0,-2,1f).apply {
                if (players.childCount > 0) marginStart = dp(10)
            })
        }
        val primary = player("home_primary","Открыть YouTube") {
            when {
                app.update.blocksChanges -> { showPage(7); focusContent() }
                app.video.run?.repair == true -> { showPage(5); focusContent() }
                app.snapshot.active || app.video.locksControls -> { showPage(2); focusContent() }
                !clientReady -> Unit
                !app.connected -> { showPage(5); focusContent(); app.diagnose() }
                app.module.service != "running" -> app.control("start")
                else -> openVideo(false, clientFeedback = app.offerYoutubeCheck)
            }
        }
        val smart = player("home_smarttube","SmartTube") { openVideo(true) }
        val width = resources.configuration.screenWidthDp
        val copyWidth = if (compact) (width-205).coerceIn(280,416) else (width*.46f).toInt().coerceIn(415,550)
        copy.addView(players,LinearLayout.LayoutParams(-1,-2))
        cover.addView(copy,FrameLayout.LayoutParams(dp(copyWidth),-2,Gravity.CENTER_VERTICAL or Gravity.START))
        body.addView(cover,rowParams().apply { bottomMargin=dp(if(compact) 12 else 18) })
        val shortcuts = LinearLayout(this).apply { clipChildren=false; isBaselineAligned=false }
        fun shortcut(key:String, caption:String, note:String, icon:PocketIcon, accent:Int, onPress:()->Unit) =
            ActionCard(this,icon,accent,large=true).apply {
                id=View.generateViewId(); tag=key; text=caption; detail=note
                setOnClickListener { onPress() }
                controls[key]=this
                shortcuts.addView(this,LinearLayout.LayoutParams(0,-2,1f).apply {
                    if (shortcuts.childCount>0) marginStart=dp(12)
                })
            }
        val recovery = shortcut("home_help","Исправить YouTube","Проверить сеть, обход и видео",PocketIcon.PULSE,mint) {
            if (app.profileHere && !app.awaitingVideo) profileGuide() else offerRepair()
        }
        val test = shortcut("home_test","Видеотест","Сравнить по видео и обложкам",PocketIcon.PLAY,PocketColors.blue) {
            showPage(2)
            val button = controls["video_only"]
            if (button != null && button.isEnabled && button.isShown) {
                button.requestFocus()
                confirmVideoOnly()
            } else focusContent()
        }
        body.addView(shortcuts,rowParams().apply { bottomMargin=dp(12) })
        val update = addControl(body,"home_update","Доступно обновление обхода") { showPage(7); focusContent() }
        val rows = listOf(listOf<Button>(primary,smart),listOf(recovery,test),listOf(update))
        var previousColumn=0
        rows.forEachIndexed { y, row -> row.forEachIndexed { x, b ->
            b.setOnKeyListener { _, key, event ->
                if (key !in listOf(KeyEvent.KEYCODE_DPAD_LEFT,KeyEvent.KEYCODE_DPAD_RIGHT,
                        KeyEvent.KEYCODE_DPAD_DOWN,KeyEvent.KEYCODE_DPAD_UP)) false
                else {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        if (row.size > 1) previousColumn = x
                        val target = when (key) {
                            KeyEvent.KEYCODE_DPAD_LEFT -> if (x==0) navigationButton() else row[x-1]
                            KeyEvent.KEYCODE_DPAD_RIGHT -> row.getOrNull(x+1)
                            KeyEvent.KEYCODE_DPAD_DOWN -> rows.getOrNull(y+1)?.let { it.getOrNull(x) ?: it.first() }
                            else -> rows.getOrNull(y-1)?.getOrNull(previousColumn) ?: status.takeIf { it.isFocusable }
                        }
                        if (target?.isShown == true && target.isEnabled) target.requestFocus()
                        else if (key==KeyEvent.KEYCODE_DPAD_DOWN || key==KeyEvent.KEYCODE_DPAD_UP) {
                            val step = if (key==KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1
                            var index = y+step
                            while (index in rows.indices) {
                                val fallback = rows[index].firstOrNull { it.isShown && it.isEnabled }
                                if (fallback?.requestFocus()==true) break
                                index+=step
                            }
                        }
                    }
                    true
                }
            }
        } }
        scrolling(content,body)
    }
    private fun buildHelp() {
        val body = vertical()
        val hero = hero(body, PocketIcon.PULSE)
        info = label("", 23, ink, true); hero.addView(info, rowParams())
        subtitle = label("", 15, muted); hero.addView(subtitle)
        addControl(body, "repair_stop", "Остановить восстановление") {
            when {
                app.checkingRepair -> app.cancelRepairCheck()
                app.video.run?.phase == "recover" -> { app.video.retryRestore(); if (!app.connected) app.refresh(); requestVideoTick() }
                app.video.run?.repair == true -> app.video.stop("Восстановление остановлено.", false)
            }
        }
        addControl(body, "help_youtube", "Открыть YouTube и проверить видео") { openVideo(false, feedback = !app.profileHere) }
        addControl(body, "help_smarttube", "Проверить в SmartTube") { openVideo(true, feedback = !app.profileHere) }
        addControl(body, "tv_profile", "Без входа видео не идёт") { profileGuide() }
        addControl(body, "tv_check", "Проверить YouTube TV") { confirmTvCheck(app.module.selected) }
        addControl(body, "tv_options", "Другие варианты для YouTube TV") { otherTvOptions() }
        addControl(body, "tv_report", "Отчёт YouTube TV") {
            val text=app.tvReport
            if (text.isNotBlank()) AlertDialog.Builder(this).setTitle("Последняя проверка YouTube TV").setMessage(text)
                .setPositiveButton("Поделиться") { _,_ -> shareLog(text) }
                .setNegativeButton("Закрыть",null).show()
        }
        addControl(body, "smart_repair", "Исправить YouTube") {
            if (app.tvAvailable && app.tvFailedHere) {
                val prior=app.module
                AlertDialog.Builder(this).setTitle("Проверить во встроенном плеере?")
                    .setMessage("Этот тест не проверяет вход в YouTube. Если видео не пойдёт, SV Pocket может перезапустить обход и включить запасную стратегию.")
                    .setNegativeButton("Отмена",null)
                    .setPositiveButton("Проверить") { _,_ -> if (prior==app.module && app.changesAllowed) startRepair() }.show()
            } else offerRepair()
        }
        addControl(body, "diagnose", "Проверить подключение и обход") { app.diagnose() }
        addControl(body, "help_home", "Готово — на главную") { backStack.clear(); showPage(0, remember = false); focusContent() }
        addControl(body, "help_repair", "Перезапустить обход") { app.control(if (app.module.service == "running") "restart" else "start", helpAfter = true) }
        addControl(body, "more_tools", "Другие действия") {
            moreTools=!moreTools
            render()
        }
        addControl(body, "restart_youtube", "Перезапустить текущую стратегию и YouTube") { confirmRestartYoutube() }
        addControl(body, "youtube_tcp", "YouTube через TCP") { confirmTvTcp(enable = app.tvTcp == "off") }
        addControl(body, "video_yes", "Видео работает — сохранить стратегию") {
            if (app.awaitingVideo) app.videoWorks()
            controls["help_home"]?.requestFocus()
        }
        addControl(body, "video_profile", TvOutcome.PROFILE.label) {
            if (app.awaitingVideo && !app.checkingSmart) {
                app.recordPlayerComparison()
                controls["help_youtube"]?.takeIf { it.isShown }?.requestFocus()
            }
        }
        addControl(body, "video_no", "Проблема осталась") {
            if (!app.awaitingVideo) return@addControl
            app.videoFailed()
            val next = controls["next_strategy"]?.takeIf { it.isEnabled && it.visibility == View.VISIBLE }
            (controls["tv_check"]?.takeIf { it.isShown } ?: next ?: controls["help_tests"])?.requestFocus()
        }
        addControl(body, "video_skip", "Не проверял") { app.skipFeedback(); focusContent() }
        addControl(body, "next_strategy", "Попробовать следующую стратегию") {
            app.nextStrategy?.let { confirmApply(it) }
        }
        addControl(body, "before_switch", "Вернуть прежнюю стратегию") {
            app.previousStrategy?.let { confirmApply(it) }
        }
        addControl(body, "restore_strategy", "Вернуть последнюю рабочую стратегию") { confirmApply(app.confirmedName) }
        addControl(body, "help_tests", "Открыть полный подбор стратегий") { showPage(2); focusContent() }
        addControl(body, "help_update", "Завершить обновление") { showPage(7); focusContent() }
        addControl(body, "help_setup", "Как настроить первый запуск") { showPage(4); focusContent() }
        wireVerticalButtons(body); scrolling(content, body)
    }
    private fun buildSettings() {
        val body = vertical()
        body.addView(label("Обновления", 15, mint, true), rowParams())
        addControl(body, "open_updates", "Обновление обхода YouTube") { showPage(7); focusContent() }
        addControl(body, "auto_update_check", "") { app.automaticUpdateCheck = !app.automaticUpdateCheck }
        body.addView(label("Система", 15, mint, true).apply { setPadding(0, dp(10), 0, 0) }, rowParams())
        addControl(body, "open_advanced", "Расширенные настройки") { showPage(8); focusContent() }
        addControl(body, "open_about", "О приложении и первый запуск") { showPage(4); focusContent() }
        wireVerticalButtons(body); scrolling(content, body)
    }
    private fun buildAdvanced() {
        val body = vertical()
        body.addView(label("Стратегии и диагностика", 15, mint, true), rowParams())
        addControl(body, "open_strategies", "Стратегии") { showPage(1); focusContent() }
        addControl(body, "open_tests", "Подбор стратегий") { showPage(2); focusContent() }
        addControl(body, "open_log", "Журнал и диагностика") { showPage(3); focusContent(); app.readLog() }
        body.addView(label("Управление обходом", 15, mint, true).apply { setPadding(0, dp(10), 0, 0) }, rowParams())
        addControl(body, "start", "Включить обход") { app.control("start") }
        addControl(body, "stop", "Выключить обход") { app.control("stop") }
        addControl(body, "restart", "Перезапустить обход") { app.control("restart") }
        addControl(body, "refresh", "Проверить состояние / запросить доступ") { app.refresh() }
        addControl(body, "fast_start", "") {
            val enable = !app.automaticFastStart && app.module.fastStart == "off"
            AlertDialog.Builder(this)
                .setTitle(if (enable) "Включить быстрый запуск автоматически?" else "Вернуть обычный запуск?")
                .setMessage(if (enable) "Когда сеть готова, обход начнёт запуск быстрее. Это действует и после перезагрузки приставки."
                    else "Модуль вернётся к обычному ожиданию сети. SV Pocket запомнит ваш выбор и после обновлений.")
                .setNegativeButton("Отмена", null)
                .setPositiveButton(if (enable) "Включить" else "Вернуть") { _, _ -> app.setFastStart(enable) }.show()
        }
        wireVerticalButtons(body); scrolling(content, body)
    }
    private fun buildUpdates() {
        val body = vertical()
        val hero = hero(body, PocketIcon.DOWNLOAD)
        info = label("", 23, ink, true); hero.addView(info, rowParams())
        subtitle = label("", 14, muted); hero.addView(subtitle)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            progressTintList = ColorStateList.valueOf(mint); indeterminateTintList = ColorStateList.valueOf(mint)
        }
        body.addView(progress, LinearLayout.LayoutParams(-1, dp(8)).apply { bottomMargin = dp(10) })
        progressCount = label("", 14, muted); body.addView(progressCount, rowParams())
        addControl(body, "check_update", "Проверить обновления") { app.checkUpdates() }
        addControl(body, "install_update", "Обновить обход") { confirmUpdate() }
        addControl(body, "reboot_update", "Перезагрузить сейчас") {
            AlertDialog.Builder(this).setTitle("Перезагрузить приставку?").setMessage("Просмотр видео и другие приложения закроются. Обновление завершится после запуска приставки.")
                .setNegativeButton("Позже", null).setPositiveButton("Перезагрузить") { _, _ -> app.rebootAfterUpdate() }.show()
        }
        addControl(body, "update_later", "Позже — вернуться на главную") { backStack.clear(); showPage(0, remember = false); focusContent() }
        addControl(body, "update_details", "Подробности установки") { showPage(3); focusContent(); app.readLog() }
        body.addView(label("SV Pocket проверяет каталог при открытии, не чаще раза в сутки. Установка начинается после вашего подтверждения. После обновления проверьте видео; при необходимости повторите подбор.", 13, muted).apply { setPadding(0, dp(12), 0, 0) })
        wireVerticalButtons(body); scrolling(content, body)
    }
    private fun confirmUpdate() {
        val r = app.release ?: return
        AlertDialog.Builder(this).setTitle("Обновить обход до ${r.version}?")
            .setMessage("Текущая версия: ${app.module.version}.\n\nПриложение скачает модуль, сохранит резервную копию и установит обновление. Не отключайте питание во время установки. Затем потребуется перезагрузка.")
            .setNegativeButton("Отмена", null).setPositiveButton("Обновить") { _, _ ->
                pendingUpdateVersion = r.versionCode
                if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 72)
                else app.startModuleUpdate(r.versionCode)
            }.show()
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 72 && pendingUpdateVersion > 0) app.startModuleUpdate(pendingUpdateVersion)
    }
    private fun confirmApply(name: String) {
        AlertDialog.Builder(this).setTitle(name).setMessage("Применить эту стратегию и включить обход? Если обход уже работает, он перезапустится. Затем проверьте видео.")
            .setNegativeButton("Отмена", null).setPositiveButton("Попробовать") { _, _ -> app.control("apply", name, helpAfter = true) }.show()
    }
    private fun wireVerticalButtons(parent: LinearLayout) {
        val buttons = (0 until parent.childCount).mapNotNull { parent.getChildAt(it) as? Button }
        buttons.forEachIndexed { index, button ->
            button.nextFocusLeftId = navigationButton().id
            button.setOnKeyListener { _, key, event ->
                if (key != KeyEvent.KEYCODE_DPAD_DOWN && key != KeyEvent.KEYCODE_DPAD_UP) false
                else {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val step = if (key == KeyEvent.KEYCODE_DPAD_DOWN) 1 else -1
                        var target = index + step
                        while (target in buttons.indices && (!buttons[target].isEnabled || buttons[target].visibility != View.VISIBLE)) target += step
                        if (target in buttons.indices) buttons[target].requestFocus()
                        else if (target < 0 && status.isFocusable && status.visibility == View.VISIBLE) status.requestFocus()
                    }
                    true
                }
            }
        }
    }
    private fun buildStrategies(testPage: Boolean) {
        val body = vertical()
        val actionButtons = mutableListOf<Button>()
        var lastAction: Button? = null
        if (testPage) {
            progressTitle = label("", 18, ink, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
            body.addView(progressTitle, rowParams())
            progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                progressTintList = ColorStateList.valueOf(mint); indeterminateTintList = ColorStateList.valueOf(mint)
            }
            body.addView(progress, LinearLayout.LayoutParams(-1, dp(7)).apply { bottomMargin = dp(8) })
            progressCount = label("", 14, muted).apply { maxLines = 2 }
            body.addView(progressCount, rowParams().apply { bottomMargin = dp(12) })
        }
        run {
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; isBaselineAligned = false }
            val actionsByKey = if (testPage) listOf("test_youtube" to "Подбор: YouTube", "test_all" to "Все сервисы",
                "video_only" to "Только видеотест", "cancel" to "Остановить")
            else listOf("open_tests" to "Подбор стратегий", "video_only" to "Только видеотест", "cancel" to "Остановить")
            actionsByKey.forEach { (key, caption) ->
                val (symbol, tint, note) = when (key) {
                    "test_all" -> Triple(PocketIcon.GLOBE,PocketColors.violet,"Проверка сети")
                    "video_only" -> Triple(PocketIcon.PLAY,PocketColors.blue,"Без проверки сети")
                    "cancel" -> Triple(PocketIcon.STOP,PocketColors.warning,"Вернуть настройки")
                    else -> Triple(PocketIcon.SEARCH,mint,"Сеть и видео")
                }
                val b = ActionCard(this,symbol,tint).apply {
                    id = View.generateViewId()
                    tag = key
                    text = caption
                    detail = note
                    setOnClickListener {
                        when (key) {
                            "cancel" -> confirmStop()
                            "open_tests" -> { showPage(2); controls["test_youtube"]?.requestFocus() }
                            "video_only" -> confirmVideoOnly()
                            "test_all" -> confirmTest("all")
                            else -> confirmTest("youtube")
                        }
                    }
                }
                controls[key] = b
                actionButtons.add(b)
                actions.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (actions.childCount > 0) marginStart = dp(6)
                })
            }
            body.addView(actions, rowParams())
        }
        subtitle = label("", 13, muted).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }
        body.addView(subtitle, rowParams())
        val lv = ListView(this).apply {
            id = View.generateViewId(); tag = "strategy_list"
            divider = null; dividerHeight = dp(5); isFocusable = true
            defaultFocusHighlightEnabled = false
            setPadding(dp(3), dp(3), dp(3), dp(3)); clipToPadding = false
            selector = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), shape(Color.argb(12, 125, 216, 255), ink))
                addState(intArrayOf(android.R.attr.state_pressed), shape(Color.argb(12, 125, 216, 255), ink))
                addState(intArrayOf(), shape(Color.TRANSPARENT))
            }
            setDrawSelectorOnTop(true)
            nextFocusLeftId = navigationButton().id
        }
        adapter = StrategyAdapter()
        lv.adapter = adapter
        lv.setOnItemClickListener { _, _, position, _ -> adapter?.rows?.getOrNull(position)?.let { showStrategy(it) } }
        // Do not leave horizontal actions to geometric focus search: Activity's
        // left-arrow fallback returns to the rail before Android searches siblings.
        actionButtons.forEachIndexed { index, b ->
            b.setOnFocusChangeListener { _, focused -> if (focused) lastAction = b }
            b.setOnKeyListener { _, key, event ->
                if (key !in listOf(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN)) false
                else {
                    if (event.action == KeyEvent.ACTION_DOWN) when (key) {
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                            val step = if (key == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1
                            var target = index + step
                            while (target in actionButtons.indices && (!actionButtons[target].isEnabled || !actionButtons[target].isShown)) target += step
                            if (target in actionButtons.indices) actionButtons[target].requestFocus()
                            else if (step < 0) focusNavigation()
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> if (lv.count > 0) {
                            val position = lv.selectedItemPosition.coerceAtLeast(0)
                            lv.requestFocus(); lv.setSelection(position)
                        }
                        KeyEvent.KEYCODE_DPAD_UP -> if (status.isFocusable && status.isShown) status.requestFocus()
                    }
                    true
                }
            }
        }
        // Within the list, Android still handles selection and autoscroll. At the
        // first row, Up returns to the last enabled action above the results.
        lv.setOnKeyListener { _, key, event ->
            when {
                key == KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (event.action == KeyEvent.ACTION_DOWN) focusNavigation()
                    true
                }
                key == KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN && lv.count > 0) {
                        lv.setSelectionFromTop(0, 0)
                    }
                    true
                }
                key == KeyEvent.KEYCODE_DPAD_UP && lv.selectedItemPosition <= 0 -> {
                    if (event.action == KeyEvent.ACTION_DOWN) {
                        val target = lastAction?.takeIf { it.isEnabled && it.isShown }
                            ?: actionButtons.firstOrNull { it.isEnabled && it.isShown }
                        target?.requestFocus()
                    }
                    true
                }
                else -> false
            }
        }
        list = lv
        body.addView(lv, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(body, FrameLayout.LayoutParams(-1, -1))
    }
    private fun buildJournal() {
        val body = vertical()
        val buttons = LinearLayout(this)
        listOf("read_log" to "Обновить", "copy_log" to "Скопировать", "share_log" to "Поделиться").forEach { (key, caption) ->
            val b = button(caption) { when (key) { "read_log" -> app.readLog(); "copy_log" -> copyLog(); else -> shareLog() } }
            b.tag = key
            controls[key] = b
            buttons.addView(b, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        }
        body.addView(buttons, rowParams())
        body.addView(label("Стрелки ↑ ↓ прокручивают журнал. «Поделиться» отправляет полный журнал файлом .txt.", 13, muted), rowParams())
        journal = label("", 13, muted).apply { typeface = Typeface.MONOSPACE; setPadding(dp(10), dp(10), dp(10), dp(10)); background = shape(card) }
        val scroll = ScrollView(this).apply {
            tag = "log_scroll"; isFocusable = true; isFocusableInTouchMode = true; background = focusBackground()
            defaultFocusHighlightEnabled = false
            addView(journal, FrameLayout.LayoutParams(-1, -2)); nextFocusLeftId = navigationButton().id
        }
        body.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        content.addView(body, FrameLayout.LayoutParams(-1, -1))
    }
    private fun buildAbout() {
        val body = vertical()
        body.addView(brandLogo(), LinearLayout.LayoutParams(dp(210), dp(38)).apply { bottomMargin = dp(8) })
        body.addView(label("Android TV   ·   ${getString(R.string.app_tagline)}", 15, muted), rowParams())
        fun section(name: String, description: String) {
            val block = vertical().apply {
                background = PocketSurface(resources.displayMetrics.density)
                setPadding(dp(18), dp(14), dp(18), dp(14))
            }
            block.addView(label(name, 17, mint, true), rowParams())
            block.addView(label(description, 15, ink))
            body.addView(block, rowParams())
        }
        section("Первый запуск", "1. Установите Zapret Pocket в Magisk и перезагрузите приставку.\n2. Разрешите SV Pocket доступ суперпользователя.\n3. Нажмите «Открыть YouTube» и включите обычный ролик.\n4. Если видео не идёт, откройте «Диагностика».")
        section("Ролик идёт только с аккаунтом", "Откройте «Диагностика» → «Без входа видео не идёт». Сравните один обычный ролик в двух профилях. Если с аккаунтом всё работает, сохраните отметку. Можно смотреть со своим профилем или попробовать SmartTube без смены стратегии. SV Pocket не читает данные аккаунта.")
        section("Если YouTube не работает", "Если встроенный тест пройден, а видео не работает, откройте «Диагностика» → «Проверить YouTube TV». Включите обычный ролик и вернитесь с результатом. Дополнительные настройки подключения находятся в пункте «Другие действия».\n\nДля автоматической проверки на главной нажмите «Исправить YouTube». Оставьте приложение открытым. Проверим интернет, модуль и воспроизведение. Если понадобится, перезапустим обход и попробуем сохранённые стратегии. Остановимся, когда видео пройдёт 20 секунд без пауз.\n\nЕсли проверочный ролик недоступен, откройте YouTube или SmartTube и проверьте видео вручную. Полный подбор запускается отдельно.")
        section("Как проходит подбор", "Проверка сети может занять несколько часов. Её можно свернуть. Перезагрузка прервёт подбор, а готовые результаты сохранятся. Не запускайте одновременно другой модуль обхода или тестер Pocket.\n\nДля видеотеста оставьте приложение открытым. Для зачёта нужны две обложки и 20 секунд видео подряд на ${VideoRank.MIN_PASSES} разных стратегиях. Предпочтение получают варианты без подгрузок, затем учитывается время до устойчивого старта. После включения повторим проверку. Если успешных проверок меньше, сохранится прежний выбор.")
        section("Как читать результаты", "Оценка сети показывает успешные проверки HTTP и TLS. Это отдельный результат от воспроизведения видео. Кнопка OK открывает подробности стратегии, а стрелка вправо возвращает к началу списка. Если сменился провайдер, повторите подбор.")
        section("Модуль и обновления", "Приложение читает каталог установленного модуля Pocket. Команды проверены с версиями 71–74. Обновление доступно в настройках и устанавливается после подтверждения. Для завершения перезагрузите приставку. Автозапуском управляет Magisk.\n\nSV Pocket — независимое приложение для Android TV.")
        scrolling(content, body).apply {
            tag = "about_scroll"; isFocusable = true; isFocusableInTouchMode = true
            nextFocusLeftId = navigationButton().id
        }
    }
    private fun render() {
        if (!::content.isInitialized) return
        // Android may immediately refocus the first menu item when we disable
        // the current control. Keep the remote in the section the user opened.
        val previousFocus = currentFocus
        requestVideoTick()
        val m = app.module; val s = app.snapshot; val u = app.update; val r = app.release
        val idle = app.busy.isEmpty() && !app.updateRequested
        val canControl = app.changesAllowed && m.error.isEmpty()
        val clientReadyNow = clientReady
        moduleVersion.text = if (app.connected && m.version.isNotBlank()) "Модуль ${m.version}" else ""
        val awaiting = app.awaitingVideo
        val profile = (page==0 || page==5) && app.profileHere
        val nextChoice = if (page == 5 && app.helpAlternatives) app.nextStrategy else null
        val vr = app.video.run
        status.text = when {
            page == 5 && (app.checkingRepair || vr?.repair == true) -> ""
            vr?.phase == "recover" -> vr.message
            vr?.phase == "restore" -> "Возвращаем прежнюю настройку обхода…"
            vr?.phase == "switch" && vr.clip == 1 && vr.rows.isEmpty() && vr.firstClipError.isEmpty() -> "Проверим первую группу на резервном ролике. Включаем ${vr.owned}…"
            vr?.phase == "switch" -> "Включаем ${vr.owned}. Затем откроется видеоплеер…"
            vr?.phase == "recheck" || vr?.confirming == true -> "Проверка после включения ${vr?.owned}…"
            vr?.phase == "commit" -> if (vr.repair) "Подтверждаем состояние обхода…" else "Включаем победителя: ${vr.owned}…"
            app.cancelInFlight -> "Отправляем команду остановки…"
            s.active && s.cancelRequested -> s.headline()
            page == 0 && app.busy == "Проверяем состояние обхода…" -> ""
            app.busy.isNotEmpty() -> app.busy
            app.error.isNotEmpty() -> "Не удалось выполнить действие. OK — подробности"
            u.installing -> "Обновление устанавливается. Не отключайте питание приставки."
            u.pending && page != 7 -> "Обновление готово. Завершите его в разделе «Обновление обхода»."
            s.restore == "failed" && m.service != "running" -> "Обход не восстановился после подбора. Откройте диагностику."
            page == 5 && (awaiting || profile || app.notice.startsWith("Проверено в YouTube TV")) -> ""
            (page == 1 || page == 2) && app.notice == s.headline() -> ""
            else -> app.notice
        }
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        status.setTextColor(if (app.error.isNotEmpty()) PocketColors.warning else muted)
        status.isFocusable = app.error.isNotEmpty(); status.isClickable = app.error.isNotEmpty()
        fun visible(key: String, value: Boolean) { controls[key]?.visibility = if (value) View.VISIBLE else View.GONE }
        controls.forEach { (key, b) ->
            b.isEnabled = when (key) {
                "start", "stop", "restart", "help_repair" -> canControl
                "fast_start" -> canControl && m.fastStart in setOf("on", "off")
                "test_youtube", "test_all", "video_only" -> canControl && m.compatible && m.strategies.isNotEmpty()
                "cancel" -> app.canCancel || app.video.locksControls && vr?.phase !in setOf("restore","commit")
                "refresh", "read_log", "diagnose" -> idle && !u.installing
                "video_yes" -> canControl && m.service == "running" && m.selected.isNotEmpty()
                "video_no", "video_profile" -> canControl
                "next_strategy" -> canControl && nextChoice != null
                "restore_strategy" -> canControl && app.canRestore
                "check_update" -> !app.checkingUpdates && !app.updateRequested && !u.installing
                "install_update" -> canControl && r != null && r.versionCode > m.versionCode && r.minAppVersion <= BuildConfig.VERSION_CODE
                "reboot_update" -> idle && u.pending && !s.active
                "home_help", "smart_repair" -> idle && !s.active && !app.video.locksControls && !u.blocksChanges && !app.cancelInFlight
                "repair_stop" -> app.checkingRepair || vr?.phase !in setOf("restore","commit")
                "home_smarttube", "help_smarttube", "help_youtube" -> !app.video.locksControls
                "home_test" -> !app.video.locksControls || vr?.repair != true
                else -> true
            }
            // Temporarily block activation without moving D-pad focus. Home
            // still routes to a running test, recovery or update while busy.
            val clickable = when (key) {
                "home_primary" -> clientReadyNow || u.blocksChanges || s.active || app.video.locksControls
                "home_smarttube", "help_smarttube", "help_youtube" -> clientReadyNow
                "restart_youtube", "youtube_tcp", "tv_check", "tv_options", "tv_profile" -> clientReadyNow && canControl
                else -> return@forEach
            }
            b.isClickable = clickable
            b.alpha = if (clickable) 1f else .65f
        }
        controls["cancel"]?.text = if(vr?.phase=="recover") "Восстановить" else "Остановить"
        (controls["auto_update_check"] as? PocketButton)?.apply {
            text = "Проверять обновления при запуске"
            toggle = app.automaticUpdateCheck
            contentDescription = "$text · " + if (app.automaticUpdateCheck) "включено" else "выключено"
        }
        controls["fast_start"]?.text = when {
            !app.connected -> "Режим запуска: ожидаем данные модуля"
            m.fastStart !in setOf("on", "off") -> "Быстрый запуск: нужен совместимый Pocket 71–74"
            app.automaticFastStart && m.fastStart == "on" -> "Быстрый запуск включён · Вернуть обычный"
            app.automaticFastStart -> "Автоматический быстрый запуск · Выбрать обычный"
            m.fastStart == "on" -> "Завершить возврат к обычному запуску"
            else -> "Обычный запуск · Включить автоматический быстрый запуск"
        }
        if (page == 0) {
            val picking = s.active || app.video.locksControls
            val run = vr?.takeIf { app.video.matches(s, m) }
            val repair = app.video.lastEvent?.takeIf { it.repair && it.catalog == m.catalogId &&
                !it.needsFreshVideo && it.phase == "done" && it.winner == m.selected && it.currentFor(app.video.bootStamp,videoNetwork()) }
            val passed = (repair ?: run)?.rows?.firstOrNull { it.name == m.selected && it.passed }
            health?.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                val color = when {
                    !clientReadyNow -> PocketColors.blue
                    !app.connected || m.service != "running" -> PocketColors.warning
                    else -> mint
                }
                setColor(color)
                setStroke(dp(3),Color.argb(95,Color.red(color),Color.green(color),Color.blue(color)))
            }
            info?.text = when {
                u.pending -> "Обновление готово"
                u.installing || app.updateRequested -> "Обновляем обход"
                vr?.repair == true -> "Восстанавливаем YouTube"
                picking -> "Идёт подбор"
                !clientReadyNow -> "Проверяем обход…"
                !app.connected -> "Настройка обхода"
                m.service == "running" -> "Обход включён"
                m.service == "stopped" -> "Обход выключен"
                else -> "Нужна проверка"
            }
            subtitle?.text = when {
                u.pending -> "Перезагрузите приставку, чтобы завершить установку."
                u.installing || app.updateRequested -> "Дождитесь окончания установки."
                s.active -> "Проверено стратегий  ${s.completed} из ${s.total}"
                vr?.repair == true -> "Проверка стратегии  ${vr.queue.getOrNull(vr.rows.size) ?: m.selected}"
                app.video.locksControls -> "Видеотест  ·  Прошли проверку  ${run?.passCount ?: 0}"
                !clientReadyNow -> "Дождитесь проверки состояния модуля Pocket"
                !app.connected -> "Проверьте модуль и разрешение Magisk."
                else -> {
                    val detail = when {
                        m.service == "stopped" -> "Включите обход для просмотра видео"
                        profile -> "По вашему ответу YouTube работает с аккаунтом"
                        app.tvFailedHere -> if (app.smartConfirmed) "YouTube · сбой    SmartTube · работает" else "YouTube · вы отметили сбой"
                        app.selectedConfirmed -> "YouTube работал  ·  ${formatTime(app.confirmedAt / 1000)}"
                        app.smartConfirmed -> "Вы подтвердили просмотр в SmartTube"
                        repair != null && passed != null -> "Видео проверено во встроенном плеере"
                        passed != null && run?.currentFor(app.video.bootStamp,videoNetwork()) != true -> "Видео и обложки · прошлый тест"
                        passed != null -> "Видеотест 20 с  ·  Обложки 2/2"
                        vr?.needsFreshVideo == true -> "Для проверки обложек запустите видеотест"
                        run?.rows?.any { it.name == m.selected } == true -> "Видео не прошло последнюю проверку"
                        else -> "Выберите приложение для просмотра"
                    }
                    val name = m.selected.ifEmpty { "не выбрана" }
                    SpannableStringBuilder("Стратегия   ").apply {
                        val start = length
                        append(name)
                        setSpan(ForegroundColorSpan(mint), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        append("\n").append(detail)
                    }
                }
            }
            controls["home_primary"]?.text = when {
                u.blocksChanges -> "К обновлению"
                vr?.repair == true -> "Восстановление"
                picking -> "Открыть подбор"
                !clientReadyNow -> "Подождите…"
                !app.connected -> "Настроить обход"
                m.service != "running" -> "Включить обход"
                else -> "Открыть YouTube"
            }
            (controls["home_primary"] as? PocketButton)?.iconKind = when {
                u.blocksChanges -> PocketIcon.DOWNLOAD
                picking -> PocketIcon.SEARCH
                !clientReadyNow -> PocketIcon.REFRESH
                !app.connected -> PocketIcon.SETTINGS
                m.service != "running" -> PocketIcon.POWER
                else -> PocketIcon.YOUTUBE
            }
            (controls["home_help"] as? ActionCard)?.apply {
                text = if (profile) "Просмотр без входа" else "Исправить YouTube"
                detail = when {
                    profile -> "Рекомендации и ваш ответ"
                    app.tvAvailable && app.tvFailedHere -> "Проверить профиль и плеер"
                    else -> "Проверить подключение и видео"
                }
            }
            (controls["home_test"] as? ActionCard)?.apply {
                val resume = run?.phase == "paused" && app.video.canResume(s, m, videoNetwork())
                text = when { picking && vr?.repair != true -> "Ход подбора"; resume -> "Продолжить"; else -> "Видеотест" }
                detail = when { picking && vr?.repair != true -> "Посмотреть результаты"; resume -> "Вернуться к видеотесту"; else -> "Сравнить по видео и обложкам" }
            }
            visible("home_update", !u.blocksChanges && r != null && r.versionCode > m.versionCode && app.connected)
        }
        if (page == 5) {
            val repair = vr?.takeIf { it.repair && it.inProgress }
            val working = app.checkingRepair || repair != null
            val completed = app.help.phase == "restored"
            val exhausted = app.help.phase == "exhausted"
            val interrupted = app.help.phase == "inconclusive"
            val current = repair?.queue?.getOrNull(repair.rows.size) ?: m.selected
            val showProfile = profile && !awaiting && !working && !app.video.locksControls && !s.active && !u.blocksChanges &&
                app.help.phase!="tv-short" && !app.help.offline
            val ready = !working && (app.help.ready || awaiting || showProfile) && app.connected && !s.active && !u.blocksChanges
            heroEmblem?.apply {
                kind = when {
                    working -> PocketIcon.PULSE
                    showProfile || completed || app.help.phase == "done" -> PocketIcon.CHECK
                    exhausted || interrupted || app.help.offline || app.help.phase=="tv-failed" -> PocketIcon.INFO
                    else -> PocketIcon.PULSE
                }
                accent = if (working) PocketColors.blue else if (exhausted || interrupted || app.help.offline || app.help.phase=="tv-failed") PocketColors.gold else mint
            }
            info?.text = when {
                repair?.phase == "recover" -> "Проверьте доступ Magisk"
                repair?.phase == "restore" -> "Возвращаем настройки"
                repair?.confirming == true -> "Повторная проверка"
                repair?.phase == "commit" -> "Подтверждаем результат"
                repair?.observeOnly == true -> "Проверяем текущую стратегию"
                repair != null -> if (repair.original == current && repair.wasOn) "Перезапускаем обход" else "Проверяем стратегию"
                awaiting -> if (app.checkingSmart) "Видео работает в SmartTube?" else "Видео работает в YouTube?"
                showProfile -> "С аккаунтом видео работает"
                else -> app.help.title
            }
            subtitle?.text = when {
                repair?.phase == "recover" -> repair.message
                repair != null -> "Стратегия $current  ·  ${minOf(repair.rows.size+1,repair.queue.size)} из ${repair.queue.size}\nОставьте SV Pocket открытым до завершения проверки."
                awaiting -> if (app.checkingSmart) "Ответ относится только к SmartTube." else "Оцените обычный ролик. Для гостевого режима есть отдельный ответ."
                showProfile -> "По вашему ответу в гостевом режиме ролик не идёт. Выберите свой профиль в YouTube или откройте SmartTube. Стратегия ${m.selected} сохранена."
                else -> app.help.detail + if (!working && !completed && app.connected && m.selected.isNotEmpty())
                    "\nСтратегия  ${m.selected}" else ""
            }
            controls["repair_stop"]?.text = when {
                repair?.phase == "recover" -> "Повторить возврат настроек"
                app.checkingRepair -> "Отменить проверку"
                else -> "Остановить восстановление"
            }
            controls["smart_repair"]?.text = when {
                app.tvAvailable && app.tvFailedHere -> "Автопроверка во встроенном плеере"
                app.help.offline || interrupted -> "Повторить восстановление"
                else -> "Исправить YouTube"
            }
            controls["diagnose"]?.text = "Проверить сеть без смены настроек"
            controls["help_repair"]?.text = if (m.service == "running") "Перезапустить обход" else "Включить обход"
            val trialReady=app.tvAvailable && !working && !app.pendingTv && !awaiting
            visible("tv_profile",!working && !app.pendingTv && !awaiting && app.connected && !s.active && !u.blocksChanges &&
                !app.video.locksControls && m.service=="running" && m.selected in m.strategyNames)
            controls["tv_profile"]?.text = if (profile) "Просмотр без входа · Изменить ответ" else "Без входа видео не идёт"
            visible("tv_check",trialReady)
            visible("tv_options",trialReady && app.tvChoices.isNotEmpty() && app.tvChoiceValid() && app.tvFailedHere)
            visible("tv_report",!working && !app.pendingTv && !awaiting && app.tvReport.isNotBlank() && (!showProfile || moreTools))
            visible("repair_stop",working)
            visible("smart_repair", !working && !app.video.locksControls && !s.active && !u.blocksChanges &&
                !awaiting && !profile && !exhausted && !completed && app.help.phase != "done")
            visible("diagnose", !working && !ready && !s.active && !u.blocksChanges && !app.video.locksControls)
            visible("help_home", !working && (app.help.phase == "done" || completed) && !awaiting)
            visible("help_repair", ready && !awaiting && app.help.phase == "repair")
            val showClients = ready && !awaiting && (showProfile || !exhausted &&
                app.help.phase !in listOf("tv-failed","tv-short","done"))
            visible("help_youtube", showClients)
            controls["help_youtube"]?.text = if (showProfile) "Открыть YouTube" else "Открыть YouTube и проверить видео"
            val canRestartTv = !working && app.connected && !s.active && !u.blocksChanges &&
                !app.video.locksControls && m.service != "stopped" && m.selected in m.strategyNames
            val tools = !working && !awaiting && !app.pendingTv && (canRestartTv ||
                !s.active && !u.blocksChanges && !app.video.locksControls && tvTcpAvailable)
            visible("more_tools",tools)
            controls["more_tools"]?.text = when {
                moreTools -> "Скрыть дополнительные действия"
                canRestartTv && tvTcpAvailable -> "Другие действия · Перезапуск и TCP"
                tvTcpAvailable -> "Другие действия · Режим TCP"
                else -> "Другие действия · Перезапуск"
            }
            visible("restart_youtube", canRestartTv && tools && moreTools)
            controls["restart_youtube"]?.text = "Перезапустить ${m.selected} и YouTube"
            visible("youtube_tcp", tools && moreTools && tvTcpAvailable)
            (controls["youtube_tcp"] as? PocketButton)?.apply {
                val enabled = app.tvTcp == "on"
                text = if (enabled) "YouTube через TCP · Включено" else "YouTube через TCP"
                toggle = enabled
            }
            visible("before_switch", !working && !awaiting && canControl && app.previousStrategy != null)
            controls["before_switch"]?.text = "Вернуть прежнюю стратегию · ${app.previousStrategy.orEmpty()}"
            visible("help_smarttube", showClients)
            controls["help_smarttube"]?.text = if (showProfile) "Открыть SmartTube" else "Проверить в SmartTube"
            controls["video_yes"]?.text = if (app.checkingSmart) "В SmartTube видео работает" else "Обычный ролик работает"
            visible("video_profile", awaiting && ready && !app.checkingSmart)
            visible("video_skip",awaiting && ready)
            visible("video_yes", awaiting && ready)
            visible("video_no", awaiting && ready)
            visible("next_strategy", ready && !awaiting && !profile && app.helpAlternatives)
            visible("restore_strategy", ready && !awaiting && !profile && app.helpAlternatives && app.canRestore)
            visible("help_tests", !working && (s.active || app.video.locksControls || ready && !awaiting && !profile && (app.helpAlternatives || exhausted)))
            visible("help_update", !working && u.blocksChanges)
            visible("help_setup", !working && !app.connected && !app.help.offline)
            controls["next_strategy"]?.text = nextChoice?.let { "Попробовать: $it" } ?: "Других стратегий нет — откройте подбор"
            controls["restore_strategy"]?.text = "Вернуть рабочую · ${app.confirmedName}"
        }
        if (page == 1 || page == 2) {
            val run=vr?.takeIf { app.video.matches(s,m) }
            val paused = run?.phase == "paused" && app.video.canResume(s, m, videoNetwork())
            val videoBusy = app.video.locksControls
            // Keep the entry visible even with no previous test or a vanished session.
            // While testing, replace the start button with Stop to keep the TV row readable.
            visible("video_only", !s.active && !videoBusy)
            visible("cancel", s.active || videoBusy)
            controls["video_only"]?.text = if (paused) "Продолжить видеотест" else "Только видеотест"
            progressTitle?.text = when {
                run?.confirming == true -> "Проверяем результат после включения"
                run?.phase == "done" && !run.currentFor(app.video.bootStamp,videoNetwork()) ->
                    "Сохранённый видеотест  ·  Лучшая — ${run.winner}"
                run?.phase == "done" -> if (m.selected == run.winner) "Видеотест завершён  ·  Выбрана ${run.winner}"
                    else "Видеотест завершён  ·  Лучшая по видео — ${run.winner}"
                run?.phase in setOf("paused", "stopped", "recover") -> run?.message
                run?.repair == true -> "Восстановление YouTube"
                videoBusy -> if (run?.directSession != null) "Видеотест" else "Этап 2 из 2  ·  Проверка видео"
                s.status == "interrupted" && VideoRank.reusable(s,m) -> "Подбор прерван  ·  Сетевой рейтинг сохранён"
                s.active && s.profile == "youtube" -> "Этап 1 из 2  ·  " + s.headline()
                s.id.isEmpty() -> "Выберите режим проверки"
                s.status == "completed" && s.completed == s.total && !s.cancelRequested && s.restore != "failed" -> "Результаты сетевой проверки"
                else -> s.headline()
            }
            progressTitle?.setTextColor(if (run?.phase == "done") mint else ink)
            progress?.apply {
                visibility = if (s.active || videoBusy) View.VISIBLE else View.GONE
                isIndeterminate = s.status in setOf("starting", "restoring", "cancelling") || run?.phase in setOf("commit", "restore")
                max = if (run?.repair == true) 1 else if (videoBusy) VideoRank.MIN_PASSES else maxOf(1, s.total)
                progress = if (videoBusy) run?.passCount ?: 0 else s.completed
            }
            progressCount?.text = when {
                run != null && run.queue.isNotEmpty() ->
                    (if (run.catalogOnly) "" else "Сеть  ${s.completed}/${s.total}     ·     ") +
                        "Проверено видео  ${run.rows.size}    ·    Подошло  ${run.passCount}" +
                        if (videoBusy && !run.repair && run.passCount<VideoRank.MIN_PASSES) " из ${VideoRank.MIN_PASSES}" else ""
                s.id.isEmpty() -> if (m.strategies.isEmpty()) "Каталог пока недоступен" else "Стратегий в каталоге  ${m.strategies.size}"
                else -> "Проверено  ${s.completed}/${s.total}    ·    Пропущено  ${s.results.count { it.status == "SKIP" }}" +
                    if (s.started > 0) "    ·    ${formatTime(s.started)}" else ""
            }
            subtitle?.apply {
                text = when {
                    run?.phase == "done" && m.service=="running" -> "Встроенный тест  ·  OK на активной стратегии — проверить в YouTube"
                    run?.phase == "done" -> "Встроенный тест  ·  Откройте стратегию кнопкой OK, чтобы включить её"
                    vr?.needsFreshVideo == true && !videoBusy && !s.active -> "Старые результаты без обложек. Нажмите «Только видеотест»."
                    run?.repair == true -> "Проверяем воспроизведение и загрузку двух обложек."
                    videoBusy && run != null -> if (run.passCount >= VideoRank.MIN_PASSES)
                        "Завершаем группу и сравниваем время запуска."
                        else "Для выбора нужны ${VideoRank.MIN_PASSES} стратегий с видео 20 с подряд и обложками."
                    paused -> "Продолжите видеотест с последней непроверенной стратегии."
                    run?.catalogOnly == true && run.phase == "stopped" -> "Видеотест остановлен. Сетевая проверка не проводилась."
                    s.status == "interrupted" && run == null && VideoRank.reusable(s,m) ->
                        "Выберите «Только видеотест», чтобы продолжить без повторной проверки сети."
                    run?.phase == "paused" -> "Условия изменились. При новом запуске ролики проверим с начала."
                    !app.connected && s.id.isEmpty() -> "Откройте раздел «Диагностика» для подключения модуля."
                    !m.compatible && app.connected -> "Для подбора обновите модуль Pocket в настройках."
                    s.id.isEmpty() -> "«Только видеотест» начнёт с текущей стратегии без проверки сети по всему каталогу."
                    !s.matches(m) -> "Результаты из прежнего каталога. Повторите подбор для актуальной оценки."
                    run?.phase == "stopped" -> "Результаты сохранены. Выберите стратегию вручную."
                    s.active -> ""
                    else -> "По качеству сетевого подключения  ·  OK открывает подробности"
                }
                visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
            }
        }
        if (page == 7) {
            heroEmblem?.apply {
                kind = when { u.pending -> PocketIcon.POWER; u.phase in setOf("failed", "interrupted") -> PocketIcon.INFO; else -> PocketIcon.DOWNLOAD }
                accent = if (u.phase in setOf("failed", "interrupted")) Color.rgb(255, 199, 164) else mint
            }
            info?.text = when {
                app.updateRequested || u.installing -> "Обновление устанавливается"
                u.pending -> "Осталась перезагрузка"
                u.phase in setOf("failed", "interrupted") -> "Обновление не завершено"
                !app.connected -> "Сначала подключите обход"
                r != null && r.versionCode > m.versionCode && r.minAppVersion > BuildConfig.VERSION_CODE -> "Сначала обновите SV Pocket"
                r != null && r.versionCode > m.versionCode -> "Доступно обновление ${r.version}"
                r == null -> "Проверьте наличие обновлений"
                else -> "Доступных обновлений нет"
            }
            subtitle?.text = "Установлено: ${m.version.ifEmpty { "не определено" }}" +
                (if (r != null) "  ·  В каталоге: ${r.version}" else "") + "\n\n" + when {
                    u.pending -> "Модуль установлен. Новая версия начнёт работать после перезагрузки."
                    u.phase in setOf("failed", "interrupted") -> "Откройте подробности установки. Если перезагрузка уже была, проверьте состояние модуля. Резервная копия сохранена на приставке."
                    r != null && r.versionCode < m.versionCode -> "Установленная версия новее доступной в каталоге."
                    else -> r?.notes.orEmpty()
                }
            progress?.apply { visibility = if (app.updateRequested || u.installing) View.VISIBLE else View.GONE; max = 100; isIndeterminate = app.updateProgress < 0; progress = app.updateProgress.coerceAtLeast(0) }
            progressCount?.text = if (app.updateRequested) app.busy else app.updateMessage
            visible("install_update", !u.blocksChanges && r != null && r.versionCode > m.versionCode)
            visible("reboot_update", u.pending)
            visible("update_later", u.pending)
            visible("update_details", u.phase != "idle" || app.error.isNotEmpty())
        }
        updateRows()
        journal?.let { view ->
            val full = app.diagnosticText()
            val preview = if (full.length <= 32000) full else full.take(4000) +
                "\n\n[Показаны начало и конец. Полный журнал — в файле «Поделиться».]\n\n" + full.takeLast(28000)
            if (view.text != preview) view.text = preview
        }
        // The Stop control disappears while the strategy is being committed or restored.
        // Transfer focus exactly once, unless the viewer moved to the menu.
        if (page==5 && awaiting && idle && (followFeedback || !nav.contains(currentFocus) &&
            currentFocus?.tag?.toString() !in listOf("video_yes","video_profile","video_no","video_skip"))) {
            if (controls["video_yes"]?.takeIf { it.isShown && it.isEnabled }?.requestFocus()==true) {
                followFeedback=false
                return
            }
        }
        if (page==5 && followTv && idle && !app.pendingTv) {
            followTv=false
            val action=when {
                app.help.phase=="tv-short" -> "tv_check"
                profile -> "help_youtube"
                app.help.phase=="done" -> "help_home"
                controls["tv_options"]?.isShown==true -> "tv_options"
                else -> "tv_profile"
            }
            if (controls[action]?.takeIf { it.isShown && it.isEnabled }?.requestFocus()==true) return
        }
        if (page == 5 && followRepair && !app.checkingRepair && vr?.repair != true) {
            val key = when (app.help.phase) {
                "restored" -> "help_youtube"
                "exhausted" -> "help_tests"
                else -> "smart_repair"
            }
            val action = controls[key]?.takeIf { it.isShown && it.isEnabled }
            if (action != null && action.requestFocus()) {
                followRepair = false
                return
            }
            if (idle) followRepair = false
        }
        if (previousFocus != null && !nav.contains(previousFocus) &&
            (previousFocus.visibility != View.VISIBLE || !previousFocus.isEnabled) && list?.hasFocus() != true) {
            val next = controls.values.firstOrNull { it.visibility == View.VISIBLE && it.isEnabled }
                ?: list?.takeIf { it.count > 0 } ?: navigationButton()
            next.requestFocus()
        }
    }
    private fun seconds(milliseconds: Long) = String.format(Locale.forLanguageTag("ru"), "%.1f с", milliseconds / 1000.0)
    private fun formatTime(seconds: Long): String = if (seconds == 0L) "" else SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(seconds * 1000))
    private data class Row(val name: String, val result: ProbeResult? = null, val video: VideoMark? = null, val badge: String = "")
    private fun updateRows() {
        val adapter = adapter ?: return
        val lv = list ?: return
        val s = app.snapshot
        val m = app.module
        val run = app.video.run?.takeIf { app.video.matches(s,m) }
        val completed = run?.takeIf { it.phase == "done" && it.winner.isNotEmpty() }
        // Status ticks, player launches and update notifications do not change the ranking.
        if (adapter.lastSnapshot === s && adapter.lastModule === m &&
            adapter.lastMarks === run?.rows && adapter.lastCompleted === completed) return
        adapter.lastSnapshot = s
        adapter.lastModule = m
        adapter.lastMarks = run?.rows
        adapter.lastCompleted = completed
        val ranked = if (run?.catalogOnly == true) emptyList() else s.ranked
        val checked = ranked.mapTo(hashSetOf()) { it.name }
        val marks=run?.rows?.associateBy{it.name}.orEmpty()
        val order=VideoRank.winners(run?.rows.orEmpty()).mapIndexed { i, row -> row.name to i }.toMap()
        val catalog = if (run?.catalogOnly == true) run.queue else m.strategies
        val rows = (ranked.map { Row(it.name, it) } + catalog.filter { it !in checked }.map { Row(it) })
            .map { row ->
                val mark = marks[row.name]
                val badge = when {
                    run?.winner == row.name -> " · ЛУЧШАЯ ПО ВИДЕО"
                    mark?.passed == true -> if (run?.phase == "done") " · ЗАПАСНАЯ" else " · ВИДЕО ПРОШЛО"
                    else -> ""
                }
                row.copy(video = mark, badge = badge)
            }
            .sortedWith(compareBy<Row> { it.name != completed?.winner }
                .thenBy { order[it.name] ?: Int.MAX_VALUE })
        val reveal = completed?.takeIf { shownVideoResultByPage[page] !== it && rows.firstOrNull()?.name == it.winner }
        if (reveal == null && adapter.rows == rows && adapter.selected == app.module.selected && adapter.current == app.snapshot.current && adapter.running == app.snapshot.active) return
        val focusWinner = adapter.rows.isNotEmpty() && resumed && hasWindowFocus() && !nav.contains(currentFocus)
        val focusedName = if (reveal == null && lv.hasFocus()) adapter.rows.getOrNull(lv.selectedItemPosition)?.name else null
        adapter.rows = rows; adapter.selected = app.module.selected; adapter.current = app.snapshot.current; adapter.running = app.snapshot.active
        adapter.notifyDataSetChanged()
        if (reveal != null) {
            shownVideoResultByPage[page] = reveal
            selectionByPage[page] = 0
            if (focusWinner) lv.requestFocus()
            lv.setSelectionFromTop(0, 0)
        } else if (focusedName != null) {
            val pos = rows.indexOfFirst { it.name == focusedName }
            if (pos >= 0 && pos != lv.selectedItemPosition) lv.setSelection(pos)
        }
    }
    private inner class StrategyAdapter : BaseAdapter() {
        var lastSnapshot: TestSnapshot? = null
        var lastModule: ModuleInfo? = null
        var lastMarks: List<VideoMark>? = null
        var lastCompleted: VideoRun? = null
        var rows = emptyList<Row>(); var selected = ""; var current = ""; var running = false
        private val identities = mutableMapOf<String, Long>()
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = identities.getOrPut(rows[position].name) { identities.size.toLong() }
        override fun hasStableIds() = true
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView as? ResultCard ?: ResultCard()
            val row = rows[position]
            val active = row.name == selected
            view.isActivated = active
            val winner = row.name == lastCompleted?.winner
            view.trophy.visibility = if (winner) View.VISIBLE else View.GONE
            view.rank.visibility = if (winner) View.GONE else View.VISIBLE
            view.rank.text = (position + 1).toString().padStart(2, '0')
            view.rank.setTextColor(if (active) mint else muted)
            view.minimumHeight = dp(if (winner) 76 else 60)
            view.name.textSize = if (winner) 20f else 17f
            view.name.text = SpannableStringBuilder(row.name).apply {
                val start = length
                append(row.badge)
                val badgeEnd = length
                if (active) append("  ·  ВЫБРАНА")
                if (length > start) {
                    setSpan(ForegroundColorSpan(if (active) mint else PocketColors.blue), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (winner && badgeEnd > start)
                        setSpan(ForegroundColorSpan(PocketColors.gold),start,badgeEnd,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(RelativeSizeSpan(.78f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            val result = row.result
            view.detail.text = when {
                row.video?.passed == true -> "20 с подряд  ·  Обложки 2/2  ·  Старт за ${seconds(row.video.stableMs)}" + if(row.video.resets>0) "  ·  Пауз ${row.video.resets}" else ""
                row.video != null -> row.video.description()
                result?.status == "SKIP" -> "Пропущена при проверке"
                result != null && result.total > 0 -> buildList {
                    if (result.httpTotal > 0) add("HTTP  ${result.httpOk}/${result.httpTotal}")
                    if (result.tls12Total > 0) add("TLS 1.2  ${result.tls12Ok}/${result.tls12Total}")
                    if (result.tls13Total > 0) add("TLS 1.3  ${result.tls13Ok}/${result.tls13Total}")
                }.joinToString("    ·    ")
                running && row.name == current -> "Проверяем сейчас…"
                running -> "В очереди на проверку"
                else -> "Нет результатов проверки"
            }
            view.network.text = if (result != null && result.status == "OK" && result.total > 0)
                "Сеть  ${result.ok}/${result.total}" else ""
            return view
        }
    }

    private inner class ResultCard : LinearLayout(this@MainActivity) {
        val trophy = ImageView(this@MainActivity).apply {
            setImageDrawable(PocketIconDrawable(PocketIcon.TROPHY,PocketColors.gold))
            visibility = View.GONE
        }
        val rank = label("", 14, muted, true)
        val name = label("", 17, ink, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        val detail = label("", 13, muted).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        val network = label("", 14, ink, true)
        init {
            gravity = Gravity.CENTER_VERTICAL
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            isFocusable = false
            background = PocketSurface(resources.displayMetrics.density)
            setPadding(dp(15), dp(10), dp(17), dp(10))
            minimumHeight = dp(63)
            addView(trophy, LayoutParams(dp(25),dp(25)).apply { marginEnd = dp(12) })
            addView(rank, LayoutParams(dp(37), -2))
            val description = vertical()
            description.addView(name)
            description.addView(detail, LayoutParams(-1, -2).apply { topMargin = dp(4) })
            addView(description, LayoutParams(0, -2, 1f))
            addView(network, LayoutParams(-2, -2).apply { marginStart = dp(10) })
        }
    }
    private fun showStrategy(row: Row) {
        val available = row.name in app.module.strategies
        val message = buildString {
            row.video?.let { append(it.description()).append("\n"); if(it.detail.isNotBlank()) append(it.detail).append("\n") }
            append(row.result?.description() ?: "Нет сетевой оценки для этой стратегии.")
            if (row.name==app.module.selected && app.profileHere)
                append("\nПо вашему ответу YouTube работает с аккаунтом.")
            if (row.result != null && !app.snapshot.matches(app.module)) append("\nЭто результат прежнего каталога. Требуется новая проверка.")
            if (available && app.changesAllowed) {
                if (row.name==app.module.selected && app.module.service=="running")
                    append("\n\nМожно открыть YouTube и проверить обычный ролик без смены настроек.")
                else append("\n\nПосле выбора Pocket перезапустит обход. Затем проверьте ролик в YouTube.")
            }
            if (!available) append("\n\nВ текущем каталоге этой стратегии нет. Результат сохранён от предыдущей версии модуля.")
            if (app.snapshot.active) append("\n\nСначала остановите подбор и дождитесь восстановления сервиса.")
        }
        val dialog = AlertDialog.Builder(this).setTitle(row.name).setMessage(message)
            .setNegativeButton("Закрыть", null)
        if (available && app.changesAllowed) {
            if (row.name == app.module.selected && app.module.service == "running")
                dialog.setNeutralButton("Проверить в YouTube") { _, _ ->
                    if (app.module.selected == row.name && app.changesAllowed) openVideo(false,clientFeedback=true)
                }
            if (row.name!=app.module.selected || app.module.service!="running")
                dialog.setPositiveButton("Выбрать и перезапустить") { _, _ -> app.control("apply", row.name) }
        }
        dialog.show()
    }
    private fun startSavedVideo(resume: Boolean, snapshot: TestSnapshot, module: ModuleInfo) {
        val network = videoNetwork()
        if (!app.changesAllowed || snapshot != app.snapshot || module != app.module ||
            resume != app.video.canResume(snapshot, module, network)) {
            Toast.makeText(this, "Состояние изменилось. Повторите выбор видеотеста.", Toast.LENGTH_LONG).show()
            render()
            return
        }
        app.video.armSaved(snapshot, module, network)
        requestVideoTick()
    }
    private fun confirmVideoOnly() {
        val s = app.snapshot
        val m = app.module
        val resume = app.video.canResume(s, m, videoNetwork())
        val rated = VideoRank.reusable(s, m)
        val title = when {
            resume -> "Продолжить видеотест?"
            rated -> "Проверить видео по сохранённому рейтингу?"
            else -> "Запустить только видеотест?"
        }
        val mode = when {
            resume -> "Готовые результаты видео сохранятся."
            rated && app.video.run?.needsFreshVideo == true -> "В старом тесте не проверяли обложки. Повторять проверку сети (${s.completed}/${s.total}) не нужно."
            rated -> "Используем сетевой рейтинг (${s.completed}/${s.total}). Повторная проверка сети не нужна."
            else -> "Начнём с ${m.selected}, затем пройдём по каталогу без предварительной проверки сети."
        }
        AlertDialog.Builder(this).setTitle(title)
            .setMessage(mode + selectionNotice() +
                "\n\nОставьте SV Pocket открытым. Встроенный плеер проверит 20 секунд видео и две обложки. После ${VideoRank.MIN_PASSES} успехов закончим группу и перепроверим лучшую стратегию. При сбое вернём прежнюю.\n\nИнтернет может прерываться.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton(if (resume) "Продолжить" else "Запустить") { _, _ -> startSavedVideo(resume, s, m) }.show()
    }
    private fun selectionNotice() = if (app.profileHere)
        "\n\nС аккаунтом видео уже работало. Новая проверка может сменить стратегию." else ""
    private fun confirmTest(profile: String) {
        val youtube=profile=="youtube"
        val dialog=AlertDialog.Builder(this).setTitle(if(youtube) "Подобрать и включить стратегию YouTube?" else "Проверить все сервисы?")
            .setMessage(if (youtube) "Проверим адреса YouTube для всего каталога (${app.module.strategies.size} стратегий). Это может занять несколько часов.${selectionNotice()}\n\nЗатем оставьте SV Pocket открытым. Встроенный плеер проверит 20 секунд видео и две обложки. После ${VideoRank.MIN_PASSES} успехов закончим группу и перепроверим лучшую стратегию. При сбое вернём прежнюю.\n\nИнтернет может прерываться."
                else "Проверим сеть для стандартных сервисов Pocket. После подбора восстановим прежние настройки. Во время проверки интернет может прерываться.")
            .setNegativeButton("Отмена",null).setPositiveButton("Начать подбор") { _,_-> app.launch(profile) }
        if (youtube) {
            val s = app.snapshot
            val m = app.module
            val resume = app.video.canResume(s,m,videoNetwork())
            dialog.setNeutralButton(if (resume) "Продолжить видеотест" else "Только видеотест") { _, _ ->
                if (resume) startSavedVideo(true, s, m) else confirmVideoOnly()
            }
        }
        dialog.show()
    }
    private fun confirmStop() {
        if(app.video.run?.phase=="recover"){ app.video.retryRestore();if(!app.connected)app.refresh();requestVideoTick();return }
        val session = app.snapshot.id
        AlertDialog.Builder(this).setTitle("Остановить подбор?").setMessage("Готовые результаты сохранятся. Вернём прежнее состояние обхода.")
            .setNegativeButton("Продолжить подбор",null).setPositiveButton("Остановить") { _,_->
                app.stopSelection(session)
            }.show()
    }
    private fun showError() {
        AlertDialog.Builder(this).setTitle("Ошибка").setMessage(app.error)
            .setPositiveButton("Закрыть", null).setNegativeButton("Скопировать журнал") { _, _ -> copyLog() }.show()
    }
    private fun copyLog(full: String = app.diagnosticText()) {
        try {
            val text = if (full.length > 160000) full.take(2000) + "\n[Средняя часть журнала сокращена]\n" + full.takeLast(158000) else full
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("SV Pocket log", text))
            Toast.makeText(this, "Журнал скопирован в буфер обмена", Toast.LENGTH_LONG).show()
        } catch (e: Exception) { Toast.makeText(this, "Копирование не удалось: ${e.message}", Toast.LENGTH_LONG).show() }
    }
    private var preparingLog = false
    private fun shareLog(shortReport: String? = null) {
        if (preparingLog) return
        val targets = try { DiagnosticShare.targets(this) } catch (_: RuntimeException) { emptyList() }
        DiagnosticShare.choose(this, targets, { copyLog(shortReport ?: app.diagnosticText()) }, { sendLog(it, shortReport) })
    }
    private fun sendLog(target: DiagnosticShare.Target, shortReport: String?) {
        if (preparingLog) return
        preparingLog = true
        val report = shortReport ?: app.diagnosticText()
        val context = applicationContext
        Thread({
            val intent = try { DiagnosticShare.attachment(context, target, report) } catch (_: Exception) { null }
            runOnUiThread {
                preparingLog = false
                if (resumed && !isFinishing && !isDestroyed && page == (if (shortReport==null) 3 else 5)) {
                    try {
                        if (intent != null) startActivity(intent) else throw java.io.IOException()
                    } catch (_: Exception) {
                        DiagnosticShare.choose(this, emptyList(), { copyLog(report) }, { sendLog(it, shortReport) },
                            if (intent == null) "Не удалось подготовить файл журнала." else "Приложение для отправки недоступно.")
                    }
                }
            }
        }, "pocket-log-export").start()
    }
    private fun hasYoutubeTvLauncher(): Boolean {
        val launch = runCatching { packageManager.getLeanbackLaunchIntentForPackage(youtubeTvPackage)
            ?: packageManager.getLaunchIntentForPackage(youtubeTvPackage) }.getOrNull()
        if (launch == null) Toast.makeText(this,"Нет ярлыка YouTube для Android TV.",Toast.LENGTH_LONG).show()
        return launch != null
    }

    private fun confirmRestartYoutube() {
        if (!clientReady || !app.changesAllowed || !hasYoutubeTvLauncher()) return
        val strategy = app.module.selected
        AlertDialog.Builder(this).setTitle("Перезапустить $strategy и YouTube?")
            .setMessage("SV Pocket заново запустит текущую стратегию без подбора. YouTube закроется и откроется снова. Аккаунт и данные сохранятся. Проверьте обложки и любой ролик, затем вернитесь в SV Pocket.")
            .setNegativeButton("Отмена",null)
            .setPositiveButton("Перезапустить") { _,_ ->
                if (clientReady && strategy == app.module.selected) app.reopenYoutubeTv {
                    openVideo(false, clientFeedback = true, tvOnly = true)
                }
            }.show()
    }

    private fun confirmTvTcp(enable: Boolean) {
        val strategy = app.module.selected
        val catalog = app.module.catalogId
        fun valid() = clientReady && app.changesAllowed && tvTcpAvailable &&
            app.module.selected == strategy && app.module.catalogId == catalog &&
            (app.tvTcp == "off") == enable
        if (!valid() || (enable && !hasYoutubeTvLauncher())) return
        val explanation = if (enable)
            "Если обложки или видео не загружаются, попробуйте другое подключение. Модуль переключит только YouTube для Android TV на TCP. Вернуть прежний режим можно здесь."
        else "Модуль уберёт ограничение для YouTube на Android TV. Приложение снова сможет само выбирать тип подключения."
        AlertDialog.Builder(this)
            .setTitle(if (enable) "Включить YouTube через TCP?" else "Вернуть прежний режим YouTube?")
            .setMessage(explanation + if (!enable && app.module.service == "stopped")
                "\n\nОбход останется выключенным."
            else "\n\nSV Pocket перезапустит обход со стратегией $strategy и заново откроет YouTube. Аккаунт и данные сохранятся.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton(if (enable) "Включить TCP" else "Вернуть режим") { _, _ ->
                if (valid()) app.toggleTvTcp(enable) {
                    openVideo(false, clientFeedback = true, tvOnly = true)
                }
            }.show()
    }

    private fun confirmTvCheck(target: String) {
        val prior=app.module
        val replace=target!=prior.selected
        if (!clientReady || !app.tvAvailable || !app.changesAllowed || !hasYoutubeTvLauncher()) return
        val intro=if (replace)
            "Модуль включит $target для всей приставки. Интернет может ненадолго прерваться. Выбор сохранится до ручной смены. В диагностике можно вернуть ${app.previousStrategy ?: prior.selected}."
        else if (app.profileHere) "Оставим стратегию $target и перезапустим YouTube. Выберите свой аккаунт. Если ролик не идёт и с ним, отметьте ошибку. Прежняя отметка о работе с аккаунтом будет снята."
        else "Оставим стратегию $target. Перезапустим только YouTube, без очистки данных."
        AlertDialog.Builder(this).setTitle("Проверить YouTube TV?")
            .setMessage("$intro\n\nПроверим декодеры (до 14 с). Запустите обычный ролик. Через 20 секунд или при ошибке вернитесь сюда и выберите ответ.\n\nМожно сначала проверить Shorts для сравнения. После ответа сохраним сводку из журнала YouTube. Отправка вручную.")
            .setNegativeButton("Отмена",null)
            .setPositiveButton(if (replace) "Включить и проверить" else "Открыть YouTube TV") { _,_ ->
                if (clientReady && prior==app.module && app.changesAllowed && !app.pendingTv) {
                    app.launchTvCheck(target) { openVideo(false, tvOnly=true, trial=true) }
                }
            }.show()
    }

    private fun otherTvOptions() {
        val choices=app.tvChoices
        if (!app.tvChoiceValid() || choices.isEmpty()) return
        AlertDialog.Builder(this).setTitle("Другие правила подключения YouTube")
            .setItems(choices.toTypedArray()) { _,i ->
                if (app.tvChoiceValid() && choices[i] in app.tvChoices) confirmTvCheck(choices[i])
            }.setNegativeButton("Закрыть",null).show()
    }

    private var followTv=false
    private var tvPromptOpen=false
    private fun askTvTrial() {
        if (tvPromptOpen || !resumed || !hasWindowFocus() || isFinishing || isDestroyed ||
            app.busy.isNotEmpty()) return
        val trial=app.trial() ?: return
        if (!app.trialReady(trial)) {
            app.closeTrial(trial,null)
            Toast.makeText(this,"Условия изменились или прошло больше 5 минут. Ответ не засчитан.",Toast.LENGTH_LONG).show()
            return
        }
        if (page!=5) showPage(5)
        tvPromptOpen=true
        val options=listOf(TvOutcome.OK,TvOutcome.PROFILE,TvOutcome.ERROR,TvOutcome.SHORT,
            TvOutcome.LOADING,TvOutcome.SOUND_ONLY,TvOutcome.COVERS)
        val withAccount=app.profileHere
        val title=if (withAccount) "Как прошла проверка с аккаунтом?" else "Как прошла проверка YouTube TV?"
        val dialog=AlertDialog.Builder(this).setTitle(title)
            .setItems(options.map {
                if (withAccount && it==TvOutcome.ERROR) "Ошибка даже с аккаунтом" else it.label
            }.toTypedArray()) { _, i ->
                followTv=true
                app.closeTrial(trial,options[i])
            }
            .setNegativeButton("Не проверял") { _,_ -> app.closeTrial(trial,null) }
            .setOnCancelListener { app.closeTrial(trial,null) }
            .setOnDismissListener { tvPromptOpen=false }.create()
        dialog.show()
    }

    private fun askAboutClient() {
        if (app.pendingTv) { askTvTrial(); return }
        val expected = checkingClient ?: return
        if (!clientLeft || !resumed || isFinishing || isDestroyed || !hasWindowFocus() || app.busy.isNotEmpty()) return
        checkingClient=null
        fun valid() = app.changesAllowed && app.validFeedback(expected)
        if (!valid()) return
        app.checkOffered()
        val answers = if (checkingTvPackage)
            listOf(TvOutcome.OK,TvOutcome.PROFILE,TvOutcome.ERROR) else listOf(TvOutcome.OK,TvOutcome.ERROR)
        val withAccount=app.profileHere
        val title=if (withAccount) "Как работает YouTube с аккаунтом?" else "Как работает YouTube на ${expected.name}?"
        AlertDialog.Builder(this).setTitle(title)
            .setItems(answers.map { when (it) {
                TvOutcome.OK -> TvOutcome.OK.label
                TvOutcome.ERROR -> if (withAccount) "Ролик не идёт даже с аккаунтом" else "Обычный ролик не работает"
                else -> it.label
            } }.toTypedArray()) { _,i ->
                if (!valid()) return@setItems
                when (answers[i]) {
                    TvOutcome.OK -> app.videoWorks(false)
                    TvOutcome.PROFILE -> app.recordProfile(expected)
                    else -> {
                        app.videoFailed(false)
                        if (page != 5) showPage(5)
                        if (controls["tv_profile"]?.takeIf { it.isShown }?.requestFocus()!=true) focusContent()
                    }
                }
            }.setNegativeButton("Позже",null).show()
    }

    private fun openVideo(smart: Boolean, feedback: Boolean = false, clientFeedback: Boolean = false, tvOnly: Boolean = false, trial: Boolean = false) {
        if (!resumed || isFinishing || isDestroyed || !clientReady) return
        val names = if (smart) listOf(
            "org.smarttube.stable",
            "org.smarttube.beta",
            "app.smarttube.fdroid",
            "app.smarttube",
            "com.teamsmart.videomanager.tv",
            "com.teamsmart.videomanager.tv.beta",
            "com.teamsmart.videomanager.tv.stable",
            "com.liskovsoft.smarttubetv"
        ) else if (tvOnly) listOf(youtubeTvPackage) else listOf(youtubeTvPackage, "com.google.android.youtube")
        val pm = packageManager
        var blocked = false
        fun open(pkg: String): Boolean {
            for (tv in listOf(true, false)) {
                try {
                    val intent = (if (tv) pm.getLeanbackLaunchIntentForPackage(pkg)
                        else pm.getLaunchIntentForPackage(pkg)) ?: continue
                    val started=System.currentTimeMillis()
                    val elapsed=android.os.SystemClock.elapsedRealtime()
                    startActivity(intent)
                    if (trial && pkg==youtubeTvPackage) app.tvLaunched(started,elapsed)
                } catch (_: RuntimeException) {
                    // A missing/disabled TV activity must not suppress the normal launcher or beta.
                    blocked = true
                    continue
                }
                if (clientFeedback && !smart) {
                    checkingClient = app.feedbackTicket()
                    checkingTvPackage = pkg == youtubeTvPackage
                    clientLeft = false
                }
                if (feedback) {
                    app.videoOpened(smart)
                    followFeedback=true
                }
                return true
            }
            return false
        }
        if (names.any(::open)) return
        fun failed() {
            val label = if (smart) "SmartTube" else "YouTube"
            Toast.makeText(this, if (blocked) "Приставка не разрешила открыть $label. Проверьте настройки приложения."
                else "Нет доступного ярлыка $label. Проверьте приложение в текущем профиле приставки.", Toast.LENGTH_LONG).show()
        }
        if (!smart) return failed()
        // Alternate builds may keep the title but change the package name. Never
        // open a title match without showing the actual package to the user.
        val variants = linkedMapOf<String, String>()
        for (category in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val launcher = Intent(Intent.ACTION_MAIN).addCategory(category)
            val entries = try { pm.queryIntentActivities(launcher, 0) } catch (_: RuntimeException) { emptyList() }
            for (entry in entries) {
                val ai = entry.activityInfo ?: continue
                val pkg = ai.packageName
                if (!ai.exported || pkg == packageName || pkg in names || pkg in variants) continue
                try {
                    val label = listOf(entry.loadLabel(pm), ai.applicationInfo.loadLabel(pm))
                        .map { it.toString().trim() }.firstOrNull {
                            it.filter(Char::isLetterOrDigit).startsWith("smarttube", ignoreCase = true)
                        } ?: continue
                    variants[pkg] = label.take(60).replace('\n', ' ') + "\n" + pkg
                } catch (_: RuntimeException) { continue }
            }
        }
        if (variants.isEmpty()) return failed()
        AlertDialog.Builder(this).setTitle("Открыть SmartTube")
            .setItems(variants.values.toTypedArray()) { _, index ->
                if (resumed && !isFinishing && !isDestroyed && clientReady && !open(variants.keys.elementAt(index))) failed()
            }
            .setNegativeButton("Отмена", null).show()
    }
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && !nav.contains(currentFocus)) {
            focusNavigation(); return true
        }
        return super.onKeyDown(keyCode, event)
    }
    @Deprecated("TV back navigation")
    override fun onBackPressed() {
        when {
            backStack.isNotEmpty() -> { rememberPosition(); val previous = backStack.removeAt(backStack.lastIndex); showPage(previous, remember = false); focusContent() }
            page != 0 -> { showPage(0, remember = false); nav[0].requestFocus() }
            !nav.contains(currentFocus) -> focusNavigation()
            else -> super.onBackPressed()
        }
    }
}
