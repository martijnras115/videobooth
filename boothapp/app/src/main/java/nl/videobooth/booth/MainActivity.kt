package nl.videobooth.booth

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Videobooth app: één groene knop start de camera, de intro, de vragen en de afsluiting.
 * De Arduino bedient de camera en bevestigt met de lichtsensor dat er echt wordt opgenomen.
 */
class MainActivity : Activity(), ArduinoListener {

    // ---------------- kleuren en letters (ontwerp A) ----------------
    private val cBg = Color.parseColor("#F5F1EA")
    private val cInk = Color.parseColor("#22211F")
    private val cMuted = Color.parseColor("#6B655C")
    private val cSoft = Color.parseColor("#9A9387")
    private val cTop = Color.parseColor("#7A746A")
    private val cGreen = Color.parseColor("#1E8C4E")
    private val cRed = Color.parseColor("#D64933")
    private val cLine = Color.parseColor("#D8D1C4")
    private val cTrack = Color.parseColor("#DDD5C8")

    private lateinit var serif: Typeface
    private lateinit var sans: Typeface
    private lateinit var sansMedium: Typeface
    private lateinit var sansBold: Typeface
    private var scale = 1f
    // Tekstgrootte "Groot" (gekozen 2026-12-20): titels x1.2, overige tekst x1.35
    private val T = 1.2f
    private val B = 1.35f

    // ---------------- onderdelen ----------------
    private lateinit var prefs: Instellingen
    private lateinit var speaker: Speaker
    private lateinit var log: Logboek
    private var arduino: ArduinoLink? = null
    private lateinit var pakket: Pakket
    private lateinit var root: FrameLayout
    private val handler = Handler(Looper.getMainLooper())

    // ---------------- toestand ----------------
    private enum class Fase {
        VERBINDEN, STARTCHECK, KLAAR, CAMERA_START, INTRO, VRAAG, ANTWOORD, NOG_KLAAR, KLAARZITTEN,
        AFSLUITING, AFTELLEN, CAMERA_STOP, STORING
    }

    private var fase = Fase.VERBINDEN
    private var faseToken = 0
    private var vraag = 0
    private var storingCode = ""
    private var storingTekst = ""
    private var checkStap = 0
    private var sessieStart = 0L
    private var lastTouch = 0L
    private var adminOpen = false
    private var lastPong = 0L
    private val animators = ArrayList<ValueAnimator>()

    // ======================================================================
    // levenscyclus
    // ======================================================================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
        )
        prefs = Instellingen(this)
        log = Logboek(this)
        speaker = Speaker(this)
        laadLetters()
        laadPakket()

        root = FrameLayout(this).apply { setBackgroundColor(cBg) }
        setContentView(root)
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) handler.post { render() }
        }

        log.add("app_gestart", "versie ${versie()}")
        startArduino()
        handler.post(heartbeat)
        render()
    }

    override fun onResume() {
        super.onResume()
        verbergBalken()
        regelKiosk()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) verbergBalken()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED && !prefs.demo) arduino?.reconnect()
    }

    @Deprecated("Terugknop doet niets in de booth")
    override fun onBackPressed() {
        if (adminOpen) sluitBeheer()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        stopAnimaties()
        speaker.release()
        arduino?.close()
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) lastTouch = System.currentTimeMillis()
        return super.dispatchTouchEvent(ev)
    }

    private fun versie(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (_: Exception) { "?" }

    private fun laadLetters() {
        fun font(file: String, settings: String): Typeface = try {
            Typeface.Builder(assets, "fonts/$file").setFontVariationSettings(settings).build()
        } catch (_: Exception) { Typeface.DEFAULT }
        // Lettertype B "halfvet" (gekozen 2026-12-20): beter leesbaar op afstand
        serif = font("Fraunces.ttf", "'wght' 600, 'opsz' 96, 'SOFT' 0, 'WONK' 0")
        sans = font("Inter.ttf", "'wght' 500")
        sansMedium = font("Inter.ttf", "'wght' 600")
        sansBold = font("Inter.ttf", "'wght' 700")
    }

    private fun laadPakket() {
        pakket = try { Opslag.vind(this, prefs.pakket) } catch (_: Exception) { Opslag.demo(this) }
    }

    // ======================================================================
    // Arduino
    // ======================================================================

    private fun startArduino() {
        arduino?.close()
        arduino = if (prefs.demo) DemoArduino(this) else UsbArduino(this, this)
        arduino?.start()
        if (arduino?.connected != true) zetFase(Fase.VERBINDEN)
    }

    private fun stuur(cmd: String) {
        if (cmd != "HB") log.add("naar_arduino", cmd)
        arduino?.send(cmd)
    }

    private val heartbeat = object : Runnable {
        override fun run() {
            if (arduino?.connected == true) arduino?.send("HB")
            handler.postDelayed(this, 3000)
        }
    }

    override fun onArduinoConnection(connected: Boolean, info: String) {
        log.add(if (connected) "arduino_verbonden" else "arduino_weg", info)
        if (connected) {
            // Valt de tablet weg tijdens een opname, dan stopt de Arduino zelf na 15 s.
            stuur("SET WATCHDOG 15")
            if (fase == Fase.VERBINDEN || (fase == Fase.STORING && storingCode == "E2")) startcheckOfKlaar()
        } else {
            if (inSessie()) storing("E2", "Arduino niet verbonden")
            else if (fase != Fase.STORING) zetFase(Fase.VERBINDEN)
        }
        if (adminOpen) toonBeheer()
    }

    override fun onArduinoLine(line: String) {
        if (line == "PONG") { lastPong = System.currentTimeMillis(); return }
        if (!line.startsWith("RAW")) log.add("van_arduino", line)
        if (adminOpen) adminLog?.let { it.text = (line + "\n" + it.text).take(3000) }
        val parts = line.split(" ")
        val kind = parts.getOrNull(0) ?: ""
        val what = parts.getOrNull(1) ?: ""

        when {
            kind == "EVT" && what == "RECORDING" -> when (fase) {
                Fase.CAMERA_START -> opnameLoopt()
                Fase.STARTCHECK -> if (checkStap == 1) {
                    checkStap = 2
                    later(2000) { checkStap = 3; stuur("STOP") }
                }
                else -> {}
            }
            kind == "EVT" && what == "STOPPED" -> when (fase) {
                Fase.CAMERA_STOP -> sessieKlaar()
                Fase.STARTCHECK -> if (checkStap == 3) {
                    log.add("startcheck_ok")
                    zetFase(Fase.KLAAR)
                }
                else -> {}
            }
            kind == "EVT" && what == "UNEXPECTED_STOP" ->
                if (inSessie() && fase != Fase.CAMERA_STOP) storing("E3", "Camera stopte onverwacht (kaart vol of te warm?)")
            kind == "ERR" && what == "START_TIMEOUT" ->
                if (fase == Fase.CAMERA_START || fase == Fase.STARTCHECK) storing("E1", "Camera reageert niet")
            kind == "ERR" && what == "STOP_TIMEOUT" ->
                if (fase == Fase.CAMERA_STOP || fase == Fase.STARTCHECK) storing("E4", "Camera stopt niet")
            kind == "ERR" && what == "BUSY" ->
                if (fase == Fase.CAMERA_START || fase == Fase.CAMERA_STOP || fase == Fase.STARTCHECK) {
                    // Arduino is nog bezig: even later opnieuw proberen
                    val cmd = if (fase == Fase.CAMERA_STOP || checkStap == 3) "STOP" else "START"
                    later(700) { stuur(cmd) }
                }
        }
    }

    // ======================================================================
    // sessieverloop
    // ======================================================================

    private fun inSessie() = fase in setOf(
        Fase.CAMERA_START, Fase.INTRO, Fase.VRAAG, Fase.ANTWOORD, Fase.NOG_KLAAR, Fase.KLAARZITTEN,
        Fase.AFSLUITING, Fase.AFTELLEN, Fase.CAMERA_STOP
    )

    private fun zetFase(f: Fase) {
        fase = f
        faseToken++
        render()
    }

    /** Voert [block] uit na [ms], maar alleen als de fase intussen niet veranderd is. */
    private fun later(ms: Long, block: () -> Unit) {
        val t = faseToken
        handler.postDelayed({ if (t == faseToken) block() }, ms)
    }

    private fun startcheckOfKlaar() {
        if (prefs.startcheck && !prefs.demo) {
            checkStap = 1
            zetFase(Fase.STARTCHECK)
            log.add("startcheck")
            stuur("START")
            later(15000) { storing("E1", "Startcheck mislukt: camera reageert niet") }
        } else {
            zetFase(Fase.KLAAR)
        }
    }

    private fun startSessie() {
        if (fase != Fase.KLAAR) return
        if (arduino?.connected != true) { storing("E2", "Arduino niet verbonden"); return }
        laadPakket()
        log.sessie = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        log.opnameStart = 0L
        log.add("sessie_start", "pakket ${pakket.id}, ${pakket.vragen.size} vragen")
        zetVolume()
        zetFase(Fase.CAMERA_START)
        stuur("START")
        later(8000) { storing("E1", "Camera reageert niet") }
    }

    private fun opnameLoopt() {
        sessieStart = System.currentTimeMillis()
        log.opnameStart = sessieStart
        log.add("opname_bevestigd")
        zetFase(Fase.INTRO)
        log.add("intro")
        speaker.play(pakket.audio("intro"), pakket.intro) { if (fase == Fase.INTRO) stelVraag(0) }
    }

    private fun stelVraag(i: Int) {
        if (sessieTeLang()) { afsluiting(); return }
        vraag = i
        zetFase(Fase.VRAAG)
        log.add("vraag_${i + 1}", pakket.vragen[i])
        speaker.play(pakket.audio("vraag${i + 1}"), pakket.vragen[i]) { if (fase == Fase.VRAAG) antwoorden() }
    }

    private fun antwoorden() {
        lastTouch = System.currentTimeMillis()
        zetFase(Fase.ANTWOORD)
        bewaakStilte()
    }

    private fun bewaakStilte() {
        later(1000) {
            val stil = System.currentTimeMillis() - lastTouch
            when {
                sessieTeLang() -> { log.add("max_sessieduur"); afsluiting() }
                fase == Fase.ANTWOORD && stil > prefs.stilteSec * 1000L -> nogKlaar()
                fase == Fase.NOG_KLAAR && stil > prefs.nogKlaarSec * 1000L -> { log.add("geen_reactie"); afsluiting() }
                else -> bewaakStilte()
            }
        }
    }

    private fun nogKlaar() {
        zetFase(Fase.NOG_KLAAR)
        log.add("nog_klaar")
        lastTouch = System.currentTimeMillis()
        speaker.play(pakket.audio("nogklaar"), pakket.nogKlaar) {
            if (fase == Fase.NOG_KLAAR) { lastTouch = System.currentTimeMillis(); bewaakStilte() }
        }
    }

    private fun volgende() {
        if (fase != Fase.ANTWOORD && fase != Fase.NOG_KLAAR) return
        speaker.stop()
        log.add("volgende")
        if (vraag + 1 < pakket.vragen.size) klaarZitten() else afsluiting()
    }

    /** Korte pauze met 3, 2, 1 zodat iedereen weer goed kan gaan zitten. */
    private var zitRest = 0

    private fun klaarZitten() {
        zitRest = prefs.zitSec
        if (zitRest <= 0) { stelVraag(vraag + 1); return }
        zetFase(Fase.KLAARZITTEN)
        log.add("klaarzitten", "${zitRest}s")
        zitTik()
    }

    private fun zitTik() {
        later(1000) {
            zitRest--
            if (zitRest <= 0) stelVraag(vraag + 1)
            else { zitCijfer?.text = zitRest.toString(); zitCijfer?.animate()?.cancel(); zitCijfer?.let { pop(it) }; zitTik() }
        }
    }

    private fun pop(v: View) {
        v.scaleX = 1.25f; v.scaleY = 1.25f; v.alpha = 0.4f
        v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(350).start()
    }

    private fun herhaal() {
        if (fase != Fase.ANTWOORD && fase != Fase.NOG_KLAAR) return
        log.add("herhaal_${vraag + 1}")
        stelVraag(vraag)
    }

    private fun sessieTeLang() =
        sessieStart > 0 && System.currentTimeMillis() - sessieStart > prefs.maxSessieMin * 60_000L

    private fun afsluiting() {
        if (fase == Fase.AFSLUITING || fase == Fase.AFTELLEN || fase == Fase.CAMERA_STOP) return
        zetFase(Fase.AFSLUITING)
        log.add("afsluiting")
        speaker.play(pakket.audio("afsluiting"), pakket.afsluiting) { if (fase == Fase.AFSLUITING) aftellen() }
    }

    private var aftelRest = 0

    private fun aftellen() {
        aftelRest = prefs.aftelSec
        zetFase(Fase.AFTELLEN)
        tik()
    }

    private fun tik() {
        later(1000) {
            aftelRest--
            ring?.waarde = aftelRest
            if (aftelRest <= 0) stopCamera() else tik()
        }
    }

    private fun stopCamera() {
        zetFase(Fase.CAMERA_STOP)
        log.add("stop_gevraagd")
        stuur("STOP")
        later(12000) { storing("E4", "Camera stopt niet") }
    }

    private fun sessieKlaar() {
        log.add("opname_gestopt")
        log.add("sessie_einde")
        log.opnameStart = 0L
        log.sessie = ""
        sessieStart = 0L
        zetFase(Fase.KLAAR)
    }

    private fun storing(code: String, tekst: String) {
        speaker.stop()
        storingCode = code
        storingTekst = tekst
        log.add("storing_$code", tekst)
        val wasOpname = inSessie() || fase == Fase.STARTCHECK
        zetFase(Fase.STORING)
        // Probeer de camera hoe dan ook te stoppen; de Arduino drukt alleen als het lampje brandt.
        if (wasOpname && arduino?.connected == true) handler.postDelayed({ arduino?.send("STOP") }, 1500)
        log.opnameStart = 0L
        sessieStart = 0L
    }

    private fun opnieuw() {
        log.add("opnieuw_proberen")
        if (arduino?.connected == true) startcheckOfKlaar() else { arduino?.reconnect(); zetFase(Fase.VERBINDEN) }
    }

    private fun zetVolume() {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        am.setStreamVolume(AudioManager.STREAM_MUSIC, (max * prefs.volume / 100).coerceIn(1, max), 0)
    }

    // ======================================================================
    // kioskmodus
    // ======================================================================

    private fun dpm() = getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    private fun adminComp() = ComponentName(this, BoothAdminReceiver::class.java)
    private fun isOwner() = dpm().isDeviceOwnerApp(packageName)

    private fun inLockTask(): Boolean {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        return am.lockTaskModeState != android.app.ActivityManager.LOCK_TASK_MODE_NONE
    }

    private fun regelKiosk() {
        if (!isOwner()) return
        val d = dpm()
        val a = adminComp()
        try {
            d.setLockTaskPackages(a, arrayOf(packageName))
            if (Build.VERSION.SDK_INT >= 28) d.setLockTaskFeatures(a, DevicePolicyManager.LOCK_TASK_FEATURE_NONE)
            d.setKeyguardDisabled(a, true)
            d.setStatusBarDisabled(a, true)
            d.setGlobalSetting(a, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, "7")
            val home = IntentFilter(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT)
            }
            if (prefs.kiosk) d.addPersistentPreferredActivity(a, home, ComponentName(this, MainActivity::class.java))
            else d.clearPackagePersistentPreferredActivities(a, packageName)
        } catch (_: Exception) { }
        try {
            if (prefs.kiosk && !inLockTask()) startLockTask()
            if (!prefs.kiosk && inLockTask()) stopLockTask()
        } catch (_: Exception) { }
    }

    @Suppress("DEPRECATION")
    private fun verbergBalken() {
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN
            or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
    }

    /** Laat de kiosk tijdelijk los, bijvoorbeeld om Android instellingen te openen. */
    private fun openBuitenApp(intent: Intent) {
        try { if (inLockTask()) stopLockTask() } catch (_: Exception) { }
        try { startActivity(intent) } catch (_: Exception) { toast("Kan dit scherm niet openen") }
    }

    // ======================================================================
    // schermen
    // ======================================================================

    private fun px(v: Float) = v * scale
    private fun pxi(v: Float) = (v * scale).toInt()

    private fun render() {
        if (adminOpen) return
        stopAnimaties()
        ring = null
        zitCijfer = null
        val w = root.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val h = root.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        scale = minOf(w / 1280f, h / 800f)
        root.removeAllViews()

        when (fase) {
            Fase.VERBINDEN -> schermStoring(
                "Even pauze", "Roep even een\nmedewerker.",
                "De booth maakt nog geen contact met de camera.",
                "Code E2 · ${arduino?.info ?: "Arduino niet verbonden"}", knop = true)
            Fase.STARTCHECK -> schermWacht("Even geduld", "De booth wordt\nklaargezet.", "De camera maakt een korte testopname.")
            Fase.KLAAR -> schermStart()
            Fase.CAMERA_START -> schermWacht("De camera start", "Een moment…", "Zo meteen hoor je de eerste uitleg.", rec = false)
            Fase.INTRO -> schermIntro()
            Fase.VRAAG -> schermVraag()
            Fase.ANTWOORD, Fase.NOG_KLAAR -> schermAntwoord()
            Fase.KLAARZITTEN -> schermKlaarZitten()
            Fase.AFSLUITING, Fase.AFTELLEN, Fase.CAMERA_STOP -> schermAfsluiting()
            Fase.STORING -> schermStoring(
                "Even pauze", "Roep even een\nmedewerker.",
                when (storingCode) {
                    "E1" -> "De camera wil nog niet opnemen. Er gaat niets verloren."
                    "E3" -> "De camera is gestopt met opnemen."
                    "E4" -> "De camera stopt niet vanzelf."
                    else -> "De booth maakt geen contact met de camera."
                },
                "Code $storingCode · $storingTekst", knop = true)
        }
    }

    private fun tv(text: String, size: Float, color: Int, face: Typeface, lineMult: Float = 1.2f) =
        TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size))
            setTextColor(color)
            typeface = face
            includeFontPadding = false
            setLineSpacing(0f, lineMult)
        }

    private fun lp(w: Int = ViewGroup.LayoutParams.WRAP_CONTENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) =
        LinearLayout.LayoutParams(w, h)

    /** Basisopbouw: kop met logo (5x tikken = beheer), midden, voet. */
    private fun frame(rec: Boolean, mid: View, voet: View?, boog: Boolean = false) {
        if (boog) {
            val arch = View(this).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(Color.parseColor("#E7DCCB"), Color.parseColor("#D9C8AE"))
                ).apply {
                    val r = px(260f)
                    cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                }
            }
            root.addView(arch, FrameLayout.LayoutParams(pxi(520f), pxi(560f)).apply {
                gravity = Gravity.END or Gravity.TOP
                topMargin = pxi(120f)
                rightMargin = -pxi(80f)
            })
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pxi(64f), pxi(40f), pxi(64f), pxi(40f))
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val logo = tv("MEO · VIDEOBOOTH", 15f, cInk, sansBold).apply {
            letterSpacing = 0.14f
            setPadding(0, pxi(10f), pxi(60f), pxi(10f))
            setOnClickListener { logoTik() }
        }
        top.addView(logo, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (rec) top.addView(recLabel())
        col.addView(top, lp(ViewGroup.LayoutParams.MATCH_PARENT))

        val midWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(mid, lp(ViewGroup.LayoutParams.MATCH_PARENT))
        }
        col.addView(midWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (voet != null) col.addView(voet, lp(ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun recLabel(): View {
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val dot = View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(cRed) }
        }
        row.addView(dot, LinearLayout.LayoutParams(pxi(10f), pxi(10f)).apply { rightMargin = pxi(10f) })
        row.addView(tv("Camera loopt", 16f * B, cTop, sans))
        anim(0f, 1f, 1600, ValueAnimator.REVERSE) { dot.alpha = 0.35f + 0.65f * it }
        return row
    }

    private fun col(vararg views: View): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        views.forEach { addView(it, lp()) }
    }

    private fun eyebrow(text: String, color: Int = cGreen) =
        tv(text, 20f * B, color, sansBold).apply { letterSpacing = 0.02f; setPadding(0, 0, 0, pxi(14f)) }

    private fun h1(text: String) = tv(text, 76f * T, cInk, serif, 1.08f).apply { letterSpacing = -0.01f }
    private fun h2(text: String) = tv(text, 60f * T, cInk, serif, 1.15f).apply { maxWidth = pxi(1150f) }
    private fun lead(text: String) = tv(text, 24f * B, cMuted, sans, 1.5f).apply {
        maxWidth = pxi(760f * B); setPadding(0, pxi(16f), 0, 0)
    }
    private fun foot(text: String) = tv(text, 17f * B, cSoft, sans)

    private fun groeneKnop(text: String, onClick: () -> Unit): View {
        val b = tv("$text   →", 30f * B, Color.WHITE, sansBold).apply {
            gravity = Gravity.CENTER
            setPadding(pxi(54f * B), pxi(30f * B), pxi(54f * B), pxi(30f * B))
            background = GradientDrawable().apply { cornerRadius = px(999f); setColor(cGreen) }
            elevation = px(10f)
            isClickable = true
            setOnClickListener { isEnabled = false; onClick() }
        }
        drukEffect(b)
        return b
    }

    private fun ghostKnop(text: String, onClick: () -> Unit): View {
        val b = tv(text, 22f * B, cMuted, sansMedium).apply {
            gravity = Gravity.CENTER
            setPadding(pxi(30f), pxi(20f), pxi(30f), pxi(20f))
            background = GradientDrawable().apply {
                cornerRadius = px(999f); setColor(Color.TRANSPARENT); setStroke(pxi(1.5f).coerceAtLeast(1), cLine)
            }
            setOnClickListener { isEnabled = false; onClick() }
        }
        drukEffect(b)
        return b
    }

    private fun drukEffect(v: View) {
        v.setOnTouchListener { view, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(80).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            }
            false
        }
    }

    private fun rij(vararg views: View): LinearLayout = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, pxi(32f), 0, 0)
        views.forEachIndexed { i, v -> addView(v, lp().apply { if (i > 0) leftMargin = pxi(24f) }) }
    }

    private fun voortgang(klaar: Int): View {
        val row = LinearLayout(this)
        val n = pakket.vragen.size.coerceAtLeast(1)
        val segW = if (n <= 8) 42f else (420f / n).coerceAtLeast(10f)
        for (i in 0 until n) {
            row.addView(View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = px(2f); setColor(if (i < klaar) cInk else cTrack)
                }
            }, LinearLayout.LayoutParams(pxi(segW), pxi(4f).coerceAtLeast(2)).apply { if (i > 0) leftMargin = pxi(10f) })
        }
        return row
    }

    private fun voetRij(links: View, rechts: View?): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(links, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (rechts != null) addView(rechts)
    }

    /** Geluidsgolf die beweegt zolang de stem praat. */
    private fun golf(): View {
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, pxi(44f), 0, 0)
        }
        val base = floatArrayOf(14f, 26f, 38f, 22f, 32f, 16f, 28f, 12f)
        val bars = base.mapIndexed { i, hgt ->
            View(this).apply {
                background = GradientDrawable().apply { cornerRadius = px(3f); setColor(cGreen) }
            }.also { row.addView(it, LinearLayout.LayoutParams(pxi(6f), pxi(hgt)).apply { if (i > 0) leftMargin = pxi(7f) }) }
        }
        row.minimumHeight = pxi(84f)
        anim(0f, (Math.PI * 2).toFloat(), 1400, ValueAnimator.RESTART) { t ->
            bars.forEachIndexed { i, v ->
                val f = 0.45f + 0.55f * kotlin.math.abs(kotlin.math.sin(t + i * 0.9f))
                v.scaleY = f
            }
        }
        return row
    }

    private fun anim(from: Float, to: Float, ms: Long, mode: Int, onValue: (Float) -> Unit) {
        val a = ValueAnimator.ofFloat(from, to).apply {
            duration = ms
            repeatCount = ValueAnimator.INFINITE
            repeatMode = mode
            interpolator = LinearInterpolator()
            addUpdateListener { onValue(it.animatedValue as Float) }
        }
        animators.add(a)
        a.start()
    }

    private fun stopAnimaties() {
        animators.forEach { it.cancel() }
        animators.clear()
    }

    // ---- 1 start ----
    private fun schermStart() {
        val mid = col(h1(pakket.welkomTitel), lead(pakket.welkomTekst))
        mid.addView(rij(groeneKnop("Begin met de vragen") { startSessie() }), lp())
        if (pakket.toestemming.isNotBlank()) {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, pxi(20f), 0, 0) }
            val check = tv("✓", 17f * B, Color.WHITE, sansBold).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = px(7f); setColor(cGreen) }
            }
            row.addView(check, LinearLayout.LayoutParams(pxi(26f * B), pxi(26f * B)).apply { rightMargin = pxi(14f) })
            row.addView(tv(pakket.toestemming, 19f * B, cMuted, sans).apply { maxWidth = pxi(1100f) })
            mid.addView(row, lp())
        }
        frame(false, mid, foot(pakket.duur), boog = false)
    }

    // ---- 2 intro ----
    private fun schermIntro() {
        val mid = col(eyebrow("Even voorbereiden"),
            h2("Ga goed zitten. Kijk in de camera, of gewoon naar elkaar."), golf())
        frame(true, mid, voetRij(voortgang(0), foot("Daar komt de eerste vraag")))
    }

    // ---- 3 vraag wordt voorgelezen ----
    private fun schermVraag() {
        val mid = col(eyebrow("Vraag ${vraag + 1} van ${pakket.vragen.size}"), h2(pakket.vragen[vraag]), golf())
        frame(true, mid, voetRij(voortgang(vraag + 1), foot("Luister even mee…")))
    }

    // ---- 4 antwoorden ----
    private fun schermAntwoord() {
        val laatste = vraag + 1 >= pakket.vragen.size
        val mid = col(eyebrow("Vraag ${vraag + 1} van ${pakket.vragen.size}"), h2(pakket.vragen[vraag]),
            lead(if (fase == Fase.NOG_KLAAR) "Ben je klaar? Tik dan op de groene knop."
                 else if (laatste) "Neem rustig de tijd. Klaar? Dan ronden we af."
                 else "Neem rustig de tijd. Klaar? Ga door naar de volgende."))
        mid.addView(rij(
            groeneKnop(if (laatste) "Afronden" else "Volgende vraag") { volgende() },
            ghostKnop("↺  Herhaal vraag") { herhaal() }
        ), lp())
        frame(true, mid, voetRij(voortgang(vraag + 1), null))
    }

    // ---- 4b aftellen naar de volgende vraag ----
    private var zitCijfer: TextView? = null

    private fun schermKlaarZitten() {
        val tekst = col(eyebrow("Zo meteen vraag ${vraag + 2} van ${pakket.vragen.size}"), h1("Ga weer\ngoed zitten."),
            lead("De volgende vraag komt eraan."))
        val mid = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        mid.addView(tekst, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val cijfer = tv(zitRest.toString(), 220f, cGreen, serif, 1f).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, pxi(40f), 0)
        }
        zitCijfer = cijfer
        mid.addView(cijfer, LinearLayout.LayoutParams(pxi(300f), ViewGroup.LayoutParams.WRAP_CONTENT))
        frame(true, mid, voetRij(voortgang(vraag + 1), foot("Camera loopt door")))
        pop(cijfer)
    }

    // ---- 5 afsluiting ----
    private var ring: Ring? = null

    private fun schermAfsluiting() {
        val tekst = col(eyebrow("Dat was de laatste vraag"), h1(pakket.afsluitingTitel), lead("Je mag de booth nu weer verlaten."))
        val mid = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        mid.addView(tekst, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val r = Ring(this).apply {
            totaal = prefs.aftelSec
            waarde = when (fase) { Fase.AFTELLEN -> aftelRest; Fase.CAMERA_STOP -> 0; else -> prefs.aftelSec }
        }
        ring = r
        mid.addView(r, LinearLayout.LayoutParams(pxi(150f), pxi(150f)))
        val voetTekst = if (fase == Fase.CAMERA_STOP) "Opname wordt gestopt" else "Opname stopt vanzelf"
        frame(fase != Fase.CAMERA_STOP, mid, voetRij(voortgang(pakket.vragen.size), foot(voetTekst)))
    }

    // ---- wachten ----
    private fun schermWacht(boven: String, titel: String, uitleg: String, rec: Boolean = false) {
        val mid = col(eyebrow(boven), h1(titel), lead(uitleg), golf())
        frame(rec, mid, null)
    }

    // ---- 6 storing ----
    private fun schermStoring(boven: String, titel: String, uitleg: String, code: String, knop: Boolean) {
        val mid = col(eyebrow(boven, cRed), h1(titel), lead(uitleg))
        val voet = voetRij(foot(code), if (knop) tv("Medewerker: opnieuw proberen", 17f * B, cSoft, sans).apply {
            setPadding(pxi(20f), pxi(14f), 0, pxi(14f))
            setOnClickListener { opnieuw() }
        } else null)
        frame(false, mid, voet)
    }

    /** Ring met aftellen, zoals in het ontwerp. */
    private inner class Ring(ctx: Context) : View(ctx) {
        var totaal = 10
        var waarde = 10
            set(v) { field = v; invalidate() }
        private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.parseColor("#E2DACD") }
        private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = cGreen; strokeCap = Paint.Cap.ROUND }
        private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = cInk; textAlign = Paint.Align.CENTER; typeface = serif }

        override fun onDraw(c: Canvas) {
            val sw = width * 0.04f
            track.strokeWidth = sw; arc.strokeWidth = sw
            val r = RectF(sw, sw, width - sw, height - sw)
            c.drawOval(r, track)
            val frac = if (totaal > 0) waarde.coerceAtLeast(0) / totaal.toFloat() else 0f
            c.drawArc(r, -90f, 360f * frac, false, arc)
            txt.textSize = height * 0.37f
            val y = height / 2f - (txt.descent() + txt.ascent()) / 2f
            c.drawText(waarde.coerceAtLeast(0).toString(), width / 2f, y, txt)
        }
    }

    // ======================================================================
    // beheer (verborgen): 5x snel op het logo tikken, dan pincode
    // ======================================================================

    private var tikken = 0
    private var eersteTik = 0L
    private var adminLog: TextView? = null

    private fun logoTik() {
        val now = System.currentTimeMillis()
        if (now - eersteTik > 3000) { tikken = 0; eersteTik = now }
        tikken++
        if (tikken >= 5) { tikken = 0; vraagPin() }
    }

    private fun vraagPin() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "Pincode"
            textSize = 24f
        }
        val d = AlertDialog.Builder(this)
            .setTitle("Beheer")
            .setView(input)
            .setPositiveButton("Open") { _, _ ->
                if (input.text.toString() == prefs.pin) { log.add("beheer_open"); toonBeheer() }
                else toast("Onjuiste pincode")
            }
            .setNegativeButton("Annuleer", null)
            .create()
        d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        d.show()
        input.requestFocus()
    }

    private fun sluitBeheer() {
        adminOpen = false
        adminLog = null
        laadPakket()
        render()
    }

    private fun toonBeheer() {
        adminOpen = true
        stopAnimaties()
        root.removeAllViews()
        scale = minOf(root.width / 1280f, root.height / 800f).takeIf { it > 0 } ?: 1f

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pxi(48f), pxi(36f), pxi(48f), pxi(48f))
        }
        val kop = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        kop.addView(tv("Beheer", 44f, cInk, serif), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        kop.addView(knop("Terug naar de booth", cGreen, Color.WHITE) { sluitBeheer() })
        page.addView(kop)

        // status
        page.addView(sectie("Status"))
        val accu = accuTekst()
        page.addView(regel("Arduino", arduino?.info ?: "-", arduino?.connected == true))
        page.addView(regel("Booth", "fase ${fase.name.lowercase()}" + if (fase == Fase.STORING) " ($storingCode $storingTekst)" else "", fase == Fase.KLAAR))
        page.addView(regel("Kiosk", when {
            isOwner() && inLockTask() -> "aan (device owner)"
            isOwner() -> "device owner, kiosk staat uit"
            else -> "niet afgesloten: app is geen device owner (zie handleiding)"
        }, isOwner() && inLockTask()))
        page.addView(regel("Stroom", accu.first, accu.second))
        page.addView(regel("Stem", speaker.ttsStatus, !speaker.ttsStatus.startsWith("Geen")))
        page.addView(regel("Bestanden", if (Opslag.heeftToegang()) Opslag.root(this).absolutePath
            else "geen toegang tot Documents, nu in ${Opslag.root(this).absolutePath}", Opslag.heeftToegang()))
        page.addView(regel("Versie", versie(), true))

        // pakket
        page.addView(sectie("Vragenpakket"))
        val pakketten = try { Opslag.pakketten(this) } catch (_: Exception) { listOf(Opslag.demo(this)) }
        val pRow = wrapRij()
        pakketten.forEach { p ->
            val gekozen = p.id == prefs.pakket
            pRow.addView(knop("${p.naam} (${p.vragen.size})", if (gekozen) cGreen else Color.WHITE,
                if (gekozen) Color.WHITE else cInk) {
                prefs.pakket = p.id; laadPakket(); log.add("pakket_gekozen", p.id); toonBeheer()
            })
        }
        page.addView(pRow)
        page.addView(tv("Pakketten staan in ${Opslag.pakkettenMap(this).absolutePath}. Zie LEESMIJ.txt daar.", 16f, cMuted, sans)
            .apply { setPadding(0, pxi(8f), 0, 0) })

        // camera
        page.addView(sectie("Camera en Arduino"))
        val cRow = wrapRij()
        cRow.addView(knop("Startcheck nu", Color.WHITE, cInk) { sluitBeheer(); if (arduino?.connected == true) startcheckOfKlaar() })
        listOf("STATUS", "START", "STOP", "CAL", "PING").forEach { c -> cRow.addView(knop(c, Color.WHITE, cInk) { stuur(c) }) }
        cRow.addView(knop("Opnieuw verbinden", Color.WHITE, cInk) { arduino?.reconnect() })
        cRow.addView(knop(if (prefs.demo) "Demo zonder Arduino: AAN" else "Demo zonder Arduino: uit",
            if (prefs.demo) cRed else Color.WHITE, if (prefs.demo) Color.WHITE else cInk) {
            prefs.demo = !prefs.demo; log.add("demo", prefs.demo.toString()); startArduino(); toonBeheer()
        })
        cRow.addView(knop(if (prefs.startcheck) "Startcheck bij opstarten: aan" else "Startcheck bij opstarten: uit",
            Color.WHITE, cInk) { prefs.startcheck = !prefs.startcheck; toonBeheer() })
        page.addView(cRow)
        val logView = tv(log.recent.toList().takeLast(12).reversed().joinToString("\n"), 14f, cMuted, Typeface.MONOSPACE)
            .apply { setPadding(0, pxi(10f), 0, 0) }
        adminLog = logView
        page.addView(logView)

        // tijden
        page.addView(sectie("Tijden en geluid"))
        page.addView(stepper("Stilte na een vraag, dan vraagt de stem of ze klaar zijn", prefs.stilteSec, "s", 30, 600, 15) { prefs.stilteSec = it })
        page.addView(stepper("Daarna wachten tot de afsluiting", prefs.nogKlaarSec, "s", 10, 120, 5) { prefs.nogKlaarSec = it })
        page.addView(stepper("Maximale sessieduur", prefs.maxSessieMin, "min", 3, 60, 1) { prefs.maxSessieMin = it })
        page.addView(stepper("Aftellen voor de volgende vraag (0 = uit)", prefs.zitSec, "s", 0, 10, 1) { prefs.zitSec = it })
        page.addView(stepper("Aftellen na de afsluiting", prefs.aftelSec, "s", 3, 30, 1) { prefs.aftelSec = it })
        page.addView(stepper("Volume", prefs.volume, "%", 10, 100, 5) { prefs.volume = it; zetVolume() })
        val tRow = wrapRij()
        tRow.addView(knop("Test de stem", Color.WHITE, cInk) { zetVolume(); speaker.play(pakket.audio("intro"), pakket.intro) {} })
        tRow.addView(knop("Stop geluid", Color.WHITE, cInk) { speaker.stop() })
        page.addView(tRow)

        // kiosk en tablet
        page.addView(sectie("Tablet"))
        val kRow = wrapRij()
        kRow.addView(knop(if (prefs.kiosk) "Kiosk: aan" else "Kiosk: uit", Color.WHITE, cInk) {
            prefs.kiosk = !prefs.kiosk; regelKiosk(); toonBeheer()
        })
        if (Build.VERSION.SDK_INT >= 30 && !Opslag.heeftToegang()) {
            kRow.addView(knop("Toegang tot bestanden geven", cGreen, Color.WHITE) {
                openBuitenApp(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            })
        }
        kRow.addView(knop("Android instellingen", Color.WHITE, cInk) { openBuitenApp(Intent(Settings.ACTION_SETTINGS)) })
        kRow.addView(knop("Pincode wijzigen", Color.WHITE, cInk) { wijzigPin() })
        if (isOwner()) kRow.addView(knop("Device owner opheffen", Color.WHITE, cRed) { bevestigOwnerWeg() })
        page.addView(kRow)

        val scroll = ScrollView(this).apply { addView(page) }
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun sectie(t: String) = tv(t, 26f, cInk, serif).apply { setPadding(0, pxi(32f), 0, pxi(12f)) }

    private fun regel(label: String, waarde: String, ok: Boolean): View = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, pxi(4f), 0, pxi(4f))
        val dot = View(context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (ok) cGreen else Color.parseColor("#E0A030")) }
        }
        addView(dot, LinearLayout.LayoutParams(pxi(12f), pxi(12f)).apply { rightMargin = pxi(12f) })
        addView(tv(label, 18f, cInk, sansBold), LinearLayout.LayoutParams(pxi(150f), ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(tv(waarde, 18f, cMuted, sans), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun knop(t: String, bg: Int, fg: Int, onClick: () -> Unit) = tv(t, 18f, fg, sansMedium).apply {
        gravity = Gravity.CENTER
        setPadding(pxi(24f), pxi(14f), pxi(24f), pxi(14f))
        background = GradientDrawable().apply { cornerRadius = px(999f); setColor(bg); setStroke(1, cLine) }
        setOnClickListener { onClick() }
        layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /** Rij knoppen die netjes doorloopt op een volgende regel. */
    private fun wrapRij(): ViewGroup = object : ViewGroup(this) {
        val gap = pxi(12f)
        override fun onMeasure(wSpec: Int, hSpec: Int) {
            val maxW = View.MeasureSpec.getSize(wSpec)
            var x = 0; var y = 0; var rowH = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                c.measure(View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST), View.MeasureSpec.UNSPECIFIED)
                if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
                x += c.measuredWidth + gap
                rowH = maxOf(rowH, c.measuredHeight)
            }
            setMeasuredDimension(maxW, y + rowH)
        }
        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val maxW = r - l
            var x = 0; var y = 0; var rowH = 0
            for (i in 0 until childCount) {
                val c = getChildAt(i)
                if (x > 0 && x + c.measuredWidth > maxW) { x = 0; y += rowH + gap; rowH = 0 }
                c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
                x += c.measuredWidth + gap
                rowH = maxOf(rowH, c.measuredHeight)
            }
        }
    }

    private fun stepper(label: String, start: Int, eenheid: String, min: Int, max: Int, stap: Int, save: (Int) -> Unit): View {
        var v = start
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, pxi(6f), 0, pxi(6f)) }
        val waarde = tv("$v $eenheid", 20f, cInk, sansBold).apply { gravity = Gravity.CENTER }
        row.addView(tv(label, 18f, cMuted, sans), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(knop("−", Color.WHITE, cInk) { v = (v - stap).coerceAtLeast(min); waarde.text = "$v $eenheid"; save(v) })
        row.addView(waarde, LinearLayout.LayoutParams(pxi(120f), ViewGroup.LayoutParams.WRAP_CONTENT))
        row.addView(knop("+", Color.WHITE, cInk) { v = (v + stap).coerceAtMost(max); waarde.text = "$v $eenheid"; save(v) })
        return row
    }

    private fun wijzigPin() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "Nieuwe pincode (minstens 4 cijfers)"
        }
        AlertDialog.Builder(this).setTitle("Pincode wijzigen").setView(input)
            .setPositiveButton("Opslaan") { _, _ ->
                val p = input.text.toString()
                if (p.length >= 4) { prefs.pin = p; toast("Pincode gewijzigd") } else toast("Minstens 4 cijfers")
            }
            .setNegativeButton("Annuleer", null).show()
    }

    private fun bevestigOwnerWeg() {
        AlertDialog.Builder(this).setTitle("Device owner opheffen?")
            .setMessage("De kiosk werkt daarna niet meer tot je de tablet opnieuw inricht. Alleen doen als je de app wilt verwijderen.")
            .setPositiveButton("Opheffen") { _, _ ->
                try {
                    if (inLockTask()) stopLockTask()
                    val d = dpm()
                    d.clearPackagePersistentPreferredActivities(adminComp(), packageName)
                    d.setStatusBarDisabled(adminComp(), false)
                    d.setKeyguardDisabled(adminComp(), false)
                    @Suppress("DEPRECATION") d.clearDeviceOwnerApp(packageName)
                    log.add("device_owner_opgeheven")
                } catch (e: Exception) { toast("Mislukt: ${e.message}") }
                toonBeheer()
            }
            .setNegativeButton("Annuleer", null).show()
    }

    private fun accuTekst(): Pair<String, Boolean> {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return "onbekend" to false
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val laadt = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val pct = if (level >= 0) level * 100 / sc else -1
        return "accu $pct%, ${if (laadt) "laadt" else "laadt NIET"}" to laadt
    }

    private fun toast(t: String) = android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_SHORT).show()
}
