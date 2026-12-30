package dev.mxd.engine.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.InputType
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import dev.mxd.engine.R
import dev.mxd.engine.core.Settings
import dev.mxd.engine.core.TerminalLink
import java.util.concurrent.Executors

/** One terminal that outlives the screen showing it, so switching tabs keeps the session. */
class TerminalSession(val title: String, private val open: () -> TerminalLink) {
    private val io = Executors.newSingleThreadExecutor()
    val emulator = TermEmulator(80, 24) { send(it) }
    @Volatile var onChange: () -> Unit = {}
    @Volatile var closed = false; private set
    @Volatile private var link: TerminalLink? = null
    private var size = 80 to 24

    init {
        Thread({
            try {
                val l = open()
                if (closed) { l.close(); return@Thread }
                link = l
                synchronized(emulator) { l.resize(size.first, size.second) }
                val buf = ByteArray(16384)
                while (true) {
                    val n = l.input.read(buf)
                    if (n < 0) break
                    synchronized(emulator) { emulator.write(buf, n) }
                    onChange()
                }
                print("\r\n[Session ended]\r\n")
            } catch (e: Exception) {
                if (!closed) print("\r\n[${e.message ?: "Connection lost"}]\r\n")
            }
            closed = true
            onChange()
        }, "terminal").start()
    }

    private fun print(s: String) = synchronized(emulator) { emulator.write(s.toByteArray()) }
    fun send(s: String) { if (!closed) io.execute { runCatching { link?.send(s.toByteArray()) } } }
    fun resize(cols: Int, rows: Int) {
        if (size == cols to rows) return
        synchronized(emulator) { emulator.resize(cols, rows); size = cols to rows }
        io.execute { runCatching { link?.resize(cols, rows) } }
    }
    fun close() { closed = true; io.execute { runCatching { link?.close() } }; io.shutdown() }
}

@SuppressLint("ViewConstructor")
class TerminalView(context: Context, private val session: TerminalSession, private val settings: Settings) : View(context) {
    private val density = resources.displayMetrics.density
    private var textDp = settings.terminalSize
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = resources.getFont(R.font.jetbrains_mono_nerd); textSize = textDp * density }
    private var cw = 1f
    private var chh = 1f
    private var scroll = 0f
    /** Set by the Ctrl key in the key bar; applies to the next key. */
    var ctrl = false
    var alt = false
    var onCtrlUsed: () -> Unit = {}
    private val padX = 6 * density
    private val padY = 4 * density

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        session.onChange = { postInvalidateOnAnimation() }
        contentDescription = "Terminal"
        keepScreenOn = settings.terminalAwake
    }

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            requestFocus()
            context.getSystemService(InputMethodManager::class.java).showSoftInput(this@TerminalView, 0)
            return true
        }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
            val max = synchronized(session.emulator) { session.emulator.history.size }
            scroll = (scroll - dy / chh).coerceIn(0f, max.toFloat())
            invalidate()
            return true
        }
        override fun onLongPress(e: MotionEvent) = paste()
    })
    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            textDp = (textDp * d.scaleFactor).coerceIn(MIN, MAX)
            paint.textSize = textDp * density
            fit()
            return true
        }

        override fun onScaleEnd(d: ScaleGestureDetector) { settings.terminalSize = textDp }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        scale.onTouchEvent(e)
        if (!scale.isInProgress) gestures.onTouchEvent(e)
        return true
    }

    /** Takes over what was changed in the terminal's settings. */
    fun applySettings() {
        textDp = settings.terminalSize
        paint.textSize = textDp * density
        keepScreenOn = settings.terminalAwake
        fit()
    }

    fun paste() {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return
        val t = clip.getItemAt(0).coerceToText(context).toString().replace("\r\n", "\n").replace('\n', '\r')
        val bracket = synchronized(session.emulator) { session.emulator.bracketedPaste }
        send(if (bracket) "\u001b[200~$t\u001b[201~" else t)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = fit()

    private fun fit() {
        cw = paint.measureText("M")
        chh = paint.fontSpacing
        if (width > 0 && height > 0) session.resize(((width - 2 * padX) / cw).toInt().coerceAtLeast(2), ((height - 2 * padY) / chh).toInt().coerceAtLeast(2))
        invalidate()
    }

    override fun onDraw(c: Canvas) = synchronized(session.emulator) {
        val t = session.emulator
        val off = scroll.toInt().coerceAtMost(t.history.size)
        // Compose doesn't clip this view, so painting the whole canvas would cover its neighbours.
        paint.color = BG
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        c.translate(padX, padY)
        for (y in 0 until t.rows) {
            val row = t.line(y - off)
            val top = y * chh
            for (x in row.indices) {
                val cell = row[x]
                val inverse = cell.flags and TermEmulator.INVERSE != 0
                var fg = TermEmulator.rgb(if (cell.flags and TermEmulator.BOLD != 0 && cell.fg in 0..7) cell.fg + 8 else cell.fg, FG)
                var bg = TermEmulator.rgb(cell.bg, BG)
                if (inverse) { val s = fg; fg = bg; bg = s }
                if (bg != BG) { paint.color = bg; c.drawRect(x * cw, top, (x + 1) * cw + 0.5f, top + chh, paint) }
                if (cell.ch != 0 && cell.ch != 32) {
                    paint.color = fg
                    paint.alpha = if (cell.flags and TermEmulator.DIM != 0) 150 else 255
                    paint.isFakeBoldText = cell.flags and TermEmulator.BOLD != 0
                    paint.isUnderlineText = cell.flags and TermEmulator.UNDERLINE != 0
                    c.drawText(String(Character.toChars(cell.ch)), x * cw, top - paint.fontMetrics.ascent, paint)
                    paint.isFakeBoldText = false; paint.isUnderlineText = false
                }
            }
        }
        if (off == 0 && t.cursorVisible && !session.closed) {
            // Without focus the cursor stays on, so it can still be found.
            val blinks = settings.terminalBlink && hasFocus()
            if (!blinks || System.currentTimeMillis() / BLINK % 2 == 0L) {
                paint.color = CURSOR
                val x = t.cx * cw
                val y = t.cy * chh
                when (settings.terminalCursor) {
                    "block" -> { paint.alpha = 130; c.drawRect(x, y, x + cw, y + chh, paint) }
                    "underline" -> c.drawRect(x, y + chh - 2 * density, x + cw, y + chh, paint)
                    else -> c.drawRect(x, y, x + 2 * density, y + chh, paint)
                }
                paint.alpha = 255
            }
            if (blinks) postInvalidateDelayed(BLINK - System.currentTimeMillis() % BLINK)
        }
    }

    fun send(s: String) { scroll = 0f; session.send(s) }

    fun type(s: String) {
        if (ctrl && s.length == 1) {
            ctrl = false; onCtrlUsed()
            send((s[0].uppercaseChar().code and 0x1f).toChar().toString())
        } else if (alt) {
            alt = false; onCtrlUsed()
            send("\u001b$s")
        } else send(s.replace('\n', '\r'))
    }

    /** Everything in the history and on the screen. */
    fun copyAll() {
        val text = synchronized(session.emulator) {
            (-session.emulator.history.size until session.emulator.rows).joinToString("\n") { session.emulator.text(it) }
        }.trim()
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Terminal", text))
    }

    fun arrow(c: Char) = send(if (synchronized(session.emulator) { session.emulator.appCursorKeys }) "\u001bO$c" else "\u001b[$c")

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        // Visible-password input turns off suggestions, which would rewrite commands.
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        info.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, false) {
            private var composing = ""
            override fun commitText(text: CharSequence, pos: Int): Boolean { replaceComposing(text.toString()); composing = ""; return true }
            override fun setComposingText(text: CharSequence, pos: Int): Boolean { replaceComposing(text.toString()); return true }
            override fun finishComposingText(): Boolean { composing = ""; return true }
            override fun deleteSurroundingText(before: Int, after: Int): Boolean { send("\u007f".repeat(before)); return true }
            private fun replaceComposing(new: String) {
                val same = composing.commonPrefixWith(new)
                if (composing.length > same.length) send("\u007f".repeat(composing.length - same.length))
                if (new.length > same.length) type(new.substring(same.length))
                composing = new
            }
        }
    }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        when (code) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> send("\r")
            KeyEvent.KEYCODE_DEL -> send("\u007f")
            KeyEvent.KEYCODE_FORWARD_DEL -> send("\u001b[3~")
            KeyEvent.KEYCODE_TAB -> send("\t")
            KeyEvent.KEYCODE_ESCAPE -> send("\u001b")
            KeyEvent.KEYCODE_DPAD_UP -> arrow('A')
            KeyEvent.KEYCODE_DPAD_DOWN -> arrow('B')
            KeyEvent.KEYCODE_DPAD_RIGHT -> arrow('C')
            KeyEvent.KEYCODE_DPAD_LEFT -> arrow('D')
            KeyEvent.KEYCODE_MOVE_HOME -> send("\u001b[H")
            KeyEvent.KEYCODE_MOVE_END -> send("\u001b[F")
            KeyEvent.KEYCODE_PAGE_UP -> send("\u001b[5~")
            KeyEvent.KEYCODE_PAGE_DOWN -> send("\u001b[6~")
            else -> {
                val ch = e.getUnicodeChar(e.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv())
                if (ch == 0) return super.onKeyDown(code, e)
                val s = String(Character.toChars(ch))
                when {
                    e.isCtrlPressed -> send((s[0].uppercaseChar().code and 0x1f).toChar().toString())
                    e.isAltPressed -> send("\u001b$s")
                    else -> type(s)
                }
            }
        }
        return true
    }

    companion object {
        const val BG = 0xFF05080A.toInt()
        const val FG = 0xFFB9F5D4.toInt()
        const val CURSOR = 0xFF00FF9C.toInt()
        const val MIN = 5f
        const val MAX = 24f
        private const val BLINK = 600L
    }
}
