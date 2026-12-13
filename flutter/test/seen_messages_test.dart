import 'package:flutter_test/flutter_test.dart';
import 'package:optikpi_push/src/seen_messages.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'support/fakes.dart';

void main() {
  var now = DateTime(2026, 12, 1);
  SeenMessages seen() => SeenMessages(now: () => now);

  setUp(() {
    useEmptyPreferences();
    now = DateTime(2026, 12, 1);
  });

  test('a message is drawn once, also across instances', () async {
    expect(await seen().isFirstDelivery('m1'), isTrue);
    expect(await seen().isFirstDelivery('m1'), isFalse);
    expect(await seen().isFirstDelivery('m2'), isTrue);
  });

  test('a message without an id is always drawn', () async {
    expect(await seen().isFirstDelivery(null), isTrue);
    expect(await seen().isFirstDelivery(''), isTrue);
    expect(await seen().isFirstDelivery(null), isTrue);
  });

  test('an id is forgotten after the keep time', () async {
    await seen().isFirstDelivery('m1');
    now = now.add(SeenMessages.keep + const Duration(minutes: 1));
    expect(await seen().isFirstDelivery('m1'), isTrue);
  });

  test('keeps at most maxEntries ids, dropping the oldest', () async {
    for (var i = 0; i < SeenMessages.maxEntries + 5; i++) {
      now = now.add(const Duration(seconds: 1));
      await seen().isFirstDelivery('m$i');
    }
    final keys = (await SharedPreferencesAsync().getKeys()).where((k) => k.contains('.seen.'));
    expect(keys, hasLength(SeenMessages.maxEntries));
    expect(await seen().isFirstDelivery('m${SeenMessages.maxEntries + 4}'), isFalse);
    expect(await seen().isFirstDelivery('m0'), isTrue);
  });
}
