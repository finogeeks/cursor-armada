import SwiftUI

enum MdInline: Equatable {
    case text(String)
    case code(String)
    case bold(String)
    case italic(String)
    case link(label: String, href: String)
}

enum MdBlock: Equatable {
    case paragraph([MdInline])
    case heading(level: Int, spans: [MdInline])
    case quote([MdInline])
    case rule
    case list(ordered: Bool, items: [[MdInline]])
    case codeFence(lang: String, code: String)
    case table(head: [[MdInline]], body: [[[MdInline]]])
    case mermaid(String)
}

enum MarkdownItemKind {
    case group
    case island
}

struct MarkdownFlowItem {
    let kind: MarkdownItemKind
    let blocks: [MdBlock]
}

enum MarkdownBlocks {
    static let collapsedPreview: CGFloat = 180
    static let collapsedFade: CGFloat = 28
    static let liftThreshold = 6

    static func parse(_ source: String) -> [MdBlock] {
        splitFences(source.replacingOccurrences(of: "\r\n", with: "\n"))
    }

    static func isWebViewIsland(_ block: MdBlock) -> Bool {
        if case .mermaid = block { return true }
        return false
    }

    static func hasVerticalInnerScroller(_ block: MdBlock) -> Bool { false }

    static func mermaidIslandHeight(_ content: CGFloat, cap: CGFloat) -> CGFloat {
        min(max(content, 1), max(cap, 1))
    }

    static func webViewLayoutHeight(_ content: CGFloat, cap: CGFloat) -> CGFloat {
        mermaidIslandHeight(content, cap: cap)
    }

    static func needsLift(_ blocks: [MdBlock], threshold: Int = liftThreshold) -> Bool {
        blocks.contains(where: isWebViewIsland) || blocks.count > threshold
    }

    static func flowItems(_ blocks: [MdBlock], threshold: Int = liftThreshold) -> [MarkdownFlowItem] {
        if !needsLift(blocks, threshold: threshold) {
            return [MarkdownFlowItem(kind: .group, blocks: blocks)]
        }
        return blocks.map { block in
            if isWebViewIsland(block) {
                return MarkdownFlowItem(kind: .island, blocks: [block])
            }
            return MarkdownFlowItem(kind: .group, blocks: [block])
        }
    }

    static func collapsedClipHeight(_ contentHeight: CGFloat, cap: CGFloat = collapsedPreview, minHeight: CGFloat = 24) -> CGFloat {
        min(max(contentHeight, minHeight), cap)
    }

    static func collapsedUsesInnerScroll() -> Bool { false }

    static func mdScale(_ fontScale: String) -> CGFloat {
        switch fontScale {
        case "large": return 1.25
        case "xlarge": return 1.5
        default: return 1
        }
    }

    static func renderArticle(_ blocks: [MdBlock]) -> String {
        blocks.map(renderBlock).joined()
    }

    private static func renderBlock(_ b: MdBlock) -> String {
        switch b {
        case .mermaid(let code):
            return "<div class=\"mermaid\">\(escape(code))</div>"
        case .codeFence(_, let code):
            return "<pre><code>\(escape(code))</code></pre>"
        case .paragraph(let spans):
            return "<p>\(renderInlines(spans))</p>"
        case .heading(let level, let spans):
            return "<h\(level)>\(renderInlines(spans))</h\(level)>"
        case .quote(let spans):
            return "<blockquote>\(renderInlines(spans))</blockquote>"
        case .rule:
            return "<hr>"
        case .list(let ordered, let items):
            let tag = ordered ? "ol" : "ul"
            return "<\(tag)>" + items.map { "<li>\(renderInlines($0))</li>" }.joined() + "</\(tag)>"
        case .table(let head, let body):
            var html = "<div class=\"wrap\"><table><thead><tr>"
            html += head.map { "<th>\(renderInlines($0))</th>" }.joined()
            html += "</tr></thead><tbody>"
            for r in body {
                html += "<tr>" + r.map { "<td>\(renderInlines($0))</td>" }.joined() + "</tr>"
            }
            html += "</tbody></table></div>"
            return html
        }
    }

    private static func renderInlines(_ spans: [MdInline]) -> String {
        spans.map { span in
            switch span {
            case .text(let t): return escape(t)
            case .code(let t): return "<code>\(escape(t))</code>"
            case .bold(let t): return "<strong>\(escape(t))</strong>"
            case .italic(let t): return "<em>\(escape(t))</em>"
            case .link(let label, let href):
                let escaped = href.replacingOccurrences(of: "\"", with: "&quot;")
                return "<a href=\"\(escaped)\">\(escape(label))</a>"
            }
        }.joined()
    }

    private static func escape(_ s: String) -> String {
        s.replacingOccurrences(of: "&", with: "&amp;")
            .replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;")
    }

    private static func fenceLang(_ info: String) -> String {
        let token = info.trimmingCharacters(in: .whitespaces).split(whereSeparator: { $0 == " " || $0 == "\t" }).first.map(String.init) ?? ""
        return token.lowercased()
    }

    private static func splitFences(_ source: String) -> [MdBlock] {
        var out: [MdBlock] = []
        var rest = source
        while let start = rest.range(of: "```") {
            let before = String(rest[..<start.lowerBound])
            if !before.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                out.append(contentsOf: parseFlow(before))
            }
            rest = String(rest[start.upperBound...])
            let nl = rest.firstIndex(of: "\n") ?? rest.endIndex
            let lang = fenceLang(String(rest[..<nl]))
            rest = nl == rest.endIndex ? "" : String(rest[rest.index(after: nl)...])
            let code: String
            if let end = rest.range(of: "```") {
                code = String(rest[..<end.lowerBound]).trimmingCharacters(in: .newlines)
                rest = String(rest[end.upperBound...])
                if rest.hasPrefix("\n") { rest.removeFirst() }
            } else {
                code = rest
                rest = ""
            }
            out.append(lang == "mermaid" ? .mermaid(code) : .codeFence(lang: lang, code: code))
        }
        if !rest.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            out.append(contentsOf: parseFlow(rest))
        }
        return out
    }

    private static func parseFlow(_ text: String) -> [MdBlock] {
        let lines = text.split(separator: "\n", omittingEmptySubsequences: false).map(String.init)
        var i = 0
        var out: [MdBlock] = []
        while i < lines.count {
            let t = lines[i].trimmingCharacters(in: .whitespaces)
            if t.isEmpty { i += 1; continue }
            if t.hasPrefix("|") && t.contains("|") {
                var rows: [String] = []
                while i < lines.count {
                    let r = lines[i].trimmingCharacters(in: .whitespaces)
                    if r.hasPrefix("|") { rows.append(r); i += 1 } else { break }
                }
                if let table = parseTable(rows) { out.append(table) }
                continue
            }
            if t == "---" || t == "***" || t == "___" {
                out.append(.rule)
                i += 1
                continue
            }
            if t.hasPrefix("> ") || t == ">" {
                var buf: [String] = []
                while i < lines.count {
                    let r = lines[i].trimmingCharacters(in: .whitespaces)
                    if r.hasPrefix("> ") { buf.append(String(r.dropFirst(2))); i += 1 }
                    else if r == ">" { buf.append(""); i += 1 }
                    else { break }
                }
                out.append(.quote(parseInlines(buf.joined(separator: " "))))
                continue
            }
            if let h = heading(t) {
                out.append(.heading(level: h.level, spans: parseInlines(h.text)))
                i += 1
                continue
            }
            if isUl(t) || isOl(t) {
                let ordered = isOl(t)
                var items: [[MdInline]] = []
                while i < lines.count {
                    let r = lines[i].trimmingCharacters(in: .whitespaces)
                    if ordered, let item = olItem(r) { items.append(parseInlines(item)); i += 1 }
                    else if !ordered, let item = ulItem(r) { items.append(parseInlines(item)); i += 1 }
                    else { break }
                }
                out.append(.list(ordered: ordered, items: items))
                continue
            }
            var para: [String] = [t]
            i += 1
            while i < lines.count {
                let r = lines[i].trimmingCharacters(in: .whitespaces)
                if r.isEmpty || r.hasPrefix("|") || r.hasPrefix("#") || r.hasPrefix("> ") || isUl(r) || isOl(r) || r == "---" { break }
                para.append(r)
                i += 1
            }
            out.append(.paragraph(parseInlines(para.joined(separator: " "))))
        }
        return out
    }

    private static func heading(_ t: String) -> (level: Int, text: String)? {
        if t.hasPrefix("### ") { return (3, String(t.dropFirst(4))) }
        if t.hasPrefix("## ") { return (2, String(t.dropFirst(3))) }
        if t.hasPrefix("# ") { return (1, String(t.dropFirst(2))) }
        return nil
    }

    private static func isUl(_ t: String) -> Bool { t.hasPrefix("- ") || t.hasPrefix("* ") }
    private static func ulItem(_ t: String) -> String? {
        if t.hasPrefix("- ") { return String(t.dropFirst(2)) }
        if t.hasPrefix("* ") { return String(t.dropFirst(2)) }
        return nil
    }
    private static func isOl(_ t: String) -> Bool { olItem(t) != nil }
    private static func olItem(_ t: String) -> String? {
        guard let dot = t.firstIndex(of: ".") else { return nil }
        let n = t[..<dot]
        guard !n.isEmpty, n.allSatisfy(\.isNumber) else { return nil }
        let rest = t[t.index(after: dot)...]
        guard rest.hasPrefix(" ") else { return nil }
        return String(rest.dropFirst())
    }

    private static func parseTable(_ rows: [String]) -> MdBlock? {
        let parsed = rows.map { row -> [String] in
            var parts = row.split(separator: "|", omittingEmptySubsequences: false).map { $0.trimmingCharacters(in: .whitespaces) }
            if parts.first == "" { parts.removeFirst() }
            if parts.last == "" { parts.removeLast() }
            return parts
        }.filter { row in !row.allSatisfy { $0.allSatisfy({ $0 == "-" || $0 == ":" || $0.isWhitespace }) } }
        guard let head = parsed.first else { return nil }
        let body = Array(parsed.dropFirst())
        return .table(head: head.map(parseInlines), body: body.map { $0.map(parseInlines) })
    }

    static func parseInlines(_ raw: String) -> [MdInline] {
        guard let re = try? NSRegularExpression(pattern: #"`([^`]+)`|\*\*([^*]+)\*\*|\*([^*]+)\*|\[([^\]]+)\]\(([^)]+)\)"#) else {
            return raw.isEmpty ? [] : [.text(raw)]
        }
        let ns = raw as NSString
        let matches = re.matches(in: raw, range: NSRange(location: 0, length: ns.length))
        var out: [MdInline] = []
        var cursor = 0
        for m in matches {
            if m.range.location > cursor {
                out.append(.text(ns.substring(with: NSRange(location: cursor, length: m.range.location - cursor))))
            }
            if m.range(at: 1).location != NSNotFound {
                out.append(.code(ns.substring(with: m.range(at: 1))))
            } else if m.range(at: 2).location != NSNotFound {
                out.append(.bold(ns.substring(with: m.range(at: 2))))
            } else if m.range(at: 3).location != NSNotFound {
                out.append(.italic(ns.substring(with: m.range(at: 3))))
            } else {
                let label = ns.substring(with: m.range(at: 4))
                let href = WorkspaceFileLink.rewrite(ns.substring(with: m.range(at: 5)))
                out.append(.link(label: label, href: href))
            }
            cursor = m.range.location + m.range.length
        }
        if cursor < ns.length {
            out.append(.text(ns.substring(from: cursor)))
        }
        return out.filter { if case .text(let t) = $0 { return !t.isEmpty } else { return true } }
    }
}

private struct BlockHeightKey: PreferenceKey {
    static var defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = nextValue()
    }
}

struct MarkdownBlockColumn: View {
    let blocks: [MdBlock]
    var onWorkspaceFile: ((String) -> Void)? = nil
    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            ForEach(Array(blocks.enumerated()), id: \.offset) { _, block in
                MarkdownBlockView(block: block, onWorkspaceFile: onWorkspaceFile)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

struct CollapsedMarkdownGroup: View {
    let blocks: [MdBlock]
    var fadeColor: Color
    var minHeight: CGFloat = 24
    var onContentHeight: ((CGFloat) -> Void)? = nil
    @State private var contentH: CGFloat = 24

    var body: some View {
        let clipH = MarkdownBlocks.collapsedClipHeight(contentH, minHeight: minHeight)
        let overflows = contentH > MarkdownBlocks.collapsedPreview
        ZStack(alignment: .bottom) {
            MarkdownBlockColumn(blocks: blocks)
                .fixedSize(horizontal: false, vertical: true)
                .background(
                    GeometryReader { g in
                        Color.clear.preference(key: BlockHeightKey.self, value: g.size.height)
                    }
                )
                .frame(maxWidth: .infinity, alignment: .top)
            if overflows {
                LinearGradient(colors: [fadeColor.opacity(0), fadeColor], startPoint: .top, endPoint: .bottom)
                    .frame(height: MarkdownBlocks.collapsedFade)
                    .allowsHitTesting(false)
            }
        }
        .frame(height: clipH, alignment: .top)
        .clipped()
        .onPreferenceChange(BlockHeightKey.self) { h in
            if h > 0, abs(h - contentH) > 0.5 {
                contentH = h
                onContentHeight?(h)
            }
        }
    }
}

struct MarkdownBlockView: View {
    let block: MdBlock
    var onWorkspaceFile: ((String) -> Void)? = nil
    @EnvironmentObject var appearance: Appearance
    @Environment(\.hub) private var hub

    private var scale: CGFloat { MarkdownBlocks.mdScale(appearance.fontScale) }
    private var dark: Bool { appearance.theme != "light" }
    private var fg: Color { dark ? Color(hex: 0xFAFAFA) : Color(hex: 0x0A0A0A) }
    private var muted: Color { dark ? Color(hex: 0xA3A3A3) : Color(hex: 0x737373) }
    private var codeBg: Color { dark ? Color(hex: 0x171717) : Color(hex: 0xF5F5F5) }
    private var codeFg: Color { dark ? Color(hex: 0xFAFAFA) : Color(hex: 0x0A0A0A) }
    private var border: Color { dark ? Color(hex: 0x2A2A2A) : Color(hex: 0xE5E5E5) }
    private var link: Color { dark ? Color(hex: 0x599CE7) : Color(hex: 0x3B82C4) }
    private var quote: Color { dark ? Color(hex: 0x2A2A2A) : Color(hex: 0xE5E5E5) }

    var body: some View {
        switch block {
        case .paragraph(let spans):
            MarkdownInlineText(spans: spans, size: 13 * scale, weight: .regular, color: fg, link: link, codeBg: codeBg, codeFg: codeFg, scale: scale, onWorkspaceFile: onWorkspaceFile)
        case .heading(let level, let spans):
            let size: CGFloat = level == 1 ? 16 : (level == 2 ? 15 : 14)
            let weight: Font.Weight = level <= 2 ? .semibold : .medium
            MarkdownInlineText(spans: spans, size: size * scale, weight: weight, color: fg, link: link, codeBg: codeBg, codeFg: codeFg, scale: scale, onWorkspaceFile: onWorkspaceFile)
        case .quote(let spans):
            HStack(alignment: .top, spacing: 12) {
                Rectangle().fill(quote).frame(width: 2)
                MarkdownInlineText(spans: spans, size: 13 * scale, weight: .regular, color: muted, link: link, codeBg: codeBg, codeFg: codeFg, scale: scale, onWorkspaceFile: onWorkspaceFile)
            }
        case .rule:
            Divider().background(border).padding(.vertical, 4)
        case .list(let ordered, let items):
            VStack(alignment: .leading, spacing: 2) {
                ForEach(Array(items.enumerated()), id: \.offset) { i, spans in
                    HStack(alignment: .top, spacing: 0) {
                        Text(ordered ? "\(i + 1)." : "•")
                            .font(.system(size: 13 * scale))
                            .foregroundStyle(fg)
                            .frame(width: 20, alignment: .leading)
                        MarkdownInlineText(spans: spans, size: 13 * scale, weight: .regular, color: fg, link: link, codeBg: codeBg, codeFg: codeFg, scale: scale, onWorkspaceFile: onWorkspaceFile)
                    }
                }
            }
        case .codeFence(_, let code):
            ScrollView(.horizontal, showsIndicators: true) {
                Text(code)
                    .font(.system(size: 12 * scale, design: .monospaced))
                    .foregroundStyle(codeFg)
                    .fixedSize(horizontal: true, vertical: true)
                    .padding(10)
            }
            .background(codeBg)
            .clipShape(RoundedRectangle(cornerRadius: 6))
        case .table(let head, let body):
            NativeMarkdownTable(head: head, body: body, scale: scale, fg: fg, border: border, link: link, codeBg: codeBg, codeFg: codeFg, onWorkspaceFile: onWorkspaceFile)
        case .mermaid(let code):
            MarkdownMermaidIsland(code: code)
        }
    }
}

struct MarkdownInlineText: View {
    let spans: [MdInline]
    let size: CGFloat
    let weight: Font.Weight
    let color: Color
    let link: Color
    let codeBg: Color
    let codeFg: Color
    let scale: CGFloat
    var onWorkspaceFile: ((String) -> Void)? = nil

    var body: some View {
        Text(attributed)
            .environment(\.openURL, OpenURLAction { url in
                if let path = WorkspaceFileLink.path(from: url) {
                    onWorkspaceFile?(path)
                    return .handled
                }
                return .systemAction
            })
            .frame(maxWidth: .infinity, alignment: .leading)
            .fixedSize(horizontal: false, vertical: true)
    }

    private var attributed: AttributedString {
        var out = AttributedString()
        for span in spans {
            var piece: AttributedString
            switch span {
            case .text(let t):
                piece = AttributedString(t)
                piece.font = .system(size: size, weight: weight)
                piece.foregroundColor = color
            case .bold(let t):
                piece = AttributedString(t)
                piece.font = .system(size: size, weight: .semibold)
                piece.foregroundColor = color
            case .italic(let t):
                piece = AttributedString(t)
                piece.font = .system(size: size, weight: weight).italic()
                piece.foregroundColor = color
            case .code(let t):
                piece = AttributedString(t)
                piece.font = .system(size: 12 * scale, design: .monospaced)
                piece.foregroundColor = codeFg
                piece.backgroundColor = codeBg
            case .link(let label, let href):
                piece = AttributedString(label)
                piece.font = .system(size: size, weight: weight)
                piece.foregroundColor = link
                if let url = URL(string: href) {
                    piece.link = url
                }
            }
            out.append(piece)
        }
        return out
    }
}

struct NativeMarkdownTable: View {
    let head: [[MdInline]]
    let body: [[[MdInline]]]
    let scale: CGFloat
    let fg: Color
    let border: Color
    let link: Color
    let codeBg: Color
    let codeFg: Color
    var onWorkspaceFile: ((String) -> Void)? = nil

    var body: some View {
        let cols = max(head.count, body.map(\.count).max() ?? 0)
        ScrollView(.horizontal, showsIndicators: true) {
            VStack(alignment: .leading, spacing: 0) {
                tableRow(head, cols: cols, header: true)
                ForEach(Array(body.enumerated()), id: \.offset) { _, row in
                    tableRow(row, cols: cols, header: false)
                }
            }
        }
    }

    @ViewBuilder
    private func tableRow(_ row: [[MdInline]], cols: Int, header: Bool) -> some View {
        HStack(alignment: .top, spacing: 0) {
            ForEach(0..<cols, id: \.self) { i in
                let cell = i < row.count ? row[i] : []
                MarkdownInlineText(spans: cell, size: 12 * scale, weight: header ? .semibold : .regular, color: fg, link: link, codeBg: codeBg, codeFg: codeFg, scale: scale, onWorkspaceFile: onWorkspaceFile)
                    .frame(minWidth: 96, alignment: .leading)
                    .padding(.horizontal, 8)
                    .padding(.vertical, 4)
                    .overlay(Rectangle().stroke(border, lineWidth: 1))
            }
        }
    }
}

/// Mermaid is the only default WebView island. Frame height is always
/// min(content, cap) in points; `--armada-vh` is the same height in points
/// (WKWebView CSS px == points at initial-scale=1). Never layout the web view
/// at unbounded height.
struct MarkdownMermaidIsland: View {
    let code: String
    @State private var measured: CGFloat = 80

    var body: some View {
        let cap = currentMarkdownSafeMaxHeight()
        let shown = MarkdownBlocks.mermaidIslandHeight(measured, cap: cap)
        MarkdownWebView(
            text: "```mermaid\n\(code)\n```",
            height: $measured,
            scrollEnabled: measured > shown + 0.5
        )
        .frame(height: shown, alignment: .top)
        .clipped()
    }
}

struct MarkdownDocumentView: View {
    let text: String
    var onWorkspaceFile: ((String) -> Void)? = nil

    var body: some View {
        let blocks = MarkdownBlocks.parse(text)
        VStack(alignment: .leading, spacing: 8) {
            ForEach(Array(MarkdownBlocks.flowItems(blocks).enumerated()), id: \.offset) { _, part in
                MarkdownBlockColumn(blocks: part.blocks, onWorkspaceFile: onWorkspaceFile)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

extension Color {
    init(hex: UInt32) {
        self.init(
            red: Double((hex >> 16) & 0xFF) / 255,
            green: Double((hex >> 8) & 0xFF) / 255,
            blue: Double(hex & 0xFF) / 255
        )
    }
}
