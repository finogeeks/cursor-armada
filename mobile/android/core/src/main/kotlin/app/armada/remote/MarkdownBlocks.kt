package app.armada.remote

/**
 * Shared markdown block AST used by Android and iOS native renderers.
 *
 * Classification and fence/flow rules come from the existing splitFences / parseFlow
 * implementation (see MarkdownHtml / MarkdownHTML). Do not add a third parser.
 *
 * WebView islands are reserved for Mermaid. Tables and code fences are native
 * and must not grow a vertical inner scroller. Collapsed previews clip the
 * whole block group to [COLLAPSED_PREVIEW_DP] with a [COLLAPSED_FADE_DP] fade.
 */
sealed class MdInline {
    data class Text(val text: String) : MdInline()
    data class Code(val text: String) : MdInline()
    data class Bold(val text: String) : MdInline()
    data class Italic(val text: String) : MdInline()
    data class Link(val label: String, val href: String) : MdInline()
}

sealed class MdBlock {
    data class Paragraph(val spans: List<MdInline>) : MdBlock()
    data class Heading(val level: Int, val spans: List<MdInline>) : MdBlock()
    data class Quote(val spans: List<MdInline>) : MdBlock()
    data object Rule : MdBlock()
    data class ListBlock(val ordered: Boolean, val items: List<List<MdInline>>) : MdBlock()
    data class CodeFence(val lang: String, val code: String) : MdBlock()
    data class Table(val head: List<List<MdInline>>, val body: List<List<List<MdInline>>>) : MdBlock()
    data class Mermaid(val code: String) : MdBlock()
}

enum class MarkdownItemKind { Group, Island }

data class MarkdownFlowItem(
    val kind: MarkdownItemKind,
    val blocks: List<MdBlock>,
)

object MarkdownBlocks {
    const val COLLAPSED_PREVIEW_DP = 180f
    const val COLLAPSED_FADE_DP = 28f
    const val LIFT_BLOCK_THRESHOLD = 6

    fun parse(source: String): List<MdBlock> = splitFences(source.replace("\r\n", "\n"))

    fun isWebViewIsland(block: MdBlock): Boolean = block is MdBlock.Mermaid

    /** Tables and code never use a vertical inner pane. Mermaid islands may cap and scroll inside the cap only. */
    fun hasVerticalInnerScroller(block: MdBlock): Boolean = false

    fun mermaidIslandHeight(content: Float, cap: Float): Float {
        val safeCap = cap.coerceAtLeast(1f)
        return minOf(maxOf(content, 1f), safeCap)
    }

    /** A remaining WebView must always receive a finite, capped frame. Never wrap_content / unbounded height. */
    fun webViewLayoutHeight(content: Float, cap: Float): Float = mermaidIslandHeight(content, cap)

    fun needsLift(blocks: List<MdBlock>, threshold: Int = LIFT_BLOCK_THRESHOLD): Boolean =
        blocks.any { isWebViewIsland(it) } || blocks.size > threshold

    /**
     * Short plain-text replies stay one Group (a native Column in one parent item).
     * A Mermaid island or many blocks are lifted into multiple parent-list items.
     * Never nest a Lazy list inside a Lazy item: each item is a Column or one island.
     */
    fun flowItems(blocks: List<MdBlock>, threshold: Int = LIFT_BLOCK_THRESHOLD): List<MarkdownFlowItem> {
        if (!needsLift(blocks, threshold)) {
            return listOf(MarkdownFlowItem(MarkdownItemKind.Group, blocks))
        }
        return blocks.map { block ->
            if (isWebViewIsland(block)) MarkdownFlowItem(MarkdownItemKind.Island, listOf(block))
            else MarkdownFlowItem(MarkdownItemKind.Group, listOf(block))
        }
    }

    fun collapsedClipHeight(contentHeight: Float, cap: Float = COLLAPSED_PREVIEW_DP, minHeight: Float = 24f): Float =
        minOf(maxOf(contentHeight, minHeight), cap)

    /** Collapsed previews clip the whole group. They must not inner-scroll or rely on a WebView max-height. */
    fun collapsedUsesInnerScroll(): Boolean = false

    fun mdScale(fontScale: String): Float = when (fontScale) {
        "large" -> 1.25f
        "xlarge" -> 1.5f
        else -> 1f
    }

    private fun fenceLang(info: String): String {
        val token = info.trim().split(Regex("\\s+")).firstOrNull() ?: ""
        return token.lowercase()
    }

    private fun splitFences(source: String): List<MdBlock> {
        val out = mutableListOf<MdBlock>()
        var rest = source
        while (true) {
            val start = rest.indexOf("```")
            if (start < 0) {
                if (rest.trim().isNotEmpty()) out += parseFlow(rest)
                break
            }
            val before = rest.substring(0, start)
            if (before.trim().isNotEmpty()) out += parseFlow(before)
            rest = rest.substring(start + 3)
            val nl = rest.indexOf('\n')
            val lang = fenceLang(if (nl < 0) rest else rest.substring(0, nl))
            rest = if (nl < 0) "" else rest.substring(nl + 1)
            val end = rest.indexOf("```")
            val code: String
            if (end >= 0) {
                code = rest.substring(0, end).trim('\n')
                rest = rest.substring(end + 3).removePrefix("\n")
            } else {
                code = rest
                rest = ""
            }
            out += if (lang == "mermaid") MdBlock.Mermaid(code) else MdBlock.CodeFence(lang, code)
        }
        return out
    }

    private fun parseFlow(text: String): List<MdBlock> {
        val lines = text.split("\n")
        var i = 0
        val out = mutableListOf<MdBlock>()
        while (i < lines.size) {
            val t = lines[i].trim()
            if (t.isEmpty()) { i++; continue }
            if (t.startsWith("|") && t.contains("|")) {
                val rows = mutableListOf<String>()
                while (i < lines.size) {
                    val r = lines[i].trim()
                    if (r.startsWith("|")) { rows += r; i++ } else break
                }
                parseTable(rows)?.let { out += it }
                continue
            }
            if (t == "---" || t == "***" || t == "___") {
                out += MdBlock.Rule
                i++
                continue
            }
            if (t.startsWith("> ") || t == ">") {
                val buf = mutableListOf<String>()
                while (i < lines.size) {
                    val r = lines[i].trim()
                    when {
                        r.startsWith("> ") -> { buf += r.removePrefix("> "); i++ }
                        r == ">" -> { buf += ""; i++ }
                        else -> break
                    }
                }
                out += MdBlock.Quote(parseInlines(buf.joinToString(" ")))
                continue
            }
            val headingParts = heading(t)
            if (headingParts != null) {
                out += MdBlock.Heading(headingParts.first, parseInlines(headingParts.second))
                i++
                continue
            }
            if (isUl(t) || isOl(t)) {
                val ordered = isOl(t)
                val items = mutableListOf<List<MdInline>>()
                while (i < lines.size) {
                    val r = lines[i].trim()
                    val item = if (ordered) olItem(r) else ulItem(r)
                    if (item != null) { items += parseInlines(item); i++ } else break
                }
                out += MdBlock.ListBlock(ordered, items)
                continue
            }
            val para = mutableListOf(t)
            i++
            while (i < lines.size) {
                val r = lines[i].trim()
                if (r.isEmpty() || r.startsWith("|") || r.startsWith("#") || r.startsWith("> ") || isUl(r) || isOl(r) || r == "---") break
                para += r
                i++
            }
            out += MdBlock.Paragraph(parseInlines(para.joinToString(" ")))
        }
        return out
    }

    private fun heading(t: String): Pair<Int, String>? = when {
        t.startsWith("### ") -> 3 to t.removePrefix("### ")
        t.startsWith("## ") -> 2 to t.removePrefix("## ")
        t.startsWith("# ") -> 1 to t.removePrefix("# ")
        else -> null
    }

    private fun isUl(t: String) = t.startsWith("- ") || t.startsWith("* ")
    private fun ulItem(t: String): String? = when {
        t.startsWith("- ") -> t.removePrefix("- ")
        t.startsWith("* ") -> t.removePrefix("* ")
        else -> null
    }
    private fun isOl(t: String) = olItem(t) != null
    private fun olItem(t: String): String? {
        val dot = t.indexOf('.')
        if (dot <= 0) return null
        val n = t.substring(0, dot)
        if (n.any { !it.isDigit() }) return null
        if (!t.substring(dot).startsWith(". ")) return null
        return t.substring(dot + 2)
    }

    private fun parseTable(rows: List<String>): MdBlock.Table? {
        val parsed = rows.map { row ->
            val parts = row.split("|").map { it.trim() }.toMutableList()
            if (parts.firstOrNull() == "") parts.removeFirst()
            if (parts.lastOrNull() == "") parts.removeLast()
            parts
        }.filter { row -> !row.all { cell -> cell.all { it == '-' || it == ':' || it.isWhitespace() } } }
        val head = parsed.firstOrNull() ?: return null
        val body = parsed.drop(1)
        return MdBlock.Table(
            head = head.map { parseInlines(it) },
            body = body.map { r -> r.map { parseInlines(it) } },
        )
    }

    internal fun parseInlines(raw: String): List<MdInline> {
        val out = mutableListOf<MdInline>()
        var i = 0
        for (m in INLINE_RE.findAll(raw)) {
            if (m.range.first > i) out += MdInline.Text(raw.substring(i, m.range.first))
            when {
                m.groups[1] != null -> out += MdInline.Code(m.groupValues[1])
                m.groups[2] != null -> out += MdInline.Bold(m.groupValues[2])
                m.groups[3] != null -> out += MdInline.Italic(m.groupValues[3])
                else -> {
                    val href = WorkspaceFile.rewriteHref(m.groupValues[5])
                    out += MdInline.Link(m.groupValues[4], href)
                }
            }
            i = m.range.last + 1
        }
        if (i < raw.length) out += MdInline.Text(raw.substring(i))
        return out.filterNot { it is MdInline.Text && it.text.isEmpty() }
    }

    private val INLINE_RE = Regex("`([^`]+)`|\\*\\*([^*]+)\\*\\*|\\*([^*]+)\\*|\\[([^\\]]+)]\\(([^)]+)\\)")
}
