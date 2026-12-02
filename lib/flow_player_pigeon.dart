import 'package:flutter/foundation.dart';

import 'flow_player_platform_interface.dart';
import 'src/messages.g.dart';

/// An implementation of [FlowPlayerPlatform] that uses Pigeon, for
/// non-web platforms.
class PigeonFlowPlayer extends FlowPlayerPlatform {
  /// Creates a new plugin implementation instance.
  PigeonFlowPlayer({@visibleForTesting FlowPlayerPluginApi? api})
    : _hostApi = api ?? FlowPlayerPluginApi();

  final FlowPlayerPluginApi _hostApi;

  @override
  Future<String?> getPlatformVersion() async {
    return _hostApi.getPlatformVersion();
  }
}
