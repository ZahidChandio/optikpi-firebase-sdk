import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:optikpi_push/src/config.dart';
import 'package:optikpi_push/src/taps.dart';
import 'package:optikpi_push/src/tracker.dart';

import 'support/fakes.dart';

void main() {
  late FakeTrackServer server;
  const config = PushConfig(
    trackUrl: 'https://op.example/track',
    appLinks: {'deposit': '/wallet/deposit'},
    customActionRoutes: {'wallet': '/wallet'},
  );
  final buttons = jsonEncode([
    {
      'label': 'Deposit',
      'action': {'type': 'deeplink', 'value': 'app://deposit'},
    },
    {
      'label': 'Later',
      'action': {'type': 'dismiss'},
    },
  ]);

  /// The tap's target, once its reports are done.
  Future<String?> tap(Map<String, String> data, {int? button}) async {
    final result = handleTap(
      data: data,
      config: config,
      tracker: PushTracker(config: config, platform: 'android', client: server.client),
      buttonIndex: button,
    );
    await result.reports;
    return result.target;
  }

  setUp(() {
    useEmptyPreferences();
    server = FakeTrackServer();
  });

  test('a tap opens the tap target and counts as impression and click', () async {
    expect(await tap({'analyticsLabel': 't1', 'url': '/games'}), '/games');
    expect(server.sent, ['impression_t1', 'click_t1']);
  });

  test('a tap on the campaign link is not counted as a click again', () async {
    final target = await tap({'analyticsLabel': 't1', 'clickLink': 'https://r.example/x'});
    expect(target, 'https://r.example/x');
    expect(server.sent, ['impression_t1']);
  });

  test('a button opens its target and counts as a click', () async {
    expect(await tap({'analyticsLabel': 't1', 'buttons': buttons}, button: 0), '/wallet/deposit');
    expect(server.sent, ['impression_t1', 'click_t1']);
  });

  test('a dismiss button only closes', () async {
    expect(await tap({'analyticsLabel': 't1', 'buttons': buttons}, button: 1), isNull);
    expect(server.sent, ['impression_t1']);
  });

  test('an unknown button index opens nothing', () async {
    expect(await tap({'analyticsLabel': 't1', 'buttons': buttons}, button: 7), isNull);
    expect(server.sent, ['impression_t1']);
  });

  test('the target is known before any report is sent', () async {
    final result = handleTap(
      data: {'analyticsLabel': 't1', 'url': '/games'},
      config: config,
      tracker: PushTracker(config: config, platform: 'android', client: server.client),
    );
    expect(result.target, '/games');
    expect(server.sent, isEmpty);
    await result.reports;
    expect(server.sent, ['impression_t1', 'click_t1']);
  });

  test('buttonIndexOf', () {
    expect(buttonIndexOf('optikpi_button_2', 'optikpi_button_'), 2);
    expect(buttonIndexOf(null, 'optikpi_button_'), isNull);
    expect(buttonIndexOf('other_1', 'optikpi_button_'), isNull);
    expect(buttonIndexOf('optikpi_button_x', 'optikpi_button_'), isNull);
  });
}
