import SwiftUI
import UniformTypeIdentifiers

struct LibraryScreen: View {
    let model: LibraryModel
    @Binding var appearance: Appearance
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Namespace private var selection
    @AppStorage("xfiles.haptics") private var haptics = true
    @State private var route: [ReadDestination] = []
    @State private var section: SectionFilter = .library
    @State private var kind: DocumentKind?
    @State private var query = ""
    @State private var importing = false
    @State private var panel: Panel?
    @State private var destinationAfterDismissal: FilyDestination?
    @State private var toolPreset: DocumentTools.Operation?
    @State private var deleteCandidate: DocumentRecord?

    private enum Panel: String, Identifiable {
        case settings, contents, tools, fily, scanner, codes, duplicates
        var id: Self { self }
    }

    private enum SectionFilter: String, CaseIterable {
        case library = "Library", recent = "Recent", bookmarks = "Bookmarks", tools = "Tools"

        var icon: String {
            switch self {
            case .library: "folder"
            case .recent: "clock"
            case .bookmarks: "bookmark"
            case .tools: "wrench.and.screwdriver"
            }
        }
    }

    private var results: [DocumentRecord] {
        let search = query.trimmingCharacters(in: .whitespacesAndNewlines)
        let matching = model.documents.filter { record in
            (kind == nil || kind == record.viewerKind) &&
            (search.isEmpty || record.name.localizedStandardContains(search)) &&
            (section != .recent || record.openedAt != nil) &&
            (section != .bookmarks || record.bookmarked)
        }
        return section == .recent ? matching.sorted { ($0.openedAt ?? .distantPast) > ($1.openedAt ?? .distantPast) } : matching
    }

    // Kept in small typed parts: as one chain, the Swift compiler gives up on it.
    var body: some View {
        NavigationStack(path: $route) {
            screenWithPanels
                .alert("Xfiles", isPresented: showsMessage) {
                    Button("OK", role: .cancel) { model.message = nil }
                } message: { Text(model.message ?? "") }
                .confirmationDialog("Remove imported copy?", isPresented: confirmsRemoval,
                                    titleVisibility: .visible, presenting: deleteCandidate) { record in
                    Button("Remove from Xfiles", role: .destructive) {
                        deleteCandidate = nil
                        Task { await model.remove(record.id) }
                    }
                } message: { record in
                    Text("The imported copy of \(record.name) will be removed. The original file stays in Files.")
                }
        }
    }

    private var showsMessage: Binding<Bool> {
        Binding(get: { model.message != nil }, set: { if !$0 { model.message = nil } })
    }

    private var confirmsRemoval: Binding<Bool> {
        Binding(get: { deleteCandidate != nil }, set: { if !$0 { deleteCandidate = nil } })
    }

    private var screenWithPanels: some View {
        screen
            .navigationDestination(for: ReadDestination.self) { destination in
                ReaderScreen(id: destination.id, library: model, startPage: destination.page)
            }
            .sheet(item: $panel, onDismiss: handleFilyDismissal) { selected in panelContent(selected) }
            .task { await model.reload() }
            .fileImporter(isPresented: $importing, allowedContentTypes: [.data], allowsMultipleSelection: true,
                          onCompletion: finishImport)
            .onOpenURL { if $0.isFileURL { receive([$0]) } }
    }

    private var screen: some View {
        sectionContent
            .navigationTitle(section == .tools ? "Tools" : "Xfiles")
            .toolbar { libraryToolbar }
            .safeAreaInset(edge: .bottom) { bottomBar }
    }

    private var sectionContent: some View {
        VStack(spacing: 0) {
            if section == .tools {
                toolCards
            } else if model.loading {
                Spacer()
                ProgressView("Loading library")
                Spacer()
            } else {
                fileList
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background { GlassWallpaper() }
        .sensoryFeedback(.impact(weight: .light), trigger: panel) { old, new in
            haptics && old != new && new == .fily
        }
    }

    @ToolbarContentBuilder private var libraryToolbar: some ToolbarContent {
        ToolbarItem(placement: .topBarTrailing) { toolbarControls }
    }

    private var toolbarControls: some View {
        HStack(spacing: 2) {
            if section != .tools {
                filterMenu
                filyButtons
            }
            moreMenu
        }
        .buttonStyle(.plain)
        .xfilesGlass(in: Capsule())
    }

    private var bottomBar: some View {
        VStack(spacing: 8) {
            if model.importCount > 0 {
                ProgressView("Importing files").padding(12).xfilesGlass(in: Capsule())
            }
            dock
        }
    }

    @ViewBuilder private func panelContent(_ selected: Panel) -> some View {
        switch selected {
        case .settings: SettingsScreen(appearance: $appearance)
        case .contents: ContentSearch(library: model) { route.append($0) }
        case .tools: DocumentTools(library: model, initial: nil, preset: toolPreset) { route.append($0) }
        case .scanner: DocumentScanner(library: model) { route.append($0) }
        case .codes: CodeScanner()
        case .duplicates: DuplicateFiles(library: model)
        case .fily:
            FilyScreen(library: model, selected: nil, openFile: { route.append($0) }, goToPage: nil,
                       openDestination: { destinationAfterDismissal = $0 })
        }
    }

    private func finishImport(_ result: Result<[URL], Error>) {
        switch result {
        case .success(let urls): receive(urls)
        case .failure(let error): model.message = error.localizedDescription
        }
    }

    private var filterMenu: some View {
        Menu {
            Picker("File type", selection: $kind) {
                Label("All files", systemImage: "tray").tag(nil as DocumentKind?)
                ForEach(DocumentKind.allCases, id: \.self) { item in
                    Label(item.title, systemImage: item.symbol).tag(Optional(item))
                }
            }
        } label: {
            Image(systemName: kind == nil ? "line.3.horizontal.decrease" : "line.3.horizontal.decrease.circle.fill")
                .frame(width: 40, height: 40)
        }
        .accessibilityLabel("Filter file types")
    }

    @ViewBuilder private var filyButtons: some View {
        Button { panel = .fily } label: {
            Image(systemName: "mic.fill")
                .font(.system(size: 17, weight: .medium))
                .frame(width: 38, height: 40)
        }
        .accessibilityLabel("Open Fily")
        Button { panel = .fily } label: {
            Image(systemName: "sparkles")
                .font(.system(size: 18, weight: .semibold))
                .foregroundStyle(LinearGradient(colors: [.blue, .purple], startPoint: .topLeading, endPoint: .bottomTrailing))
                .frame(width: 40, height: 40)
                .background(.ultraThinMaterial, in: Circle())
                .overlay(Circle().stroke(.white.opacity(0.72), lineWidth: 1))
                .shadow(color: .blue.opacity(0.2), radius: 7, y: 3)
        }
        .accessibilityLabel("Ask Fily")
    }

    private var moreMenu: some View {
        Menu {
            Button("Search contents", systemImage: "magnifyingglass") { panel = .contents }
            Button("Document tools", systemImage: "wrench.and.screwdriver") { toolPreset = nil; panel = .tools }
            Button("Scan document", systemImage: "doc.viewfinder") { panel = .scanner }
            Button("QR and barcode scanner", systemImage: "qrcode.viewfinder") { panel = .codes }
            Button("Find duplicates", systemImage: "doc.on.doc") { panel = .duplicates }
            Button("Ask Fily", systemImage: "sparkles") { panel = .fily }
            Button("Settings", systemImage: "gearshape") { panel = .settings }
        } label: { Image(systemName: "ellipsis").frame(width: 40, height: 40) }
            .accessibilityLabel("More actions")
    }

    private struct Shortcut: Identifiable {
        let id: DocumentTools.Operation
        let name: String
        let symbol: String
        let color: Color
    }

    private static let shortcuts: [Shortcut] = [
        Shortcut(id: .merge, name: "Merge", symbol: "doc.on.doc", color: .blue),
        Shortcut(id: .pages, name: "Pages", symbol: "square.grid.2x2", color: .purple),
        Shortcut(id: .compress, name: "Compress", symbol: "arrow.down.right.and.arrow.up.left", color: .green),
        Shortcut(id: .rotate, name: "Rotate", symbol: "rotate.right", color: .indigo),
        Shortcut(id: .sign, name: "Sign", symbol: "signature", color: .orange),
        Shortcut(id: .protect, name: "Protect", symbol: "lock", color: .blue)
    ]

    private var toolCards: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Button { panel = .scanner } label: {
                    Image("scan_desk").resizable().scaledToFit()
                        .clipShape(RoundedRectangle(cornerRadius: 26))
                        .overlay(alignment: .bottomLeading) {
                            Label("Scan to PDF", systemImage: "doc.viewfinder")
                                .font(.headline).padding(.horizontal, 18).padding(.vertical, 12)
                                .xfilesGlass(in: Capsule()).padding(12)
                        }
                }
                .accessibilityLabel("Scan to PDF")
                Text("PDF tools").font(.title2.bold()).accessibilityAddTraits(.isHeader)
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 96), spacing: 10)], spacing: 10) {
                    ForEach(Self.shortcuts) { item in
                        Button { toolPreset = item.id; panel = .tools } label: {
                            VStack(spacing: 10) {
                                Image(systemName: item.symbol).font(.title).foregroundStyle(item.color)
                                Text(item.name).font(.subheadline.bold())
                            }
                            .frame(maxWidth: .infinity, minHeight: 96)
                            .xfilesGlass(in: RoundedRectangle(cornerRadius: 20))
                        }
                        .accessibilityLabel(item.id.label)
                    }
                }
                toolLink("All document tools", "square.grid.3x3") { toolPreset = nil; panel = .tools }
                toolLink("QR and barcode scanner", "qrcode.viewfinder") { panel = .codes }
                toolLink("Create archive", "archivebox") { toolPreset = .zip; panel = .tools }
                toolLink("Find duplicates", "doc.on.doc") { panel = .duplicates }
            }
            .buttonStyle(.plain)
            .sensoryFeedback(.impact(weight: .light), trigger: panel) { _, new in haptics && new != nil }
            .frame(maxWidth: 640)
            .padding(16)
        }
    }

    private func toolLink(_ name: String, _ symbol: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                Image(systemName: symbol).foregroundStyle(.blue).frame(width: 28)
                Text(name).font(.headline)
                Spacer()
                Image(systemName: "chevron.right").foregroundStyle(.secondary)
            }
            .padding(16).xfilesGlass(in: RoundedRectangle(cornerRadius: 20))
        }
    }

    private var dock: some View {
        HStack(spacing: 12) {
            HStack(spacing: 0) {
                ForEach(SectionFilter.allCases, id: \.self) { item in
                    Button { section = item } label: {
                        Image(systemName: item.icon)
                            .foregroundStyle(section == item ? Color.blue : Color.primary)
                            .frame(maxWidth: .infinity, minHeight: 48)
                            .background {
                                if section == item {
                                    Capsule().fill(.regularMaterial)
                                        .matchedGeometryEffect(id: "section", in: selection)
                                }
                            }
                            .contentShape(Rectangle())
                    }
                    .accessibilityLabel(item.rawValue)
                    .accessibilityAddTraits(section == item ? .isSelected : [])
                }
            }
            .padding(4)
            .xfilesGlass(in: Capsule())
            .animation(reduceMotion ? nil : .spring(duration: 0.32, bounce: 0.18), value: section)
            .sensoryFeedback(.selection, trigger: section) { _, _ in haptics }
            Button { importing = true } label: {
                Image(systemName: "plus").frame(width: 56, height: 56).contentShape(Circle())
            }
            .disabled(model.importCount > 0)
            .accessibilityLabel("Import files")
            .xfilesGlass(in: Circle())
        }
        .font(.title3.weight(.medium))
        .buttonStyle(.plain)
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }

    private var fileList: some View {
        let visible = results
        if section == .library && !searchOrFilterActive {
            let recent = model.documents.filter { $0.openedAt != nil }.sorted { ($0.openedAt ?? .distantPast) > ($1.openedAt ?? .distantPast) }.prefix(8)
            return AnyView(libraryHome(visible, recent: Array(recent)))
        }
        return AnyView(List(visible) { record in
            NavigationLink(value: ReadDestination(id: record.id)) {
                Label {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(record.name).font(.body.weight(.medium)).lineLimit(2)
                        Text(ByteCountFormatter.string(fromByteCount: record.byteCount, countStyle: .file))
                            .font(.caption).foregroundStyle(.secondary)
                    }
                } icon: {
                    Image(systemName: record.viewerKind.symbol).foregroundStyle(.tint)
                }
                .overlay(alignment: .trailing) {
                    if record.bookmarked {
                        Image(systemName: "bookmark.fill").font(.caption).foregroundStyle(.tint)
                            .padding(.trailing, 4).accessibilityLabel("Bookmarked")
                    }
                }
                .padding(.trailing, record.bookmarked ? 20 : 0)
                .padding(.vertical, 3)
            }
            .listRowInsets(EdgeInsets(top: 14, leading: 28, bottom: 14, trailing: 28))
            .listRowBackground(GlassRow())
            .listRowSeparator(.hidden)
            .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                Button(role: .destructive) { deleteCandidate = record } label: { Label("Remove", systemImage: "trash") }
            }
            .swipeActions(edge: .leading, allowsFullSwipe: false) {
                Button { Task { await model.bookmark(record.id) } } label: {
                    Label(record.bookmarked ? "Remove bookmark" : "Bookmark", systemImage: record.bookmarked ? "bookmark.slash" : "bookmark")
                }
            }
            .contextMenu {
                Button { Task { await model.bookmark(record.id) } } label: {
                    Label(record.bookmarked ? "Remove bookmark" : "Bookmark", systemImage: "bookmark")
                }
                Button(role: .destructive) { deleteCandidate = record } label: { Label("Remove", systemImage: "trash") }
            }
        }
        .listStyle(.plain)
        .searchable(text: $query, prompt: "Search file names")
        .scrollContentBackground(.hidden)
        .refreshable { await model.reload() }
        .animation(reduceMotion ? nil : .smooth(duration: 0.24), value: visible.map(\.id))
        .overlay {
            if visible.isEmpty {
                if searchOrFilterActive {
                    ContentUnavailableView("No matching files", systemImage: "magnifyingglass")
                } else if section == .library {
                    ContentUnavailableView {
                        Label("No files yet", systemImage: "tray")
                    } description: {
                        Text("Import PDFs, photos, media, and documents from Files.")
                    } actions: {
                        Button("Import files") { importing = true }.buttonStyle(.borderedProminent)
                            .disabled(model.importCount > 0)
                    }
                } else {
                    ContentUnavailableView(
                        section == .recent ? "No recent files" : "No bookmarks yet",
                        systemImage: section == .recent ? "clock" : "bookmark"
                    )
                }
            }
        })
    }

    private func libraryHome(_ visible: [DocumentRecord], recent: [DocumentRecord]) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                if !recent.isEmpty {
                    HStack { Text("Recent").font(.title2.bold()); Spacer(); Button("See All") { section = .recent }.font(.headline) }
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: 14) { ForEach(recent) { record in libraryCard(record, featured: true) } }
                    }
                }
                HStack { Text("Library").font(.title2.bold()); Spacer(); Image(systemName: "arrow.up.arrow.down").foregroundStyle(.secondary) }
                if visible.isEmpty {
                    ContentUnavailableView { Label("No files yet", systemImage: "tray") } description: { Text("Import PDFs, photos, media, and documents from Files.") } actions: {
                        Button("Import files") { importing = true }.buttonStyle(.borderedProminent).disabled(model.importCount > 0)
                    }
                } else {
                    LazyVGrid(columns: [GridItem(.flexible(), spacing: 12), GridItem(.flexible(), spacing: 12)], spacing: 18) {
                        ForEach(visible) { record in libraryCard(record) }
                    }
                }
            }
            .buttonStyle(.plain).padding(.horizontal, 16).padding(.top, 16).padding(.bottom, 20)
        }.refreshable { await model.reload() }
    }

    private func libraryCard(_ record: DocumentRecord, featured: Bool = false) -> some View {
        NavigationLink(value: ReadDestination(id: record.id)) {
            VStack(alignment: .leading, spacing: 7) {
                ZStack(alignment: .bottomLeading) {
                    RoundedRectangle(cornerRadius: 24).fill(LinearGradient(colors: cardColors(record.viewerKind), startPoint: .topLeading, endPoint: .bottomTrailing))
                    Image(systemName: record.viewerKind.symbol).font(.system(size: featured ? 54 : 42, weight: .light)).foregroundStyle(.white.opacity(0.92)).frame(maxWidth: .infinity, maxHeight: .infinity)
                    if record.bookmarked { Image(systemName: "bookmark.fill").font(.caption).padding(10).foregroundStyle(.white) }
                }
                .frame(width: featured ? 220 : nil, height: featured ? 190 : 132).frame(maxWidth: featured ? nil : .infinity)
                Text(record.name).font(.subheadline.weight(.medium)).lineLimit(2).multilineTextAlignment(.leading)
                if !featured { Text(ByteCountFormatter.string(fromByteCount: record.byteCount, countStyle: .file)).font(.caption).foregroundStyle(.secondary) }
            }
            .frame(maxWidth: featured ? nil : .infinity, alignment: .leading)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Open \(record.name)")
    }

    private func cardColors(_ kind: DocumentKind) -> [Color] {
        switch kind {
        case .image: [.cyan, .blue]
        case .media: [.indigo, .purple]
        case .pdf: [.blue, .indigo]
        case .book: [.orange, .red]
        default: [.teal, .blue]
        }
    }

    private var searchOrFilterActive: Bool {
        kind != nil || !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private func receive(_ urls: [URL]) {
        Task {
            let ids = await model.importFiles(urls)
            if urls.count == 1, let id = ids.first { route.append(ReadDestination(id: id)) }
        }
    }

    private func handleFilyDismissal() {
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
