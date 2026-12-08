package com.musewatch

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.util.Log
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.chaquo.python.Python
import com.musewatch.Bubbles.Kind
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Muse on the watch, laid out like Meta's own watch app: the avatar full body with two round
 * buttons (conversation, mic); swipe left for the conversation in bubbles, with the keyboard,
 * a small avatar and the mic at the bottom. Swipe right goes back; long-press pairs again.
 *
 * The SDK token is too long to type on a watch, so it arrives once over adb:
 *   adb shell am start -n com.musewatch/.MainActivity --es sdk_token mgst_...
 */
class MainActivity : Activity() {

    companion object {
        /** Boolean extra: open listening (the tile sets it; the home key sends ACTION_ASSIST). */
        const val EXTRA_LISTEN = "listen"
        /** True while the screen owns the mic or Muse is still talking: Hey Muse stays off. */
        @Volatile var micBusy = false
        private const val TAG = "MuseUI"
        private const val SAMPLE_RATE = 16_000
        // send_voice takes up to 2 MiB of WAV: 16-bit mono at 16 kHz is ~65 s.
        private const val MAX_PCM_BYTES = SAMPLE_RATE * 2 * 60
        private const val AVATAR_CHECK_MS = 5 * 60_000L
        private const val AVATAR_RETRY_MS = 30_000L
        private const val SILENCE_LEVEL = 0.08f // loudness() of a quiet room is ~0.01-0.03
        private const val END_SILENCE_BYTES = SAMPLE_RATE * 2 * 6 / 5 // 1.2 s quiet after speech: done
        private const val FIRST_WAIT_BYTES = SAMPLE_RATE * 2 * 8      // nobody spoke within 8 s
        private const val FOLLOW_UP_WAIT_BYTES = SAMPLE_RATE * 2 * 5  // after a reply, wait 5 s for more
        private const val BUTTONS_MS = 5_000L // the original hides its buttons after ~5 s
        private const val HISTORY_MAX = 60
        private const val PAGE_MS = 250L
        private const val MAX_AUTO_TURNS = 2
        // Full-body framing measured on Meta's watch app (head at y≈27, feet at y≈451 of 480);
        // the identity's display_crop is for the phone call screen and cuts off the legs.
        private val BODY_CROP = floatArrayOf(0.5f, 0.518f, 1.277f)
        /** First word of Muse's English steps → Portuguese, when no specific phrase above matched. */
        private val VERBS = mapOf(
            listOf("sharing", "telling", "explaining") to "💡 Compartilhando",
            listOf("making", "creating", "building", "drawing", "designing") to "✨ Criando",
            listOf("checking", "verifying", "reviewing", "inspecting") to "🔍 Verificando",
            listOf("looking", "finding", "browsing", "researching") to "🔎 Pesquisando",
            listOf("reading", "opening") to "📖 Lendo",
            listOf("writing", "drafting", "editing", "composing") to "✍️ Escrevendo",
            listOf("sending", "posting", "replying") to "📤 Enviando",
            listOf("getting", "fetching", "loading", "downloading", "pulling") to "⏳ Buscando",
            listOf("calculating", "computing", "counting", "measuring") to "🧮 Calculando",
            listOf("planning", "organizing", "scheduling") to "🗓️ Organizando",
            listOf("analyzing", "analysing", "comparing", "evaluating") to "🧐 Analisando",
            listOf("translating") to "🌐 Traduzindo",
            listOf("summarizing", "summarising") to "📝 Resumindo",
            listOf("saving", "remembering", "storing", "updating") to "💾 Salvando",
            listOf("setting", "configuring", "adjusting") to "⚙️ Ajustando",
            listOf("playing") to "▶️ Tocando",
            listOf("running", "executing", "processing") to "⚙️ Processando",
        )
    }

    private val permissions = arrayOf(
        "android.permission.BLUETOOTH_ADVERTISE",
        "android.permission.BLUETOOTH_CONNECT",
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.BODY_SENSORS",
        "android.permission.health.READ_HEART_RATE",
        "android.permission.ACTIVITY_RECOGNITION",
        "android.permission.RECORD_AUDIO",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
    )
    private val bluetooth = permissions.take(2)

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var px: Px
    private lateinit var mainPage: FrameLayout
    private lateinit var chatPage: FrameLayout
    private lateinit var body: AvatarView
    private lateinit var mini: AvatarView
    private lateinit var statusView: TextView
    private lateinit var chatButton: RoundButton
    private lateinit var micButton: RoundButton
    private lateinit var leftButton: RoundButton
    private lateinit var rightButton: RoundButton
    private lateinit var downButton: RoundButton
    private lateinit var scroll: ScrollView
    private lateinit var list: LinearLayout
    private lateinit var input: EditText
    private lateinit var tts: TextToSpeech
    private lateinit var swipe: GestureDetector
    private val avatarDir by lazy { File(filesDir, "avatar") }
    private val historyFile by lazy { File(filesDir, "chat.json") }

    private var mode = Mode.IDLE
    private var player: MediaPlayer? = null
    @Volatile private var recording = false
    @Volatile private var cancelled = false
    private var resumed = false
    private var paired = false
    private var online = false
    private var muse = "Muse"
    private var clips = mapOf<String, String>()
    private var light = setOf<String>() // clips on a white backdrop, cut out when drawn
    private var wokeUp = false
    private var greeting = false // the one-shot waking clip is on: let it finish
    private var syncing = false
    private var nextSync = 0L
    private var listenOnOpen = false // opened by the home key or Hey Muse: start listening at once
    private var onChat = false
    private var listening: TextView? = null // "Ouvindo…", then the user's own words
    private var lastAction = ""
    private var autoTurns = 0 // listens in a row nobody tapped for; capped so room noise can't loop

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true) // Hey Muse opens it with the screen off
        setTurnScreenOn(true)
        saveTokenFrom(intent)
        listenOnOpen = isAssist(intent)
        onChat = listenOnOpen
        px = Px(resources.displayMetrics.widthPixels)

        // Square box of `size` px (on the 480 screen) centred at (cx, cy).
        fun at(size: Int, cx: Int, cy: Int) = LayoutParams(px(size), px(size)).apply {
            leftMargin = px(cx - size / 2); topMargin = px(cy - size / 2)
        }

        // -- Main page: the avatar full body, buttons that fade away ----------------------
        body = AvatarView(this).apply { onFinished = { greeting = false; refresh() } }
        chatButton = RoundButton(this, Icon.CHAT, px).apply { setOnClickListener { showPage(true) } }
        micButton = RoundButton(this, Icon.MIC, px).apply { setOnClickListener { showPage(true); talk() } }
        mainPage = FrameLayout(this).apply {
            addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(chatButton, at(70, 135, 412))
            addView(micButton, at(70, 345, 412))
            setOnClickListener { if (mode == Mode.PAIRING) startPairing() else showButtons() }
            setOnLongClickListener { startPairing(); true }
        }

        // -- Conversation page --------------------------------------------------------------
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(25), px(56), px(27), px(124))
        }
        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = true // drawn curved along the round screen
            isFocusableInTouchMode = true // the rotary crown scrolls the focused view
            defaultFocusHighlightEnabled = false // after the crown or keyboard it greyed the whole page
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(list)
            setOnScrollChangeListener { _, _, _, _, _ -> updateDown() }
        }
        mini = AvatarView(this).apply {
            cutBlack = true // chat bubbles scroll behind it
            setOnClickListener { showPage(false) }
        }
        // Text dims under the clock edge and behind the bottom bar, as in the original.
        fun shade(top: Int, height: Int, dark: GradientDrawable.Orientation) = View(this).apply {
            background = GradientDrawable(dark, intArrayOf(0xE6000000.toInt(), 0x00000000))
        } to LayoutParams(LayoutParams.MATCH_PARENT, px(height)).apply { topMargin = px(top) }
        leftButton = RoundButton(this, Icon.KEYBOARD, px).apply {
            setOnClickListener { if (mode == Mode.LISTENING) cancelListening() else typeMessage() }
        }
        rightButton = RoundButton(this, Icon.MIC, px).apply {
            setOnClickListener {
                when (mode) {
                    Mode.LISTENING -> recording = false // the recorder thread sends what it has
                    Mode.THINKING -> Unit
                    Mode.SPEAKING -> { stopVoice(); setMode(Mode.IDLE); talk() }
                    else -> talk()
                }
            }
        }
        downButton = RoundButton(this, Icon.DOWN, px).apply {
            visibility = View.GONE
            setOnClickListener { scrollToEnd() }
        }
        chatPage = FrameLayout(this).apply {
            addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            shade(0, 90, GradientDrawable.Orientation.TOP_BOTTOM).let { addView(it.first, it.second) }
            shade(330, 150, GradientDrawable.Orientation.BOTTOM_TOP).let { addView(it.first, it.second) }
            addView(leftButton, at(70, 135, 412))
            addView(mini, LayoutParams(px(92), px(92)).apply { leftMargin = px(194); topMargin = px(388) })
            addView(rightButton, at(70, 345, 412))
            addView(downButton, at(62, 240, 435))
        }
        (if (onChat) mainPage else chatPage).visibility = View.GONE

        statusView = TextView(this).apply {
            gravity = Gravity.CENTER; textSize = 13f; setTextColor(0xCCFFFFFF.toInt())
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
        }
        // Off-screen field the keyboard types into; the conversation shows what was sent.
        input = EditText(this).apply {
            alpha = 0f
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            setOnEditorActionListener { _, action, event ->
                val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_UP
                if (action == EditorInfo.IME_ACTION_SEND || action == EditorInfo.IME_ACTION_DONE || enter) {
                    val typed = text.toString()
                    setText("")
                    getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(windowToken, 0)
                    scroll.requestFocus()
                    sendText(typed)
                    true
                } else false
            }
        }

        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(input, LayoutParams(1, 1))
            addView(mainPage, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(chatPage, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            addView(statusView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                topMargin = px(40); leftMargin = px(90); rightMargin = px(90)
            })
        })

        swipe = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null || abs(e2.x - e1.x) < px(70) || abs(vx) < abs(vy) * 1.5f) return false
                when {
                    vx < 0 && !onChat -> showPage(true)
                    vx > 0 && onChat -> showPage(false)
                    vx > 0 -> finish() // swipe-to-dismiss is off in the theme so pages can swipe
                    else -> return false
                }
                return true
            }
        })

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) tts.language = Locale("pt", "BR")
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) = ui.post { doneSpeaking() }.let {}
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = onDone(id)
        })

        loadHistory()
        loadAvatar()
        requestPermissions(permissions, 1)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        swipe.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (onChat) showPage(false) else @Suppress("DEPRECATION") super.onBackPressed()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        saveTokenFrom(intent)
        if (isAssist(intent)) {
            showPage(true)
            if (mode == Mode.IDLE) listenOnOpen = true
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(requestCode, perms, results)
        if (bluetooth.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            startForegroundService(Intent(this, MuseService::class.java))
        } else {
            statusView.text = "Preciso da permissão de Bluetooth"
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        micBusy = true
        if (MuseService.running) startService(Intent(this, MuseService::class.java).setAction(MuseService.ACTION_PROMOTE))
        nextSync = 0L // check for a new avatar every time the app comes up
        if (onChat) { scroll.requestFocus(); scrollToEnd() } else showButtons()
        ui.post(object : Runnable {
            override fun run() {
                poll()
                ui.postDelayed(this, 1000)
            }
        })
    }

    override fun onPause() {
        resumed = false
        micBusy = mode != Mode.IDLE
        ui.removeCallbacksAndMessages(null)
        recording = false // leaving the screen ends the recording; what was said is still sent
        // Muse keeps talking with the screen dimmed, as an assistant should.
        body.stop()
        mini.stop()
        greeting = false
        super.onPause()
    }

    override fun onDestroy() {
        stopVoice()
        tts.shutdown()
        super.onDestroy()
    }

    // -- State ----------------------------------------------------------------

    private fun poll() {
        if (!MuseService.running) return
        val py = Python.getInstance().getModule("watch_main")
        paired = py.callAttr("is_paired").toBoolean()
        online = paired && py.callAttr("connected").toBoolean()
        if (online) {
            py.callAttr("muse_name").toString().takeIf { it.isNotBlank() }?.let { muse = it }
            if (!syncing && SystemClock.elapsedRealtime() >= nextSync) syncAvatar()
        }
        refresh()
        if (listenOnOpen && online && mode == Mode.IDLE) {
            listenOnOpen = false
            showPage(true)
            talk()
        }
    }

    private fun setMode(m: Mode) {
        mode = m
        micBusy = resumed || m != Mode.IDLE
        if (m == Mode.IDLE || m == Mode.PAIRING) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        refresh()
    }

    private fun refresh() {
        if (!paired && mode == Mode.IDLE) mode = Mode.PAIRING
        if (paired && mode == Mode.PAIRING) mode = Mode.IDLE
        statusView.text = when {
            mode == Mode.PAIRING -> if (MuseService.running) MuseService.status else "Toque para parear"
            !online && mode == Mode.IDLE -> "Conectando…"
            else -> "" // at rest the avatar speaks for itself
        }
        val listen = mode == Mode.LISTENING
        leftButton.icon = if (listen) Icon.CLOSE else Icon.KEYBOARD
        rightButton.icon = if (listen) Icon.SEND else Icon.MIC
        rightButton.alpha = if (mode == Mode.THINKING) 0.45f else 1f
        // Only the page on screen plays its clip: one video decoder at a time.
        if (onChat) {
            body.stop()
            greeting = false
            mini.circle = mode == Mode.THINKING // the round "working" badge
            play(mini, if (mode == Mode.THINKING) "working" else "call_idle")
        } else {
            mini.stop()
            play(body, when {
                mode == Mode.THINKING -> "working"
                !online && mode == Mode.IDLE -> "connecting"
                !wokeUp -> "waking" // the zoomed-in hello the original opens with
                else -> "call_idle"
            })
        }
    }

    /** Plays [wanted], else the full body, else the square idle clip. */
    private fun play(view: AvatarView, wanted: String) {
        if (view === body && greeting) return
        val name = listOf(wanted, "call_idle", "idle").first { clips.containsKey(it) || it == "idle" }
        val path = clips[name] ?: return
        if (name == "waking") { wokeUp = true; greeting = true }
        view.play(name, path, loop = name != "waking", crop = if (name == "call_idle") BODY_CROP else null,
            whiteBackdrop = name in light)
    }

    private fun showPage(chat: Boolean) {
        if (chat == onChat) return
        onChat = chat
        val w = window.decorView.width.toFloat()
        val (show, hide) = if (chat) chatPage to mainPage else mainPage to chatPage
        show.visibility = View.VISIBLE
        show.translationX = if (chat) w else -w
        show.animate().translationX(0f).setDuration(PAGE_MS).start()
        hide.animate().translationX(if (chat) -w else w).setDuration(PAGE_MS).withEndAction {
            hide.visibility = View.GONE
            hide.translationX = 0f
        }.start()
        if (chat) { scroll.requestFocus(); scrollToEnd() } else showButtons()
        refresh()
    }

    private val hideButtons = Runnable {
        for (b in listOf(chatButton, micButton)) {
            b.animate().alpha(0f).setDuration(300).withEndAction { b.visibility = View.INVISIBLE }.start()
        }
    }

    private fun showButtons() {
        for (b in listOf(chatButton, micButton)) {
            b.visibility = View.VISIBLE
            b.animate().alpha(1f).setDuration(200).start()
        }
        ui.removeCallbacks(hideButtons)
        ui.postDelayed(hideButtons, BUTTONS_MS)
    }

    // -- Avatar ---------------------------------------------------------------

    private fun loadAvatar() {
        val manifest = try {
            JSONObject(File(avatarDir, "avatar.json").readText())
        } catch (e: Exception) {
            return
        }
        val found = manifest.optJSONObject("clips") ?: return
        clips = found.keys().asSequence().map { it to found.getString(it) }.filter { File(it.second).exists() }.toMap()
        // Older manifests didn't list them: every clip but the full body came light-only then.
        light = manifest.optJSONArray("light")?.let { names -> (0 until names.length()).map { names.getString(it) }.toSet() }
            ?: (clips.keys - "call_idle")
        manifest.optString("name").takeIf { it.isNotBlank() }?.let { muse = it }
        val idle = clips["idle"]
        val face = MuseFace.file(this)
        if (idle != null && (!face.exists() || face.lastModified() < File(idle).lastModified())) {
            thread(name = "muse-face") { MuseFace.refresh(applicationContext, idle) }
        }
        body.stop()
        mini.stop()
        greeting = false
    }

    private fun syncAvatar() {
        syncing = true
        thread(name = "muse-avatar") {
            var failed = false
            val changed = try {
                Python.getInstance().getModule("watch_main")
                    .callAttr("sync_avatar", avatarDir.absolutePath).toBoolean()
            } catch (e: Exception) {
                failed = true // offline, or a new avatar still rendering: ask again soon
                false
            }
            ui.post {
                syncing = false
                // A check is one small request; clips download only when the avatar changed.
                nextSync = SystemClock.elapsedRealtime() + if (failed) AVATAR_RETRY_MS else AVATAR_CHECK_MS
                if (changed) { loadAvatar(); refresh() }
            }
        }
    }

    // -- Conversation ---------------------------------------------------------

    private fun addRow(kind: Kind, text: String): TextView {
        val row = Bubbles.make(this, kind, text, px).apply { tag = kind }
        list.addView(row)
        while (list.childCount > HISTORY_MAX) list.removeViewAt(0)
        if (kind != Kind.LISTENING) saveHistory()
        // Scroll once the new row has its place: a long reply opens at its first line, under the
        // question, like the original; anything else shows the end.
        list.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
                list.removeOnLayoutChangeListener(this)
                val end = list.height - scroll.height
                if (kind == Kind.MUSE) scroll.post {
                    scroll.smoothScrollTo(0, minOf(row.top - px(133), end).coerceAtLeast(0))
                    scroll.postDelayed({ updateDown() }, 300)
                } else scrollToEnd()
            }
        })
        return row
    }

    /** A gray line in the conversation, not sent to Muse. */
    private fun note(text: String) = addRow(Kind.ACTION, text)

    /** What Muse is doing for the request, like "❤️ Verificando batimento". */
    private fun action(text: String) {
        val line = describe(text) ?: return
        if (line == lastAction) return
        lastAction = line
        note(line)
    }

    /** Muse reports its steps in English ("Sharing location"); the usual ones read in Portuguese. */
    private fun describe(text: String): String? {
        val s = text.lowercase()
        if (s.startsWith("is ") || s in setOf("online", "idle", "working", "responding", "thinking")) return null
        return listOf(
            listOf("heart", "batim") to "❤️ Verificando batimento",
            listOf("step", "passo") to "👟 Contando passos",
            listOf("batter", "bateria") to "🔋 Verificando bateria",
            listOf("locat", "locali") to "📍 Verificando localização",
            listOf("timer") to "⏱️ Criando timer",
            listOf("alarm") to "⏰ Criando alarme",
            listOf("creating image", "generat", "criando imagem") to "🎨 Criando imagem",
            listOf("image", "imagem", "picture", "photo", "foto") to "🖼️ Mostrando imagem",
            listOf("making something", "creating", "criando") to "✨ Criando algo",
            listOf("messag", "mensag") to "💬 Enviando mensagem",
            listOf("search", "pesquis", "web") to "🔎 Pesquisando",
            listOf("weather", "clima") to "🌤️ Vendo o clima",
        ).firstOrNull { (keys, _) -> keys.any { it in s } }?.second
            ?: VERBS.entries.firstOrNull { (verbs, _) -> verbs.any { s.startsWith(it) } }?.value
            // Any other English step ("Doing something") would be unreadable here.
            ?: if (s.substringBefore(' ').endsWith("ing")) "⏳ Trabalhando" else text
    }

    private fun scrollToEnd() = scroll.post { scroll.smoothScrollTo(0, list.height); updateDown() }

    /** Away from the end, the "↓" button takes the bottom bar's place, as in the original. */
    private fun updateDown() {
        val atEnd = list.height - scroll.scrollY - scroll.height <= px(120)
        downButton.visibility = if (atEnd) View.GONE else View.VISIBLE
        for (v in listOf(leftButton, mini, rightButton)) v.visibility = if (atEnd) View.VISIBLE else View.INVISIBLE
    }

    private fun saveHistory() {
        val rows = JSONArray()
        for (i in 0 until list.childCount) {
            val row = list.getChildAt(i) as TextView
            val kind = row.tag as Kind
            if (kind != Kind.LISTENING) rows.put(JSONObject().put("k", kind.name).put("t", row.text.toString()))
        }
        try { historyFile.writeText(rows.toString()) } catch (e: Exception) { Log.w(TAG, "history", e) }
    }

    private fun loadHistory() {
        val rows = try { JSONArray(historyFile.readText()) } catch (e: Exception) { return }
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val kind = runCatching { Kind.valueOf(row.optString("k")) }.getOrNull() ?: continue
            // Steps saved by older versions may still be in English.
            val saved = row.optString("t")
            val text = if (kind == Kind.ACTION) describe(saved) ?: continue else saved
            list.addView(Bubbles.make(this, kind, text, px).apply { tag = kind })
        }
    }

    /** Muse's progress on the request in flight, called from Python (watch_main._report). */
    inner class Progress {
        fun heard(text: String) {
            ui.post { listening?.let { it.text = text; saveHistory() } }
        }

        fun status(code: String, text: String) {
            ui.post { action(text) }
        }
    }

    // -- Talk -----------------------------------------------------------------

    private fun talk() {
        when {
            mode == Mode.PAIRING -> startPairing()
            mode != Mode.IDLE -> Unit
            !online -> note("Ainda conectando à $muse…")
            checkSelfPermission("android.permission.RECORD_AUDIO") != PackageManager.PERMISSION_GRANTED ->
                note("Preciso da permissão do microfone")
            else -> record(followUp = false)
        }
    }

    private fun typeMessage() {
        if (mode == Mode.LISTENING || mode == Mode.THINKING) return
        input.setText("")
        input.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun sendText(typed: String) {
        val text = typed.trim()
        if (text.isEmpty()) return
        if (!online) { note("Ainda conectando à $muse…"); return }
        if (mode == Mode.SPEAKING) stopVoice()
        if (mode == Mode.LISTENING || mode == Mode.THINKING) return
        addRow(Kind.ME, text)
        lastAction = ""
        setMode(Mode.THINKING)
        thread(name = "muse-text") {
            val result = runCatching { ask("ask_text", text) }
            // Typed questions get a text-only reply: nothing to speak.
            ui.post { result.fold({ answer(it.first, null) }, { failed(it) }) }
        }
    }

    /** After Muse's reply: listen again for a few seconds, so the talk goes on without a tap. */
    private fun doneSpeaking() {
        if (mode != Mode.SPEAKING) return
        stopVoice()
        setMode(Mode.IDLE)
        if (resumed && online && onChat && autoTurns < MAX_AUTO_TURNS &&
            checkSelfPermission("android.permission.RECORD_AUDIO") == PackageManager.PERMISSION_GRANTED) {
            record(followUp = true)
        }
    }

    private fun isAssist(intent: Intent?) =
        intent?.action == Intent.ACTION_ASSIST || intent?.action == Intent.ACTION_VOICE_COMMAND ||
            intent?.getBooleanExtra(EXTRA_LISTEN, false) == true

    private fun startPairing() {
        startService(Intent(this, MuseService::class.java).setAction(MuseService.ACTION_PAIR))
    }

    private fun cancelListening() {
        cancelled = true
        recording = false
    }

    private fun dropListening() {
        listening?.let { list.removeView(it) }
        listening = null
        updateDown()
    }

    @SuppressLint("MissingPermission") // checked in talk() / doneSpeaking()
    private fun record(followUp: Boolean) {
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, SAMPLE_RATE),
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            note("Não consegui abrir o microfone")
            return
        }
        autoTurns = if (followUp) autoTurns + 1 else 0
        recording = true
        cancelled = false
        lastAction = ""
        listening = addRow(Kind.LISTENING, "Ouvindo…")
        setMode(Mode.LISTENING)

        thread(name = "muse-mic") {
            val pcm = ByteArrayOutputStream()
            val buffer = ByteArray(minBuffer)
            var heard = false
            var quiet = 0 // bytes since the last loud frame
            val waitBytes = if (followUp) FOLLOW_UP_WAIT_BYTES else FIRST_WAIT_BYTES
            recorder.startRecording()
            // Ends on ↑, X, 1.2 s of quiet after speech, or nobody speaking at all.
            while (recording && pcm.size() < MAX_PCM_BYTES) {
                val n = recorder.read(buffer, 0, buffer.size)
                if (n <= 0) continue
                pcm.write(buffer, 0, n)
                if (loudness(buffer, n) >= SILENCE_LEVEL) { heard = true; quiet = 0 } else quiet += n
                if (if (heard) quiet >= END_SILENCE_BYTES else pcm.size() >= waitBytes) break
            }
            recorder.stop()
            recorder.release()
            recording = false

            // Cancelled, or never louder than room noise: nothing goes to Muse.
            if (cancelled || !heard) {
                ui.post {
                    dropListening()
                    if (!heard && !followUp && !cancelled) note("Não ouvi nada")
                    if (mode == Mode.LISTENING) setMode(Mode.IDLE)
                }
                return@thread
            }
            ui.post {
                // The user's bubble until Muse sends back what it understood.
                listening?.apply { text = "🎤"; setTextColor(Color.WHITE); tag = Kind.ME }
                saveHistory()
                setMode(Mode.THINKING)
            }
            val result = runCatching { ask("ask_voice", pcm.toByteArray(), SAMPLE_RATE) }
            ui.post { result.fold({ answer(it.first, it.second) }, { failed(it) }) }
        }
    }

    /** [reply text, reply message ids] from watch_main; blocks. */
    private fun ask(method: String, vararg args: Any): Pair<String, String> {
        val answer = Python.getInstance().getModule("watch_main").callAttr(method, *args, Progress()).asList()
        return answer[0].toString() to answer[1].toString()
    }

    private fun failed(e: Throwable) {
        listening = null
        note("⚠️ " + (e.message?.lineSequence()?.lastOrNull { it.isNotBlank() } ?: "Erro ao falar com a $muse"))
        setMode(Mode.IDLE)
    }

    private fun answer(text: String, ids: String?) {
        listening = null
        addRow(Kind.MUSE, text)
        if (ids == null) {
            setMode(Mode.IDLE)
            return
        }
        // Still THINKING until Muse's own voice starts; the reply is already on screen.
        lateinit var voice: StreamingVoice
        voice = StreamingVoice { ui.post { if (mode == Mode.THINKING) playVoice(voice, text) } }
        thread(name = "muse-voice") {
            try {
                if (ids.isNotBlank()) {
                    Python.getInstance().getModule("watch_main").callAttr("stream_tts", ids, voice)
                }
            } catch (e: Exception) {
                // reported below if nothing at all arrived
            }
            voice.end()
            if (voice.received == 0) ui.post { if (mode == Mode.THINKING) speakFallback(text) }
        }
    }

    private fun playVoice(voice: StreamingVoice, text: String) {
        setMode(Mode.SPEAKING)
        player = MediaPlayer().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            setOnPreparedListener { it.start() }
            setOnCompletionListener { doneSpeaking() }
            setOnErrorListener { _, _, _ -> stopVoice(); speakFallback(text); true }
            try {
                setDataSource(voice)
                prepareAsync()
            } catch (e: Exception) {
                stopVoice()
                speakFallback(text)
            }
        }
    }

    /** The watch's own voice, if Muse's voice endpoint fails. */
    private fun speakFallback(text: String) {
        setMode(Mode.SPEAKING)
        val plain = text.replace(Regex("[*_#`>]+"), "")
        if (tts.speak(plain, TextToSpeech.QUEUE_FLUSH, null, "reply") != TextToSpeech.SUCCESS) setMode(Mode.IDLE)
    }

    private fun stopVoice() {
        player?.release()
        player = null
        tts.stop()
    }

    /** RMS of 16-bit little-endian PCM, scaled to 0..1. */
    private fun loudness(buf: ByteArray, n: Int): Float {
        var sum = 0.0
        var i = 0
        while (i + 1 < n) {
            val s = ((buf[i + 1].toInt() shl 8) or (buf[i].toInt() and 0xFF)).toShort().toDouble()
            sum += s * s
            i += 2
        }
        val rms = sqrt(sum / maxOf(1, n / 2))
        return (rms / 6000.0).toFloat().coerceIn(0f, 1f)
    }

    private fun saveTokenFrom(intent: Intent?) {
        val token = intent?.getStringExtra("sdk_token")?.trim() ?: return
        // Same place the SDK's config.sdk_token() reads; it validates the format on use.
        val dir = File(filesDir, "musegadget").apply { mkdirs() }
        File(dir, "sdk_token").writeText(token)
        intent.removeExtra("sdk_token")
    }
}
