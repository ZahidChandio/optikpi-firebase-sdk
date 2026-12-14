import 'dart:async';
import 'dart:convert';

import 'package:http/http.dart' as http;
import 'package:shared_preferences/shared_preferences.dart';

import 'config.dart';
import 'log.dart';
import 'payload.dart';
import 'version.dart';

/// Reports impression and click to the app's tracking URL, once per push and status
/// (remembered across restarts). A report that fails is kept and sent again after the next
/// report that gets through, or at the next `OptikpiPush.init`; OptiKPI counts each trackingId + status once, so a
/// resend is safe.
///
/// Each report is its own preference key, so the app and a background isolate never overwrite
/// each other's entries. [SharedPreferencesAsync] keeps no cache, so both see the same data.
final class PushTracker {
  PushTracker({
    required this.config,
    required this.platform,
    SharedPreferencesAsync? prefs,
    http.Client? client,
    DateTime Function()? now,
  }) : _prefs = prefs ?? SharedPreferencesAsync(),
       _client = client ?? http.Client(),
       _now = now ?? DateTime.now;

  static const String impression = 'impression';
  static const String click = 'click';

  /// A kept report is dropped after this many failed sends, or when this many are waiting.
  static const int maxAttempts = 10;
  static const int maxPending = 100;

  /// How long a sent report is remembered, so a re-delivered push isn't reported twice.
  static const Duration sentKeep = Duration(days: 30);
  static const Duration timeout = Duration(seconds: 10);

  static const String _sentPrefix = 'optikpi_push.sent.';
  static const String _pendingPrefix = 'optikpi_push.pending.';

  final PushConfig config;

  /// `android` or `ios`, as the contract names them.
  final String platform;
  final SharedPreferencesAsync _prefs;
  final http.Client _client;
  final DateTime Function() _now;

  /// Reports run one at a time, in order: an impression goes before the click of the same tap.
  Future<void> _queue = Future.value();

  /// Sends a report for [data]; the future completes once it's sent or kept for later.
  Future<void> track(Map<String, String> data, String status) {
    final trackingId = PushPayload.trackingId(data);
    if (trackingId == null || config.trackUrl == null) return Future.value();
    final key = '${status}_$trackingId';
    // The new report first (the OS may end a background isolate soon). When it gets through,
    // the kept ones follow; while the endpoint is down they wait, rather than each new report
    // retrying all of them.
    return _enqueue(() async {
      final fields = reportedFields(data, config.reportFields);
      if (await _deliver(trackingId, status, 1, fields)) await _sendPending(skipKey: key);
    });
  }

  /// Sends the reports kept after a failure, and forgets sent reports older than [sentKeep].
  Future<void> flush() {
    final forget = _enqueue(_forgetOldSent);
    if (config.trackUrl == null) return forget;
    return _enqueue(() => _sendPending());
  }

  Future<void> _enqueue(Future<void> Function() work) {
    final next = _queue.then((_) => work()).catchError((Object error) {
      pushWarn('Tracking error: $error');
    });
    _queue = next;
    return next;
  }

  Future<void> _forgetOldSent() async {
    final now = _now().millisecondsSinceEpoch;
    final all = await _prefs.getAll();
    for (final MapEntry(:key, :value) in all.entries) {
      if (key.startsWith(_sentPrefix) && isExpired(value, now)) await _prefs.remove(key);
    }
  }

  /// A sent report's entry holds its send time; anything else isn't one of ours.
  static bool isExpired(Object? sentAt, int now) =>
      sentAt is! int || now - sentAt > sentKeep.inMilliseconds;

  /// True when the report is sent (now or earlier). It's kept before the send and removed once
  /// sent, so the OS ending the isolate mid-send doesn't lose it. A kept report holds only the
  /// tracking id, status, attempts and the push's [PushConfig.reportFields], never its text or links.
  Future<bool> _deliver(
    String trackingId,
    String status,
    int attempt, [
    Map<String, String> fields = const {},
  ]) async {
    final key = '${status}_$trackingId';
    final pendingKey = '$_pendingPrefix$key';
    if (await _prefs.containsKey('$_sentPrefix$key')) {
      await _prefs.remove(pendingKey);
      return true;
    }
    final isKept =
        await _prefs.containsKey(pendingKey) || (await _pendingKeys()).length < maxPending;
    if (isKept) {
      await _prefs.setString(pendingKey, pendingEntry(trackingId, status, attempt, fields));
    }
    if (await _send(trackingId, status, fields)) {
      await _prefs.setInt('$_sentPrefix$key', _now().millisecondsSinceEpoch);
      await _prefs.remove(pendingKey);
      pushLog('$status sent for $trackingId');
      return true;
    }
    if (!isKept || attempt >= maxAttempts) {
      await _prefs.remove(pendingKey);
      pushWarn('$status for $trackingId dropped after $attempt tries');
    }
    return false;
  }

  /// What's kept of a report: `{"trackingId", "status", "attempts"}`, plus `fields` when any.
  static String pendingEntry(
    String trackingId,
    String status,
    int attempts, [
    Map<String, String> fields = const {},
  ]) => jsonEncode({
    'trackingId': trackingId,
    'status': status,
    'attempts': attempts,
    if (fields.isNotEmpty) 'fields': fields,
  });

  /// The push's [keys] that hold text, sent in the report as they were in the push.
  static Map<String, String> reportedFields(Map<String, String> data, List<String> keys) => {
    for (final key in keys)
      if (data[key]?.isNotEmpty ?? false) key: data[key]!,
  };

  Future<Set<String>> _pendingKeys() async =>
      (await _prefs.getKeys()).where((key) => key.startsWith(_pendingPrefix)).toSet();

  Future<void> _sendPending({String? skipKey}) async {
    for (final prefKey in await _pendingKeys()) {
      final key = prefKey.substring(_pendingPrefix.length);
      if (key == skipKey) continue;
      try {
        final entry = jsonDecode((await _prefs.getString(prefKey))!) as Map<String, dynamic>;
        // An older build kept the whole push: only its tracking id is used.
        final oldData = entry['data'];
        final trackingId = oldData is Map
            ? PushPayload.trackingId(oldData.map((key, value) => MapEntry('$key', '$value')))
            : entry['trackingId'];
        final status = entry['status'];
        if (trackingId is! String || trackingId.isEmpty || status is! String) {
          await _prefs.remove(prefKey);
          continue;
        }
        final attempts = entry['attempts'] ?? entry['attempt'];
        final kept = entry['fields'];
        final fields = kept is Map
            ? {
                for (final MapEntry(:key, :value) in kept.entries)
                  if (value is String) '$key': value,
              }
            : const <String, String>{};
        // The endpoint is down again: the rest wait for the next report or init.
        final attempt = (attempts is int ? attempts : 1) + 1;
        if (!await _deliver(trackingId, status, attempt, fields)) return;
      } on Object {
        await _prefs.remove(prefKey);
      }
    }
  }

  /// True on a 2xx answer.
  Future<bool> _send(String trackingId, String status, Map<String, String> fields) async {
    try {
      final response = await _client
          .post(
            Uri.parse(config.trackUrl!),
            headers: {
              'Content-Type': 'application/json',
              'x-sdk-version': 'optikpi_push-flutter/$optikpiPushVersion',
              ...config.trackingHeaders,
            },
            body: jsonEncode({
              ...fields,
              'trackingId': trackingId,
              'status': status,
              'platform': platform,
            }),
          )
          .timeout(timeout);
      if (response.statusCode >= 200 && response.statusCode < 300) return true;
      pushWarn('$status tracking failed: HTTP ${response.statusCode}');
    } on Object catch (error) {
      pushWarn('$status tracking error: $error');
    }
    return false;
  }
}
