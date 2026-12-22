import AVFoundation
import AVKit
import MediaPlayer
import SwiftUI

struct MediaReader: View {
    let url: URL
    let seconds: Double
    let onTime: (Double) -> Void
    let onCheckpoint: () -> Void
    var control: ReaderControl? = nil
    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.dismiss) private var dismiss
    @AppStorage("xfiles.media.autoLosslessUSB") private var autoLosslessUSB = true
    @State private var player: AVPlayer?
    @State private var sidecar = MediaSubtitleSession()
    @State private var optionsOpen = false
    @State private var audioTracks: AVMediaSelectionGroup?
    @State private var subtitles: AVMediaSelectionGroup?
    @State private var owner = UUID()
    @State private var fallback: Fallback?
    @State private var requestedPlay = false
    @State private var nativeAttempt = 0
    @State private var diagnostics = MediaSourceDiagnostics()
    @State private var usbAudioStatus: String?
    @State private var videoPlaying = false

    private struct Fallback {
        let seconds: Double
        let playing: Bool
        let reason: String?
    }

    var body: some View {
        Group {
            if let fallback {
                CompatibilityPlayer(url: url, seconds: fallback.seconds, resumePlaying: fallback.playing,
                                    control: control, onTime: onTime, onCheckpoint: onCheckpoint, sidecar: sidecar, reason: fallback.reason)
            } else if let player {
                VStack(spacing: 0) {
                    VideoPlayer(player: player).background(.black)
                        .overlay { TimedSidecarOverlay(session: sidecar) { player.currentTime().seconds } }
                        .overlay(alignment: .top) { videoTopBar(player) }
                        .overlay(alignment: .center) { videoTransport(player) }
                        .overlay(alignment: .bottom) { videoTimeline(player) }
                    if let usbAudioStatus {
                        Label(usbAudioStatus, systemImage: "cable.connector")
                            .font(.caption)
                            .padding(.horizontal, 10)
                            .padding(.vertical, 6)
                            .xfilesGlass(in: Capsule())
                    }
                    Menu {
                        Button("Playback options", systemImage: "slider.horizontal.3") { optionsOpen = true }
                        Button("Use compatibility playback", systemImage: "play.rectangle") { switchToFallback() }
                    } label: {
                        Label("Playback options", systemImage: "slider.horizontal.3")
                    }
                    .padding(12).xfilesGlass(in: Capsule()).padding(8)
                }
            } else {
                ProgressView("Preparing media")
            }
        }
        .sheet(isPresented: $optionsOpen) {
            if let player {
                MediaOptions(player: player, audio: audioTracks, subtitles: subtitles, sidecar: sidecar, diagnostics: diagnostics, usbStatus: usbAudioStatus,
                             autoLosslessUSB: $autoLosslessUSB, onCompatibility: { switchToFallback() })
            }
        }
        .task(id: url) {
            await sidecar.restore(for: url)
            if sidecar.enabled, let subtitles, subtitles.allowsEmptySelection {
                player?.currentItem?.select(nil, in: subtitles)
            }
        }
        .task(id: nativeAttempt) {
            guard fallback == nil else { return }
            let asset = AVURLAsset(url: url)
            do {
                guard try await asset.load(.isPlayable) else {
                    switchToFallback(reason: "AVPlayer could not open this format.")
                    return
                }
                let facts = await MediaSourceDiagnostics.load(from: asset)
                try Task.checkCancellation()
                diagnostics = facts
                if !facts.audio.isEmpty && facts.audio.allSatisfy({ !$0.playable }) {
                    switchToFallback(reason: "AVPlayer found audio tracks but could not play them.")
                    return
                }
                let duration = try await asset.load(.duration).seconds
                try Task.checkCancellation()
                let session = AVAudioSession.sharedInstance()
                try session.setCategory(.playback, mode: .default)
                try? session.setSupportsMultichannelContent(facts.audio.contains { $0.playable && $0.channels > 2 })
                let item = AVPlayerItem(asset: asset)
                item.allowedAudioSpatializationFormats = [.monoAndStereo, .multichannel]
                let active = AVPlayer(playerItem: item)
                let controls = AudioControls()
                if !facts.hasVideo {
                    active.audiovisualBackgroundPlaybackPolicy = .continuesIfPossible
                    controls.connect(title: url.deletingPathExtension().lastPathComponent) { [weak active] command in
                        guard let active else { return }
                        switch command {
                        case .play: active.play()
                        case .pause: active.pause()
                        case .toggle: if active.rate == 0 { active.play() } else { active.pause() }
                        case .seek(let time): active.seek(to: CMTime(seconds: time, preferredTimescale: 600))
                        }
                    }
                }
                let usbRate = MediaUSBRatePreference()
                defer {
                    controls.close()
                    usbRate.clear(session: session)
                    usbAudioStatus = nil
                    active.pause()
                    control?.remove(owner: owner)
                }
                let position = seconds.isFinite ? max(seconds, 0) : 0
                if duration.isFinite, duration > 0, position > 0 {
                    _ = await active.seek(
                        to: CMTime(seconds: min(position, duration), preferredTimescale: 600),
                        toleranceBefore: .zero,
                        toleranceAfter: .zero
                    )
                }
                try Task.checkCancellation()
                player = active
                audioTracks = try? await asset.loadMediaSelectionGroup(for: .audible)
                subtitles = try? await asset.loadMediaSelectionGroup(for: .legible)
                if sidecar.enabled, let subtitles, subtitles.allowsEmptySelection {
                    active.currentItem?.select(nil, in: subtitles)
                }
                try Task.checkCancellation()
                installControl(active)
                while !Task.isCancelled {
                    if active.currentItem?.status == .failed || active.error != nil {
                        switchToFallback(reason: "Native playback failed.")
                        break
                    }
                    if active.currentItem?.status == .readyToPlay,
                       item.tracks.contains(where: { activeTrack in
                           guard activeTrack.isEnabled, let id = activeTrack.assetTrack?.trackID else { return false }
                           return facts.audio.contains { $0.id == id && !$0.playable }
                       }) {
                        switchToFallback(reason: "AVPlayer could not play the selected audio track.")
                        break
                    }
                    if scenePhase == .active {
                        let selected = Set(item.tracks.compactMap { track in
                            track.isEnabled ? track.assetTrack?.trackID : nil
                        })
                        let selectedAudio = facts.audio.filter { selected.contains($0.id) }
                        let source = selectedAudio.count == 1 ? selectedAudio.first : (facts.audio.count == 1 ? facts.audio.first : nil)
                        usbAudioStatus = usbRate.update(session: session, sourceRate: autoLosslessUSB ? source?.losslessRate : nil)
                    } else {
                        usbRate.clear(session: session)
                        usbAudioStatus = nil
                    }
                    requestedPlay = active.timeControlStatus != .paused
                    controls.update(position: active.currentTime().seconds, duration: duration, rate: Double(active.rate))
                    record(active)
                    try await Task.sleep(for: .seconds(1))
                }
            } catch is CancellationError {
                // The reader left the screen.
            } catch {
                guard fallback == nil else { return }
                switchToFallback(reason: "Native playback could not start.")
            }
        }
        .onDisappear { finish(); control?.remove(owner: owner) }
        .onChange(of: scenePhase) { _, phase in
            if phase != .active {
                if diagnostics.hasVideo { finish() }
                else if let player { record(player); onCheckpoint() }
            }
        }
    }

    private func videoTopBar(_ player: AVPlayer) -> some View {
        HStack {
            Button { dismiss() } label: { Image(systemName: "chevron.left").font(.headline).frame(width: 44, height: 44).contentShape(Circle()) }
                .xfilesGlass(in: Circle()).accessibilityLabel("Back")
            Text(url.deletingPathExtension().lastPathComponent).font(.headline).lineLimit(1).frame(maxWidth: .infinity)
            Menu {
                Button("Playback options", systemImage: "slider.horizontal.3") { optionsOpen = true }
                Button("Use compatibility playback", systemImage: "play.rectangle") { switchToFallback() }
            } label: { Image(systemName: "ellipsis").font(.headline).frame(width: 48, height: 44) }
                .xfilesGlass(in: Capsule()).accessibilityLabel("More video options")
        }
        .buttonStyle(.plain).padding(.horizontal, 12).padding(.top, 10)
    }

    private func videoTransport(_ player: AVPlayer) -> some View {
        HStack(spacing: 28) {
            Button { seek(player, by: -10) } label: { Image(systemName: "gobackward.10").font(.title2).frame(width: 56, height: 56) }
            Button { player.rate == 0 ? player.play() : player.pause() } label: {
                Image(systemName: videoPlaying ? "pause.fill" : "play.fill").font(.largeTitle).frame(width: 86, height: 86)
            }
            .simultaneousGesture(TapGesture().onEnded { videoPlaying.toggle() })
            Button { seek(player, by: 10) } label: { Image(systemName: "goforward.10").font(.title2).frame(width: 56, height: 56) }
        }
        .foregroundStyle(.white).buttonStyle(.plain)
        .background(.ultraThinMaterial, in: Capsule()).overlay(Capsule().stroke(.white.opacity(0.52), lineWidth: 1))
        .shadow(color: .black.opacity(0.22), radius: 18, y: 8)
    }

    private func videoTimeline(_ player: AVPlayer) -> some View {
        TimelineView(.periodic(from: .now, by: 0.5)) { _ in
            let duration = max(player.currentItem?.duration.seconds ?? 0, 0)
            let current = max(player.currentTime().seconds, 0)
            VStack(spacing: 8) {
                HStack(spacing: 10) {
                    Text(timeLabel(current)).font(.caption.monospacedDigit())
                    Slider(value: Binding(get: { min(current, duration) }, set: { player.seek(to: CMTime(seconds: $0, preferredTimescale: 600)) }), in: 0...max(duration, 1))
                        .tint(.white)
                    Text(timeLabel(duration)).font(.caption.monospacedDigit())
                }
                HStack {
                    Button { optionsOpen = true } label: { Label("Playback", systemImage: "slider.horizontal.3") }
                    Spacer()
                    Button { optionsOpen = true } label: { Image(systemName: "waveform") }
                    Button { optionsOpen = true } label: { Image(systemName: "airplayvideo") }
                }.font(.subheadline.weight(.medium))
            }
            .foregroundStyle(.white).padding(.horizontal, 14).padding(.vertical, 10)
            .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 24))
            .overlay(RoundedRectangle(cornerRadius: 24).stroke(.white.opacity(0.52), lineWidth: 1))
            .padding(.horizontal, 12).padding(.bottom, 10)
        }
    }

    private func seek(_ player: AVPlayer, by offset: Double) {
        let target = max(0, player.currentTime().seconds + offset)
        player.seek(to: CMTime(seconds: target, preferredTimescale: 600))
    }

    private func timeLabel(_ seconds: Double) -> String {
        guard seconds.isFinite else { return "0:00" }
        let value = max(0, Int(seconds))
        return String(format: "%d:%02d", value / 60, value % 60)
    }

    private func installControl(_ active: AVPlayer) {
        var capabilities: Set<ReaderCommand.Capability> = [.playback, .seek]
        if audioTracks != nil { capabilities.insert(.audio) }
        capabilities.insert(.subtitles)
        control?.install(owner: owner, supports: capabilities) { [weak active] command in
            guard let active, let item = active.currentItem else { return .unavailable("Playback has closed.") }
            switch command {
            case .playback(let play):
                if play { active.play() } else { active.pause() }
                requestedPlay = play
            case let .seek(value, relative):
                let total = item.duration.seconds
                guard total.isFinite, total > 0 else { return .unavailable("This media has no seekable duration.") }
                let now = active.currentTime().seconds
                let target = value + (relative && now.isFinite ? now : 0)
                active.seek(to: CMTime(seconds: min(max(0, target), total), preferredTimescale: 600))
            case .audio, .subtitles:
                optionsOpen = true
            case .audioTrack(let query):
                guard let group = audioTracks, let option = group.options.match(query, label: { $0.displayName }) else {
                    return .unavailable("I couldn’t identify that audio track.")
                }
                item.select(option, in: group)
            case .subtitlesOn:
                if sidecar.ready {
                    sidecar.enabled = true
                    if let subtitles, subtitles.allowsEmptySelection { item.select(nil, in: subtitles) }
                    return .done
                }
                guard let group = subtitles, let option = group.defaultOption ?? group.options.first else {
                    return .unavailable("This file has no available subtitle track.")
                }
                item.select(option, in: group)
            case .subtitlesOff:
                if sidecar.enabled { sidecar.enabled = false; return .done }
                guard let subtitles, subtitles.allowsEmptySelection else { return .unavailable("These subtitles cannot be turned off.") }
                item.select(nil, in: subtitles)
            default:
                return .unavailable("That action isn’t available during playback.")
            }
            return .done
        }
    }

    private func switchToFallback(reason: String? = nil) {
        guard fallback == nil else { return }
        let now = player?.currentTime().seconds
        let position = now.flatMap { $0.isFinite && $0 > 0 ? $0 : nil } ?? seconds
        let playing = requestedPlay || (player.map { $0.timeControlStatus != .paused } ?? false)
        player?.pause()
        player = nil
        optionsOpen = false
        control?.remove(owner: owner)
        fallback = Fallback(seconds: position, playing: playing, reason: reason)
        nativeAttempt += 1
    }

    private func record(_ active: AVPlayer) {
        let time = active.currentTime().seconds
        if time.isFinite, time >= 0 { onTime(time) }
    }

    private func finish() {
        requestedPlay = false
        guard let player else { return }
        player.pause()
        if player.currentItem?.status == .readyToPlay {
            record(player)
            onCheckpoint()
        }
    }
}


@MainActor
final class AudioControls {
    enum Action: Sendable { case play, pause, toggle, seek(Double) }
    private var targets: [(MPRemoteCommand, Any)] = []
    private var handler: ((Action) -> Void)?
    private var title = ""

    func connect(title: String, handler: @escaping (Action) -> Void) {
        self.title = title
        self.handler = handler
        let center = MPRemoteCommandCenter.shared()
        register(center.playCommand) { _ in .play }
        register(center.pauseCommand) { _ in .pause }
        register(center.togglePlayPauseCommand) { _ in .toggle }
        register(center.changePlaybackPositionCommand) { event in
            guard let seek = event as? MPChangePlaybackPositionCommandEvent else { return nil }
            return .seek(seek.positionTime)
        }
    }

    private func register(_ command: MPRemoteCommand, action: @escaping @Sendable (MPRemoteCommandEvent) -> Action?) {
        let token = command.addTarget { @Sendable [weak self] event in
            guard let request = action(event) else { return .commandFailed }
            Task { @MainActor in self?.handler?(request) }
            return .success
        }
        targets.append((command, token))
    }

    func update(position: Double, duration: Double, rate: Double) {
        guard handler != nil else { return }
        var info: [String: Any] = [MPMediaItemPropertyTitle: title, MPNowPlayingInfoPropertyPlaybackRate: rate]
        if position.isFinite { info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = max(0, position) }
        if duration.isFinite && duration > 0 { info[MPMediaItemPropertyPlaybackDuration] = duration }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    func close() {
        guard handler != nil else { return }
        for (command, token) in targets { command.removeTarget(token) }
        targets.removeAll()
        handler = nil
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
    }
}

private struct MediaOptions: View {
    let player: AVPlayer
    let audio: AVMediaSelectionGroup?
    let subtitles: AVMediaSelectionGroup?
    let sidecar: MediaSubtitleSession
    let diagnostics: MediaSourceDiagnostics
    let usbStatus: String?
    @Binding var autoLosslessUSB: Bool
    let onCompatibility: () -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var rate: Float = 1
    @State private var audioIndex: Int?
    @State private var subtitleIndex: Int?

    var body: some View {
        NavigationStack {
            Form {
                Picker("Speed", selection: $rate) {
                    ForEach([0.5, 0.75, 1, 1.25, 1.5, 2] as [Float], id: \.self) { rate in
                        Text("\(rate.formatted())×").tag(rate)
                    }
                }
                .onChange(of: rate) { _, value in
                    player.defaultRate = value
                    if player.rate != 0 { player.rate = value }
                }
                if let audio {
                    trackPicker("Audio", group: audio, selection: $audioIndex)
                }
                if let subtitles {
                    trackPicker("Subtitles", group: subtitles, selection: $subtitleIndex, embedded: true)
                }
                Section("Source audio tracks") {
                    ForEach(diagnostics.audio) { track in
                        LabeledContent(track.language ?? "Audio", value: track.playable ? track.format : track.format + " · unavailable in AVPlayer")
                    }
                    Button("Use compatibility playback", action: onCompatibility)
                }
                if let sourceColor = diagnostics.sourceColor {
                    LabeledContent("Source color", value: sourceColor)
                }
                Toggle("Match source rate on USB", isOn: $autoLosslessUSB)
                MediaRouteDetails(engine: "AVPlayer", showsHDR: diagnostics.hasVideo, usbStatus: usbStatus)
                SidecarTimingOptions(session: sidecar) {
                    if let subtitles, subtitles.allowsEmptySelection {
                        player.currentItem?.select(nil, in: subtitles)
                        subtitleIndex = nil
                    }
                }
            }
            .glassList()
            .navigationTitle("Playback options")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .onAppear {
                rate = player.defaultRate
                audioIndex = selectedIndex(audio)
                subtitleIndex = selectedIndex(subtitles)
            }
        }
    }

    private func selectedIndex(_ group: AVMediaSelectionGroup?) -> Int? {
        guard let group, let selected = player.currentItem?.currentMediaSelection.selectedMediaOption(in: group) else { return nil }
        return group.options.firstIndex(of: selected)
    }

    private func trackPicker(_ title: String, group: AVMediaSelectionGroup, selection: Binding<Int?>, embedded: Bool = false) -> some View {
        Picker(title, selection: selection) {
            if group.allowsEmptySelection || selection.wrappedValue == nil {
                Text(group.allowsEmptySelection ? "Off" : "Automatic").tag(nil as Int?)
            }
            ForEach(Array(group.options.enumerated()), id: \.offset) { index, option in
                Text(option.displayName).tag(Optional(index))
            }
        }
        .onChange(of: selection.wrappedValue) { _, choice in
            if let choice, group.options.indices.contains(choice) {
                if embedded { sidecar.enabled = false }
                player.currentItem?.select(group.options[choice], in: group)
            } else if group.allowsEmptySelection {
                player.currentItem?.select(nil, in: group)
            }
        }
    }
}
