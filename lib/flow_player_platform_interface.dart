import 'package:plugin_platform_interface/plugin_platform_interface.dart';

import 'flow_player_pigeon.dart';

abstract class FlowPlayerPlatform extends PlatformInterface {
  /// Constructs a FlowPlayerPlatform.
  FlowPlayerPlatform() : super(token: _token);

  static final Object _token = Object();

  static FlowPlayerPlatform _instance = PigeonFlowPlayer();

  /// The instance of [FlowPlayerPlatform] to use.
  ///
  /// Defaults to [PigeonFlowPlayer].
  static FlowPlayerPlatform get instance => _instance;

  /// Platform-specific implementations should set this with their own
  /// platform-specific class that extends [FlowPlayerPlatform] when
  /// they register themselves.
  static set instance(FlowPlayerPlatform instance) {
    PlatformInterface.verifyToken(instance, _token);
    _instance = instance;
  }

  Future<String?> getPlatformVersion() {
    throw UnimplementedError('platformVersion() has not been implemented.');
  }
}
