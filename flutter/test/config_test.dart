import 'package:flutter_test/flutter_test.dart';
import 'package:optikpi_push/src/config.dart';

void main() {
  test('round-trips through its stored form', () {
    const config = PushConfig(
      trackUrl: 'https://op.example/track',
      appLinks: {'deposit': '/wallet/deposit'},
      customActionRoutes: {'wallet': '/wallet'},
      trackingHeaders: {'x-env': 'stage'},
      androidIcon: '@drawable/ic_push',
    );
    final copy = PushConfig.fromJson(config.toJson());
    expect(copy.trackUrl, config.trackUrl);
    expect(copy.appLinks, config.appLinks);
    expect(copy.customActionRoutes, config.customActionRoutes);
    expect(copy.trackingHeaders, config.trackingHeaders);
    expect(copy.androidIcon, config.androidIcon);
  });

  test('a missing or unreadable stored config is the default', () {
    for (final json in [null, 'not json', '[]', '{"trackUrl": 5}']) {
      final config = PushConfig.fromJson(json);
      expect(config.trackUrl, isNull, reason: json);
      expect(config.androidIcon, PushConfig.defaultAndroidIcon, reason: json);
    }
  });
}
