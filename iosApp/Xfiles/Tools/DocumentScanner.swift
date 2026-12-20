import SwiftUI
import VisionKit
import AVFoundation

struct CodeScanner: View {
    @Environment(\.dismiss) private var dismiss
    @State private var code: String?
    @State private var failure: String?
    @State private var authorized = false

    var body: some View {
        NavigationStack {
            Group {
                if let code {
                    VStack(spacing: 20) {
                        ScrollView { Text(code).textSelection(.enabled) }
                        Button("Copy") { UIPasteboard.general.string = code }
                        Button("Scan again") { self.code = nil }.buttonStyle(.borderedProminent)
                    }.padding()
                } else if let failure {
                    ContentUnavailableView("Scanner unavailable", systemImage: "camera", description: Text(failure))
                } else if authorized {
                    LiveCodes(code: $code, failure: $failure)
                } else {
                    ProgressView("Checking camera access")
                }
            }
            .navigationTitle("QR and barcode scanner")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
            .task {
                guard DataScannerViewController.isSupported else {
                    failure = "Live scanning is unsupported on this device."
                    return
                }
                guard await AVCaptureDevice.requestAccess(for: .video), DataScannerViewController.isAvailable else {
                    failure = "Check camera access in Settings."
                    return
                }
                authorized = true
            }
        }
    }
}

private struct LiveCodes: UIViewControllerRepresentable {
    @Binding var code: String?
    @Binding var failure: String?

    func makeCoordinator() -> Coordinator { Coordinator(self) }
    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(recognizedDataTypes: [.barcode()], recognizesMultipleItems: false,
                                                isHighlightingEnabled: true)
        scanner.delegate = context.coordinator
        Task { @MainActor [weak scanner] in
            do { try scanner?.startScanning() } catch { failure = error.localizedDescription }
        }
        return scanner
    }
    func updateUIViewController(_ scanner: DataScannerViewController, context: Context) {}
    static func dismantleUIViewController(_ scanner: DataScannerViewController, coordinator: Coordinator) {
        scanner.delegate = nil
        scanner.stopScanning()
    }

    @MainActor final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let parent: LiveCodes
        init(_ parent: LiveCodes) { self.parent = parent }
        func dataScanner(_ scanner: DataScannerViewController, didAdd addedItems: [RecognizedItem], allItems: [RecognizedItem]) {
            for case .barcode(let barcode) in addedItems {
                if let value = barcode.payloadStringValue, !value.isEmpty {
                    scanner.stopScanning()
                    parent.code = value
                    return
                }
            }
        }
        func dataScanner(_ scanner: DataScannerViewController, becameUnavailableWithError error: DataScannerViewController.ScanningUnavailable) {
            parent.failure = error.localizedDescription
        }
    }
}

struct DocumentScanner: View {
    let library: LibraryModel
    let onSaved: (ReadDestination) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var task: Task<Void, Never>?
    @State private var received = false
    @State private var error: String?

    var body: some View {
        Group {
            if let error {
                NavigationStack {
                    ContentUnavailableView("Scan could not be saved", systemImage: "doc.viewfinder", description: Text(error))
                        .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
                }
            } else if received {
                VStack(spacing: 20) {
                    ProgressView("Creating a searchable PDF")
                    Button("Cancel", role: .cancel) {
                        task?.cancel()
                        dismiss()
                    }
                }
            } else if VNDocumentCameraViewController.isSupported {
                Camera(onScan: save, onCancel: { dismiss() }, onError: { error = $0.localizedDescription })
            } else {
                NavigationStack {
                    ContentUnavailableView(
                        "Scanner unavailable", systemImage: "doc.viewfinder",
                        description: Text("Scan on a device with a supported camera, or import photos and convert them to PDF.")
                    )
                    .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Done") { dismiss() } } }
                }
            }
        }
        .onDisappear { task?.cancel() }
    }

    private func save(_ scan: VNDocumentCameraScan) {
        guard scan.pageCount > 0 else { return }
        received = true
        task = Task {
            defer { task = nil }
            do {
                let directory = try OutputFiles.folder()
                defer { OutputFiles.remove(directory) }
                var images: [URL] = []
                for page in 0..<scan.pageCount {
                    try Task.checkCancellation()
                    let path = directory.appendingPathComponent("page-\(page + 1).jpg")
                    try autoreleasepool {
                        guard let data = scan.imageOfPage(at: page).jpegData(compressionQuality: 0.9) else {
                            throw EngineError(message: "Couldn’t read scan page \(page + 1).")
                        }
                        try data.write(to: path)
                    }
                    images.append(path)
                    await Task.yield()
                }
                let output = directory.appendingPathComponent("Scanned document.pdf")
                try await NativeConversions.imagesPDF(images, to: output, searchable: true)
                try Task.checkCancellation()
                let id = try await library.importOutput(output)
                onSaved(ReadDestination(id: id))
                dismiss()
            } catch is CancellationError {
                return
            } catch {
                self.error = error.localizedDescription
            }
        }
    }

    private struct Camera: UIViewControllerRepresentable {
        let onScan: (VNDocumentCameraScan) -> Void
        let onCancel: () -> Void
        let onError: (any Error) -> Void

        func makeCoordinator() -> Coordinator { Coordinator(self) }

        func makeUIViewController(context: Context) -> VNDocumentCameraViewController {
            let controller = VNDocumentCameraViewController()
            controller.delegate = context.coordinator
            return controller
        }

        func updateUIViewController(_ controller: VNDocumentCameraViewController, context: Context) {
            context.coordinator.owner = self
        }

        @MainActor
        final class Coordinator: NSObject, @MainActor VNDocumentCameraViewControllerDelegate {
            var owner: Camera
            init(_ owner: Camera) { self.owner = owner }

            func documentCameraViewController(_ controller: VNDocumentCameraViewController, didFinishWith scan: VNDocumentCameraScan) {
                owner.onScan(scan)
            }
            func documentCameraViewControllerDidCancel(_ controller: VNDocumentCameraViewController) { owner.onCancel() }
            func documentCameraViewController(_ controller: VNDocumentCameraViewController, didFailWithError error: any Error) {
                owner.onError(error)
            }
        }
    }
}
