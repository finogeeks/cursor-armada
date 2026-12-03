package app.armada.remote

import android.content.Intent
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt

data class MarkdownColors(
    val foreground: Color,
    val muted: Color,
    val codeBg: Color,
    val codeFg: Color,
    val border: Color,
    val link: Color,
    val quote: Color,
)

@Composable
fun rememberMarkdownColors(): MarkdownColors {
    val dark = LocalAppTheme.current == "dark"
    return remember(dark) {
        if (dark) MarkdownColors(
            foreground = Color(0xFFFAFAFA),
            muted = Color(0xFFA3A3A3),
            codeBg = Color(0xFF171717),
            codeFg = Color(0xFFFAFAFA),
            border = Color(0xFF2A2A2A),
            link = Color(0xFF599CE7),
            quote = Color(0xFF2A2A2A),
        ) else MarkdownColors(
            foreground = Color(0xFF0A0A0A),
            muted = Color(0xFF737373),
            codeBg = Color(0xFFF5F5F5),
            codeFg = Color(0xFF0A0A0A),
            border = Color(0xFFE5E5E5),
            link = Color(0xFF3B82C4),
            quote = Color(0xFFE5E5E5),
        )
    }
}

@Composable
fun MarkdownBlockColumn(
    blocks: List<MdBlock>,
    modifier: Modifier = Modifier,
    onWorkspaceFile: ((String) -> Unit)? = null,
    spacing: Int = 8,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing.dp)) {
        blocks.forEach { block ->
            MarkdownBlockView(block, onWorkspaceFile)
        }
    }
}

@Composable
fun CollapsedMarkdownGroup(
    blocks: List<MdBlock>,
    onWorkspaceFile: ((String) -> Unit)? = null,
    minHeightDp: Float = 24f,
    fadeColor: Color,
    onContentHeight: ((Float) -> Unit)? = null,
) {
    val density = LocalDensity.current
    var contentH by remember(blocks) { mutableFloatStateOf(minHeightDp) }
    val clipH = MarkdownBlocks.collapsedClipHeight(contentH, minHeight = minHeightDp)
    val overflows = markdownOverflows(contentH, MarkdownBlocks.COLLAPSED_PREVIEW_DP)
    Box(Modifier.fillMaxWidth().height(clipH.dp).clipToBounds()) {
        MarkdownBlockColumn(
            blocks,
            modifier = Modifier
                .fillMaxWidth()
                .wrapContentHeight(align = Alignment.Top, unbounded = true)
                .onSizeChanged { size ->
                    val h = size.height / density.density
                    if (h > 0f && h != contentH) {
                        contentH = h
                        onContentHeight?.invoke(h)
                    }
                },
            onWorkspaceFile = onWorkspaceFile,
        )
        Box(Modifier.align(Alignment.BottomCenter)) {
            MarkdownFade(fadeColor, overflows)
        }
    }
}

@Composable
fun MarkdownBlockView(block: MdBlock, onWorkspaceFile: ((String) -> Unit)? = null) {
    val colors = rememberMarkdownColors()
    val body = TextStyle(
        fontSize = 13.sp,
        lineHeight = 21.sp,
        color = colors.foreground,
    )
    when (block) {
        is MdBlock.Paragraph -> MarkdownInlineText(block.spans, body, onWorkspaceFile)
        is MdBlock.Heading -> {
            val size = when (block.level) {
                1 -> 16.sp
                2 -> 15.sp
                else -> 14.sp
            }
            val weight = if (block.level <= 2) FontWeight.SemiBold else FontWeight.Medium
            MarkdownInlineText(
                block.spans,
                TextStyle(fontSize = size, lineHeight = (size.value + 6).sp, fontWeight = weight, color = colors.foreground),
                onWorkspaceFile,
            )
        }
        is MdBlock.Quote -> Row {
            Box(Modifier.width(2.dp).heightIn(min = 16.dp).background(colors.quote))
            MarkdownInlineText(
                block.spans,
                body.copy(color = colors.muted),
                onWorkspaceFile,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
        is MdBlock.Rule -> HorizontalDivider(color = colors.border, modifier = Modifier.padding(vertical = 4.dp))
        is MdBlock.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            block.items.forEachIndexed { i, spans ->
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        if (block.ordered) "${i + 1}." else "•",
                        style = body,
                        modifier = Modifier.width(20.dp),
                    )
                    MarkdownInlineText(spans, body, onWorkspaceFile, modifier = Modifier.weight(1f))
                }
            }
        }
        is MdBlock.CodeFence -> NativeCodeFence(block.code, colors)
        is MdBlock.Table -> NativeTable(block, colors, onWorkspaceFile)
        is MdBlock.Mermaid -> MarkdownMermaidIsland(block.code)
    }
}

@Composable
fun MarkdownInlineText(
    spans: List<MdInline>,
    style: TextStyle,
    onWorkspaceFile: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = rememberMarkdownColors()
    val context = LocalContext.current
    val annotated = remember(spans, colors, style) {
        buildAnnotatedString {
            spans.forEach { span ->
                when (span) {
                    is MdInline.Text -> append(span.text)
                    is MdInline.Bold -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(span.text) }
                    is MdInline.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(span.text) }
                    is MdInline.Code -> withStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            background = colors.codeBg,
                            color = colors.codeFg,
                        ),
                    ) { append(span.text) }
                    is MdInline.Link -> withLink(
                        LinkAnnotation.Clickable(
                            tag = span.href,
                            styles = TextLinkStyles(style = SpanStyle(color = colors.link)),
                            linkInteractionListener = {
                                openMarkdownHref(context, span.href, onWorkspaceFile)
                            },
                        ),
                    ) { append(span.label) }
                }
            }
        }
    }
    Text(annotated, modifier = modifier.fillMaxWidth(), style = style)
}

fun openMarkdownHref(context: android.content.Context, href: String, onWorkspaceFile: ((String) -> Unit)?) {
    val path = WorkspaceFile.pathFromHref(href)
    if (path != null) {
        onWorkspaceFile?.invoke(path)
        return
    }
    val uri = runCatching { Uri.parse(href) }.getOrNull() ?: return
    val scheme = uri.scheme ?: return
    if (scheme == "http" || scheme == "https" || scheme == "mailto") {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
    }
}

@Composable
fun NativeCodeFence(code: String, colors: MarkdownColors) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(colors.codeBg)
            .horizontalScroll(rememberScrollState())
            .padding(10.dp),
    ) {
        Text(
            code,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            color = colors.codeFg,
            softWrap = false,
            overflow = TextOverflow.Visible,
        )
    }
}

@Composable
fun NativeTable(table: MdBlock.Table, colors: MarkdownColors, onWorkspaceFile: ((String) -> Unit)?) {
    val cellStyle = TextStyle(fontSize = 12.sp, lineHeight = 18.sp, color = colors.foreground)
    val cols = maxOf(table.head.size, table.body.maxOfOrNull { it.size } ?: 0)
    fun cells(row: List<List<MdInline>>): List<List<MdInline>> =
        (0 until cols).map { i -> row.getOrElse(i) { emptyList() } }
    Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Column {
            TableRow(cells(table.head), cellStyle, colors, onWorkspaceFile, header = true)
            table.body.forEach { row ->
                TableRow(cells(row), cellStyle, colors, onWorkspaceFile, header = false)
            }
        }
    }
}

@Composable
private fun TableRow(
    cells: List<List<MdInline>>,
    style: TextStyle,
    colors: MarkdownColors,
    onWorkspaceFile: ((String) -> Unit)?,
    header: Boolean,
) {
    Row(Modifier.border(1.dp, colors.border)) {
        cells.forEach { cell ->
            Box(
                Modifier
                    .widthIn(min = 96.dp)
                    .border(1.dp, colors.border)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                MarkdownInlineText(
                    cell,
                    if (header) style.copy(fontWeight = FontWeight.SemiBold) else style,
                    onWorkspaceFile,
                    modifier = Modifier.widthIn(min = 80.dp),
                )
            }
        }
    }
}

/**
 * Mermaid is the only default WebView island. Frame height is always
 * min(content, cap) in dp; `--armada-vh` is the same height in physical pixels.
 * Never layout this WebView at unconstrained wrap_content height.
 */
@Composable
fun MarkdownMermaidIsland(code: String) {
    val fontScale = LocalFontScale.current
    val theme = LocalAppTheme.current
    val safeMax = rememberMarkdownSafeMaxDp()
    var measured by remember(code, fontScale, theme) { mutableFloatStateOf(80f) }
    val shown = MarkdownBlocks.mermaidIslandHeight(measured, safeMax)
    val holder = remember { MarkdownHolder() }
    holder.onHeight = { h -> measured = h }
    holder.onWorkspaceFile = null
    val viewportPx = with(LocalDensity.current) { shown.dp.roundToPx() }
    val islandScroll = measured > shown + 0.5f
    holder.scrollable = islandScroll
    holder.viewportPx = viewportPx
    AndroidView(
        factory = { c ->
            WebView(c).apply {
                settings.javaScriptEnabled = true
                isVerticalScrollBarEnabled = islandScroll
                isHorizontalScrollBarEnabled = false
                isNestedScrollingEnabled = islandScroll
                overScrollMode = View.OVER_SCROLL_NEVER
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                addJavascriptInterface(MermaidBridge(this, holder), "ArmadaMermaid")
                setOnTouchListener { v, event ->
                    if (holder.scrollable) {
                        when (event.actionMasked) {
                            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                                v.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                        false
                    } else {
                        if (event.actionMasked == MotionEvent.ACTION_MOVE) {
                            v.parent?.requestDisallowInterceptTouchEvent(false)
                        }
                        event.actionMasked == MotionEvent.ACTION_MOVE
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String?) {
                        view.evaluateJavascript(MarkdownHtml.viewportSizeJs(holder.viewportPx, holder.scrollable), null)
                        view.evaluateJavascript(MarkdownHtml.MEASURE_JS) { raw ->
                            val h = raw?.trim('"')?.toFloatOrNull() ?: return@evaluateJavascript
                            holder.onHeight(maxOf(h, 1f))
                        }
                    }
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                        val uri = request.url
                        if (uri.host != "armada.local") return null
                        val name = uri.lastPathSegment ?: return null
                        if (name != "mermaid.min.js" && name != "mermaid-boot.js") return null
                        return try {
                            WebResourceResponse("application/javascript", "UTF-8", view.context.assets.open(name))
                        } catch (_: Exception) {
                            null
                        }
                    }
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
                }
            }
        },
        update = { web ->
            web.isVerticalScrollBarEnabled = holder.scrollable
            web.isNestedScrollingEnabled = holder.scrollable
            if (!holder.scrollable) web.scrollTo(0, 0)
            web.evaluateJavascript(MarkdownHtml.viewportSizeJs(holder.viewportPx, holder.scrollable), null)
            val key = "$code|$fontScale|$theme|$viewportPx"
            if (holder.lastKey != key) {
                holder.lastKey = key
                val html = MarkdownHtml.mermaidDocument(code, fontScale, theme, viewportPx.takeIf { it > 0 })
                web.loadDataWithBaseURL("https://armada.local/", html, "text/html", "utf-8", null)
            }
        },
        modifier = Modifier.fillMaxWidth().height(shown.dp).clipToBounds(),
    )
}

fun LazyListScope.markdownFlowItems(
    keyPrefix: String,
    blocks: List<MdBlock>,
    onWorkspaceFile: ((String) -> Unit)? = null,
) {
    MarkdownBlocks.flowItems(blocks).forEachIndexed { i, part ->
        item(key = "$keyPrefix-$i") {
            MarkdownBlockColumn(part.blocks, onWorkspaceFile = onWorkspaceFile)
        }
    }
}

@Composable
fun MarkdownDocument(text: String, onWorkspaceFile: ((String) -> Unit)? = null) {
    val blocks = remember(text) { MarkdownBlocks.parse(text) }
    if (MarkdownBlocks.needsLift(blocks)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MarkdownBlocks.flowItems(blocks).forEach { part ->
                MarkdownBlockColumn(part.blocks, onWorkspaceFile = onWorkspaceFile)
            }
        }
    } else {
        MarkdownBlockColumn(blocks, onWorkspaceFile = onWorkspaceFile)
    }
}


fun LazyListScope.chatHistoryMarkdownRows(
    rows: List<ChatItemDto>,
    expanded: MutableMap<String, Boolean>,
    heights: MutableMap<String, Float>,
) {
    rows.forEachIndexed { index, item ->
        when (item) {
            is ChatItemDto.Line -> {
                val key = "line-${item.role}-$index"
                chatTurnItems(
                    key = key,
                    turn = ChatTurnDto(item.role, item.text),
                    expanded = expanded[key] == true,
                    contentHeight = heights[key] ?: 24f,
                    onToggle = { expanded[key] = expanded[key] != true },
                    onContentHeight = { heights[key] = it },
                )
            }
            is ChatItemDto.Process -> item(key = "process-${item.label}-$index") {
                ProcessFold(item)
            }
        }
        item(key = "gap-$index") { Spacer(Modifier.height(16.dp)) }
    }
}

fun LazyListScope.chatTurnItems(
    key: String,
    turn: ChatTurnDto,
    expanded: Boolean,
    contentHeight: Float,
    onToggle: () -> Unit,
    onContentHeight: (Float) -> Unit,
    onWorkspaceFile: ((String) -> Unit)? = null,
) {
    val blocks = MarkdownBlocks.parse(turn.text)
    val overflows = markdownOverflows(contentHeight, CHAT_TURN_MAX_HEIGHT)
    val collapsed = overflows && !expanded
    val user = turn.role == "user"
    if (collapsed || !MarkdownBlocks.needsLift(blocks)) {
        item(key = key) {
            ChatTurnShell(user = user, first = true, last = true) {
                if (collapsed) {
                    CollapsedMarkdownGroup(
                        blocks,
                        onWorkspaceFile = onWorkspaceFile,
                        fadeColor = if (user) LocalIosPalette.current.secondary else MaterialTheme.colorScheme.background,
                        onContentHeight = onContentHeight,
                    )
                } else {
                    MeasuredMarkdownColumn(blocks, onWorkspaceFile, onContentHeight)
                }
                if (overflows) MarkdownToggle(expanded, onToggle)
            }
        }
        return
    }
    val parts = MarkdownBlocks.flowItems(blocks)
    parts.forEachIndexed { i, part ->
        val isLast = i == parts.lastIndex && !overflows
        item(key = "$key-$i") {
            ChatTurnShell(user = user, first = i == 0, last = isLast) {
                MarkdownBlockColumn(part.blocks, onWorkspaceFile = onWorkspaceFile)
            }
        }
    }
    if (overflows) {
        item(key = "$key-toggle") {
            ChatTurnShell(user = user, first = false, last = true) {
                MarkdownToggle(expanded, onToggle)
            }
        }
    }
}

fun LazyListScope.detailPromptItems(
    label: String,
    text: String,
    expanded: Boolean,
    contentHeight: Float,
    onToggle: () -> Unit,
    onContentHeight: (Float) -> Unit,
) {
    val blocks = MarkdownBlocks.parse(text)
    val overflows = markdownOverflows(contentHeight, DETAIL_PROMPT_MAX_HEIGHT)
    val collapsed = overflows && !expanded
    if (collapsed || !MarkdownBlocks.needsLift(blocks)) {
        item(key = "prompt") {
            DetailCardShell(first = true, last = true) {
                DetailCardHeader(label, overflows, expanded, onToggle)
                if (collapsed) {
                    CollapsedMarkdownGroup(
                        blocks,
                        fadeColor = LocalIosPalette.current.secondary,
                        onContentHeight = onContentHeight,
                    )
                } else {
                    MeasuredMarkdownColumn(blocks, null, onContentHeight)
                }
            }
        }
        return
    }
    item(key = "prompt-head") {
        DetailCardShell(first = true, last = false) {
            DetailCardHeader(label, overflows, expanded, onToggle)
        }
    }
    MarkdownBlocks.flowItems(blocks).forEachIndexed { i, part ->
        val last = i == MarkdownBlocks.flowItems(blocks).lastIndex && !overflows
        item(key = "prompt-$i") {
            DetailCardShell(first = false, last = last) {
                MarkdownBlockColumn(part.blocks)
            }
        }
    }
    if (overflows) {
        item(key = "prompt-end") {
            DetailCardShell(first = false, last = true) { }
        }
    }
}

fun LazyListScope.detailReplyItems(text: String?, isLive: Boolean, onOpenFile: (String) -> Unit) {
    if (text.isNullOrEmpty()) {
        item(key = "reply-empty") {
            Text(if (isLive) "还没有终态正文" else "没有正文", color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        }
        return
    }
    markdownFlowItems("reply", MarkdownBlocks.parse(text), onOpenFile)
}

fun LazyListScope.workspaceMarkdownItems(text: String, onOpenFile: (String) -> Unit) {
    markdownFlowItems("file", MarkdownBlocks.parse(text), onOpenFile)
}

@Composable
fun ChatTurnShell(user: Boolean, first: Boolean, last: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val bubble = LocalIosPalette.current.secondary
    val shape = RoundedCornerShape(
        topStart = if (first) 16.dp else 0.dp,
        topEnd = if (first) 16.dp else 0.dp,
        bottomStart = if (last) 16.dp else 0.dp,
        bottomEnd = if (last) 16.dp else 0.dp,
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (user) Arrangement.End else Arrangement.Start) {
        Column(
            Modifier
                .fillMaxWidth(if (user) 0.78f else 1f)
                .then(
                    if (user) {
                        Modifier
                            .clip(shape)
                            .background(bubble)
                            .padding(horizontal = 14.dp)
                            .padding(top = if (first) 8.dp else 0.dp, bottom = if (last) 8.dp else 0.dp)
                    } else Modifier.padding(top = if (first) 0.dp else 0.dp)
                ),
            horizontalAlignment = if (user) Alignment.End else Alignment.Start,
            content = content,
        )
    }
}

@Composable
fun DetailCardShell(first: Boolean, last: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val bubble = LocalIosPalette.current.secondary
    val shape = RoundedCornerShape(
        topStart = if (first) 12.dp else 0.dp,
        topEnd = if (first) 12.dp else 0.dp,
        bottomStart = if (last) 12.dp else 0.dp,
        bottomEnd = if (last) 12.dp else 0.dp,
    )
    Column(
        Modifier.fillMaxWidth().clip(shape).background(bubble).padding(horizontal = 12.dp)
            .padding(top = if (first) 12.dp else 4.dp, bottom = if (last) 12.dp else 4.dp),
        content = content,
    )
}

@Composable
fun DetailCardHeader(label: String, overflows: Boolean, expanded: Boolean, onToggle: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        if (overflows) BarButton(markdownToggleLabel(expanded), compact = true, onClick = onToggle)
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
fun MarkdownToggle(expanded: Boolean, onToggle: () -> Unit) {
    Text(
        markdownToggleLabel(expanded),
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.clickable(onClick = onToggle).padding(top = 6.dp),
    )
}

@Composable
fun MeasuredMarkdownColumn(
    blocks: List<MdBlock>,
    onWorkspaceFile: ((String) -> Unit)?,
    onContentHeight: (Float) -> Unit,
) {
    val density = LocalDensity.current
    MarkdownBlockColumn(
        blocks,
        modifier = Modifier.fillMaxWidth().onSizeChanged { size ->
            val h = size.height / density.density
            if (h > 0f) onContentHeight(h)
        },
        onWorkspaceFile = onWorkspaceFile,
    )
}
