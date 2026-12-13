import 'dart:convert';

import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:shared_preferences_platform_interface/in_memory_shared_preferences_async.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_async_platform_interface.dart';

/// Fresh, empty preferences for [SharedPreferencesAsync].
void useEmptyPreferences() {
  SharedPreferencesAsyncPlatform.instance = InMemorySharedPreferencesAsync.empty();
}

/// A tracking endpoint that records each report and answers with [status].
final class FakeTrackServer {
  int status = 200;
  final List<Map<String, dynamic>> reports = [];
  final List<Map<String, String>> headers = [];

  late final http.Client client = MockClient((request) async {
    reports.add(jsonDecode(request.body) as Map<String, dynamic>);
    headers.add(request.headers);
    return http.Response('', status);
  });

  List<String> get sent => [for (final r in reports) '${r['status']}_${r['trackingId']}'];
}
