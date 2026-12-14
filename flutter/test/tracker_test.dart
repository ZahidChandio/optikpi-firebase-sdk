import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/testing.dart';
import 'package:optikpi_push/src/config.dart';
import 'package:optikpi_push/src/tracker.dart';
import 'package:optikpi_push/src/version.dart';

import 'support/fakes.dart';

void main() {
  late FakeTrackServer server;
  var now = DateTime(2026, 12, 1);

  PushTracker tracker({String? trackUrl = 'https://op.example/track'}) => PushTracker(
    config: PushConfig(trackUrl: trackUrl, trackingHeaders: const {'x-env': 'stage'}),
    platform: 'android',
    client: server.client,
    now: () => now,
  );

  setUp(() {
    useEmptyPreferences();
    server = FakeTrackServer();
    now = DateTime(2026, 12, 1);
  });

  test('sends the report with the SDK version and the app headers', () async {
    await tracker().track({'analyticsLabel': 't1'}, PushTracker.impression);
    expect(server.reports.single, {
      'trackingId': 't1',
      'status': 'impression',
      'platform': 'android',
    });
    expect(server.headers.single['x-sdk-version'], 'optikpi_push-flutter/$optikpiPushVersion');
    expect(server.headers.single['x-env'], 'stage');
  });

  test('sends nothing without a tracking id or a trackUrl', () async {
    await tracker().track({'title': 'Hi'}, PushTracker.click);
    await tracker(trackUrl: null).track({'analyticsLabel': 't1'}, PushTracker.click);
    expect(server.reports, isEmpty);
  });

  test('reports each push and status once, also across instances', () async {
    await tracker().track({'analyticsLabel': 't1'}, PushTracker.impression);
    await tracker().track({'analyticsLabel': 't1'}, PushTracker.impression);
    await tracker().track({'analyticsLabel': 't1'}, PushTracker.click);
    expect(server.sent, ['impression_t1', 'click_t1']);
  });

  test('keeps a failed report and sends it after the next one that gets through', () async {
    server.status = 503;
    final first = tracker();
    await first.track({'analyticsLabel': 't1'}, PushTracker.impression);
    // While the endpoint is down, a new report doesn't retry the kept ones.
    await first.track({'analyticsLabel': 't2'}, PushTracker.impression);
    expect(server.sent, ['impression_t1', 'impression_t2']);
    server.status = 200;
    final second = tracker();
    await second.track({'analyticsLabel': 't3'}, PushTracker.impression);
    expect(server.sent.skip(2), ['impression_t3', 'impression_t1', 'impression_t2']);
    // All are now sent: a flush sends nothing.
    await second.flush();
    expect(server.sent, hasLength(5));
  });

  test('drops a report after its last attempt', () async {
    server.status = 500;
    final t = tracker();
    await t.track({'analyticsLabel': 't1'}, PushTracker.impression);
    for (var i = 1; i < PushTracker.maxAttempts; i++) {
      await t.flush();
    }
    expect(server.reports, hasLength(PushTracker.maxAttempts));
    await t.flush();
    expect(server.reports, hasLength(PushTracker.maxAttempts));
  });

  test('keeps at most maxPending failed reports', () async {
    server.status = 500;
    final t = tracker();
    for (var i = 0; i <= PushTracker.maxPending; i++) {
      await t.track({'analyticsLabel': 'p$i'}, PushTracker.impression);
    }
    expect(server.reports, hasLength(PushTracker.maxPending + 1));
    server.status = 200;
    server.reports.clear();
    await t.flush();
    expect(server.reports, hasLength(PushTracker.maxPending));
    expect(server.sent, isNot(contains('impression_p${PushTracker.maxPending}')));
  });

  test('forgets a sent report after 30 days, so it can be sent again', () async {
    await tracker().track({'analyticsLabel': 't1'}, PushTracker.impression);
    now = now.add(PushTracker.sentKeep + const Duration(minutes: 1));
    final later = tracker();
    await later.flush();
    await later.track({'analyticsLabel': 't1'}, PushTracker.impression);
    expect(server.sent, ['impression_t1', 'impression_t1']);
  });

  test('isExpired', () {
    const day = 24 * 60 * 60 * 1000;
    expect(PushTracker.isExpired(0, 30 * day), isFalse);
    expect(PushTracker.isExpired(0, 30 * day + 1), isTrue);
    expect(PushTracker.isExpired(true, 0), isTrue);
    expect(PushTracker.isExpired(null, 0), isTrue);
  });

  test('a network error keeps the report', () async {
    var calls = 0;
    final failing = MockClient((_) async {
      calls++;
      throw const SocketException('offline');
    });
    const config = PushConfig(trackUrl: 'https://op.example/track');
    await PushTracker(
      config: config,
      platform: 'ios',
      client: failing,
    ).track({'analyticsLabel': 't1'}, PushTracker.impression);
    expect(calls, 1);
    await PushTracker(config: config, platform: 'ios', client: server.client).flush();
    expect(server.reports.single['platform'], 'ios');
  });

  test("sends the push's reportFields with the report, also when resent", () async {
    PushTracker reporting() => PushTracker(
      config: const PushConfig(
        trackUrl: 'https://op.example/track',
        reportFields: ['environment', 'missing'],
      ),
      platform: 'android',
      client: server.client,
      now: () => now,
    );
    server.status = 503;
    await reporting().track({
      'analyticsLabel': 't1',
      'environment': 'PROD',
      'title': 'Hi',
    }, PushTracker.impression);
    server.status = 200;
    await reporting().flush();
    expect(server.reports.last, {
      'environment': 'PROD',
      'trackingId': 't1',
      'status': 'impression',
      'platform': 'android',
    });
  });

  test('PushConfig keeps reportFields through its stored copy', () {
    const config = PushConfig(reportFields: ['environment']);
    expect(PushConfig.fromJson(config.toJson()).reportFields, ['environment']);
  });
}
