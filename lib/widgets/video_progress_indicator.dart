// ignore_for_file: deprecated_member_use

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

class VideoProgressIndicator extends StatefulWidget {
  final ValueListenable<int> position;
  final ValueListenable<int> duration;
  final ValueListenable<int> buffered;
  final ValueChanged<int> onSeek;
  final Color progressColor;
  final Color backgroundColor;
  final Color bufferedColor;
  final Color thumbColor;
  final double barHeight;
  final double thumbRadius;
  final double touchHeight;
  final bool enabled;

  const VideoProgressIndicator({
    super.key,
    required this.position,
    required this.duration,
    required this.buffered,
    required this.onSeek,
    this.progressColor = Colors.red,
    this.backgroundColor = Colors.white24,
    this.bufferedColor = Colors.white54,
    this.thumbColor = Colors.white,
    this.barHeight = 3,
    this.thumbRadius = 6,
    this.touchHeight = 30,
    this.enabled = true,
  });

  @override
  State<VideoProgressIndicator> createState() => _VideoProgressIndicatorState();
}

class _VideoProgressIndicatorState extends State<VideoProgressIndicator> {
  double? _dragPosition;

  int get _duration => widget.duration.value;

  int get _currentPosition {
    if (_dragPosition != null) return _dragPosition!.round();
    return widget.position.value;
  }

  int _getPosition(double dx, double width) {
    if (_duration <= 0 || width <= 0) return 0;
    final percentage = (dx / width).clamp(0.0, 1.0);
    return (percentage * _duration).round().clamp(0, _duration);
  }

  void _handleTap(TapUpDetails details, double width) {
    if (!widget.enabled || _duration <= 0) return;
    final position = _getPosition(details.localPosition.dx, width);
    setState(() => _dragPosition = position.toDouble());
    widget.onSeek(position);
  }

  void _handleDragStart(DragStartDetails details, double width) {
    if (!widget.enabled || _duration <= 0) return;
    final position = _getPosition(details.localPosition.dx, width);
    setState(() => _dragPosition = position.toDouble());
    widget.onSeek(position);
  }

  void _handleDragUpdate(DragUpdateDetails details, double width) {
    if (!widget.enabled || _duration <= 0) return;
    final position = _getPosition(details.localPosition.dx, width);
    setState(() => _dragPosition = position.toDouble());
    widget.onSeek(position);
  }

  void _handleDragEnd(DragEndDetails details) {
    setState(() => _dragPosition = null);
  }

  @override
  Widget build(BuildContext context) {
    return AnimatedBuilder(
      animation: Listenable.merge([
        widget.position,
        widget.duration,
        widget.buffered,
      ]),
      builder: (context, child) {
        return LayoutBuilder(
          builder: (context, constraints) {
            final width = constraints.maxWidth;
            final duration = _duration;
            final position = _currentPosition.clamp(0, duration > 0 ? duration : 0);
            final buffered = widget.buffered.value.clamp(0, duration > 0 ? duration : 0);

            return GestureDetector(
              behavior: HitTestBehavior.translucent,
              onTapUp: widget.enabled
                  ? (details) => _handleTap(details, width)
                  : null,
              onHorizontalDragStart: widget.enabled
                  ? (details) => _handleDragStart(details, width)
                  : null,
              onHorizontalDragUpdate: widget.enabled
                  ? (details) => _handleDragUpdate(details, width)
                  : null,
              onHorizontalDragEnd: widget.enabled ? _handleDragEnd : null,
              child: SizedBox(
                height: widget.touchHeight,
                width: double.infinity,
                child: CustomPaint(
                  painter: _ProgressPainter(
                    progress: duration > 0 ? position / duration : 0,
                    buffered: duration > 0 ? buffered / duration : 0,
                    progressColor: widget.progressColor,
                    backgroundColor: widget.backgroundColor,
                    bufferedColor: widget.bufferedColor,
                    thumbColor: widget.thumbColor,
                    barHeight: widget.barHeight,
                    thumbRadius: widget.thumbRadius,
                    isDragging: _dragPosition != null,
                  ),
                ),
              ),
            );
          },
        );
      },
    );
  }
}

class _ProgressPainter extends CustomPainter {
  final double progress;
  final double buffered;
  final Color progressColor;
  final Color backgroundColor;
  final Color bufferedColor;
  final Color thumbColor;
  final double barHeight;
  final double thumbRadius;
  final bool isDragging;

  _ProgressPainter({
    required this.progress,
    required this.buffered,
    required this.progressColor,
    required this.backgroundColor,
    required this.bufferedColor,
    required this.thumbColor,
    required this.barHeight,
    required this.thumbRadius,
    required this.isDragging,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final centerY = size.height / 2;
    final width = size.width;
    final progressWidth = width * progress.clamp(0.0, 1.0);
    final bufferedWidth = width * buffered.clamp(0.0, 1.0);

    final backgroundPaint = Paint()
      ..color = backgroundColor
      ..strokeWidth = barHeight
      ..strokeCap = StrokeCap.round;

    final bufferedPaint = Paint()
      ..color = bufferedColor
      ..strokeWidth = barHeight
      ..strokeCap = StrokeCap.round;

    final progressPaint = Paint()
      ..color = progressColor
      ..strokeWidth = barHeight
      ..strokeCap = StrokeCap.round;

    canvas.drawLine(
      Offset(0, centerY),
      Offset(width, centerY),
      backgroundPaint,
    );

    if (bufferedWidth > 0) {
      canvas.drawLine(
        Offset(0, centerY),
        Offset(bufferedWidth, centerY),
        bufferedPaint,
      );
    }

    if (progressWidth > 0) {
      canvas.drawLine(
        Offset(0, centerY),
        Offset(progressWidth, centerY),
        progressPaint,
      );
    }

    if (progressWidth > 0 || progress >= 0) {
      canvas.drawCircle(
        Offset(progressWidth, centerY),
        isDragging ? thumbRadius + 2 : thumbRadius,
        Paint()..color = thumbColor,
      );
    }
  }

  @override
  bool shouldRepaint(covariant _ProgressPainter oldDelegate) {
    return progress != oldDelegate.progress ||
        buffered != oldDelegate.buffered ||
        isDragging != oldDelegate.isDragging ||
        progressColor != oldDelegate.progressColor ||
        backgroundColor != oldDelegate.backgroundColor ||
        bufferedColor != oldDelegate.bufferedColor ||
        thumbColor != oldDelegate.thumbColor;
  }
}