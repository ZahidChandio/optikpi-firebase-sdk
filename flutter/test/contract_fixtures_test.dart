import 'package:flutter_test/flutter_test.dart';
import 'package:optikpi_push/optikpi_push.dart';

import 'support/contract_fixtures.dart';

/// Runs the payload cases every push SDK shares: contract/fixtures/payload-cases.json.
void main() {
  final cases = readPayloadCases();
  List<Map<String, dynamic>> section(String name) => (cases[name] as List).cast();

  test('buttons', () {
    for (final c in section('buttons')) {
      final buttons = PushPayload.buttons(stringMap(c['data']));
      final got = [
        for (final b in buttons)
          {'label': b.label, 'type': b.type, 'value': b.value, 'customData': b.customData},
      ];
      expect(got, c['expected'], reason: c['name'] as String);
    }
  });

  test('button targets', () {
    final targets = cases['buttonTargets'] as Map<String, dynamic>;
    final appLinks = stringMap(targets['appLinks']);
    final routes = stringMap(targets['customActionRoutes']);
    for (final c in (targets['cases'] as List).cast<Map<String, dynamic>>()) {
      final data = {'buttons': jsonEncodeButtons(c['action'])};
      final button = PushPayload.buttons(data).single;
      expect(
        PushPayload.buttonTarget(button, appLinks: appLinks, customActionRoutes: routes),
        c['expected'],
        reason: '${c['action']}',
      );
    }
  });

  test('tap target', () {
    for (final c in section('tapTarget')) {
      expect(PushPayload.tapTarget(stringMap(c['data'])), c['expected'], reason: '${c['data']}');
    }
  });

  test('whether a tap counts as a click', () {
    for (final c in section('trackTapClick')) {
      expect(
        PushPayload.shouldTrackTapClick(stringMap(c['data'])),
        c['expected'],
        reason: c['name'] as String,
      );
    }
  });

  test('tracking id', () {
    for (final c in section('trackingId')) {
      expect(PushPayload.trackingId(stringMap(c['data'])), c['expected'], reason: '${c['data']}');
    }
  });

  test('carousel image', () {
    for (final c in section('carouselImage')) {
      expect(
        PushPayload.firstCarouselImage(stringMap(c['data'])),
        c['expected'],
        reason: '${c['data']}',
      );
    }
  });

  test('OptiKPI push or not', () {
    for (final c in section('isOptikpiPush')) {
      expect(
        PushPayload.isOptikpiPush(stringMap(c['data'])),
        c['expected'],
        reason: '${c['data']}',
      );
    }
  });

  test('push style', () {
    for (final c in section('pushStyle')) {
      final style = PushPayload.style(stringMap(c['data']));
      final got = {
        'type': style.name,
        'endsAt': style.endsAt,
        'dismissOnExpire': style.dismissOnExpire,
        'progressValue': style.progressValue,
        'progressMax': style.progressMax,
        'progressDirection': style.progressDirection,
        'images': style.images,
        'autoRotate': style.autoRotate,
        'textPosition': style.textPosition,
      };
      expect(got, c['expected'], reason: c['name'] as String);
    }
  });

  test('progress text', () {
    for (final c in section('progressText')) {
      expect(
        PushPayload.progressText((c['value'] as num).toDouble(), (c['max'] as num).toDouble()),
        c['expected'],
        reason: '${c['value']} of ${c['max']}',
      );
    }
  });
}
