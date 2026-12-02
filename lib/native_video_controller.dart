// ignore_for_file: unused_field

import 'dart:async';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';

enum NativePlayerState {
  idle,
  buffering,
  ready,
  ended,
  error,
}

class NativeVideoController {
  // ============================================================
  // SINGLETON
  // ============================================================
  static final NativeVideoController instance = NativeVideoController._internal();
  factory NativeVideoController() => instance;
  NativeVideoController._internal() {
    _listenNativeEvents();
  }

  // ============================================================
  // CHANNEL
  // ============================================================
  static const MethodChannel _channel = MethodChannel('native_video_controls');

  // ============================================================
  // VALUE NOTIFIERS
  // ============================================================
  final ValueNotifier<int> position = ValueNotifier(0);
  final ValueNotifier<int> duration = ValueNotifier(0);
  final ValueNotifier<int> buffered = ValueNotifier(0);
  final ValueNotifier<bool> isPlaying = ValueNotifier(false);
  final ValueNotifier<bool> isBuffering = ValueNotifier(false);
  final ValueNotifier<bool> isMuted = ValueNotifier(false);
  final ValueNotifier<bool> isFullscreen = ValueNotifier(false);
  final ValueNotifier<NativePlayerState> state = ValueNotifier(NativePlayerState.idle);
  final ValueNotifier<double> aspectRatio = ValueNotifier(16 / 9);
  final ValueNotifier<int> volume = ValueNotifier(100);
  final ValueNotifier<bool> isEnded = ValueNotifier(false);
  final ValueNotifier<bool> isAdShowing = ValueNotifier(false);
  final ValueNotifier<String> currentSubtitle = ValueNotifier('');

  final ValueNotifier<int> _uiUpdateTick = ValueNotifier(0);
  ValueNotifier<int> get uiUpdate => _uiUpdateTick;

  final ValueNotifier<List<Map<String, dynamic>>> audioTracks = ValueNotifier([]);
  final ValueNotifier<List<Map<String, dynamic>>> textTracks = ValueNotifier([]);

  // ============================================================
  // INTERNAL STATE
  // ============================================================
  Timer? _progressThrottle;
  Timer? _seekDebounce;

  Map<String, dynamic>? _pendingProgress;

  String? currentSource;

  bool _initialized = false;
  bool _nativeDisposed = false;

  int _lastReportedPosition = -1;
  int _lastReportedDuration = -1;
  int _lastReportedBuffered = -1;

  bool _lastReportedPlaying = false;
  bool _lastReportedBuffering = false;

  // ============================================================
  // INITIALIZATION
  // ============================================================
  Future<void> initialize() async {
    if (_initialized) return;
    _initialized = true;
    _nativeDisposed = false;
    debugPrint('[NativeVideoController] Initialized');
  }

  void _notifyUI() {
    _uiUpdateTick.value++;
  }

  // ============================================================
  // VALUE HELPERS
  // ============================================================
  int _toInt(dynamic value, [int fallback = 0]) {
    if (value is int) return value;
    if (value is num) return value.toInt();
    return int.tryParse(value?.toString() ?? '') ?? fallback;
  }

  double _toDouble(dynamic value, [double fallback = 0]) {
    if (value is num) return value.toDouble();
    return double.tryParse(value?.toString() ?? '') ?? fallback;
  }

  bool _toBool(dynamic value) {
    return value == true || value == 1 || value == 'true';
  }

  Map<String, dynamic> _toMap(dynamic value) {
    if (value is Map) {
      return Map<String, dynamic>.from(value);
    }
    return <String, dynamic>{};
  }

  List<Map<String, dynamic>> _toTrackList(dynamic value) {
    if (value is! List) return [];

    return value
        .whereType<Map>()
        .map((item) => Map<String, dynamic>.from(item))
        .toList();
  }

  // ============================================================
  // NATIVE METHOD CALL
  // ============================================================
  Future<T?> _invoke<T>(
    String method, [
    dynamic arguments,
  ]) async {
    try {
      return await _channel.invokeMethod<T>(method, arguments);
    } on PlatformException catch (e) {
      debugPrint('[NativeVideoController] $method: ${e.message}');
    } on MissingPluginException catch (e) {
      debugPrint('[NativeVideoController] $method: ${e.message}');
    } catch (e) {
      debugPrint('[NativeVideoController] $method: $e');
    }

    return null;
  }

  // ============================================================
  // NATIVE EVENT LISTENER
  // ============================================================
  void _listenNativeEvents() {
    _channel.setMethodCallHandler(_handleNativeEvent);
  }

  Future<void> _handleNativeEvent(MethodCall call) async {
    try {
      switch (call.method) {
        case 'onBuffering':
          _handleBuffering(_toBool(call.arguments));
          break;

        case 'onVideoInfo':
          _handleVideoInfo(_toMap(call.arguments));
          break;

        case 'onPlayingState':
          _handlePlayingState(_toBool(call.arguments));
          break;

        case 'onVideoEnd':
          _handleVideoEnd();
          break;

        case 'onProgress':
          _handleProgressUpdate(_toMap(call.arguments));
          break;

        case 'onSeekComplete':
          _handleSeekComplete(_toInt(call.arguments));
          break;

        case 'onSubtitle':
          _handleSubtitle(call.arguments?.toString() ?? '');
          break;

        case 'onTracksData':
          _handleTracksData(_toMap(call.arguments));
          break;

        case 'onTracksChanged':
          debugPrint('[NativeVideoController] Tracks changed');
          break;

        case 'onError':
          _handleError(call.arguments);
          break;

        default:
          debugPrint('[NativeVideoController] Unknown event: ${call.method}');
      }
    } catch (e) {
      debugPrint('[NativeVideoController] Event error: $e');
    }
  }

  // ============================================================
  // EVENT HANDLERS
  // ============================================================
  void _handleBuffering(bool value) {
    if (_lastReportedBuffering == value) return;

    _lastReportedBuffering = value;
    isBuffering.value = value;

    if (value) {
      if (state.value != NativePlayerState.ended &&
          state.value != NativePlayerState.error) {
        state.value = NativePlayerState.buffering;
      }
    } else if (state.value == NativePlayerState.buffering) {
      state.value = NativePlayerState.ready;
    }

    _notifyUI();
  }

  void _handleVideoInfo(Map<String, dynamic> map) {
    bool changed = false;

    final newDuration = _toInt(map['duration']);
    final newAspectRatio = _toDouble(
      map['aspectRatio'],
      16 / 9,
    );

    if (newDuration >= 0 && newDuration != duration.value) {
      duration.value = newDuration;
      _lastReportedDuration = newDuration;
      changed = true;
    }

    if (newAspectRatio > 0 && aspectRatio.value != newAspectRatio) {
      aspectRatio.value = newAspectRatio;
      changed = true;
    }

    if (isEnded.value) {
      isEnded.value = false;
      changed = true;
    }

    if (changed) _notifyUI();
  }

  void _handlePlayingState(bool value) {
    if (_lastReportedPlaying == value) return;

    _lastReportedPlaying = value;
    isPlaying.value = value;

    if (value) {
      if (isEnded.value) {
        isEnded.value = false;
      }

      if (state.value != NativePlayerState.error) {
        state.value = NativePlayerState.ready;
      }
    }

    _notifyUI();
  }

  void _handleVideoEnd() {
    isPlaying.value = false;
    isBuffering.value = false;

    _lastReportedPlaying = false;
    _lastReportedBuffering = false;

    isEnded.value = true;
    state.value = NativePlayerState.ended;

    position.value = duration.value;
    _lastReportedPosition = duration.value;

    currentSubtitle.value = '';

    _notifyUI();
  }

  void _handleSeekComplete(int value) {
    final pos = value.clamp(0, duration.value > 0 ? duration.value : value);

    position.value = pos;
    _lastReportedPosition = pos;

    _notifyUI();
  }

  void _handleSubtitle(String value) {
    if (currentSubtitle.value == value) return;

    currentSubtitle.value = value;
    _notifyUI();
  }

  void _handleTracksData(Map<String, dynamic> map) {
    final newAudioTracks = _toTrackList(map['audioTracks']);
    final newTextTracks = _toTrackList(map['textTracks']);

    // Always update, including empty lists.
    // Empty lists mean that the new media has no tracks.
    audioTracks.value = newAudioTracks;
    textTracks.value = newTextTracks;

    debugPrint(
      '[NativeVideoController] Tracks: '
      '${newAudioTracks.length} audio, '
      '${newTextTracks.length} subtitles',
    );

    _notifyUI();
  }

  void _handleError(dynamic arguments) {
    final map = _toMap(arguments);

    final message = map['message']?.toString() ??
        arguments?.toString() ??
        'Unknown playback error';

    debugPrint('[NativeVideoController] Error: $message');

    isBuffering.value = false;
    isPlaying.value = false;

    _lastReportedBuffering = false;
    _lastReportedPlaying = false;

    state.value = NativePlayerState.error;

    _notifyUI();
  }

  // ============================================================
  // PROGRESS HANDLING
  // ============================================================
  void _handleProgressUpdate(Map<String, dynamic> map) {
    _pendingProgress = map;

    if (_progressThrottle?.isActive ?? false) return;

    _progressThrottle = Timer(
      const Duration(milliseconds: 100),
      () {
        final progress = _pendingProgress;
        _pendingProgress = null;

        if (progress != null) {
          _applyProgressUpdate(progress);
        }
      },
    );
  }

  void _applyProgressUpdate(Map<String, dynamic> map) {
    final pos = _toInt(map['position']);
    final dur = _toInt(map['duration']);
    final buf = _toInt(map['buffered']);
    final playing = _toBool(map['isPlaying']);

    bool changed = false;

    if (pos >= 0 && position.value != pos) {
      position.value = pos;
      _lastReportedPosition = pos;
      changed = true;
    }

    if (dur >= 0 && duration.value != dur) {
      duration.value = dur;
      _lastReportedDuration = dur;
      changed = true;
    }

    if (buf >= 0 && buffered.value != buf) {
      buffered.value = buf;
      _lastReportedBuffered = buf;
      changed = true;
    }

    if (isPlaying.value != playing) {
      isPlaying.value = playing;
      _lastReportedPlaying = playing;
      changed = true;
    }

    if (changed) _notifyUI();
  }

  // ============================================================
  // LOAD VIDEO
  // ============================================================
  Future<void> loadVideo(
    String source, {
    bool autoPlay = true,
  }) async {
    if (source.trim().isEmpty) {
      state.value = NativePlayerState.error;
      _notifyUI();
      return;
    }

    try {
      await initialize();

      currentSource = source;
      _resetState();

      currentSubtitle.value = '';
      audioTracks.value = [];
      textTracks.value = [];

      final result = await _invoke<bool>(
        'loadSource',
        {
          'source': source,
          'autoPlay': autoPlay,
        },
      );

      if (result == false) {
        _handleError('Unable to load video');
      }
    } catch (e) {
      debugPrint('[NativeVideoController] Load error: $e');
      _handleError(e.toString());
    }
  }

  Future<void> preloadVideo(String source) async {
    await _invoke<bool>(
      'preloadSource',
      {'source': source},
    );
  }

  void _resetState() {
    _progressThrottle?.cancel();
    _pendingProgress = null;

    position.value = 0;
    duration.value = 0;
    buffered.value = 0;

    _lastReportedPosition = 0;
    _lastReportedDuration = 0;
    _lastReportedBuffered = 0;

    isPlaying.value = false;
    isBuffering.value = true;

    _lastReportedPlaying = false;
    _lastReportedBuffering = true;

    isEnded.value = false;
    currentSubtitle.value = '';

    state.value = NativePlayerState.buffering;

    _notifyUI();
  }

  // ============================================================
  // PLAYBACK CONTROLS
  // ============================================================
  Future<void> play() async {
    await _invoke<bool>('play');
  }

  Future<void> pause() async {
    await _invoke<bool>('pause');
  }

  Future<void> togglePlayPause() async {
    final result = await _invoke<bool>('togglePlay');

    if (result != null) {
      _handlePlayingState(result);
    }
  }

  Future<void> stop() async {
    await _invoke<bool>('stop');
    _resetToIdle();
  }

  void _resetToIdle() {
    _progressThrottle?.cancel();
    _seekDebounce?.cancel();

    position.value = 0;
    duration.value = 0;
    buffered.value = 0;

    _lastReportedPosition = 0;
    _lastReportedDuration = 0;
    _lastReportedBuffered = 0;

    isPlaying.value = false;
    isBuffering.value = false;
    isEnded.value = false;

    _lastReportedPlaying = false;
    _lastReportedBuffering = false;

    currentSource = null;
    currentSubtitle.value = '';

    audioTracks.value = [];
    textTracks.value = [];

    state.value = NativePlayerState.idle;

    _notifyUI();
  }

  Future<void> replay() async {
    _seekDebounce?.cancel();

    await _invoke<bool>(
      'seekTo',
      {'position': 0},
    );

    isEnded.value = false;
    position.value = 0;
    _lastReportedPosition = 0;

    await play();

    _notifyUI();
  }

  // ============================================================
  // SEEK
  // ============================================================
  Future<void> seekTo(int milliseconds) async {
    final target = milliseconds.clamp(
      0,
      duration.value > 0 ? duration.value : milliseconds,
    );

    _seekDebounce?.cancel();

    _seekDebounce = Timer(
      const Duration(milliseconds: 50),
      () {
        _invoke<bool>(
          'seekTo',
          {'position': target},
        );
      },
    );
  }

  Future<void> forward({int seconds = 10}) async {
    await _invoke<bool>(
      'forward',
      {'seconds': seconds},
    );
  }

  Future<void> backward({int seconds = 10}) async {
    await _invoke<bool>(
      'backward',
      {'seconds': seconds},
    );
  }

  // ============================================================
  // SPEED
  // ============================================================
  Future<void> setSpeed(double speed) async {
    final value = speed.clamp(0.25, 3.0).toDouble();

    await _invoke<bool>(
      'setSpeed',
      {'speed': value},
    );
  }

  // ============================================================
  // VOLUME
  // ============================================================
  Future<int> getVolume() async {
    final result = await _invoke<int>('getVolume');

    if (result != null) {
      volume.value = result.clamp(0, 100);
      return volume.value;
    }

    return volume.value;
  }

  Future<void> setVolume(int level) async {
    final value = level.clamp(0, 100);

    await _invoke<bool>(
      'setVolume',
      {'level': value},
    );

    volume.value = value;
    _notifyUI();
  }

  Future<void> toggleMute() async {
    final result = await _invoke<bool>('toggleMute');

    if (result != null) {
      isMuted.value = result;
      _notifyUI();
    }
  }

  // ============================================================
  // BRIGHTNESS
  // ============================================================
  Future<void> setBrightness(int level) async {
    await _invoke<bool>(
      'setBrightness',
      {'level': level.clamp(0, 100)},
    );
  }

  Future<int> getBrightness() async {
    final result = await _invoke<int>('getBrightness');
    return result ?? 50;
  }

  // ============================================================
  // FULLSCREEN
  // ============================================================
  Future<void> enterFullscreen() async {
    if (isFullscreen.value) return;

    isFullscreen.value = true;
    _notifyUI();
  }

  Future<void> exitFullscreen() async {
    if (!isFullscreen.value) return;

    isFullscreen.value = false;
    _notifyUI();
  }

  Future<void> toggleFullscreen() async {
    isFullscreen.value = !isFullscreen.value;
    _notifyUI();
  }

  // ============================================================
  // QUALITY
  // ============================================================
  Future<void> setQuality(String quality) async {
    await _invoke<bool>(
      'setQuality',
      {'quality': quality},
    );
  }

  Future<List<String>> getAvailableQualities() async {
    final result = await _invoke<List<dynamic>>(
      'getAvailableQualities',
    );

    if (result == null) return ['Auto'];

    return result.map((e) => e.toString()).toList();
  }

  // ============================================================
  // AUDIO TRACKS
  // ============================================================
  Future<void> selectAudio(int id) async {
    await _invoke<bool>(
      'selectAudioTrack',
      {'id': id},
    );
  }

  Future<List<Map<String, dynamic>>> getAudioTracks() async {
    if (audioTracks.value.isNotEmpty) {
      return audioTracks.value;
    }

    final result = await _invoke<List<dynamic>>(
      'getAvailableAudioTracks',
    );

    if (result != null) {
      audioTracks.value = _toTrackList(result);
      return audioTracks.value;
    }

    return [];
  }

  // ============================================================
  // SUBTITLE TRACKS
  // ============================================================
  Future<void> selectSubtitle(int id) async {
    await _invoke<bool>(
      'selectTextTrack',
      {'id': id},
    );
  }

  Future<void> disableSubtitles() async {
    await _invoke<bool>('disableSubtitles');

    currentSubtitle.value = '';
    _notifyUI();
  }

  Future<List<Map<String, dynamic>>> getSubtitleTracks() async {
    if (textTracks.value.isNotEmpty) {
      return textTracks.value;
    }

    final result = await _invoke<List<dynamic>>(
      'getAvailableTextTracks',
    );

    if (result != null) {
      textTracks.value = _toTrackList(result);
      return textTracks.value;
    }

    return [];
  }

  // ============================================================
  // APPLICATION LIFECYCLE
  // ============================================================
  Future<void> onAppBackgrounded() async {
    await _invoke<bool>('appBackgrounded');
  }

  Future<void> onAppForegrounded() async {
    await _invoke<bool>('appForegrounded');
  }

  // ============================================================
  // AD OVERLAY
  // ============================================================
  Future<void> adOverlayStarted() async {
    isAdShowing.value = true;

    await _invoke<bool>('adOverlayStarted');

    _notifyUI();
  }

  Future<void> adOverlayClosed() async {
    isAdShowing.value = false;

    await _invoke<bool>('adOverlayClosed');

    _notifyUI();
  }

  // ============================================================
  // GETTERS
  // ============================================================
  Future<int> getPosition() async {
    final result = await _invoke<int>('getPosition');
    return result ?? position.value;
  }

  Future<int> getDuration() async {
    final result = await _invoke<int>('getDuration');
    return result ?? duration.value;
  }

  Future<bool> getIsPlaying() async {
    final result = await _invoke<bool>('isPlaying');
    return result ?? isPlaying.value;
  }

  // ============================================================
  // BUFFERING INFORMATION
  // ============================================================
  Future<Map<String, dynamic>> getBuffered() async {
    final result = await _invoke<Map<dynamic, dynamic>>(
      'getBuffered',
    );

    if (result == null) {
      return {
        'bufferedPosition': buffered.value,
        'bufferedPercent': duration.value > 0
            ? (buffered.value * 100 / duration.value).round()
            : 0,
      };
    }

    return Map<String, dynamic>.from(result);
  }

  // ============================================================
  // FORMAT HELPERS
  // ============================================================
  String formatDuration(int milliseconds) {
    if (milliseconds <= 0) return '00:00';

    final dur = Duration(milliseconds: milliseconds);

    String two(int value) => value.toString().padLeft(2, '0');

    final hours = two(dur.inHours);
    final minutes = two(dur.inMinutes.remainder(60));
    final seconds = two(dur.inSeconds.remainder(60));

    if (dur.inHours > 0) {
      return '$hours:$minutes:$seconds';
    }

    return '$minutes:$seconds';
  }

  String formatShort(int milliseconds) {
    if (milliseconds <= 0) return '00:00';

    final dur = Duration(milliseconds: milliseconds);

    String two(int value) => value.toString().padLeft(2, '0');

    return '${two(dur.inMinutes)}:${two(dur.inSeconds.remainder(60))}';
  }

  // ============================================================
  // DISPOSE
  // ============================================================
  void dispose() {
    _progressThrottle?.cancel();
    _seekDebounce?.cancel();

    _progressThrottle = null;
    _seekDebounce = null;
    _pendingProgress = null;

    // Do not dispose ValueNotifiers here.
    // This controller is a singleton and can be reused.
    //
    // Only release the native player.
    if (!_nativeDisposed) {
      _nativeDisposed = true;
      _channel.invokeMethod('dispose').catchError((error) {
        debugPrint('[NativeVideoController] Dispose error: $error');
      });
    }

    _resetToIdle();
  }

  Future<void> disposePlayer() async {
    dispose();
  }
}