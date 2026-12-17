package com.slawa99.pockettv

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.os.*
import android.view.*
import android.webkit.*
import android.widget.*
import org.json.JSONArray

internal fun Context.videoNetwork(): Long =
    getSystemService(ConnectivityManager::class.java).activeNetwork?.networkHandle ?: 0L

/** One disposable process. The optional WebView has no bridge to app or system APIs. */
class VideoProbeActivity : Activity() {
    private val life = Binder()
    private val main = Handler(Looper.getMainLooper())
    private val clock get() = SystemClock.elapsedRealtime()
    private lateinit var status: TextView
    private lateinit var playback: PlaybackDial
    private var view: WebView? = null
    private lateinit var stop: Button
    private var meter = VideoMeter(0)
    private var loaded = false
    private var finished = false
    private var checkingCovers = false
    private val finalCheck get() = intent.getBooleanExtra("finalCheck",false)
    private var polling = false
    private var blocked = false
    private var blockedAt = 0L
    private var createdAt = SystemClock.elapsedRealtime()
    private var native: YoutubeTrial? = null
    private var observed: TvMeter? = null
    private var playingInTv = false
    private var tvNote = ""
    private lateinit var playerTitle: TextView
    private lateinit var frame: FrameLayout
    private val elapsedStart get() = observed?.startup ?: meter.startup
    private val loop = object : Runnable {
        override fun run() {
            if (finished || checkingCovers) return
            try {
                pulse()
            } catch (_: Exception) {
                // A failed asset read or WebView call provides no evidence about this strategy.
                end("invalid", "Не удалось продолжить встроенный тест. Стратегия не оценена.")
            }
            if (!finished && !checkingCovers) main.postDelayed(this,400)
        }
    }
    private val ticket get() = intent.getStringExtra("token").orEmpty()
    private fun label(s: String, size: Float, color: Int = PocketColors.ink) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); includeFontPadding = false
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState!=null || ticket.isBlank()) { end("pause","Экран плеера был закрыт."); return }
        // On newer TVs Back can bypass Activity.onBackPressed and arrive as onPause.
        // Preserve the difference between an explicit Stop and leaving via Home.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
                stopFromRemote()
            }
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN
        fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
        val compact = resources.configuration.screenWidthDp < 850 || resources.configuration.screenHeightDp < 455
        val pad = dp(if (compact) 14 else 22)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = AmbientBackground()
            setPadding(pad, pad, pad, pad)
        }
        val idx = intent.getIntExtra("index", 1)
        val count = intent.getIntExtra("count", 1)
        val group = (idx - 1) / VideoRank.GROUP + 1
        val passes = intent.getIntExtra("passes", 0)
        val repair = intent.getBooleanExtra("repair",false)
        val observe = intent.getBooleanExtra("observeOnly",false)
        val leader = intent.getStringExtra("leader").orEmpty()
        val reserve = !finalCheck && intent.getIntExtra("clip", 0) == 1
        val target = VideoRank.MIN_PASSES
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.sv_pocket_wordmark)
            scaleType = ImageView.ScaleType.FIT_START
            contentDescription = getString(R.string.app_name)
        }
        header.addView(logo, LinearLayout.LayoutParams(dp(if (compact) 116 else 140), dp(if (compact) 19 else 23)))
        playerTitle = label("Видеотест YouTube", if (compact) 16f else 19f)
        header.addView(playerTitle.apply {
            setPadding(dp(18), 0, dp(8), 0)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        },
            LinearLayout.LayoutParams(0, -2, 1f))
        // The size of the candidate list isn't a playback target. Finish the group
        // in which enough qualified strategies were found, then verify the winner.
        val step = when {
            finalCheck -> "Проверка после включения"
            repair -> "Восстановление YouTube"
            else -> "Группа $group   ·   Стратегия №$idx"
        }
        header.addView(label(step, if (compact) 13f else 14f, PocketColors.blue).apply {
            setPadding(dp(13), dp(6), dp(13), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.argb(26, 72, 207, 255))
                cornerRadius = dp(18).toFloat()
            }
        })
        page.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(if (compact) 10 else 14) })
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val playerColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        frame = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
                cornerRadius = dp(14).toFloat()
            }
            clipToOutline = true
        }
        playerColumn.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        val hint = when {
            finalCheck -> "Ещё раз проверим видео и обе обложки. При сбое вернём прежнюю настройку."
            observe -> "Проверяем видео и две обложки. Если всё работает, настройки останутся прежними."
            repair -> "Как только видео и обе обложки пройдут проверку, остановимся на этой стратегии."
            count < target -> "Для автовыбора нужны $target успешных проверок. Вы сможете выбрать стратегию вручную."
            passes >= target -> "Нужные стратегии найдены. Завершим группу и ещё раз проверим лучшую."
            else -> "После $target успешных проверок видео и обложек закончим группу и выберем лучшую стратегию."
        }
        playerColumn.addView(label(hint, if (compact) 13f else 15f, PocketColors.muted).apply {
            gravity = Gravity.CENTER_VERTICAL
            minLines = 2
            compoundDrawablePadding = dp(10)
            val icon = PocketIconDrawable(PocketIcon.INFO, PocketColors.blue)
            icon.setBounds(0, 0, dp(21), dp(21))
            setCompoundDrawablesRelative(icon, null, null, null)
            setPadding(dp(4), dp(if (compact) 7 else 12), dp(4), 0)
        }, LinearLayout.LayoutParams(-1, -2))
        row.addView(playerColumn, LinearLayout.LayoutParams(0, -1, 1.9f))
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = PocketSurface(resources.displayMetrics.density, hero = true)
            gravity = Gravity.CENTER_VERTICAL
            clipToPadding = false
            clipChildren = false
            setPadding(pad, dp(14), pad, dp(14))
        }
        fun line(view: View, after: Int) {
            panel.addView(view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(after) })
        }
        line(label(when {
            finalCheck -> "Проверяем ещё раз"
            observe -> "Проверка без перезапуска"
            repair && idx == 1 -> "После запуска обхода"
            repair -> "Запасная стратегия"
            else -> "Текущая стратегия"
        }, 14f, PocketColors.muted), 4)
        line(label(intent.getStringExtra("candidate").orEmpty(), if (compact) 21f else 27f).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, if (compact) 6 else 12)
        playback = PlaybackDial(this).apply { contentDescription = "0 из 20 секунд" }
        panel.addView(playback,LinearLayout.LayoutParams(-1, dp(if (compact) 70 else 108)).apply { bottomMargin=dp(5) })
        status = label("Открываем видеоплеер…", if (compact) 13f else 15f).apply {
            gravity = Gravity.CENTER
            // A rebuffer or a blocked autoplay prompt must not move the Stop button.
            minLines = 2
        }
        line(status, if (compact) 5 else 10)
        if (!finalCheck && !repair) {
            line(label(if (passes >= target) "Успешно  $passes  ·  Завершаем группу"
                else "Успешно  $passes из $target", if (compact) 13f else 15f, PocketColors.mint).apply {
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }, 7)
            val segments = LinearLayout(this)
            repeat(target) { index ->
                val segment = View(this).apply {
                    background = GradientDrawable().apply {
                        setColor(if (index < passes) PocketColors.mint else Color.rgb(59, 81, 109))
                        cornerRadius = dp(4).toFloat()
                    }
                }
                segments.addView(segment, LinearLayout.LayoutParams(0, dp(6), 1f).apply {
                    if (index > 0) marginStart = dp(5)
                })
            }
            line(segments, if (compact) 7 else 12)
            if (leader.isNotBlank()) line(label("Лидер  ·  $leader",14f,PocketColors.gold).apply {
                maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END
            },6)
        } else {
            line(label("20 с без пауз  ·  2 обложки", if (compact) 13f else 15f, PocketColors.mint).apply {
                gravity = Gravity.CENTER
            }, 14)
        }
        if (reserve) line(label("Резервный ролик", 13f, PocketColors.muted), 8)
        stop = PocketButton(this, PocketIcon.STOP).apply {
            text = if (repair) "Остановить" else "Остановить видеотест"
            textSize = if (compact) 14f else 15f
            tag = "stop_video"
            setOnClickListener { end("stop","Видеотест остановлен.") }
        }
        line(stop, 0)
        val panelScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(panel, FrameLayout.LayoutParams(-1, -2))
        }
        row.addView(panelScroll, LinearLayout.LayoutParams(0, -1, 1f).apply { marginStart = dp(14) })
        page.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(page); stop.requestFocus()
        if (intent.getBooleanExtra("webOnly",false)) { embedded(); return }
        val cover = ImageView(this).apply {
            setImageResource(R.drawable.pocket_glass)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        frame.addView(cover,FrameLayout.LayoutParams(-1,-1))
        val caption = label("Открываем YouTube…", if (compact) 15f else 18f).apply {
            setBackgroundColor(Color.argb(196,6,16,31))
            setPadding(dp(16),dp(10),dp(16),dp(10))
            gravity = Gravity.CENTER
        }
        frame.addView(caption,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM))
        status.text = "Ожидаем запуск ролика…"
        native = YoutubeTrial(this,intent.getIntExtra("clip",0).coerceIn(0,1),idx,
            intent.getLongExtra("network",0L), { caption.text = it }, { detail ->
                tvNote = detail
                if (intent.getBooleanExtra("nativeOnly",false))
                    end("invalid","Прервалась связь с YouTube. Проверка остановлена без смены плеера.")
                else embedded()
            }, { code, detail, result ->
                playingInTv = true
                observed = result
                playback.seconds = result?.seconds ?: 0
                caption.text = "Проверка в YouTube"
                if (code=="pass") checkThumbnails(detail)
                else end(code,detail,elapsedStart)
            }).also { probe -> main.post { if (!finished) probe.start() } }
    }
    private fun embedded() {
        if (finished) return
        frame.removeAllViews()
        createdAt = clock
        playerTitle.text = "Встроенный видеотест"
        status.text = "Открываем видеоплеер…"
        try {
            // Native playback must work even when this TV has no WebView provider.
            WebView.setDataDirectorySuffix("sv_video_probe")
            val w=WebView(this); view=w
            w.setBackgroundColor(Color.BLACK)
            with(w.settings) {
                javaScriptEnabled=true; domStorageEnabled=true; cacheMode=WebSettings.LOAD_NO_CACHE
                allowFileAccess=false; allowContentAccess=false; javaScriptCanOpenWindowsAutomatically=false
                mediaPlaybackRequiresUserGesture=false; mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            w.clearCache(true) // This process has a private WebView data directory, not the user's browser cache.
            w.webViewClient=object: WebViewClient(){
                override fun shouldOverrideUrlLoading(v:WebView,r:WebResourceRequest)=r.isForMainFrame || r.url.scheme!="https"
                override fun onRenderProcessGone(v:WebView,d:RenderProcessGoneDetail):Boolean {
                    if (view !== v) return true
                    view=null
                    (v.parent as? ViewGroup)?.removeView(v)
                    v.destroy()
                    end("invalid","Системный WebView завершился. Стратегия не оценена.");return true
                }
            }
            frame.addView(w,FrameLayout.LayoutParams(-1,-1))
        } catch(e:Exception){ end("invalid","Не удалось открыть системный WebView. Видеотест недоступен.");return }
        main.post(loop)
    }
    private fun pulse() {
        if (finished || checkingCovers) return
        if (videoNetwork()!=intent.getLongExtra("network",0L)) {
            end("invalid","Подключение изменилось. Запустите подбор для текущей сети.");return
        }
        val w=view ?: return
        if (!loaded) {
            if (clock - createdAt >= 20_000) {
                end("pause","Не удалось показать видеоплеер. Можно продолжить проверку позже.")
                return
            }
            val r=Rect()
            if (!hasWindowFocus() || !w.getGlobalVisibleRect(r) || r.width()<w.width*0.85 || r.height()<w.height*0.85 || w.width<=0 || w.height<=0) return
            val base="https://"+packageName.lowercase(java.util.Locale.ROOT)+"/"
            val html=assets.open("video_probe.html").bufferedReader().use{it.readText()}
                .replace("__SV_INDEX__",intent.getIntExtra("index",1).toString())
                .replace("__SV_CLIP__",intent.getIntExtra("clip",0).coerceIn(0,1).toString())
                .replace("__SV_PROVIDER__",assets.open((application as PocketApplication).videoProviderAsset()).bufferedReader().use{it.readText()})
            meter=VideoMeter(clock); loaded=true
            w.loadDataWithBaseURL(base,html,"text/html","UTF-8",null)
        }
        if (blocked && clock-blockedAt>120_000) {end("pause","Плеер ждёт нажатия OK. Можно продолжить позже.");return}
        if (!blocked && (polling || clock - meter.began > VideoMeter.LIMIT_MS)) {
            // A hung JS callback must not bypass the playback deadlines.
            val outcome = meter.deadline(clock)
            if (outcome != null) {
                end(outcome, "Нет ответа от плеера. " + meter.report(clock, -1, false), meter.startup)
                return
            }
        }
        if (polling) return
        polling=true
        w.evaluateJavascript("typeof svRead==='function'?svRead():[false,false,0,-1,0]") { value ->
            polling=false
            if (finished || checkingCovers || view !== w) return@evaluateJavascript
            val a=try { JSONArray(value) } catch(e:Exception) {
                val outcome = meter.deadline(clock)
                if (outcome != null) end(outcome, "Не удалось получить позицию видео.", meter.startup)
                return@evaluateJavascript
            }
            val err=a.optInt(2);val wait=a.optBoolean(1)
            if (err!=0) {
                // HTML5 playback failure can be specific to this candidate. Unlike a
                // missing/restricted clip or rejected app identity it doesn't end the group.
                if (err in setOf(100,101,150)) { end("clip_unavailable","код $err"); return@evaluateJavascript }
                if (err==5) { end("player_error",""); return@evaluateJavascript }
                val reason=when(err){
                    153->"YouTube не принял данные приложения для встраивания."
                    else->"Плеер YouTube сообщил об ошибке $err."
                }
                end("invalid","$reason Стратегия не оценена.");return@evaluateJavascript
            }
            if (wait) {
                if (!blocked) {
                    blocked = true
                    blockedAt = clock
                    w.requestFocus()
                    w.evaluateJavascript("document.getElementById('gesture').focus()",null)
                }
                val prompt = if (w.hasFocus()) "Нажмите OK в плеере,\nчтобы запустить ролик."
                    else "В плеере выберите\n«Запустить ролик»."
                if (status.text != prompt) status.text = prompt
                return@evaluateJavascript
            }
            if (blocked){blocked=false;meter=VideoMeter(clock);stop.requestFocus()}
            val now = clock
            val state = a.optInt(3, -1)
            val ready = a.optBoolean(0)
            val done = meter.sample(now, state, a.optDouble(4, Double.NaN), a.optInt(5, 0))
            playback.seconds = meter.seconds
            val message = when {
                meter.recovering -> "Ждём продолжения видео…\nНачнём отсчёт заново."
                meter.startup > 0 -> "Воспроизведение  ·  ${meter.seconds} с подряд"
                state == 3 -> "Буферизация перед стартом…"
                ready -> "Ждём начала воспроизведения…"
                else -> "Загружаем плеер YouTube…"
            }
            if (status.text != message) status.text = message
            if (done != null) {
                val detail = if (done == "pass" && meter.resets == 0) "" else meter.report(now, state, ready)
                if (done == "pass") checkThumbnails(detail)
                else end(done, detail, meter.startup)
            }
        }
    }
    private fun checkThumbnails(playbackInfo: String) {
        checkingCovers = true
        main.removeCallbacks(loop)
        val network = getSystemService(ConnectivityManager::class.java).activeNetwork
        val expected = intent.getLongExtra("network",0L)
        val networkChanged = "Подключение изменилось. Повторите проверку."
        if (network == null || network.networkHandle != expected) { end("invalid",networkChanged); return }
        val app = application as PocketApplication
        val clip = intent.getIntExtra("clip",0).coerceIn(0,1)
        val confirming = finalCheck
        // Stop downloading media before testing image delivery. The player
        // stays visible and Back/Stop still cancel the whole trial.
        view?.onPause()
        status.text = "20 с подряд · проверяем обложки YouTube…"
        fun complete(failure: String?) {
            if (finished) return
            when {
                videoNetwork() != expected -> end("invalid",networkChanged)
                failure != null -> end("no_cover",failure,elapsedStart)
                else -> end("pass",playbackInfo,elapsedStart)
            }
        }
        main.postDelayed({ complete("Тайм-аут загрузки обложек") }, CoverProbe.LIMIT_MS)
        Thread({
            val failure = try { app.checkCovers(network,clip,confirming) }
                catch (e: Exception) { "Не удалось проверить обложки · " + e.javaClass.simpleName }
            main.post { complete(failure) }
        }, "sv-cover-check").start()
    }

    private fun end(code:String,reason:String,start:Long=0) {
        if(finished)return
        // This handler belongs only to the current player. Drop both the polling
        // loop and the pending image timeout as soon as the result is decided.
        finished=true;main.removeCallbacksAndMessages(null)
        native?.close()
        android.util.Log.i("SVVideo","attempt=${intent.getIntExtra("index",0)} result=$code media=${observed?.seconds ?: meter.seconds}s startup=${start}ms $reason")
        val b=Bundle().apply{putBinder("player_process",life);putString("token",ticket);putString("code",code);putString("reason",reason);putLong("ms",start)
            putBoolean("nativeTv",playingInTv)
            putString("tvNote",tvNote)
            if (code == "pass" && checkingCovers) {
                putInt("covers",2);putLong("stable",observed?.stableMs ?: meter.stableMs)
                putInt("resets",observed?.resets ?: meter.resets)
            }
        }
        @Suppress("DEPRECATION")
        intent.getParcelableExtra<ResultReceiver>("reply")?.send(RESULT_OK,b)
        setResult(RESULT_OK,Intent().putExtras(b));finish()
    }
    private fun stopFromRemote() = end("stop","Видеотест остановлен с пульта.")
    @Deprecated("TV remote back")
    override fun onBackPressed() = stopFromRemote()
    override fun onResume() {
        super.onResume()
        if (!finished) native?.resumed()
    }
    override fun onPause(){
        if (!finished && native?.inClient == true) native?.paused()
        else if(!finished) end("pause","Видеотест приостановлен при выходе из приложения.")
        if (!checkingCovers) view?.onPause()
        super.onPause()
    }
    override fun onDestroy(){
        native?.close()
        main.removeCallbacks(loop)
        view?.let { w-> (w.parent as? ViewGroup)?.removeView(w);w.stopLoading();w.destroy() };view=null
        super.onDestroy()
        // Never share the previous candidate's open media connections with the next one.
        if (isFinishing && Application.getProcessName()==packageName+":videoprobe")
            main.postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) },180)
    }
}
