
import 'flow_player_platform_interface.dart';

class FlowPlayer {
  Future<String?> getPlatformVersion() {
    return FlowPlayerPlatform.instance.getPlatformVersion();
  }
}
