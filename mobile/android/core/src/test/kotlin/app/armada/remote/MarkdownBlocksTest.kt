package app.armada.remote

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MarkdownBlocksTest {
    @Test
    fun nativeBlocksAppearInParentFlow() {
        val src = """
            # Title

            hello **bold** and *i* and `code`

            - one
            - two

            > quote

            ---

            1. first
            2. second

            [docs](https://example.com)
        """.trimIndent()
        val blocks = MarkdownBlocks.parse(src)
        assertTrue(blocks.any { it is MdBlock.Heading && it.level == 1 }, blocks.toString())
        assertTrue(blocks.any { it is MdBlock.Paragraph }, blocks.toString())
        assertTrue(blocks.any { it is MdBlock.ListBlock && !it.ordered }, blocks.toString())
        assertTrue(blocks.any { it is MdBlock.Quote }, blocks.toString())
        assertTrue(blocks.any { it is MdBlock.Rule }, blocks.toString())
        assertTrue(blocks.any { it is MdBlock.ListBlock && it.ordered }, blocks.toString())
        val para = blocks.filterIsInstance<MdBlock.Paragraph>().first()
        assertTrue(para.spans.any { it is MdInline.Bold && it.text == "bold" }, para.spans.toString())
        assertTrue(para.spans.any { it is MdInline.Italic && it.text == "i" }, para.spans.toString())
        assertTrue(para.spans.any { it is MdInline.Code && it.text == "code" }, para.spans.toString())
        val linkPara = blocks.filterIsInstance<MdBlock.Paragraph>().last()
        val link = linkPara.spans.filterIsInstance<MdInline.Link>().single()
        assertEquals("docs", link.label)
        assertEquals("https://example.com", link.href)
        val items = MarkdownBlocks.flowItems(blocks, threshold = 20)
        assertEquals(1, items.size, "short plain text stays one native group in the parent flow")
        assertEquals(MarkdownItemKind.Group, items.single().kind)
        assertFalse(items.any { it.kind == MarkdownItemKind.Island })
        assertTrue(items.single().blocks.all { !MarkdownBlocks.isWebViewIsland(it) })
        assertFalse(MarkdownBlocks.needsLift(blocks.take(3)))
    }

    @Test
    fun mermaidIsLiftedAsCappedIslandAndCodeTableStayNative() {
        val src = """
            intro

            ```mermaid
            flowchart TD
              A --> B
            ```

            ```
            const a = 1
            ```

            | 项 | 内容 |
            | --- | --- |
            | 根因 | 路由 |
        """.trimIndent()
        val blocks = MarkdownBlocks.parse(src)
        assertIs<MdBlock.Paragraph>(blocks[0])
        assertIs<MdBlock.Mermaid>(blocks[1])
        assertIs<MdBlock.CodeFence>(blocks[2])
        assertIs<MdBlock.Table>(blocks[3])
        assertTrue(MarkdownBlocks.isWebViewIsland(blocks[1]))
        assertFalse(MarkdownBlocks.isWebViewIsland(blocks[2]))
        assertFalse(MarkdownBlocks.isWebViewIsland(blocks[3]))
        blocks.forEach { block ->
            assertFalse(MarkdownBlocks.hasVerticalInnerScroller(block), block.toString())
        }
        val items = MarkdownBlocks.flowItems(blocks)
        assertTrue(items.size > 1, "mermaid forces a lift into multiple parent-list items")
        assertEquals(MarkdownItemKind.Island, items[1].kind)
        assertTrue(items[1].blocks.single() is MdBlock.Mermaid)
        assertTrue(items.filter { it.blocks.any { b -> b is MdBlock.CodeFence || b is MdBlock.Table } }
            .all { it.kind == MarkdownItemKind.Group })
    }

    @Test
    fun manyBlocksLiftIntoParentList() {
        val src = (1..8).joinToString("\n\n") { "para $it" }
        val blocks = MarkdownBlocks.parse(src)
        assertEquals(8, blocks.size)
        assertTrue(MarkdownBlocks.needsLift(blocks))
        val items = MarkdownBlocks.flowItems(blocks)
        assertEquals(8, items.size)
        assertTrue(items.all { it.kind == MarkdownItemKind.Group && it.blocks.size == 1 })
    }

    @Test
    fun collapsedGroupClipsWithoutInnerScroll() {
        assertEquals(180f, MarkdownBlocks.COLLAPSED_PREVIEW_DP)
        assertEquals(28f, MarkdownBlocks.COLLAPSED_FADE_DP)
        assertEquals(180f, MarkdownBlocks.collapsedClipHeight(2_000f))
        assertEquals(40f, MarkdownBlocks.collapsedClipHeight(40f))
        assertEquals(24f, MarkdownBlocks.collapsedClipHeight(10f))
        assertFalse(MarkdownBlocks.collapsedUsesInnerScroll())
    }

    @Test
    fun mermaidIslandCapNeverLayoutsFullHeightWebView() {
        assertEquals(400f, MarkdownBlocks.mermaidIslandHeight(400f, 1_200f))
        assertEquals(1_200f, MarkdownBlocks.mermaidIslandHeight(8_000f, 1_200f))
        assertEquals(1f, MarkdownBlocks.mermaidIslandHeight(0f, 1_200f))
        val laidOut = MarkdownBlocks.webViewLayoutHeight(50_000f, 955f)
        assertEquals(955f, laidOut)
        assertTrue(laidOut < 50_000f)
        assertTrue(laidOut.isFinite())
        assertTrue(laidOut > 0f)
    }

    @Test
    fun workspacePathRewritingStaysOnLinks() {
        val blocks = MarkdownBlocks.parse("[spec](docs/foo.md)")
        val link = (blocks.single() as MdBlock.Paragraph).spans.filterIsInstance<MdInline.Link>().single()
        assertTrue(link.href.contains("armada-file://preview?p="), link.href)
        val html = MarkdownHtml.from("[spec](docs/foo.md)")
        assertTrue(html.contains("armada-file://preview?p="), html)
    }

    @Test
    fun mermaidDocumentKeepsBridgeContractAndNoPercentHeight() {
        val html = MarkdownHtml.mermaidDocument("flowchart TD\n  A[\"<b>\"] --> B")
        assertTrue(html.contains("class=\"mermaid\""), html)
        assertTrue(html.contains("&lt;b&gt;"), html)
        assertTrue(html.contains("mermaid-boot.js"), html)
        assertFalse(Regex("html,\\s*body\\s*\\{[^}]*height:\\s*100%").containsMatchIn(html), html)
        assertTrue(html.contains("height: auto"), html)
        assertFalse(html.contains("70vh"), html)
        val sized = MarkdownHtml.mermaidDocument("flowchart TD\nA-->B", viewportPx = 400)
        assertTrue(sized.contains("--armada-vh: 400px"), sized)
    }

    @Test
    fun mdScaleMatchesWebCss() {
        assertEquals(1f, MarkdownBlocks.mdScale("normal"))
        assertEquals(1.25f, MarkdownBlocks.mdScale("large"))
        assertEquals(1.5f, MarkdownBlocks.mdScale("xlarge"))
    }
}
