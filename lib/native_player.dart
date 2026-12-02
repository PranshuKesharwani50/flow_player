// ignore_for_file: unused_import, unused_field, deprecated_member_use

import 'dart:async';
import 'dart:math' show max, min;

import 'package:flow_player/colors_class.dart';
import 'package:flow_player/common_functions.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'native_video_controller.dart';

class NativeVideoPlayer extends StatefulWidget {
  final NativeVideoController controller;
  final bool autoPlay;
  final double playerAspect;
  final Function(String duration)? onDurationLoaded;
  final VoidCallback? onVideoEnd;

  const NativeVideoPlayer({
    super.key,
    required this.controller,
    this.autoPlay = true,
    this.playerAspect = 16 / 9,
    this.onDurationLoaded,
    this.onVideoEnd,
  });

  @override
  State<NativeVideoPlayer> createState() => _NativeVideoPlayerState();
}

class _NativeVideoPlayerState extends State<NativeVideoPlayer>
    with WidgetsBindingObserver, TickerProviderStateMixin {

  bool isSettingsVisible = false;
  bool _showControls = true;
  bool _isDragging = false;
  double _dragValue = 0;

  Timer? _hideTimer;

  OverlayEntry? _fullscreenOverlay;
  bool _isInFullscreen = false;

  Function(void Function())? _overlaySetState;

  late AnimationController _controlsAnimController;
  late Animation<double> _controlsOpacity;
  late AnimationController _seekAnimController;

  List<DeviceOrientation> _currentOrientation = [
    DeviceOrientation.portraitUp,
    DeviceOrientation.portraitDown,
  ];

  final GlobalKey _videoViewKey = GlobalKey();
  late final Widget _nativePlatformView;

  List<String> _qualities = ["Auto"];
  String _selectedQuality = "Auto";

  final List<double> _speeds = [0.25, 0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0];
  double _selectedSpeed = 1.0;

  List<Map<String, dynamic>> _audioTracks = [];
  String? _selectedAudioLabel;
  int? _selectedAudioId;

  List<Map<String, dynamic>> _textTracks = [];
  String? _selectedTextLabel;
  int? _selectedTextId = 100;

  Color? primaryColor;
  Color? secondryColor;
  Color? additionalColor;

  bool _isDraggingLeft = false;
  bool _isDraggingRight = false;
  double _gestureStartY = 0;
  int _gestureStartVolume = 100;
  int _gestureStartBrightness = 50;
  double _gestureDeltaY = 0;
  bool _showGestureIndicator = false;
  String _gestureIndicatorText = "";
  IconData _gestureIndicatorIcon = Icons.volume_up;

  int _lastTapTime = 0;
  bool _isDoubleTap = false;

  bool _showBuffering = true;
  Timer? _bufferingTimer;

  @override
  void initState() {
    primaryColor = Colors.red;
    secondryColor = Colors.white;
    additionalColor = Colors.white24;

    super.initState();
    WidgetsBinding.instance.addObserver(this);
    widget.controller.initialize();

    _controlsAnimController = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 200),
    );

    _controlsOpacity = Tween<double>(begin: 0, end: 1).animate(
      CurvedAnimation(parent: _controlsAnimController, curve: Curves.easeOut),
    );

    _seekAnimController = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 400),
    );

    // Android and iOS native video views.
    if (defaultTargetPlatform == TargetPlatform.android) {
      _nativePlatformView = AndroidView(
        key: _videoViewKey,
        viewType: "native_video_view",
        creationParams: const <String, dynamic>{},
        creationParamsCodec: const StandardMessageCodec(),
      );
    } else if (defaultTargetPlatform == TargetPlatform.iOS) {
      _nativePlatformView = UiKitView(
        key: _videoViewKey,
        viewType: "native_video_view",
        creationParams: const <String, dynamic>{},
        creationParamsCodec: const StandardMessageCodec(),
      );
    } else {
      _nativePlatformView = const ColoredBox(
        color: Colors.black,
        child: Center(
          child: Text(
            'Flow Player supports Android and iOS.',
            style: TextStyle(color: Colors.white),
          ),
        ),
      );
    }

    widget.controller.position.addListener(_onControllerUpdate);
    widget.controller.duration.addListener(_onControllerUpdate);
    widget.controller.isPlaying.addListener(_onControllerUpdate);
    widget.controller.isBuffering.addListener(_onBufferingUpdate);
    widget.controller.isEnded.addListener(_onControllerUpdate);
    widget.controller.isMuted.addListener(_onControllerUpdate);
    widget.controller.aspectRatio.addListener(_onControllerUpdate);
    widget.controller.currentSubtitle.addListener(_onControllerUpdate);
    widget.controller.audioTracks.addListener(_onTracksUpdate);
    widget.controller.textTracks.addListener(_onTracksUpdate);

    _startHideTimer();
    _fetchTrackInfo();
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) async {
    if (state == AppLifecycleState.paused ||
        state == AppLifecycleState.inactive) {
      await widget.controller.onAppBackgrounded();
    }

    if (state == AppLifecycleState.resumed) {
      await widget.controller.onAppForegrounded();
      _updateAll(() {});
    }
  }

  void _onControllerUpdate() {
    if (!mounted) return;

    if (widget.controller.duration.value > 0 &&
        widget.onDurationLoaded != null) {
      widget.onDurationLoaded!(
        widget.controller.formatDuration(
          widget.controller.duration.value,
        ),
      );
    }

    if (widget.controller.isEnded.value && widget.onVideoEnd != null) {
      widget.onVideoEnd!();
    }

    _updateAll(() {});
  }

  void _onTracksUpdate() {
    if (!mounted) return;

    _updateAll(() {
      _audioTracks = widget.controller.audioTracks.value;
      _textTracks = widget.controller.textTracks.value;
    });
  }

  void _onBufferingUpdate() {
    if (!mounted) return;

    _bufferingTimer?.cancel();

    if (widget.controller.isBuffering.value) {
      _updateAll(() => _showBuffering = true);
    } else {
      _bufferingTimer = Timer(const Duration(milliseconds: 200), () {
        if (mounted && !widget.controller.isBuffering.value) {
          _updateAll(() => _showBuffering = false);
        }
      });
    }
  }

  void _updateAll(VoidCallback fn) {
    fn();

    try {
      _overlaySetState?.call(() {});
    } catch (_) {}

    if (mounted) setState(() {});
  }

  void _startHideTimer() {
    _hideTimer?.cancel();

    _hideTimer = Timer(const Duration(seconds: 3), () {
      if (mounted &&
          _showControls &&
          widget.controller.isPlaying.value &&
          !_isDragging) {
        _updateAll(() {
          _showControls = false;
          _controlsAnimController.reverse();
        });
      }
    });
  }

  void _showControlsTemporarily() {
    _updateAll(() {
      _showControls = true;
      _controlsAnimController.forward();
    });

    _startHideTimer();
  }

  void _toggleControls() {
    _updateAll(() {
      _showControls = !_showControls;

      if (_showControls) {
        _controlsAnimController.forward();
        _startHideTimer();
      } else {
        _controlsAnimController.reverse();
      }
    });
  }

  Future<void> _togglePlay() async {
    await widget.controller.togglePlayPause();
    _showControlsTemporarily();
  }

  Future<void> _playReplay() async {
    _updateAll(() {});
    await widget.controller.replay();
    _showControlsTemporarily();
  }

  Future<void> _seekTo(int ms) async {
    await widget.controller.seekTo(ms);
  }

  Future<void> _seekBy(int ms) async {
    final newPos = (widget.controller.position.value + ms).clamp(
      0,
      widget.controller.duration.value > 0
          ? widget.controller.duration.value
          : widget.controller.position.value,
    );

    await _seekTo(newPos);
  }

  void _enterFullscreen() async {
    if (_isInFullscreen) return;

    _fullscreenOverlay = OverlayEntry(
      builder: (context) {
        return StatefulBuilder(
          builder: (context, setOverlayState) {
            _overlaySetState = setOverlayState;

            return Material(
              color: Colors.black,
              child: _buildPlayerContent(),
            );
          },
        );
      },
    );

    Overlay.of(context).insert(_fullscreenOverlay!);

    _updateAll(() {
      _isInFullscreen = true;
      widget.controller.isFullscreen.value = true;
    });

    WidgetsBinding.instance.addPostFrameCallback((_) async {
      if (widget.controller.aspectRatio.value > 1.0) {
        await SystemChrome.setPreferredOrientations([
          DeviceOrientation.landscapeLeft,
          DeviceOrientation.landscapeRight,
        ]);

        _currentOrientation = [
          DeviceOrientation.landscapeLeft,
          DeviceOrientation.landscapeRight,
        ];
      }

      await SystemChrome.setEnabledSystemUIMode(
        SystemUiMode.immersiveSticky,
      );
    });
  }

  void _exitFullscreen() async {
    if (!_isInFullscreen) return;

    await SystemChrome.setPreferredOrientations([
      DeviceOrientation.portraitUp,
      DeviceOrientation.portraitDown,
    ]);

    _currentOrientation = [
      DeviceOrientation.portraitUp,
      DeviceOrientation.portraitDown,
    ];

    await SystemChrome.setEnabledSystemUIMode(
      SystemUiMode.edgeToEdge,
    );

    await Future.delayed(const Duration(milliseconds: 100), () {
      _fullscreenOverlay?.remove();
      _fullscreenOverlay = null;
      _overlaySetState = null;
    });

    _updateAll(() {
      _isInFullscreen = false;
      widget.controller.isFullscreen.value = false;
    });

    _showControlsTemporarily();
  }

  void _toggleFullscreen() {
    if (_isInFullscreen) {
      _exitFullscreen();
    } else {
      _enterFullscreen();
    }
  }

  void _rotateScreen() async {
    if (_currentOrientation.contains(DeviceOrientation.portraitUp)) {
      await SystemChrome.setPreferredOrientations([
        DeviceOrientation.landscapeLeft,
        DeviceOrientation.landscapeRight,
      ]);

      _currentOrientation = [
        DeviceOrientation.landscapeLeft,
        DeviceOrientation.landscapeRight,
      ];
    } else {
      await SystemChrome.setPreferredOrientations([
        DeviceOrientation.portraitUp,
        DeviceOrientation.portraitDown,
      ]);

      _currentOrientation = [
        DeviceOrientation.portraitUp,
        DeviceOrientation.portraitDown,
      ];
    }

    _showControlsTemporarily();
  }

  Future<void> _toggleMute() async {
    await widget.controller.toggleMute();
    _showControlsTemporarily();
  }

  void _handleVerticalDragStart(DragStartDetails details) async {
    final w = MediaQuery.of(context).size.width;
    final dx = details.localPosition.dx;

    _gestureStartY = details.localPosition.dy;
    _gestureDeltaY = 0;

    if (dx < w / 2) {
      _isDraggingLeft = true;
      _isDraggingRight = false;
      _readBrightnessForGesture();
    } else {
      _isDraggingRight = true;
      _isDraggingLeft = false;
      _gestureStartVolume = await widget.controller.getVolume();
    }
  }

  void _readBrightnessForGesture() async {
    _gestureStartBrightness = await widget.controller.getBrightness();
  }

  void _handleVerticalDragUpdate(DragUpdateDetails details) {
    if (!_isDraggingLeft && !_isDraggingRight) return;

    final h = MediaQuery.of(context).size.height;

    _gestureDeltaY += details.delta.dy;

    final deltaPercent = (-_gestureDeltaY / h) * 100;

    if (_isDraggingLeft) {
      final newBrightness =
          (_gestureStartBrightness + deltaPercent).clamp(0, 100).toInt();

      widget.controller.setBrightness(newBrightness);

      _updateAll(() {
        _showGestureIndicator = true;
        _gestureIndicatorText = "$newBrightness%";
        _gestureIndicatorIcon =
            newBrightness > 0 ? Icons.brightness_high : Icons.brightness_low;
      });
    } else {
      final newVolume =
          (_gestureStartVolume + deltaPercent).clamp(0, 100).toInt();

      widget.controller.setVolume(newVolume);

      _updateAll(() {
        _showGestureIndicator = true;
        _gestureIndicatorText = "$newVolume%";
        _gestureIndicatorIcon =
            newVolume > 0 ? Icons.volume_up : Icons.volume_off;
      });
    }
  }

  void _handleVerticalDragEnd(DragEndDetails details) {
    _isDraggingLeft = false;
    _isDraggingRight = false;

    Timer(const Duration(milliseconds: 800), () {
      if (mounted) {
        _updateAll(() => _showGestureIndicator = false);
      }
    });
  }

  void _handleTap() {
    final now = DateTime.now().millisecondsSinceEpoch;

    if (now - _lastTapTime < 300) {
      _isDoubleTap = true;
      return;
    }

    _lastTapTime = now;
    _isDoubleTap = false;

    Timer(const Duration(milliseconds: 00), () {
      if (mounted && !_isDoubleTap) {
        _toggleControls();
      }
    });
  }

  void openCloseSettings() {
    _updateAll(() {
      isSettingsVisible = !isSettingsVisible;
    });
  }

  Widget settings() {
    return InkWell(
      onTap: isSettingsVisible ? openCloseSettings : null,
      child: Center(
        child: Container(
          padding: const EdgeInsets.only(top: 10, right: 10, left: 10),
          margin: const EdgeInsets.symmetric(vertical: 12),
          width: CommonFunctions.width(context, 0.7),
          height: CommonFunctions.height(context, 0.5),
          decoration: BoxDecoration(
            color: Colors.blueGrey,
            borderRadius: BorderRadius.circular(15),
          ),
          child: SingleChildScrollView(
            child: Column(
              spacing: 12,
              children: [
                _buildSettingsHeading('Quality', Icons.high_quality),
                settingsButtonLayout(
                  items: [
                    if (_qualities.isEmpty)
                      settingNoOptionAvailable('No Quality Available!'),
                    for (int x = 0; x < _qualities.length; x++)
                      settingsButton(
                        title: _qualities[x],
                        isSelected: _selectedQuality == _qualities[x],
                        onTap: () {
                          _selectedQuality = _qualities[x];
                          widget.controller.setQuality(_qualities[x]);
                          _updateAll(() {});
                        },
                      ),
                  ],
                ),
                _buildSettingsHeading('Captions', Icons.closed_caption),
                settingsButtonLayout(
                  items: [
                    if (_textTracks.isEmpty)
                      settingNoOptionAvailable('No Captions Available!'),
                    if (_textTracks.isNotEmpty)
                      settingsButton(
                        title: 'Off',
                        isSelected: _selectedTextId == 100,
                        onTap: () {
                          _selectedTextId = 100;
                          widget.controller.disableSubtitles();
                          _updateAll(() {});
                        },
                      ),
                    for (int x = 0; x < _textTracks.length; x++)
                      settingsButton(
                        title: _textTracks[x]["label"],
                        isSelected:
                            _selectedTextId == _textTracks[x]['id'],
                        onTap: () {
                          _selectedTextId = _textTracks[x]['id'];
                          widget.controller.selectSubtitle(
                            _textTracks[x]['id'],
                          );
                          _updateAll(() {});
                        },
                      ),
                  ],
                ),
                _buildSettingsHeading('Audio Track', Icons.audiotrack),
                settingsButtonLayout(
                  items: [
                    if (_audioTracks.isEmpty)
                      settingNoOptionAvailable('No Audio Tracks Available!'),
                    for (int x = 0; x < _audioTracks.length; x++)
                      settingsButton(
                        title: _audioTracks[x]["label"] ?? "Unknown",
                        isSelected:
                            _selectedAudioId == _audioTracks[x]['id'],
                        onTap: () {
                          _selectedAudioId = _audioTracks[x]['id'];
                          widget.controller.selectAudio(
                            _audioTracks[x]['id'],
                          );
                          _updateAll(() {});
                        },
                      ),
                  ],
                ),
                _buildSettingsHeading('Playback Speed', Icons.speed),
                settingsButtonLayout(
                  items: [
                    for (int x = 0; x < _speeds.length; x++)
                      settingsButton(
                        title: '${_speeds[x]}x',
                        isSelected: _selectedSpeed == _speeds[x],
                        onTap: () {
                          _selectedSpeed = _speeds[x];
                          widget.controller.setSpeed(_speeds[x]);
                          _updateAll(() {});
                        },
                      ),
                  ],
                ),
                SizedBox(width: 5,)
              ],
            ),
          ),
        ),
      ),
    );
  }

  Widget _buildSettingsHeading(String title, IconData icon) {
    return Row(
      spacing: 5,
      children: [
        Icon(icon),
        Text(
          title,
          style: TextStyle(
            color: ColorsClass.textColorWhite,
            fontSize: 13,
            fontWeight: FontWeight.bold,
          ),
        ),
      ],
    );
  }

  Widget settingNoOptionAvailable(String title) {
    return Container(
      padding: EdgeInsets.symmetric(
        vertical: 5,
        horizontal: 10,
      ),
      decoration: BoxDecoration(
        color: Colors.white10,
        borderRadius: BorderRadius.circular(5),
      ),
      child: Text(
        title,
        textAlign: TextAlign.center,
        style: TextStyle(
          color: ColorsClass.textColorGrey,
          fontWeight: FontWeight.normal,
          fontSize: 13,
        ),
      ),
    );
  }

  Widget settingsButtonLayout({
    required List<Widget> items,
  }) {
    return Column(
      spacing: 5,
      children: items,
    );
  }

  Widget settingsButton({
    bool isSelected = false,
    required String title,
    required Function() onTap,
  }) {
    return InkWell(
      onTap: onTap,
      child: Container(
        alignment: Alignment.center,
        width: double.infinity,
        padding: EdgeInsets.symmetric(
          vertical: 5,
          horizontal: 10,
        ),
        decoration: BoxDecoration(
          // color: isSelected ? themeColor2 : Colors.white10,
          borderRadius: BorderRadius.circular(5),
        ),
        child: Text(
          title,
          style: TextStyle(
            color: ColorsClass.textColorWhite,
            fontSize: 12,
            fontWeight: isSelected ? FontWeight.bold : FontWeight.normal,
            overflow: TextOverflow.ellipsis,
          ),
        ),
      ),
    );
  }

  Future<void> _fetchTrackInfo() async {
    final q = await widget.controller.getAvailableQualities();

    if (q.isNotEmpty && mounted) {
      _updateAll(() {
        _qualities = q;
        _selectedQuality = q.first;
      });
    }

    if (mounted) {
      _updateAll(() {
        _audioTracks = widget.controller.audioTracks.value;
        _textTracks = widget.controller.textTracks.value;
      });
    }
  }

  Widget _buildVideoContent() {
    return Container(
      color: Colors.black,
      child: _nativePlatformView,
    );
  }

  Widget _buildBufferingWidget() {
    return Container(
      color: Colors.black45,
      child: Center(
        child: SizedBox(
          width: 40,
          height: 40,
          child: CircularProgressIndicator(
            color: primaryColor,
            strokeWidth: 3,
          ),
        ),
      ),
    );
  }

  Widget _buildControlsOverlay() {
    return AnimatedBuilder(
      animation: _controlsAnimController,
      builder: (context, child) {
        return Opacity(
          opacity: _controlsOpacity.value,
          child: _buildControlsContent(),
        );
      },
    );
  }

  void _showSeekAnimation({required bool isForward}) {
    _seekAnimController.forward(from: 0).then((_) {
      _seekAnimController.reverse();
    });
  }

  Widget _buildControlsContent() {
    return Container(
      color: !_showBuffering ? Colors.black45 : null,
      child: Stack(
        children: [
          Center(
            child: Row(
              crossAxisAlignment: CrossAxisAlignment.center,
              mainAxisAlignment: MainAxisAlignment.spaceEvenly,
              children: [
                _buildControlButton(
                  icon: Icons.replay_10,
                  size: 25,
                  onTap: () => _seekBy(-10000),
                ),
                _showBuffering
                    ? SizedBox(
                        width: 50,
                        height: 50,
                      )
                    : widget.controller.isEnded.value
                        ? _buildControlButton(
                            icon: Icons.replay,
                            size: 50,
                            onTap: _playReplay,
                          )
                        : _buildControlButton(
                            icon: widget.controller.isPlaying.value
                                ? Icons.pause
                                : Icons.play_arrow,
                            size: 50,
                            onTap: _togglePlay,
                          ),
                _buildControlButton(
                  icon: Icons.forward_10,
                  size: 25,
                  onTap: () => _seekBy(10000),
                ),
              ],
            ),
          ),
          Column(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              SafeArea(
                child: Container(
                  padding: const EdgeInsets.symmetric(
                    horizontal: 8,
                    vertical: 4,
                  ),
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.end,
                    children: [
                      _buildIconButton(
                        icon: Icons.settings_outlined,
                        onTap: openCloseSettings,
                      ),
                    ],
                  ),
                ),
              ),
              SafeArea(
                child: Container(
                  padding: EdgeInsets.fromLTRB(
                    12,
                    0,
                    12,
                    _isInFullscreen ? 20 : 12,
                  ),
                  child: Column(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Padding(
                        padding: const EdgeInsets.only(bottom: 4),
                        child: Row(
                          crossAxisAlignment: CrossAxisAlignment.end,
                          mainAxisAlignment: MainAxisAlignment.spaceBetween,
                          children: [
                            Container(
                              margin: const EdgeInsets.symmetric(vertical: 5),
                              padding: const EdgeInsets.symmetric(
                                horizontal: 10,
                                vertical: 3,
                              ),
                              decoration: BoxDecoration(
                                color: Colors.black45,
                                borderRadius: BorderRadius.circular(100),
                              ),
                              child: Text(
                                "${widget.controller.formatShort(widget.controller.position.value)} / ${widget.controller.formatShort(widget.controller.duration.value)}",
                                style: TextStyle(
                                  fontSize: 11,
                                  color: secondryColor,
                                  fontWeight: FontWeight.w500,
                                ),
                              ),
                            ),
                            Row(
                              spacing: 0,
                              children: [
                                _buildIconButton(
                                  icon: widget.controller.isMuted.value
                                      ? Icons.volume_off
                                      : Icons.volume_up,
                                  onTap: _toggleMute,
                                ),
                                if (_isInFullscreen)
                                  _buildIconButton(
                                    icon: Icons.screen_rotation,
                                    onTap: _rotateScreen,
                                  ),
                                _buildIconButton(
                                  icon: _isInFullscreen
                                      ? Icons.fullscreen_exit
                                      : Icons.fullscreen,
                                  size: 26,
                                  onTap: _toggleFullscreen,
                                ),
                              ],
                            ),
                          ],
                        ),
                      ),
                      // ProgressBar(
                      //   progress: Duration(
                      //     milliseconds: _isDragging
                      //         ? _dragValue.toInt()
                      //         : widget.controller.position.value,
                      //   ),
                      //   total: Duration(
                      //     milliseconds: widget.controller.duration.value,
                      //   ),
                      //   buffered: Duration(
                      //     milliseconds: widget.controller.buffered.value.clamp(
                      //       0,
                      //       widget.controller.duration.value,
                      //     ),
                      //   ),
                      //   timeLabelLocation: TimeLabelLocation.none,
                      //   onDragStart: _showControls
                      //       ? (details) {
                      //           _isDragging = true;
                      //           _dragValue = widget.controller.position.value
                      //               .toDouble();
                      //         }
                      //       : null,
                      //   onDragUpdate: _showControls
                      //       ? (details) {
                      //           _dragValue =
                      //               details.timeStamp.inMilliseconds.toDouble();
                      //           _updateAll(() {});
                      //         }
                      //       : null,
                      //   onDragEnd: _showControls
                      //       ? () {
                      //           _isDragging = false;
                      //           _seekTo(_dragValue.toInt());
                      //         }
                      //       : null,
                      //   onSeek: _showControls
                      //       ? (duration) {
                      //           _seekTo(duration.inMilliseconds);
                      //         }
                      //       : null,
                      //   progressBarColor: primaryColor,
                      //   baseBarColor: Colors.white.withOpacity(0.15),
                      //   bufferedBarColor: Colors.white54,
                      //   thumbColor: Colors.white,
                      //   thumbRadius: 6,
                      //   barHeight: 3,
                      // ),
                    ],
                  ),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }

  Widget _buildControlButton({
    required IconData icon,
    required double size,
    required VoidCallback onTap,
  }) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: _showControls ? onTap : null,
        borderRadius: BorderRadius.circular(size),
        child: Container(
          padding: const EdgeInsets.all(5),
          decoration: BoxDecoration(
            color: Colors.black45,
            borderRadius: BorderRadius.circular(100),
          ),
          child: Icon(
            icon,
            size: size,
            color: secondryColor,
          ),
        ),
      ),
    );
  }

  Widget _buildIconButton({
    required IconData icon,
    required VoidCallback onTap,
    double size = 20,
  }) {
    return Material(
      color: Colors.transparent,
      child: InkWell(
        onTap: _showControls ? onTap : null,
        borderRadius: BorderRadius.circular(24),
        child: Container(
          padding: const EdgeInsets.all(8),
          child: Icon(
            icon,
            size: size,
            color: secondryColor,
          ),
        ),
      ),
    );
  }

  Widget _buildGestureIndicator() {
    if (!_showGestureIndicator) return const SizedBox.shrink();

    return Container(
      color: Colors.black54,
      child: Center(
        child: Container(
          width: 80,
          padding: const EdgeInsets.all(10),
          decoration: BoxDecoration(
            color: Colors.black,
            borderRadius: BorderRadius.circular(10),
          ),
          child: Column(
            spacing: 5,
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(
                _gestureIndicatorIcon,
                color: Colors.white,
                size: 25,
              ),
              Text(
                _gestureIndicatorText,
                style: const TextStyle(
                  color: Colors.white,
                  fontSize: 14,
                  fontWeight: FontWeight.bold,
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildSubtitleOverlay() {
    final subtitle = widget.controller.currentSubtitle.value;

    if (subtitle.isEmpty) return const SizedBox.shrink();

    return Positioned(
      bottom: _isInFullscreen ? 80 : 60,
      left: 20,
      right: 20,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
        decoration: BoxDecoration(
          color: Colors.black54,
          borderRadius: BorderRadius.circular(4),
        ),
        child: Text(
          subtitle,
          textAlign: TextAlign.center,
          style: const TextStyle(
            color: Colors.white,
            fontSize: 14,
            fontWeight: FontWeight.w400,
            shadows: [
              Shadow(
                offset: Offset(1, 1),
                blurRadius: 2,
                color: Colors.black,
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildPlayerContent() {
    return GestureDetector(
      onTap: !isSettingsVisible ? _handleTap : null,
      onDoubleTapDown: !isSettingsVisible
          ? (details) {
              final w = MediaQuery.of(context).size.width;
              final dx = details.localPosition.dx;
              final section = w / 3;

              if (dx > section * 2) {
                _seekBy(10000);
                _showSeekAnimation(isForward: true);
              } else if (dx < section) {
                _seekBy(-10000);
                _showSeekAnimation(isForward: false);
              }
            }
          : null,
      onVerticalDragStart:
          !isSettingsVisible ? _handleVerticalDragStart : null,
      onVerticalDragUpdate:
          !isSettingsVisible ? _handleVerticalDragUpdate : null,
      onVerticalDragEnd:
          !isSettingsVisible ? _handleVerticalDragEnd : null,
      onHorizontalDragStart: (_) {},
      onHorizontalDragUpdate: (_) {},
      onHorizontalDragEnd: (_) {},
      onLongPressStart: !isSettingsVisible
          ? (_) => widget.controller.setSpeed(2.0)
          : null,
      onLongPressEnd: !isSettingsVisible
          ? (_) => widget.controller.setSpeed(_selectedSpeed)
          : null,
      child: Container(
        color: Colors.black,
        child: Stack(
          fit: StackFit.expand,
          children: [
            Center(
              child: AspectRatio(
                aspectRatio: _isInFullscreen
                    ? widget.controller.aspectRatio.value
                    : widget.playerAspect,
                child: _buildVideoContent(),
              ),
            ),
            if (_showBuffering) _buildBufferingWidget(),
            _buildControlsOverlay(),
            _buildSubtitleOverlay(),
            _buildGestureIndicator(),
            if (isSettingsVisible) settings(),
          ],
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return Material(
      child: PopScope(
        canPop: !_isInFullscreen,
        onPopInvoked: (didPop) {
          if (!didPop && _isInFullscreen) {
            _exitFullscreen();
          }
        },
        child: _isInFullscreen
            ? const SizedBox.shrink()
            : _buildPlayerContent(),
      ),
    );
  }

  @override
  void dispose() {
    _hideTimer?.cancel();
    _bufferingTimer?.cancel();
    _fullscreenOverlay?.remove();
    _overlaySetState = null;

    _controlsAnimController.dispose();
    _seekAnimController.dispose();

    WidgetsBinding.instance.removeObserver(this);

    widget.controller.position.removeListener(_onControllerUpdate);
    widget.controller.duration.removeListener(_onControllerUpdate);
    widget.controller.isPlaying.removeListener(_onControllerUpdate);
    widget.controller.isBuffering.removeListener(_onBufferingUpdate);
    widget.controller.isEnded.removeListener(_onControllerUpdate);
    widget.controller.isMuted.removeListener(_onControllerUpdate);
    widget.controller.aspectRatio.removeListener(_onControllerUpdate);
    widget.controller.currentSubtitle.removeListener(_onControllerUpdate);
    widget.controller.audioTracks.removeListener(_onTracksUpdate);
    widget.controller.textTracks.removeListener(_onTracksUpdate);

    if (_isInFullscreen) {
      SystemChrome.setPreferredOrientations([
        DeviceOrientation.portraitUp,
      ]);
      SystemChrome.setEnabledSystemUIMode(SystemUiMode.edgeToEdge);
    }

    super.dispose();
  }
}