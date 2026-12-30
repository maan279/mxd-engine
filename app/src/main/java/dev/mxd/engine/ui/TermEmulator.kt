package dev.mxd.engine.ui

/**
 * A small xterm-style screen: enough for shells, nano, vim, htop and docker's progress bars.
 * Not thread-safe; the caller locks on it.
 */
class TermEmulator(cols: Int, rows: Int, private val reply: (String) -> Unit = {}) {
    /** Colours are palette indexes 0-255, 0x1000000 or more for direct RGB, or DEFAULT. */
    class Cell(@JvmField var ch: Int = ' '.code, @JvmField var fg: Int = DEFAULT, @JvmField var bg: Int = DEFAULT, @JvmField var flags: Int = 0) {
        fun set(o: Cell) { ch = o.ch; fg = o.fg; bg = o.bg; flags = o.flags }
    }

    var cols = cols; private set
    var rows = rows; private set
    private var main = grid(cols, rows)
    private var alt = grid(cols, rows)
    private var screen = main
    val history = ArrayDeque<Array<Cell>>()
    var cx = 0; private set
    var cy = 0; private set
    var cursorVisible = true; private set
    var appCursorKeys = false; private set
    var bracketedPaste = false; private set
    private val pen = Cell()
    private var top = 0
    private var bottom = rows - 1
    private var wrapNext = false
    private var autoWrap = true
    private var insert = false
    private var saved = intArrayOf(0, 0)
    private var savedMain = intArrayOf(0, 0)
    private var lineDrawing = false

    private enum class S { TEXT, ESC, CSI, OSC, OSC_ESC, CHARSET, SKIP }
    private var st = S.TEXT
    private val params = StringBuilder()
    private var utf = 0
    private var utfLeft = 0

    private fun grid(c: Int, r: Int) = Array(r) { row(c) }
    private fun row(c: Int) = Array(c) { Cell() }
    fun line(y: Int): Array<Cell> = if (y < 0) history[history.size + y] else screen[y]
    fun text(y: Int) = line(y).joinToString("") { if (it.ch == 0) "" else String(Character.toChars(it.ch)) }.trimEnd()

    fun resize(c: Int, r: Int) {
        if (c == cols && r == rows || c < 2 || r < 2) return
        // Keep the cursor's line on screen when the keyboard opens.
        val shift = if (screen === main) maxOf(0, cy - r + 1) else 0
        repeat(shift) { pushHistory(main[it]) }
        fun fit(g: Array<Array<Cell>>, off: Int) = Array(r) { y -> Array(c) { x -> Cell().apply { g.getOrNull(y + off)?.getOrNull(x)?.let(::set) } } }
        val wasMain = screen === main
        main = fit(main, shift); alt = fit(alt, 0)
        screen = if (wasMain) main else alt
        cols = c; rows = r; top = 0; bottom = r - 1
        cx = cx.coerceIn(0, c - 1); cy = (cy - shift).coerceIn(0, r - 1); wrapNext = false
    }

    fun write(b: ByteArray, n: Int = b.size) { for (i in 0 until n) byte(b[i].toInt() and 0xff) }

    private fun byte(b: Int) {
        if (utfLeft > 0) {
            if (b and 0xC0 == 0x80) {
                utf = utf shl 6 or (b and 0x3f)
                if (--utfLeft == 0) code(utf)
                return
            }
            utfLeft = 0
            code(0xFFFD)
        }
        when {
            b < 0x80 -> code(b)
            b and 0xE0 == 0xC0 -> { utf = b and 0x1f; utfLeft = 1 }
            b and 0xF0 == 0xE0 -> { utf = b and 0x0f; utfLeft = 2 }
            b and 0xF8 == 0xF0 -> { utf = b and 0x07; utfLeft = 3 }
            else -> code(0xFFFD)
        }
    }

    private fun code(c: Int) {
        when (st) {
            S.OSC -> { if (c == 7) st = S.TEXT else if (c == 27) st = S.OSC_ESC; return }
            S.OSC_ESC -> { st = if (c == '\\'.code) S.TEXT else S.OSC; return }
            S.CHARSET -> { lineDrawing = c == '0'.code; st = S.TEXT; return }
            S.SKIP -> { st = S.TEXT; return }
            else -> Unit
        }
        if (c < 32 || c == 127) { control(c); return }
        when (st) {
            S.ESC -> escape(c.toChar())
            S.CSI -> if (c in 0x40..0x7e) { st = S.TEXT; csi(c.toChar()) } else if (params.length < 64) params.append(c.toChar())
            else -> put(c)
        }
    }

    private fun control(c: Int) {
        when (c) {
            7 -> Unit
            8 -> { if (cx > 0) cx--; wrapNext = false }
            9 -> { cx = minOf(cols - 1, (cx / 8 + 1) * 8) }
            10, 11, 12 -> index()
            13 -> { cx = 0; wrapNext = false }
            27 -> { st = S.ESC; params.clear() }
        }
    }

    private fun escape(c: Char) {
        st = S.TEXT
        when (c) {
            '[' -> { st = S.CSI; params.clear() }
            ']', 'P', '_', '^' -> st = S.OSC
            '(' -> st = S.CHARSET
            ')', '#', '%' -> st = S.SKIP
            '7' -> saved = intArrayOf(cx, cy)
            '8' -> move(saved[0], saved[1])
            'D' -> index()
            'E' -> { cx = 0; index() }
            'M' -> if (cy == top) scrollDown(top, 1) else if (cy > 0) cy--
            'c' -> { pen.set(Cell()); screen = main; clear(0, 0, rows - 1, cols - 1); move(0, 0); top = 0; bottom = rows - 1; cursorVisible = true }
        }
    }

    private fun put(c0: Int) {
        val c = if (lineDrawing && c0 in 0x60..0x7e) LINES[c0 - 0x60].code else c0
        val w = width(c)
        if (w == 0) return
        if (wrapNext || cx + w > cols) { if (autoWrap) { cx = 0; index() } else cx = cols - w; wrapNext = false }
        val row = screen[cy]
        if (insert) for (x in cols - 1 downTo cx + w) row[x].set(row[x - w])
        row[cx].set(pen); row[cx].ch = c
        if (w == 2) { row[cx + 1].set(pen); row[cx + 1].ch = 0 }
        if (cx + w >= cols) { cx = cols - 1; wrapNext = true } else cx += w
    }

    private fun move(x: Int, y: Int) { cx = x.coerceIn(0, cols - 1); cy = y.coerceIn(0, rows - 1); wrapNext = false }

    private fun index() { if (cy == bottom) scrollUp(top, 1) else if (cy < rows - 1) cy++; wrapNext = false }

    private fun pushHistory(r: Array<Cell>) { history.addLast(r); if (history.size > MAX_HISTORY) history.removeFirst() }

    private fun blank() = Array(cols) { Cell(bg = pen.bg) }

    private fun scrollUp(from: Int, n: Int) = repeat(minOf(n, bottom - from + 1)) {
        if (from == 0 && screen === main) pushHistory(screen[0])
        for (y in from until bottom) screen[y] = screen[y + 1]
        screen[bottom] = blank()
    }

    private fun scrollDown(from: Int, n: Int) = repeat(minOf(n, bottom - from + 1)) {
        for (y in bottom downTo from + 1) screen[y] = screen[y - 1]
        screen[from] = blank()
    }

    private fun clear(y0: Int, x0: Int, y1: Int, x1: Int) {
        val b = Cell(bg = pen.bg)
        for (y in y0..y1) for (x in (if (y == y0) x0 else 0)..(if (y == y1) x1 else cols - 1)) screen[y][x].set(b)
    }

    private fun csi(f: Char) {
        val raw = params.toString()
        val private = raw.startsWith("?")
        if (raw.startsWith(">") || raw.startsWith("=") || raw.startsWith("<")) { if (f == 'c') reply("\u001b[>0;0;0c"); return }
        if (raw.isNotEmpty() && raw.last() in " !\"'$") return
        val p = raw.removePrefix("?").replace(':', ';').split(';').map { it.toIntOrNull() ?: 0 }
        val n = maxOf(1, p[0])
        when (f) {
            'A' -> move(cx, maxOf(if (cy >= top) top else 0, cy - n))
            'B', 'e' -> move(cx, minOf(if (cy <= bottom) bottom else rows - 1, cy + n))
            'C', 'a' -> move(cx + n, cy)
            'D' -> move(cx - n, cy)
            'E' -> move(0, cy + n)
            'F' -> move(0, cy - n)
            'G', '`' -> move(n - 1, cy)
            'd' -> move(cx, n - 1)
            'H', 'f' -> move(maxOf(1, p.getOrElse(1) { 1 }) - 1, n - 1)
            'J' -> when (p[0]) {
                0 -> clear(cy, cx, rows - 1, cols - 1)
                1 -> clear(0, 0, cy, cx)
                2 -> clear(0, 0, rows - 1, cols - 1)
                3 -> history.clear()
            }
            'K' -> when (p[0]) { 0 -> clear(cy, cx, cy, cols - 1); 1 -> clear(cy, 0, cy, cx); 2 -> clear(cy, 0, cy, cols - 1) }
            'L' -> if (cy in top..bottom) scrollDown(cy, n)
            'M' -> if (cy in top..bottom) scrollUp(cy, n, keep = false)
            'S' -> scrollUp(top, n)
            'T' -> scrollDown(top, n)
            'P' -> { val r = screen[cy]; for (x in cx until cols) if (x + n < cols) r[x].set(r[x + n]) else r[x].set(Cell(bg = pen.bg)) }
            '@' -> { val r = screen[cy]; for (x in cols - 1 downTo cx) if (x - n >= cx) r[x].set(r[x - n]) else r[x].set(Cell(bg = pen.bg)) }
            'X' -> clear(cy, cx, cy, minOf(cols - 1, cx + n - 1))
            'm' -> sgr(p)
            'r' -> if (!private) {
                val b = p.getOrElse(1) { 0 }.let { if (it == 0) rows else it }.coerceAtMost(rows)
                if (n < b) { top = n - 1; bottom = b - 1; move(0, 0) }
            }
            's' -> saved = intArrayOf(cx, cy)
            'u' -> move(saved[0], saved[1])
            'n' -> if (p[0] == 6) reply("\u001b[${cy + 1};${cx + 1}R") else if (p[0] == 5) reply("\u001b[0n")
            'c' -> reply("\u001b[?6c")
            'h', 'l' -> for (m in p) mode(m, private, f == 'h')
        }
    }

    private fun scrollUp(from: Int, n: Int, keep: Boolean) {
        val before = history.size
        scrollUp(from, n)
        if (!keep) while (history.size > before) history.removeLast()
    }

    private fun mode(m: Int, private: Boolean, on: Boolean) {
        if (!private) { if (m == 4) insert = on; return }
        when (m) {
            1 -> appCursorKeys = on
            7 -> autoWrap = on
            25 -> cursorVisible = on
            2004 -> bracketedPaste = on
            47, 1047, 1049 -> if (on && screen === main) {
                savedMain = intArrayOf(cx, cy); screen = alt; clear(0, 0, rows - 1, cols - 1)
            } else if (!on && screen === alt) {
                screen = main; top = 0; bottom = rows - 1; move(savedMain[0], savedMain[1])
            }
        }
    }

    private fun sgr(p: List<Int>) {
        var i = 0
        while (i < p.size) {
            when (val v = p[i]) {
                0 -> pen.set(Cell())
                1 -> pen.flags = pen.flags or BOLD
                2 -> pen.flags = pen.flags or DIM
                4 -> pen.flags = pen.flags or UNDERLINE
                7 -> pen.flags = pen.flags or INVERSE
                22 -> pen.flags = pen.flags and (BOLD or DIM).inv()
                24 -> pen.flags = pen.flags and UNDERLINE.inv()
                27 -> pen.flags = pen.flags and INVERSE.inv()
                in 30..37 -> pen.fg = v - 30
                in 90..97 -> pen.fg = v - 82
                39 -> pen.fg = DEFAULT
                in 40..47 -> pen.bg = v - 40
                in 100..107 -> pen.bg = v - 92
                49 -> pen.bg = DEFAULT
                38, 48 -> {
                    var color = DEFAULT
                    if (p.getOrNull(i + 1) == 5) { color = p.getOrElse(i + 2) { 0 } and 0xff; i += 2 }
                    else if (p.getOrNull(i + 1) == 2) {
                        color = 0x1000000 or (p.getOrElse(i + 2) { 0 } and 0xff shl 16) or (p.getOrElse(i + 3) { 0 } and 0xff shl 8) or (p.getOrElse(i + 4) { 0 } and 0xff)
                        i += 4
                    }
                    if (v == 38) pen.fg = color else pen.bg = color
                }
            }
            i++
        }
    }

    companion object {
        const val DEFAULT = -1
        const val BOLD = 1
        const val DIM = 2
        const val UNDERLINE = 4
        const val INVERSE = 8
        private const val MAX_HISTORY = 3000
        private const val LINES = "◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"

        fun width(c: Int): Int = when {
            c < 0x300 -> 1
            c in 0x300..0x36f || c in 0x200b..0x200f || c in 0xfe00..0xfe0f -> 0
            c in 0x1100..0x115f || c in 0x2e80..0xa4cf || c in 0xac00..0xd7a3 || c in 0xf900..0xfaff ||
                c in 0xfe30..0xfe6f || c in 0xff00..0xff60 || c in 0x1f300..0x1faff || c in 0x20000..0x3fffd -> 2
            else -> 1
        }

        fun rgb(color: Int, default: Int): Int {
            if (color == DEFAULT) return default
            if (color >= 0x1000000) return 0xff000000.toInt() or (color and 0xffffff)
            if (color < 16) return BASE[color]
            if (color >= 232) { val g = 8 + (color - 232) * 10; return 0xff000000.toInt() or (g shl 16) or (g shl 8) or g }
            fun s(v: Int) = if (v == 0) 0 else 55 + v * 40
            val c = color - 16
            return 0xff000000.toInt() or (s(c / 36) shl 16) or (s(c / 6 % 6) shl 8) or s(c % 6)
        }

        private val BASE = longArrayOf(
            0xff0b0f12, 0xffff3b5c, 0xff00ff9c, 0xffffd23f, 0xff2fa8ff, 0xffc45cff, 0xff00e5ff, 0xffb8c7cc,
            0xff3b4a52, 0xffff6b81, 0xff7dffbf, 0xffffe680, 0xff7cc8ff, 0xffde9bff, 0xff80f2ff, 0xffeafff4,
        ).map { it.toInt() }.toIntArray()
    }
}
