package app.mcleaner.core

import org.junit.Assert.assertTrue

/**
 * Checks for snapshot commands that must only look. An allowlist: every command the script runs (after
 * separators, in `$(…)` and backticks, after `if`/`while`/`do`, after `timeout`/`env`/`nice`, after
 * `find -exec`) must be a known reading command with reading arguments. So no writes, deletes, setting or
 * process changes, and never `su`.
 */
object ReadOnlyShell {
    private val allowed = setOf(
        "echo", "printf", "ls", "du", "sort", "head", "tail", "grep", "wc", "cut", "tr", "uniq", "date", "find",
        "getprop", "getenforce", "id", "which", "ps", "cat", "read", "true", "continue", "break", "for", "[",
        "pm", "dumpsys",
    )
    private val keywords = setOf("if", "elif", "while", "until", "do", "then", "else", "!", "fi", "done", "in")
    /** Variables that change what or how the shell runs. */
    private val special = Regex("""PATH|IFS|ENV|LD_[A-Z_]*""")
    private val wrappers = setOf("env", "nice", "command", "nohup", "time", "exec", "xargs")

    fun assertReadOnly(cmd: String) {
        val parsed = parse(cmd)
        // Only redirections to /dev/null or between streams may write.
        for (target in parsed.redirects) assertTrue("writes to $target: $cmd", target in setOf("/dev/null", "&1", "&2"))
        val commands = parsed.segments.flatMap { simple(it) }
        assertTrue("no commands found in $cmd", commands.isNotEmpty())
        for ((name, args) in commands) {
            assertTrue("runs `$name` (not a known reading command): $cmd", name in allowed)
            when (name) {
                "for", "read" -> assertTrue("$name sets $args", args.none { special.matches(it) })
                "pm" -> assertTrue("pm $args", args.firstOrNull() == "list")
                "dumpsys" -> assertTrue(
                    "dumpsys $args: only a service name, or printing the dropbox",
                    args.size == 1 && !args[0].startsWith("-") || args.size == 3 && args.take(2) == listOf("dropbox", "--print"),
                )
                "sort" -> assertTrue("sort -o writes", args.none { Regex("""^-[A-Za-z]*o.*|^--o.*""").matches(it) })
                "uniq" -> assertTrue("uniq with an output file", args.all { it.startsWith("-") })
                "date" -> assertTrue("date $args may set the clock", args.all { it.startsWith("+") })
                "find" -> assertTrue("find $args", args.none { it in setOf("-delete", "-fprint", "-fprint0", "-fprintf", "-fls") })
            }
        }
    }

    /**
     * Every simple command (its base name and arguments) in a one-line shell script. Quoted text is not a
     * command, but `$(…)` and backticks inside double quotes are. A quoted or `$`-built command name is kept as
     * written (with `Q` for quoted text, `S` for a substitution), so it fails the allowlist.
     */
    fun commands(cmd: String): List<Pair<String, List<String>>> = parse(cmd).segments.flatMap { simple(it) }

    /** [segments]: the script cut at separators; [redirects]: every unquoted `>` target (`&1` for `>&1`). */
    private class Parsed(val segments: List<String>, val redirects: List<String>)

    /**
     * Quoted text becomes `Q`, substitutions `S` (and are cut out as segments of their own), arithmetic `N`;
     * a command inside arithmetic is left as a segment that fails the allowlist.
     */
    private fun parse(cmd: String): Parsed {
        val done = mutableListOf<String>()
        val redirects = mutableListOf<String>()
        val suspended = ArrayDeque<StringBuilder>()
        val modes = ArrayDeque<Char>() // 's' $( ), 'b' backticks, 'g' ( ) group, '"' double quotes
        var seg = StringBuilder()
        fun cut() { done += seg.toString(); seg = StringBuilder() }
        fun open(mode: Char) { suspended.addLast(seg); seg = StringBuilder(); modes.addLast(mode) }
        fun close() { cut(); modes.removeLast(); seg = suspended.removeLast().append('S') }
        var i = 0
        while (i < cmd.length) {
            val c = cmd[i]
            val inDq = modes.lastOrNull() == '"'
            when {
                c == '\\' -> { if (!inDq) seg.append(c).append(cmd.getOrElse(i + 1) { ' ' }); i++ }
                inDq && c == '"' -> { modes.removeLast(); seg.append('Q') }
                cmd.startsWith("\${", i) -> { // ${p%/}, ${s:-x}: a value, not a group
                    val end = cmd.indexOf('}', i).let { if (it < 0) cmd.length else it }
                    val body = cmd.substring(i + 2, end)
                    if (body.contains("\$(") || body.contains('`')) done += "a-command-inside-a-parameter"
                    i = end
                    if (!inDq) seg.append('V')
                }
                cmd.startsWith("\$((", i) && arithmeticEnd(cmd, i) >= 0 -> {
                    val close = arithmeticEnd(cmd, i)
                    val end = close + 1
                    val body = cmd.substring(i + 3, close)
                    if (body.contains("\$(") || body.contains('`')) done += "a-command-inside-arithmetic"
                    i = end
                    if (!inDq) seg.append('N')
                }
                cmd.startsWith("\$(", i) -> { open('s'); i++ }
                c == '`' -> if (modes.lastOrNull() == 'b') close() else open('b')
                inDq -> {}
                c == '\'' -> { i = cmd.indexOf('\'', i + 1).let { if (it < 0) cmd.length else it }; seg.append('Q') }
                c == '"' -> modes.addLast('"')
                c == '(' -> { cut(); modes.addLast('g') }
                c == ')' -> if (modes.lastOrNull() == 's') close() else { cut(); modes.removeLastOrNull() }
                c == '>' -> {
                    // A stream number right before `>` belongs to the redirection, not to the arguments.
                    if (seg.isNotEmpty() && seg.last().isDigit() && seg.getOrNull(seg.length - 2)?.isWhitespace() != false) seg.setLength(seg.length - 1)
                    var j = i + 1
                    if (j < cmd.length && cmd[j] in ">|") j++
                    if (cmd.getOrNull(j) == '&') {
                        val start = j
                        j++
                        while (j < cmd.length && (cmd[j].isDigit() || cmd[j] == '-')) j++
                        redirects += cmd.substring(start, j)
                    } else {
                        while (j < cmd.length && cmd[j] == ' ') j++
                        val start = j
                        while (j < cmd.length && !cmd[j].isWhitespace() && cmd[j] !in ";|&(){}") j++
                        redirects += cmd.substring(start, j)
                    }
                    i = j - 1
                }
                c in ";|&{}\n" -> cut()
                else -> seg.append(c)
            }
            i++
        }
        cut()
        return Parsed(done, redirects)
    }

    /**
     * Where the `))` closing the arithmetic `$((…` at [i] starts, or -1 when it is a command substitution
     * instead, as the shell decides: a `)` at depth 0 not followed by `)` (`$((cmd) )`, `$((a);(b))`). Quoted text
     * could hide a `))`, so any quote counts as a substitution too (stricter than the shell, never looser).
     */
    private fun arithmeticEnd(cmd: String, i: Int): Int {
        var depth = 0
        for (j in i + 3 until cmd.length) {
            when (cmd[j]) {
                '(' -> depth++
                ')' -> if (depth == 0) return if (cmd.getOrNull(j + 1) == ')') j else -1 else depth--
                // Quotes, escapes and backticks are never in our arithmetic; the substitution path handles them.
                '\'', '"', '\\', '`' -> return -1
            }
        }
        return -1
    }

    /** The commands in one segment: keywords, assignments, redirections and wrappers skipped; `find -exec` split. */
    private fun simple(segment: String): List<Pair<String, List<String>>> {
        val words = segment.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() && !Regex("""^\d*[<>].*""").matches(it) }
        val out = mutableListOf<Pair<String, List<String>>>()
        var i = 0
        while (i < words.size) {
            while (i < words.size) {
                val w = words[i]
                when {
                    Regex("""^(PATH|IFS|ENV|LD_[A-Z_]*)=.*""").matches(w) -> { out += w to emptyList(); i++ }
                    w in keywords || w == "+" || Regex("""^[A-Za-z_][A-Za-z0-9_]*=.*""").matches(w) -> i++
                    w == "timeout" -> {
                        i++
                        while (i < words.size && words[i].startsWith("-")) { if (words[i] in setOf("-s", "-k")) i++; i++ }
                        if (i < words.size && Regex("""^[\d.]+[smhd]?$""").matches(words[i])) i++
                    }
                    w in wrappers -> { out += w to emptyList(); i++; while (i < words.size && words[i].startsWith("-")) i++ }
                    else -> break
                }
            }
            if (i >= words.size) break
            val name = words[i].substringAfterLast('/')
            val start = ++i
            while (i < words.size && words[i] !in setOf("-exec", "-execdir", "-ok", "-okdir")) i++
            out += name to words.subList(start, i)
            if (i < words.size) i++ // the -exec word: what follows is a command of its own
        }
        return out
    }

    /**
     * Uses of `$name` outside double quotes (word-split on a path with spaces), `$(…)` inside quotes counting
     * as unquoted again. Single-quoted text is not expanded and is skipped.
     */
    fun unquoted(cmd: String, name: String): List<String> {
        val found = mutableListOf<String>()
        val stack = ArrayDeque<Char>() // '"' double quotes, '(' a substitution or a group
        var i = 0
        while (i < cmd.length) {
            val c = cmd[i]
            val inDq = stack.lastOrNull() == '"'
            when {
                c == '\\' -> i++
                c == '\'' && !inDq -> i = cmd.indexOf('\'', i + 1).let { if (it < 0) cmd.length else it }
                c == '"' -> if (inDq) stack.removeLast() else stack.addLast('"')
                c == '$' && cmd.startsWith("(", i + 1) -> { stack.addLast('('); i++ }
                c == '(' && !inDq -> stack.addLast('(')
                c == ')' && !inDq -> stack.removeLastOrNull()
                c == '$' -> {
                    val m = Regex("""\$(\{$name\}|$name)(?![A-Za-z0-9_])""").matchAt(cmd, i)
                    if (m != null && !inDq) found += m.value
                }
            }
            i++
        }
        return found
    }
}
