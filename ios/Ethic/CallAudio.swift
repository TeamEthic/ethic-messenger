import AVFoundation
import CallKit
import LiveKit

/// Tells iOS the LiveKit room is a phone call.
///
/// Without CallKit the session stays `playAndRecord` in `.default` (LiveKit's media preset when
/// voice processing is off) and the system drops the microphone as soon as the app is backgrounded.
/// A CallKit call plus `.voiceChat` / `.videoChat` keeps capture running under the `audio` background mode.
@MainActor
final class CallAudio: NSObject, CXProviderDelegate {
    static let shared = CallAudio()

    private let provider: CXProvider
    private let controller = CXCallController()
    private var uuid: UUID?
    private var video = false
    private var onReady: (() -> Void)?
    private var readyFired = false
    private var generation = 0

    override init() {
        let config = CXProviderConfiguration()
        config.localizedName = "Ethic Messenger"
        config.supportsVideo = true
        config.maximumCallsPerCallGroup = 1
        config.maximumCallGroups = 1
        config.supportedHandleTypes = [.generic]
        config.includesCallsInRecents = false
        provider = CXProvider(configuration: config)
        super.init()
        provider.setDelegate(self, queue: .main)
    }

    /// Configure the session as a call, then run `onReady` once CallKit has activated it.
    func begin(title: String, video: Bool, onReady: @escaping () -> Void) {
        if uuid != nil { end() }
        generation += 1
        let gen = generation
        self.video = video
        self.onReady = onReady
        readyFired = false
        // LiveKit would otherwise pick `.default` mode, which iOS does not treat as a call.
        AudioManager.shared.audioSession.isAutomaticConfigurationEnabled = false
        applySession(forcePort: false)
        let id = UUID()
        uuid = id
        let handle = CXHandle(type: .generic, value: title.isEmpty ? "Звонок" : title)
        let action = CXStartCallAction(call: id, handle: handle)
        action.isVideo = video
        controller.request(CXTransaction(action: action)) { [weak self] error in
            Task { @MainActor in
                guard let self, gen == self.generation, error != nil else { return }
                self.fireReady(activate: true)
            }
        }
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            guard gen == self.generation else { return }
            self.fireReady(activate: true)
        }
    }

    func setVideo(_ video: Bool) {
        self.video = video
        applySession(forcePort: false)
        guard let uuid else { return }
        let update = CXCallUpdate()
        update.hasVideo = video
        provider.reportCall(with: uuid, updated: update)
    }

    /// Put the category back if iOS rewrote it while the app was in the background.
    func reassert() {
        guard uuid != nil else { return }
        applySession(forcePort: false)
        try? AVAudioSession.sharedInstance().setActive(true)
    }

    func end() {
        readyFired = true
        onReady = nil
        AudioManager.shared.audioSession.isAutomaticConfigurationEnabled = true
        guard let id = uuid else { return }
        uuid = nil
        let action = CXEndCallAction(call: id)
        controller.request(CXTransaction(action: action)) { error in
            guard error != nil else { return }
            Task { @MainActor in
                self.provider.reportCall(with: id, endedAt: Date(), reason: .remoteEnded)
            }
        }
    }

    private func applySession(forcePort: Bool) {
        let session = AVAudioSession.sharedInstance()
        let mode: AVAudioSession.Mode = video ? .videoChat : .voiceChat
        var options: AVAudioSession.CategoryOptions = [.allowBluetoothA2DP]
        #if swift(>=6.2)
        options.insert(.allowBluetoothHFP)
        #else
        options.insert(.allowBluetooth)
        #endif
        let speaker = AudioManager.shared.isSpeakerOutputPreferred
        if speaker { options.insert(.defaultToSpeaker) }
        try? session.setCategory(.playAndRecord, mode: mode, options: options)
        if forcePort { try? session.overrideOutputAudioPort(speaker ? .speaker : .none) }
    }

    /// Speaker button: category options alone do not move an already-active route.
    func applyRoute() { applySession(forcePort: true) }

    private func fireReady(activate: Bool) {
        guard !readyFired else { return }
        readyFired = true
        if activate { try? AVAudioSession.sharedInstance().setActive(true) }
        let cb = onReady
        onReady = nil
        cb?()
    }

    // The provider queue is the main queue, so these can hop onto the main actor synchronously.
    nonisolated func providerDidReset(_ provider: CXProvider) {
        MainActor.assumeIsolated {
            self.uuid = nil
            self.readyFired = true
            self.onReady = nil
            AudioManager.shared.audioSession.isAutomaticConfigurationEnabled = true
        }
    }

    nonisolated func provider(_ provider: CXProvider, perform action: CXStartCallAction) {
        MainActor.assumeIsolated {
            self.video = action.isVideo
            self.applySession(forcePort: false)
            provider.reportOutgoingCall(with: action.callUUID, startedConnectingAt: Date())
            action.fulfill()
        }
    }

    nonisolated func provider(_ provider: CXProvider, perform action: CXEndCallAction) {
        MainActor.assumeIsolated {
            if self.uuid == action.callUUID { self.uuid = nil }
            action.fulfill()
        }
    }

    nonisolated func provider(_ provider: CXProvider, didActivate audioSession: AVAudioSession) {
        MainActor.assumeIsolated {
            self.applySession(forcePort: false)
            if let uuid = self.uuid { provider.reportOutgoingCall(with: uuid, connectedAt: Date()) }
            self.fireReady(activate: false)
        }
    }

    nonisolated func provider(_ provider: CXProvider, didDeactivate audioSession: AVAudioSession) {}
}
