import SwiftUI
import PDFKit
import Translation

struct ReaderScreen: View {
    let id: UUID
    let library: LibraryModel
    var startPage: Int? = nil
    @Environment(\.scenePhase) private var scenePhase
    @State private var file: ReaderFile?
    @State private var progress: ReaderProgress?
    @State private var failure: String?
    @State private var panel: Panel?
    @State private var next: ReadDestination?
    @State private var pageJump: PDFPageJump?
    @State private var currentPDFPage = 0
    @State private var control = ReaderControl()
    @State private var commandAfterDismissal: ReaderCommand?
    @State private var destinationAfterDismissal: FilyDestination?
    @State private var toolPreset: DocumentTools.Operation?
    @State private var chromeHidden = false
    @State private var isBookmarked = false

    private enum Panel: String, Identifiable {
        case tools, fily, signatures, editText, markup, scanner, duplicates, contents, translation
        var id: Self { self }
    }

    // A single tap hides the navigation bar and status bar on the readers one reads through, and the next
    // tap brings them back, as in the Android app. Media has its own controls; archives and Quick Look do not.
    private func canHideChrome(_ kind: DocumentKind) -> Bool {
        switch kind {
        case .pdf, .text, .book, .office, .sheet, .slides, .image: true
        case .media, .archive, .other: false
        }
    }

    var body: some View {
        Group {
            if let file, let progress {
                switch file.record.viewerKind {
                case .pdf:
                    PDFReader(
                        url: file.url, page: startPage ?? file.record.position.page,
                        jump: pageJump, control: control, onPage: { page in
                            currentPDFPage = page
                            progress.update(page: page)
                        }
                    )
                case .media:
                    MediaReader(
                        url: file.url,
                        seconds: file.record.position.seconds,
                        onTime: progress.update(seconds:),
                        onCheckpoint: progress.flush,
                        control: control
                    )
                case .text:
                    TextReader(url: file.url, textOffset: file.record.position.textOffset,
                               onScroll: progress.update(textOffset:), control: control)
                case .book, .office, .sheet, .slides:
                    StructuredReader(file: file, store: library.store, control: control, onPosition: progress.update(block:section:offset:))
                case .archive:
                    ArchiveReader(file: file, library: library)
                case .image:
                    PhotoReader(file: file, photos: library.documents.filter { $0.viewerKind == .image },
                                control: control, onOpen: { next = $0 })
                case .other:
                    QuickLookReader(url: file.url).preview
                }
            } else if let failure {
                ContentUnavailableView("File unavailable", systemImage: "doc.badge.ellipsis", description: Text(failure))
            } else {
                ProgressView("Opening file")
            }
        }
        .contentShape(Rectangle())
        .simultaneousGesture(TapGesture().onEnded {
            if let file, canHideChrome(file.record.viewerKind) {
                withAnimation(.easeInOut(duration: 0.2)) { chromeHidden.toggle() }
            }
        })
        .statusBarHidden(chromeHidden)
        .persistentSystemOverlays(chromeHidden ? .hidden : .automatic)
        .toolbar(file?.record.viewerKind == .media || chromeHidden ? .hidden : .visible, for: .navigationBar)
        .navigationTitle(file?.record.name ?? "Reader")
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if let file {
                ToolbarItem(placement: .topBarTrailing) {
                    HStack(spacing: 2) {
                        Button {
                            isBookmarked.toggle()
                            Task { await library.bookmark(file.record.id) }
                        } label: {
                            Image(systemName: isBookmarked ? "bookmark.fill" : "bookmark")
                                .frame(width: 40, height: 40)
                        }
                        .accessibilityLabel(isBookmarked ? "Remove bookmark" : "Bookmark file")
                        ShareLink(item: file.url) {
                            Image(systemName: "square.and.arrow.up").frame(width: 40, height: 40)
                        }
                        .accessibilityLabel("Share file")
                        Menu {
                        Button("Ask Fily", systemImage: "sparkles") { panel = .fily }
                        if #available(iOS 18.0, *), [.pdf, .text, .book, .office, .sheet, .slides].contains(file.record.viewerKind) {
                            Button(file.record.viewerKind == .pdf ? "Translate page" : "Translate document",
                                   systemImage: "translate") { panel = .translation }
                        }
                        Button("Document tools", systemImage: "wrench.and.screwdriver") { toolPreset = nil; panel = .tools }
                        if file.record.viewerKind == .pdf {
                            Button("Annotate page", systemImage: "pencil.tip") { panel = .markup }
                            Button("Digital signatures", systemImage: "signature") { panel = .signatures }
                        }
                        if file.record.viewerKind == .text {
                            Button("Edit text copy", systemImage: "square.and.pencil") { panel = .editText }
                        }
                        if [.book, .office, .sheet, .slides].contains(file.record.viewerKind) {
                            Button("Contents", systemImage: "list.bullet.rectangle") { _ = control.send(.contents) }
                            if file.record.viewerKind == .book {
                                Button("Notebook", systemImage: "book.closed") { _ = control.send(.notebook) }
                            }
                        }
                        } label: { Image(systemName: "ellipsis").frame(width: 40, height: 40) }
                            .accessibilityLabel("Reader actions")
                    }
                    .buttonStyle(.plain)
                    .xfilesGlass(in: Capsule())
                }
            }
        }
        .navigationDestination(item: $next) { destination in
            ReaderScreen(id: destination.id, library: library, startPage: destination.page)
        }
        .sheet(item: $panel, onDismiss: handleFilyDismissal) { choice in
            if let file {
                switch choice {
                case .tools: DocumentTools(library: library, initial: file, preset: toolPreset) { next = $0 }
                case .scanner: DocumentScanner(library: library) { next = $0 }
                case .duplicates: DuplicateFiles(library: library)
                case .contents: ContentSearch(library: library) { next = $0 }
                case .fily:
                    FilyScreen(
                        library: library, selected: file, openFile: { next = $0 },
                        goToPage: { pageJump = PDFPageJump(page: $0) },
                        control: control, presentReaderAction: { commandAfterDismissal = $0 },
                        openDestination: { destinationAfterDismissal = $0 }
                    )
                case .signatures: PDFSignatures(url: file.url)
                case .markup: PDFMarkupEditor(file: file, page: currentPDFPage, library: library) { next = $0 }
                case .editText: TextCopyEditor(file: file, library: library) { next = $0 }
                case .translation:
                    if #available(iOS 18.0, *) { DocumentTranslation(file: file, page: currentPDFPage) }
                }
            }
        }
        .task(id: id) {
            do {
                let opened = try await library.open(id)
                if Task.isCancelled { return }
                progress = ReaderProgress(record: opened.record, store: library.store)
                isBookmarked = opened.record.bookmarked
                currentPDFPage = startPage ?? opened.record.position.page
                file = opened
            } catch {
                failure = error.localizedDescription
            }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase != .active { progress?.flush() }
        }
        .onDisappear { progress?.flush() }
    }

    private func handleFilyDismissal() {
        if let command = commandAfterDismissal {
            commandAfterDismissal = nil
            _ = control.send(command)
        }
        guard let destination = destinationAfterDismissal else { return }
        destinationAfterDismissal = nil
        switch destination {
        case .tools(let operation): toolPreset = operation; panel = .tools
        case .scanner: panel = .scanner
        case .duplicates: panel = .duplicates
        case .contents: panel = .contents
        }
    }

}

@available(iOS 18.0, *)
private struct DocumentTranslation: View {
    let file: ReaderFile
    let page: Int
    @Environment(\.dismiss) private var dismiss
    @State private var parts: [String] = []
    @State private var index = 0
    @State private var languages: [Locale.Language] = []
    @State private var target: Locale.Language?
    @State private var configuration: TranslationSession.Configuration?
    @State private var result: String?
    @State private var problem: String?
    @State private var busy = false
    @State private var truncated = false

    private func name(_ language: Locale.Language) -> String {
        Locale.current.localizedString(forIdentifier: language.minimalIdentifier) ?? language.minimalIdentifier
    }

    var body: some View {
        NavigationStack {
            Form {
                if !parts.isEmpty {
                    Section {
                        Picker("Translate to", selection: $target) {
                            ForEach(languages, id: \.self) { language in
                                Text(name(language)).tag(Optional(language))
                            }
                        }
                        if parts.count > 1 {
                            Stepper("Section \(index + 1) of \(parts.count)", value: $index, in: 0...(parts.count - 1))
                        }
                        Button("Translate") {
                            busy = true
                            result = nil
                            problem = nil
                            if configuration?.target == target, configuration != nil {
                                configuration?.invalidate()
                            } else {
                                configuration = .init(source: nil, target: target)
                            }
                        }.disabled(target == nil)
                    } footer: {
                        Text("Translation runs on this device. You may be asked to download a language.")
                    }.disabled(busy)
                    if truncated { Text("Only the available preview text is included.") }
                    if busy { ProgressView("Translating") }
                    if let result {
                        Section("Translation") { Text(result).textSelection(.enabled) }
                            .listRowBackground(Rectangle().fill(.regularMaterial))
                    }
                    Section("Original") { Text(parts[index]).textSelection(.enabled) }
                } else if problem == nil { ProgressView("Reading text") }
                if let problem { Text(problem).foregroundStyle(.secondary) }
            }
            .glassList()
            .navigationTitle(file.record.viewerKind == .pdf ? "Translate page \(page + 1)" : "Translate document")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
            .onChange(of: index) { result = nil; problem = nil }
            .onChange(of: target) { result = nil; problem = nil }
            .translationTask(configuration, action: translate)
            .task {
                do {
                    let content = try await Self.extract(file.url, kind: file.record.viewerKind, page: page)
                    guard !content.parts.isEmpty else { problem = "No readable text found."; return }
                    let supported = await Self.supportedLanguages()
                    try Task.checkCancellation()
                    languages = supported.sorted { name($0) < name($1) }
                    target = languages.first { $0.languageCode == Locale.current.language.languageCode } ?? languages.first
                    truncated = content.truncated
                    parts = content.parts
                    if languages.isEmpty { problem = "No translation languages available." }
                } catch { problem = error.localizedDescription }
            }
        }
    }

    // The session stays in the Translation callback. Only text crosses the UI boundary.
    private nonisolated func translate(_ session: TranslationSession) async {
        let text = await MainActor.run { parts.indices.contains(index) ? parts[index] : nil }
        guard let text else { return }
        do {
            let translated = try await session.translate(text).targetText
            await MainActor.run {
                if !Task.isCancelled { result = translated }
                busy = false
            }
        } catch {
            let message = error.localizedDescription
            await MainActor.run {
                if !Task.isCancelled { problem = message }
                busy = false
            }
        }
    }

    // Keep the non-Sendable availability service on the same executor as its async getter.
    private nonisolated static func supportedLanguages() async -> [Locale.Language] {
        await LanguageAvailability().supportedLanguages
    }

    private nonisolated static func extract(_ url: URL, kind: DocumentKind, page: Int) async throws
        -> (parts: [String], truncated: Bool) {
        let text: String
        var truncated = false
        switch kind {
        case .pdf: text = PDFDocument(url: url)?.page(at: page)?.string ?? ""
        case .text: text = TextReader.readText(url) ?? ""
        default:
            let doc: EngineDocument = try await DocumentEngine.run(EngineRequest(operation: "document", path: url.path))
            truncated = doc.truncated
            text = doc.nodes.compactMap { $0.text ?? $0.cells?.joined(separator: " ") }.joined(separator: "\n")
        }
        var remaining = text[...]
        var sections: [String] = []
        while !remaining.isEmpty {
            try Task.checkCancellation()
            let prefix = remaining.prefix(2500)
            var end = prefix.endIndex
            if end != text.endIndex, let space = prefix.suffix(800).lastIndex(where: \.isWhitespace) {
                end = text.index(after: space)
            }
            let part = remaining[..<end].trimmingCharacters(in: .whitespacesAndNewlines)
            if !part.isEmpty { sections.append(part) }
            remaining = remaining[end...]
        }
        return (sections, truncated)
    }
}
