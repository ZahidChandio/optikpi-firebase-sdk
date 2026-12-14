import 'dart:convert';
import 'dart:typed_data';
import 'dart:ui' as ui;

import 'package:flutter_local_notifications/flutter_local_notifications.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:optikpi_push/src/config.dart';
import 'package:optikpi_push/src/notifier.dart';
import 'package:optikpi_push/src/payload.dart';

void main() {
  final now = DateTime.fromMillisecondsSinceEpoch(1767225000000);
  const config = PushConfig(androidIcon: '@drawable/ic_push');

  AndroidNotificationDetails android(Map<String, String> data, {Uint8List? banner}) =>
      PushNotifier.details(
        PushContent(
          id: 1,
          data: data,
          title: 'Hi',
          body: 'Body',
          style: PushPayload.style(data),
          banner: banner,
        ),
        config,
        now: now,
      ).android!;

  test('a plain push: channel, icon, text style, no progress or timer', () {
    final details = android({});
    expect(details.channelId, PushNotifier.channelId);
    expect(details.icon, '@drawable/ic_push');
    expect(details.tag, PushNotifier.tag);
    expect(details.styleInformation, isA<BigTextStyleInformation>());
    expect(details.showProgress, isFalse);
    expect(details.usesChronometer, isFalse);
    expect(details.timeoutAfter, isNull);
    expect(details.actions, isEmpty);
  });

  test('a timer push counts down and is removed at its end', () {
    final details = android({'notification_type': 'timer', 'timer_end_at': '1767225600000'});
    expect(details.when, 1767225600000);
    expect(details.usesChronometer, isTrue);
    expect(details.chronometerCountDown, isTrue);
    expect(details.timeoutAfter, 600000);
  });

  test("OptiKPI's timer fields; dismiss_on_expire false keeps the push after its end", () {
    final details = android({
      'notification_type': 'timer',
      'timer_end_at': '2026-01-01T00:00:00Z',
      'dismiss_on_expire': 'false',
    });
    expect(details.when, 1767225600000);
    expect(details.chronometerCountDown, isTrue);
    expect(details.timeoutAfter, isNull);
  });

  test('ids are random, so two pushes handled at once never share one', () {
    final ids = {for (var i = 0; i < 50; i++) PushNotifier.nextId()};
    expect(ids.length, greaterThan(45));
    expect(ids.every((id) => id > 0), isTrue);
  });

  test("the payload marks the SDK's own notifications", () {
    final data = {'trackingId': 't1', 'url': '/home'};
    expect(PushNotifier.decodePayload(PushNotifier.encodePayload(data)), data);
    expect(PushNotifier.decodePayload(jsonEncode(data)), isNull);
    expect(PushNotifier.decodePayload('app route'), isNull);
    expect(PushNotifier.decodePayload(null), isNull);
  });

  test('an image download stops as soon as it passes the limit', () async {
    var chunksRead = 0;
    Stream<List<int>> chunks(int count) async* {
      for (var i = 0; i < count; i++) {
        chunksRead++;
        yield List.filled(10, i);
      }
    }

    expect(await PushNotifier.readCapped(chunks(100), 25), isNull);
    expect(chunksRead, 3);
    expect((await PushNotifier.readCapped(chunks(2), 25))!.length, 20);
  });

  test('a progress push shows a bar', () {
    final details = android({
      'notification_type': 'progress_bar',
      'progress_current': '3',
      'progress_max': '4',
    });
    expect(details.showProgress, isTrue);
    expect(details.indeterminate, isFalse);
    expect(details.maxProgress, PushNotifier.progressScale);
    expect(details.progress, 750);
  });

  test('an indeterminate progress push shows a moving bar', () {
    final details = android({
      'notification_type': 'progress_bar',
      'progress_direction': 'indeterminate',
    });
    expect(details.showProgress, isTrue);
    expect(details.indeterminate, isTrue);
  });

  test('buttons: a dismiss button stays in the background', () {
    final details = android({
      'buttons': jsonEncode([
        {
          'label': 'Deposit',
          'action': {'type': 'deeplink', 'value': '/d'},
        },
        {
          'label': 'Later',
          'action': {'type': 'dismiss'},
        },
      ]),
    });
    final actions = details.actions!;
    expect([for (final a in actions) a.id], ['optikpi_button_0', 'optikpi_button_1']);
    expect([for (final a in actions) a.title], ['Deposit', 'Later']);
    expect([for (final a in actions) a.showsUserInterface], [true, false]);
  });

  test('a banner is drawn as the big picture', () {
    final details = android({}, banner: Uint8List.fromList([1, 2, 3]));
    expect(details.styleInformation, isA<BigPictureStyleInformation>());
  });

  test('iOS: the banner file is the attachment', () {
    final details = PushNotifier.details(
      const PushContent(id: 1, data: {}, body: 'Body', bannerFile: '/tmp/b.png'),
      config,
      now: now,
    ).iOS!;
    expect(details.attachments!.single.filePath, '/tmp/b.png');
  });

  test('styledBody adds the style text for platforms without the style', () {
    final progress = {'notification_type': 'progress_bar', 'progress_current': '60'};
    expect(PushPayload.styledBody('Body', PushPayload.style(progress)), 'Body\n▰▰▰▰▰▰▱▱▱▱ 60%');
    final spinner = {'notification_type': 'progress_bar', 'progress_direction': 'indeterminate'};
    expect(PushPayload.styledBody('Body', PushPayload.style(spinner)), 'Body');
    final timer = {'notification_type': 'timer', 'timer_end_at': '1767225600000'};
    expect(
      PushPayload.styledBody(null, PushPayload.style(timer)),
      matches(RegExp(r'^⏱ \d\d:\d\d$')),
    );
  });

  test('fitImage scales the longer side down and keeps small images', () async {
    final png = await _png(400, 200);
    final scaled = await PushNotifier.fitImage(png, 100);
    final small = await PushNotifier.fitImage(png, 1000);
    expect(await _size(scaled!), (100, 50));
    expect(await _size(small!), (400, 200));
  });
}

Future<Uint8List> _png(int width, int height) async {
  final recorder = ui.PictureRecorder();
  ui.Canvas(recorder).drawRect(
    ui.Rect.fromLTWH(0, 0, width.toDouble(), height.toDouble()),
    ui.Paint()..color = const ui.Color(0xFF3366FF),
  );
  final image = await recorder.endRecording().toImage(width, height);
  final bytes = await image.toByteData(format: ui.ImageByteFormat.png);
  return bytes!.buffer.asUint8List();
}

Future<(int, int)> _size(Uint8List png) async {
  final codec = await ui.instantiateImageCodec(png);
  final frame = await codec.getNextFrame();
  return (frame.image.width, frame.image.height);
}
