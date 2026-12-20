import SwiftUI
import Metal

struct GlassWallpaper: View {
    @Environment(\.colorScheme) private var scheme
    @Environment(\.accessibilityReduceTransparency) private var solid
    var intensity: Float = 1
    private static let supportsMetal = MTLCreateSystemDefaultDevice() != nil

    var body: some View {
        Group {
            if solid || !Self.supportsMetal {
                Color(uiColor: .systemGroupedBackground)
            } else {
                Rectangle()
                    .fill(.white)
                    .colorEffect(ShaderLibrary.default.xfilesWave(
                        .boundingRect, .float(scheme == .dark ? 1 : 0), .float(intensity)
                    ))
            }
        }
        .ignoresSafeArea()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

private struct GlassSurface<S: Shape>: ViewModifier {
    let shape: S
    @Environment(\.accessibilityReduceTransparency) private var solid

    @ViewBuilder
    func body(content: Content) -> some View {
        if solid {
            content.background(Color(uiColor: .secondarySystemGroupedBackground), in: shape)
        } else {
            #if compiler(>=6.2)
            if #available(iOS 26.0, *) {
                content.glassEffect(.regular, in: shape)
            } else {
                material(content)
            }
            #else
            material(content)
            #endif
        }
    }

    private func material(_ content: Content) -> some View {
        content.background(.thinMaterial, in: shape)
            .overlay {
                shape.stroke(LinearGradient(colors: [.white.opacity(0.78), .white.opacity(0.12), .white.opacity(0.48)],
                                           startPoint: .topLeading, endPoint: .bottomTrailing), lineWidth: 1)
                    .allowsHitTesting(false)
            }
            .shadow(color: .black.opacity(0.09), radius: 8, y: 4)
    }
}

extension View {
    func xfilesGlass<S: Shape>(in shape: S) -> some View {
        modifier(GlassSurface(shape: shape))
    }

    func glassList() -> some View {
        scrollContentBackground(.hidden)
            .background { GlassWallpaper(intensity: 0.72) }
    }
}

// Use material rows for long lists so only the floating controls need live lens effects.
struct GlassRow: View {
    @Environment(\.accessibilityReduceTransparency) private var solid

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 20, style: .continuous)
        Group {
            if solid {
                shape.fill(Color(uiColor: .secondarySystemGroupedBackground))
            } else {
                shape.fill(.thinMaterial)
                    .overlay { shape.strokeBorder(.white.opacity(0.42), lineWidth: 1) }
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 4)
    }
}
