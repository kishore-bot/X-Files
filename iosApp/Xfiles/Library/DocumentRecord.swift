import Foundation
import UniformTypeIdentifiers

enum DocumentKind: String, CaseIterable, Codable, Sendable {
    case pdf, text, image, media, book, office, sheet, slides, archive, other

    init(type: UTType?) {
        guard let type else { self = .other; return }
        if type.conforms(to: .pdf) { self = .pdf }
        else if type.conforms(to: .plainText) || type.conforms(to: .sourceCode) ||
            type.conforms(to: .json) || type.conforms(to: .xml) { self = .text }
        else if type.conforms(to: .image) { self = .image }
        else if type.conforms(to: .audiovisualContent) { self = .media }
        else { self = .other }
    }

    static func classify(_ name: String, type: UTType? = nil) -> DocumentKind {
        let ext = (name as NSString).pathExtension.lowercased()
        if isMarkdown(ext) || sourceLanguage(name) != nil { return .text }
        switch ext {
        case "txt", "text", "log", "json": return .text
        case "epub": return .book
        case "doc", "docx", "odt", "rtf": return .office
        case "xls", "xlsx", "ods", "csv", "tsv": return .sheet
        case "ppt", "pptx", "odp": return .slides
        // A .gz is a .tar.gz or a single gzipped file; the engine opens both.
        case "zip", "tar", "tgz", "gz", "7z": return .archive
        case "mkv", "webm", "avi", "ac3", "eac3", "dts", "truehd", "m2ts", "opus", "oga", "ogg": return .media
        default:
            let declared = DocumentKind(type: type)
            return declared == .other ? DocumentKind(type: UTType(filenameExtension: (name as NSString).pathExtension)) : declared
        }
    }

    static func isMarkdown(_ ext: String) -> Bool {
        ["md", "markdown", "mdown", "mkd", "mdx"].contains(ext)
    }

    static func sourceLanguage(_ name: String) -> String? {
        let lower = name.lowercased()
        if ["dockerfile", "makefile", "jenkinsfile", "gemfile", "rakefile"].contains(lower) { return lower }
        let ext = (lower as NSString).pathExtension
        switch ext {
        case "kt", "kts", "java", "swift", "rs", "py", "js", "mjs", "cjs", "ts", "tsx", "jsx",
             "go", "c", "h", "cpp", "cc", "cxx", "hpp", "cs", "m", "mm", "rb", "php",
             "sh", "bash", "zsh", "fish", "ps1", "bat", "cmd", "sql", "yaml", "yml", "toml",
             "ini", "cfg", "conf", "gradle", "xml", "xsd", "plist", "css", "scss", "sass",
             "less", "dart", "lua", "r", "scala", "pl", "vue", "svelte", "properties", "env",
             "proto", "graphql", "gql", "tf", "hs", "ex", "exs", "erl", "clj", "jl", "zig",
             "nim", "v", "asm", "s", "diff", "patch", "tex", "jsonl", "ndjson":
            return ext
        default:
            return nil
        }
    }

    var title: String {
        switch self {
        case .pdf: "PDFs"
        case .text: "Text"
        case .image: "Images"
        case .media: "Audio & video"
        case .book: "EPUB"
        case .office: "Documents"
        case .sheet: "Spreadsheets"
        case .slides: "Presentations"
        case .archive: "ZIP archives"
        case .other: "Other"
        }
    }

    var symbol: String {
        switch self {
        case .pdf: "doc.richtext"
        case .text: "doc.text"
        case .image: "photo"
        case .media: "play.rectangle"
        case .book: "book"
        case .office: "doc.richtext"
        case .sheet: "tablecells"
        case .slides: "rectangle.on.rectangle"
        case .archive: "archivebox"
        case .other: "doc"
        }
    }
}

struct DocumentPosition: Codable, Equatable, Sendable {
    var page = 0
    var seconds = 0.0
    var textOffset = 0.0
    var block: Int?
    var section: Int?
    var bookOffset: Int?
}

struct DocumentRecord: Codable, Identifiable, Sendable {
    let schemaVersion: Int
    let id: UUID
    let name: String
    let kind: DocumentKind
    let byteCount: Int64
    let importedAt: Date
    var openedAt: Date? = nil
    var bookmarked = false
    var position = DocumentPosition()

    // Earlier iOS imports stored these formats as “Other” or “Text.”
    var viewerKind: DocumentKind {
        let classified = DocumentKind.classify(name)
        return classified == .other ? kind : classified
    }
}

struct ReaderFile: Sendable {
    let record: DocumentRecord
    let url: URL
}
