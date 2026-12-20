import SwiftUI
import UIKit
import WebKit

struct TextReader: View {
    let url: URL
    let textOffset: Double
    let onScroll: (Double) -> Void
    let control: ReaderControl
    @State private var text: String?
    @State private var failed = false
    @State private var source = true
    @State private var formatted: String?
    @State private var html: String?
    @State private var latestOffset = 0.0
    @State private var pendingLink: URL?
    @Environment(\.openURL) private var openURL

    private var ext: String { url.pathExtension.lowercased() }
    private var markdown: Bool { DocumentKind.isMarkdown(ext) }
    private var language: String? { DocumentKind.sourceLanguage(url.lastPathComponent) }

    var body: some View {
        Group {
            if let text {
                VStack(spacing: 0) {
                    if formatted != nil || (markdown && html != nil) {
                        Picker("Text display", selection: $source) {
                            Text(markdown ? "Preview" : "Formatted").tag(false)
                            Text("Source").tag(true)
                        }
                        .pickerStyle(.segmented)
                        .padding(6)
                        .xfilesGlass(in: Capsule())
                        .padding(.horizontal)
                        .padding(.vertical, 8)
                    }
                    if let html, !source {
                        RenderedTextSurface(
                            html: html, offset: latestOffset, control: control, hasSource: markdown,
                            onSource: { source = $0 }, onScroll: saveOffset, onLink: { pendingLink = $0 }
                        )
                    } else {
                        TextSurface(
                            text: source ? text : formatted ?? text, offset: latestOffset, control: control,
                            formatted: formatted != nil || (markdown && html != nil),
                            monospaced: markdown || language != nil || ext == "json",
                            onSource: { source = $0 }, onScroll: saveOffset
                        )
                    }
                }
            } else if failed {
                QuickLookReader(url: url).preview
            } else {
                ProgressView("Reading text")
            }
        }
        .task(id: url) {
            text = nil
            html = nil
            failed = false
            let read = Task.detached(priority: .userInitiated) { [url] in
                let text = Self.readText(url)
                var formatted: String?
                if url.pathExtension.lowercased() == "json", let text,
                   let object = try? JSONSerialization.jsonObject(with: Data(text.utf8), options: .fragmentsAllowed),
                   let encoded = try? JSONSerialization.data(withJSONObject: object, options: [.prettyPrinted, .sortedKeys, .fragmentsAllowed]) {
                    formatted = String(decoding: encoded, as: UTF8.self)
                }
                return (text, formatted)
            }
            let loaded = await read.value
            guard !Task.isCancelled else { return }
            var rendered: String?
            if let raw = loaded.0 {
                if markdown {
                    rendered = try? await DocumentEngine.run(EngineRequest(operation: "markdownPreview", text: raw))
                } else if let language {
                    rendered = try? await DocumentEngine.run(EngineRequest(operation: "sourcePreview", resource: language, text: raw))
                }
            }
            guard !Task.isCancelled else { return }
            latestOffset = textOffset
            text = loaded.0
            formatted = loaded.1
            html = rendered
            source = rendered == nil
            failed = text == nil
        }
        .alert("Open this link?", isPresented: Binding(
            get: { pendingLink != nil }, set: { if !$0 { pendingLink = nil } }
        ), presenting: pendingLink) { url in
            Button("Open") { openURL(url) }
            Button("Cancel", role: .cancel) {}
        } message: { url in
            Text(url.absoluteString)
        }
    }

    private func saveOffset(_ offset: Double) {
        latestOffset = offset
        onScroll(offset)
    }

    nonisolated static func readText(_ url: URL) -> String? {
        let limit = 1_048_576
        guard let handle = try? FileHandle(forReadingFrom: url) else { return nil }
        defer { try? handle.close() }
        do {
            let data = try handle.read(upToCount: limit + 1) ?? Data()
            guard data.count <= limit else { return nil }
            if data.starts(with: [0xFF, 0xFE]) || data.starts(with: [0xFE, 0xFF]) {
                return String(data: data, encoding: .utf16)
            }
            return String(data: data, encoding: .utf8)
        } catch {
            return nil
        }
    }
}

private struct TextSurface: UIViewRepresentable {
    let text: String
    let offset: Double
    let control: ReaderControl
    let formatted: Bool
    let monospaced: Bool
    let onSource: (Bool) -> Void
    let onScroll: (Double) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(control: control, onScroll: onScroll) }

    func makeUIView(context: Context) -> PositionedView {
        let view = PositionedView()
        view.isEditable = false
        view.isSelectable = true
        view.adjustsFontForContentSizeCategory = true
        view.textColor = .label
        view.backgroundColor = .systemBackground
        view.show(text, monospaced: monospaced)
        view.pendingOffset = offset.isFinite ? max(offset, 0) : 0
        view.delegate = context.coordinator
        return view
    }

    func updateUIView(_ uiView: PositionedView, context: Context) {
        let coordinator = context.coordinator
        coordinator.onScroll = onScroll
        if uiView.text != text || uiView.monospaced != monospaced {
            uiView.pendingOffset = offset.isFinite ? max(offset, 0) : 0
            uiView.show(text, monospaced: monospaced)
            uiView.setNeedsLayout()
        }
        var capabilities: Set<ReaderCommand.Capability> = [.scroll, .zoom]
        if formatted { capabilities.insert(.source) }
        control.install(owner: coordinator.owner, supports: capabilities) { [weak uiView] command in
            guard let view = uiView else { return .unavailable("This file is closed.") }
            let limit = max(0, view.contentSize.height - view.bounds.height + view.adjustedContentInset.bottom)
            switch command {
            case .source(let show): onSource(show)
            case .zoom(let bigger):
                let base = view.font ?? .preferredFont(forTextStyle: .body)
                view.font = base.withSize(min(44, max(12, base.pointSize + (bigger ? 2 : -2))))
            case .top: view.setContentOffset(.zero, animated: false)
            case .bottom: view.setContentOffset(CGPoint(x: 0, y: limit), animated: false)
            case .scroll(let direction):
                let y = min(limit, max(0, view.contentOffset.y + view.bounds.height * 0.8 * CGFloat(direction)))
                view.setContentOffset(CGPoint(x: 0, y: y), animated: false)
            default: return .unavailable("This text view doesn’t support that action.")
            }
            return .done
        }
    }

    static func dismantleUIView(_ view: PositionedView, coordinator: Coordinator) {
        view.delegate = nil
        coordinator.control.remove(owner: coordinator.owner)
    }

    final class PositionedView: UITextView {
        var pendingOffset: Double?
        private(set) var monospaced = false

        func show(_ text: String, monospaced: Bool) {
            self.monospaced = monospaced
            self.text = text
            font = monospaced
                ? UIFontMetrics(forTextStyle: .callout).scaledFont(for: .monospacedSystemFont(ofSize: 15, weight: .regular))
                : .preferredFont(forTextStyle: .body)
            let paragraph = NSMutableParagraphStyle()
            paragraph.lineSpacing = monospaced ? 3 : 6
            paragraph.lineBreakMode = .byWordWrapping
            textStorage.addAttribute(.paragraphStyle, value: paragraph, range: NSRange(location: 0, length: textStorage.length))
        }

        override func layoutSubviews() {
            let inset = monospaced ? 14 : max(18, (bounds.width - 688) / 2)
            let margins = UIEdgeInsets(top: 22, left: inset, bottom: 36, right: inset)
            if textContainerInset != margins { textContainerInset = margins }
            super.layoutSubviews()
            guard let offset = pendingOffset, !bounds.isEmpty, contentSize.height > 0 else { return }
            pendingOffset = nil
            let maximum = max(0, contentSize.height - bounds.height + adjustedContentInset.bottom)
            setContentOffset(CGPoint(x: 0, y: min(CGFloat(offset), maximum)), animated: false)
        }
    }

    @MainActor
    final class Coordinator: NSObject, UITextViewDelegate {
        var onScroll: (Double) -> Void
        let control: ReaderControl
        let owner = UUID()
        init(control: ReaderControl, onScroll: @escaping (Double) -> Void) {
            self.control = control
            self.onScroll = onScroll
        }

        func scrollViewDidScroll(_ scrollView: UIScrollView) {
            guard let view = scrollView as? PositionedView, view.pendingOffset == nil else { return }
            onScroll(max(0, Double(view.contentOffset.y)))
        }
    }
}

private struct RenderedTextSurface: UIViewRepresentable {
    let html: String
    let offset: Double
    let control: ReaderControl
    let hasSource: Bool
    let onSource: (Bool) -> Void
    let onScroll: (Double) -> Void
    let onLink: (URL) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(control: control) }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.defaultWebpagePreferences.allowsContentJavaScript = false
        configuration.websiteDataStore = .nonPersistent()
        let web = WKWebView(frame: .zero, configuration: configuration)
        web.isOpaque = false
        web.backgroundColor = .systemBackground
        web.scrollView.backgroundColor = .systemBackground
        web.navigationDelegate = context.coordinator
        web.scrollView.delegate = context.coordinator
        return web
    }

    func updateUIView(_ web: WKWebView, context: Context) {
        let coordinator = context.coordinator
        coordinator.onScroll = onScroll
        coordinator.onLink = onLink
        if coordinator.html != html {
            coordinator.html = html
            coordinator.initialOffset = offset.isFinite ? max(0, offset) : 0
            web.loadHTMLString(html, baseURL: nil)
        }
        var capabilities: Set<ReaderCommand.Capability> = [.scroll, .zoom]
        if hasSource { capabilities.insert(.source) }
        control.install(owner: coordinator.owner, supports: capabilities) { [weak web] command in
            guard let web else { return .unavailable("This file is closed.") }
            let scroll = web.scrollView
            let limit = max(0, scroll.contentSize.height - scroll.bounds.height + scroll.adjustedContentInset.bottom)
            switch command {
            case .source(let show): onSource(show)
            case .zoom(let bigger): web.pageZoom = min(2.5, max(0.7, web.pageZoom + (bigger ? 0.15 : -0.15)))
            case .top: scroll.setContentOffset(CGPoint(x: scroll.contentOffset.x, y: 0), animated: false)
            case .bottom: scroll.setContentOffset(CGPoint(x: scroll.contentOffset.x, y: limit), animated: false)
            case .scroll(let direction):
                let y = min(limit, max(0, scroll.contentOffset.y + scroll.bounds.height * 0.8 * CGFloat(direction)))
                scroll.setContentOffset(CGPoint(x: scroll.contentOffset.x, y: y), animated: false)
            default: return .unavailable("This preview doesn’t support that action.")
            }
            return .done
        }
    }

    static func dismantleUIView(_ web: WKWebView, coordinator: Coordinator) {
        web.stopLoading()
        web.navigationDelegate = nil
        web.scrollView.delegate = nil
        coordinator.control.remove(owner: coordinator.owner)
    }

    @MainActor
    final class Coordinator: NSObject, WKNavigationDelegate, UIScrollViewDelegate {
        let control: ReaderControl
        let owner = UUID()
        var html: String?
        var initialOffset: Double?
        var onScroll: ((Double) -> Void)?
        var onLink: ((URL) -> Void)?

        init(control: ReaderControl) { self.control = control }

        func webView(_ web: WKWebView, didFinish navigation: WKNavigation!) {
            guard let offset = initialOffset else { return }
            let scroll = web.scrollView
            let limit = max(0, scroll.contentSize.height - scroll.bounds.height + scroll.adjustedContentInset.bottom)
            scroll.setContentOffset(CGPoint(x: 0, y: min(CGFloat(offset), limit)), animated: false)
            initialOffset = nil
        }

        func webView(_ web: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy {
            guard let url = action.request.url else { return .cancel }
            let page = url.absoluteString.split(separator: "#", maxSplits: 1).first
            if page == "about:blank", action.targetFrame?.isMainFrame == true { return .allow }
            if action.navigationType == .linkActivated,
               let scheme = url.scheme?.lowercased(), ["https", "http", "mailto"].contains(scheme) {
                onLink?(url)
            }
            return .cancel
        }

        func scrollViewDidScroll(_ scrollView: UIScrollView) {
            if initialOffset == nil { onScroll?(max(0, Double(scrollView.contentOffset.y))) }
        }
    }
}
