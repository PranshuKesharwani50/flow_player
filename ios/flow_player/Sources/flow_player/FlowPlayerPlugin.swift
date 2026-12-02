import Flutter
import UIKit
import AVFoundation
import MediaPlayer

public class FlowPlayerPlugin: NSObject, FlutterPlugin, FlowPlayerPluginApi {

    private static let channelName = "native_video_controls"
    private static let viewType = "native_video_view"

    private var channel: FlutterMethodChannel?
    private let manager = NativePlayerManager.shared

    public static func register(with registrar: FlutterPluginRegistrar) {
        let instance = FlowPlayerPlugin()

        // Existing Pigeon registration
        FlowPlayerPluginApiSetup.setUp(
            binaryMessenger: registrar.messenger(),
            api: instance
        )

        // Native player method channel
        let channel = FlutterMethodChannel(
            name: channelName,
            binaryMessenger: registrar.messenger()
        )

        instance.channel = channel
        instance.manager.setChannel(channel)

        registrar.addMethodCallDelegate(instance, channel: channel)

        // Native video platform view
        registrar.register(
            NativeVideoViewFactory(manager: instance.manager),
            withId: viewType
        )

        instance.manager.observeApplicationLifecycle()
    }

    public func getPlatformVersion() throws -> String {
        return "iOS " + UIDevice.current.systemVersion
    }

    public func handle(
        _ call: FlutterMethodCall,
        result: @escaping FlutterResult
    ) {
        manager.handle(call, result: result)
    }
}

// MARK: - Native Video View

private final class NativeVideoView: NSObject, FlutterPlatformView {

    private let container: PlayerContainerView
    private let manager: NativePlayerManager

    init(
        frame: CGRect,
        manager: NativePlayerManager
    ) {
        self.manager = manager
        self.container = PlayerContainerView(frame: frame)

        super.init()

        manager.attachPlayerView(container)
    }

    func view() -> UIView {
        return container
    }

    deinit {
        manager.detachPlayerView(container)
    }
}

private final class PlayerContainerView: UIView {

    override class var layerClass: AnyClass {
        AVPlayerLayer.self
    }

    var playerLayer: AVPlayerLayer {
        return layer as! AVPlayerLayer
    }

    override init(frame: CGRect) {
        super.init(frame: frame)

        backgroundColor = .black
        playerLayer.videoGravity = .resizeAspect
    }

    required init?(coder: NSCoder) {
        super.init(coder: coder)

        backgroundColor = .black
        playerLayer.videoGravity = .resizeAspect
    }
}

// MARK: - Platform View Factory

private final class NativeVideoViewFactory: NSObject, FlutterPlatformViewFactory {

    private let manager: NativePlayerManager

    init(manager: NativePlayerManager) {
        self.manager = manager
        super.init()
    }

    func create(
        withFrame frame: CGRect,
        viewIdentifier viewId: Int64,
        arguments args: Any?
    ) -> FlutterPlatformView {
        return NativeVideoView(
            frame: frame,
            manager: manager
        )
    }

    func createArgsCodec() -> FlutterMessageCodec & NSObjectProtocol {
        return FlutterStandardMessageCodec.sharedInstance()
    }
}

// MARK: - Native Player Manager

private final class NativePlayerManager: NSObject {

    static let shared = NativePlayerManager()

    private var player: AVPlayer?
    private var playerItem: AVPlayerItem?
    private var channel: FlutterMethodChannel?

    private weak var playerView: PlayerContainerView?

    private var timeObserver: Any?
    private var itemStatusObserver: NSKeyValueObservation?
    private var timeControlObserver: NSKeyValueObservation?
    private var durationObserver: NSKeyValueObservation?

    private var endObserver: NSObjectProtocol?
    private var failedObserver: NSObjectProtocol?

    private var currentSource: String?
    private var autoPlay = true
    private var isAppInBackground = false
    private var isAdOverlayShowing = false

    private var isSeeking = false
    private var previousVolume: Float = 1.0

    private var audioTracks: [[String: Any]] = []
    private var textTracks: [[String: Any]] = []

    private var selectedAudioGroup: AVMediaSelectionGroup?
    private var selectedTextGroup: AVMediaSelectionGroup?

    private var legibleOutput: AVPlayerItemLegibleOutput?

    private override init() {
        super.init()
    }

    // MARK: Channel

    func setChannel(_ channel: FlutterMethodChannel) {
        self.channel = channel
    }

    private func sendEvent(
        _ method: String,
        _ arguments: Any? = nil
    ) {
        DispatchQueue.main.async { [weak self] in
            self?.channel?.invokeMethod(method, arguments: arguments)
        }
    }

    // MARK: Platform View

    func attachPlayerView(_ view: PlayerContainerView) {
        DispatchQueue.main.async { [weak self, weak view] in
            guard let self = self, let view = view else { return }

            self.playerView = view
            view.playerLayer.player = self.player
        }
    }

    func detachPlayerView(_ view: PlayerContainerView) {
        DispatchQueue.main.async { [weak self, weak view] in
            guard let self = self, let view = view else { return }

            if self.playerView === view {
                view.playerLayer.player = nil
                self.playerView = nil
            }
        }
    }

    // MARK: Player Initialization

    private func createPlayer() {
        if player == nil {
            player = AVPlayer()
            player?.automaticallyWaitsToMinimizeStalling = true

            playerView?.playerLayer.player = player

            observePlayer()
        }
    }

    // MARK: Load Source

    private func loadSource(
        source: String,
        autoPlay: Bool
    ) throws {
        guard !source.isEmpty else {
            throw NSError(
                domain: "FlowPlayer",
                code: 1001,
                userInfo: [
                    NSLocalizedDescriptionKey: "Source URL is empty"
                ]
            )
        }

        guard let url = URL(string: source) else {
            throw NSError(
                domain: "FlowPlayer",
                code: 1002,
                userInfo: [
                    NSLocalizedDescriptionKey: "Invalid video URL"
                ]
            )
        }

        removeObservers()
        createPlayer()

        currentSource = source
        self.autoPlay = autoPlay

        audioTracks.removeAll()
        textTracks.removeAll()

        sendEvent("onBuffering", true)

        let asset = AVURLAsset(url: url)
        let item = AVPlayerItem(asset: asset)

        item.preferredForwardBufferDuration = 5

        playerItem = item

        setupSubtitleOutput(item: item)

        player?.replaceCurrentItem(with: item)

        observeItem(item)

        if autoPlay && !isAppInBackground {
            player?.play()
        }

        loadMediaTracks(item: item)
    }

    // MARK: Player Observers

    private func observePlayer() {
        guard let player = player else { return }

        timeControlObserver = player.observe(
            \.timeControlStatus,
            options: [.initial, .new]
        ) { [weak self] player, _ in

            DispatchQueue.main.async {
                guard let self = self else { return }

                let playing = player.timeControlStatus == .playing
                let buffering = player.timeControlStatus == .waitingToPlayAtSpecifiedRate

                self.sendEvent("onPlayingState", playing)

                if buffering {
                    self.sendEvent("onBuffering", true)
                } else if playing {
                    self.sendEvent("onBuffering", false)
                }
            }
        }

        addPeriodicTimeObserver()
    }

    private func observeItem(_ item: AVPlayerItem) {
        itemStatusObserver = item.observe(
            \.status,
            options: [.initial, .new]
        ) { [weak self] item, _ in

            DispatchQueue.main.async {
                guard let self = self else { return }

                switch item.status {
                case .readyToPlay:
                    self.sendVideoInfo()
                    self.sendEvent("onBuffering", false)
                    self.loadMediaTracks(item: item)

                case .failed:
                    self.sendError(
                        item.error?.localizedDescription ?? "Unable to load video"
                    )

                default:
                    break
                }
            }
        }

        durationObserver = item.observe(
            \.duration,
            options: [.new]
        ) { [weak self] _, _ in

            DispatchQueue.main.async {
                self?.sendVideoInfo()
            }
        }

        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in

            guard let self = self else { return }

            self.sendEvent("onPlayingState", false)
            self.sendEvent("onBuffering", false)
            self.sendEvent("onVideoEnd")
        }

        failedObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemFailedToPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] notification in

            let error = notification.userInfo?[
                AVPlayerItemFailedToPlayToEndTimeErrorKey
            ] as? Error

            self?.sendError(
                error?.localizedDescription ?? "Playback failed"
            )
        }
    }

    // MARK: Progress

    private func addPeriodicTimeObserver() {
        guard let player = player else { return }

        let interval = CMTime(
            seconds: 0.5,
            preferredTimescale: 600
        )

        timeObserver = player.addPeriodicTimeObserver(
            forInterval: interval,
            queue: .main
        ) { [weak self] time in

            guard let self = self else { return }

            let position = self.milliseconds(time)
            let duration = self.milliseconds(
                self.playerItem?.duration ?? .zero
            )

            let buffered = self.bufferedPosition()

            self.sendEvent(
                "onProgress",
                [
                    "position": position,
                    "duration": duration,
                    "buffered": buffered,
                    "isPlaying": self.player?.rate != 0
                ]
            )
        }
    }

    private func bufferedPosition() -> Int {
        guard let range = playerItem?.loadedTimeRanges.first?.timeRangeValue else {
            return 0
        }

        let end = CMTimeAdd(range.start, range.duration)
        return milliseconds(end)
    }

    private func milliseconds(_ time: CMTime) -> Int {
        guard time.isValid, time.isNumeric else { return 0 }

        let seconds = CMTimeGetSeconds(time)

        guard seconds.isFinite && seconds >= 0 else { return 0 }

        return Int(seconds * 1000)
    }

    private func sendVideoInfo() {
        guard let item = playerItem else { return }

        let duration = milliseconds(item.duration)

        var aspectRatio = 16.0 / 9.0

        if let track = item.asset.tracks(withMediaType: .video).first {
            let size = track.naturalSize.applying(track.preferredTransform)

            if size.height != 0 {
                aspectRatio = abs(size.width / size.height)
            }
        }

        sendEvent(
            "onVideoInfo",
            [
                "duration": duration,
                "aspectRatio": aspectRatio
            ]
        )
    }

    // MARK: Subtitle Output

    private func setupSubtitleOutput(item: AVPlayerItem) {
        let output = AVPlayerItemLegibleOutput()

        output.setDelegate(self, queue: .main)

        item.add(output)

        legibleOutput = output
    }

    // MARK: Media Tracks

    private func loadMediaTracks(item: AVPlayerItem) {
        guard let group = item.asset.mediaSelectionGroup(
            forMediaCharacteristic: .audible
        ) else {
            audioTracks = []
            loadTextTracks(item: item)
            sendTracks()
            return
        }

        selectedAudioGroup = group
        audioTracks.removeAll()

        for (index, option) in group.options.enumerated() {
            audioTracks.append([
                "id": index,
                "label": option.displayName,
                "language": option.locale?.languageCode ?? "unknown",
                "groupIndex": index,
                "isSelected": item.currentMediaSelection.selectedMediaOption(in: group) == option
            ])
        }

        loadTextTracks(item: item)
        sendTracks()
    }

    private func loadTextTracks(item: AVPlayerItem) {
        guard let group = item.asset.mediaSelectionGroup(
            forMediaCharacteristic: .legible
        ) else {
            textTracks = []
            return
        }

        selectedTextGroup = group
        textTracks.removeAll()

        for (index, option) in group.options.enumerated() {
            textTracks.append([
                "id": index,
                "label": option.displayName,
                "language": option.locale?.languageCode ?? "unknown",
                "groupIndex": index,
                "isSelected": item.currentMediaSelection.selectedMediaOption(in: group) == option
            ])
        }
    }

    private func sendTracks() {
        sendEvent(
            "onTracksData",
            [
                "audioTracks": audioTracks,
                "textTracks": textTracks
            ]
        )

        sendEvent("onTracksChanged")
    }

    // MARK: Errors

    private func sendError(_ message: String) {
        sendEvent(
            "onError",
            [
                "message": message
            ]
        )
    }

    // MARK: Method Channel Handler

    func handle(
        _ call: FlutterMethodCall,
        result: @escaping FlutterResult
    ) {
        DispatchQueue.main.async { [weak self] in
            guard let self = self else {
                result(false)
                return
            }

            let args = call.arguments as? [String: Any] ?? [:]

            switch call.method {

            case "loadSource":
                let source = args["source"] as? String ?? ""
                let autoPlay = args["autoPlay"] as? Bool ?? true

                do {
                    try self.loadSource(
                        source: source,
                        autoPlay: autoPlay
                    )
                    result(true)
                } catch {
                    self.sendError(error.localizedDescription)
                    result(
                        FlutterError(
                            code: "LOAD_ERROR",
                            message: error.localizedDescription,
                            details: nil
                        )
                    )
                }

            case "preloadSource":
                // AVPlayer preloading can be added separately.
                result(false)

            case "play":
                if !self.isAppInBackground && !self.isAdOverlayShowing {
                    self.player?.play()
                }
                result(true)

            case "pause":
                self.player?.pause()
                result(true)

            case "togglePlay":
                if self.player?.rate != 0 {
                    self.player?.pause()
                } else if !self.isAppInBackground {
                    self.player?.play()
                }
                result(self.player?.rate != 0)

            case "stop":
                self.player?.pause()
                self.player?.replaceCurrentItem(with: nil)
                self.playerItem = nil
                self.currentSource = nil
                result(true)

            case "seekTo":
                let position = args["position"] as? Int ?? 0
                self.seek(to: position)
                result(true)

            case "forward":
                let seconds = args["seconds"] as? Int ?? 10
                let position = self.currentPosition() + seconds * 1000
                self.seek(to: position)
                result(true)

            case "backward":
                let seconds = args["seconds"] as? Int ?? 10
                let position = max(0, self.currentPosition() - seconds * 1000)
                self.seek(to: position)
                result(true)

            case "setSpeed":
                let speed = args["speed"] as? Double ?? 1.0
                self.player?.rate = Float(min(max(speed, 0.25), 3.0))
                result(true)

            case "setVolume":
                let level = args["level"] as? Int ?? 100
                self.player?.volume = Float(level.clamped(to: 0...100)) / 100.0
                result(true)

            case "getVolume":
                result(Int((self.player?.volume ?? 1.0) * 100))

            case "toggleMute":
                guard let player = self.player else {
                    result(false)
                    return
                }

                if player.isMuted {
                    player.isMuted = false
                    player.volume = self.previousVolume
                } else {
                    self.previousVolume = player.volume
                    player.isMuted = true
                }

                result(player.isMuted)

            case "setBrightness":
                let level = args["level"] as? Int ?? 50
                UIScreen.main.brightness = CGFloat(
                    level.clamped(to: 0...100)
                ) / 100.0
                result(true)

            case "getBrightness":
                result(Int(UIScreen.main.brightness * 100))

            case "getPosition":
                result(self.currentPosition())

            case "getDuration":
                result(self.currentDuration())

            case "getBuffered":
                result([
                    "bufferedPosition": self.bufferedPosition(),
                    "bufferedPercent": self.bufferedPercent()
                ])

            case "isPlaying":
                result(self.player?.rate != 0)

            case "getAvailableQualities":
                result(["Auto"])

            case "getAvailableAudioTracks":
                result(self.audioTracks)

            case "getAvailableTextTracks":
                result(self.textTracks)

            case "selectAudioTrack":
                let id = args["id"] as? Int ?? 0
                self.selectAudioTrack(id)
                result(true)

            case "selectTextTrack":
                let id = args["id"] as? Int ?? 0
                self.selectTextTrack(id)
                result(true)

            case "disableSubtitles":
                self.disableSubtitles()
                result(true)

            case "setQuality":
                let quality = args["quality"] as? String ?? "Auto"
                self.setQuality(quality)
                result(true)

            case "setRotation":
                result(true)

            case "appBackgrounded":
                self.isAppInBackground = true
                self.player?.pause()
                result(true)

            case "appForegrounded":
                self.isAppInBackground = false
                result(true)

            case "adOverlayStarted":
                self.isAdOverlayShowing = true
                self.player?.pause()
                result(true)

            case "adOverlayClosed":
                self.isAdOverlayShowing = false
                result(true)

            case "dispose":
                self.release()
                result(true)

            default:
                result(FlutterMethodNotImplemented)
            }
        }
    }

    // MARK: Seeking

    private func seek(to milliseconds: Int) {
        guard let player = player else { return }

        let duration = currentDuration()
        let target = max(0, min(milliseconds, duration))

        isSeeking = true

        let time = CMTime(
            // milliseconds: Int64(target),
            // preferredTimescale: 1000
            value: Int64(target),
            timescale: 1000
        )

        player.seek(
            to: time,
            toleranceBefore: .zero,
            toleranceAfter: .zero
        ) { [weak self] finished in

            guard let self = self, finished else { return }

            self.isSeeking = false

            self.sendEvent("onSeekComplete", target)
        }
    }

    private func currentPosition() -> Int {
        guard let player = player else { return 0 }
        return milliseconds(player.currentTime())
    }

    private func currentDuration() -> Int {
        guard let item = playerItem else { return 0 }
        return milliseconds(item.duration)
    }

    private func bufferedPercent() -> Int {
        let duration = currentDuration()

        guard duration > 0 else { return 0 }

        return min(100, bufferedPosition() * 100 / duration)
    }

    // MARK: Audio Track Selection

    private func selectAudioTrack(_ id: Int) {
        guard
            let item = playerItem,
            let group = selectedAudioGroup,
            id >= 0,
            id < group.options.count
        else {
            return
        }

        item.select(group.options[id], in: group)
        loadMediaTracks(item: item)
    }

    // MARK: Subtitle Selection

    private func selectTextTrack(_ id: Int) {
        guard
            let item = playerItem,
            let group = selectedTextGroup,
            id >= 0,
            id < group.options.count
        else {
            return
        }

        item.select(group.options[id], in: group)
        loadMediaTracks(item: item)
    }

    private func disableSubtitles() {
        guard
            let item = playerItem,
            let group = selectedTextGroup
        else {
            return
        }

        item.select(nil, in: group)
        sendEvent("onSubtitle", "")
        loadMediaTracks(item: item)
    }

    // MARK: Quality

    private func setQuality(_ quality: String) {
        guard let playerItem = playerItem else { return }

        if quality == "Auto" {
            playerItem.preferredPeakBitRate = 0
            return
        }

        let height = Int(quality.replacingOccurrences(of: "p", with: "")) ?? 1080

        // Approximate bitrate cap for adaptive HLS streams.
        let bitrate: Double

        switch height {
        case ...360:
            bitrate = 800_000
        case ...480:
            bitrate = 1_500_000
        case ...720:
            bitrate = 3_000_000
        case ...1080:
            bitrate = 6_000_000
        default:
            bitrate = 12_000_000
        }

        playerItem.preferredPeakBitRate = bitrate
    }

    // MARK: Application Lifecycle

    func observeApplicationLifecycle() {
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(applicationDidEnterBackground),
            name: UIApplication.didEnterBackgroundNotification,
            object: nil
        )

        NotificationCenter.default.addObserver(
            self,
            selector: #selector(applicationWillEnterForeground),
            name: UIApplication.willEnterForegroundNotification,
            object: nil
        )
    }

    @objc private func applicationDidEnterBackground() {
        isAppInBackground = true
        player?.pause()
    }

    @objc private func applicationWillEnterForeground() {
        isAppInBackground = false
    }

    // MARK: Cleanup

    private func removeObservers() {
        if let observer = timeObserver, let player = player {
            player.removeTimeObserver(observer)
        }

        timeObserver = nil

        itemStatusObserver = nil
        timeControlObserver = nil
        durationObserver = nil

        if let observer = endObserver {
            NotificationCenter.default.removeObserver(observer)
        }

        if let observer = failedObserver {
            NotificationCenter.default.removeObserver(observer)
        }

        endObserver = nil
        failedObserver = nil

        if let output = legibleOutput {
            playerItem?.remove(output)
        }

        legibleOutput = nil
    }

    private func release() {
        removeObservers()

        player?.pause()
        player?.replaceCurrentItem(with: nil)

        playerView?.playerLayer.player = nil

        player = nil
        playerItem = nil
        playerView = nil

        currentSource = nil
        audioTracks.removeAll()
        textTracks.removeAll()
    }
}

// MARK: - Subtitle Delegate

extension NativePlayerManager: AVPlayerItemLegibleOutputPushDelegate {

    func legibleOutput(
        _ output: AVPlayerItemLegibleOutput,
        didOutput attributedStrings: [NSAttributedString],
        nativeSampleBuffers: [Any],
        forItemTime itemTime: CMTime
    ) {
        let subtitle = attributedStrings
            .map { $0.string }
            .joined(separator: "\n")

        sendEvent("onSubtitle", subtitle)
    }
}

// MARK: - Helpers

private extension Int {
    func clamped(to range: ClosedRange<Int>) -> Int {
        return Swift.min(Swift.max(self, range.lowerBound), range.upperBound)
    }
}