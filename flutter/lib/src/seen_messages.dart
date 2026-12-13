import 'package:shared_preferences/shared_preferences.dart';

/// FCM can deliver one message twice (a retry after a lost acknowledgement). The SDK remembers
/// the ids of the messages it drew, so a second delivery isn't drawn as a second notification.
final class SeenMessages {
  SeenMessages({SharedPreferencesAsync? prefs, DateTime Function()? now})
    : _prefs = prefs ?? SharedPreferencesAsync(),
      _now = now ?? DateTime.now;

  /// Retries of one message come within hours.
  static const Duration keep = Duration(days: 3);
  static const int maxEntries = 200;
  static const String _prefix = 'optikpi_push.seen.';

  final SharedPreferencesAsync _prefs;
  final DateTime Function() _now;

  /// True the first time [messageId] is seen (or when there is none); records it.
  Future<bool> isFirstDelivery(String? messageId) async {
    if (messageId == null || messageId.isEmpty) return true;
    final now = _now().millisecondsSinceEpoch;
    final all = await _prefs.getAll();
    final seenAt = all['$_prefix$messageId'];
    if (seenAt is int && now - seenAt <= keep.inMilliseconds) return false;

    final kept = <MapEntry<String, int>>[];
    for (final MapEntry(:key, :value) in all.entries) {
      if (!key.startsWith(_prefix)) continue;
      if (value is int && now - value <= keep.inMilliseconds) {
        kept.add(MapEntry(key, value));
      } else {
        await _prefs.remove(key);
      }
    }
    kept.sort((a, b) => a.value.compareTo(b.value));
    for (var i = 0; i < kept.length - (maxEntries - 1); i++) {
      await _prefs.remove(kept[i].key);
    }
    await _prefs.setInt('$_prefix$messageId', now);
    return true;
  }
}
