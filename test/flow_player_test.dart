import 'package:flutter_test/flutter_test.dart';
import 'package:flow_player/flow_player.dart';
import 'package:flow_player/flow_player_pigeon.dart';
import 'package:flow_player/flow_player_platform_interface.dart';
import 'package:plugin_platform_interface/plugin_platform_interface.dart';

class MockFlowPlayerPlatform
    with MockPlatformInterfaceMixin
    implements FlowPlayerPlatform {
  @override
  Future<String?> getPlatformVersion() => Future.value('42');
}

void main() {
  final initialPlatform = FlowPlayerPlatform.instance;

  test('PigeonFlowPlayer is the default instance', () {
    expect(initialPlatform, isInstanceOf<PigeonFlowPlayer>());
  });

  test('getPlatformVersion', () async {
    FlowPlayer flowPlayerPlugin = FlowPlayer();
    MockFlowPlayerPlatform fakePlatform = MockFlowPlayerPlatform();
    FlowPlayerPlatform.instance = fakePlatform;

    expect(await flowPlayerPlugin.getPlatformVersion(), '42');
  });
}
