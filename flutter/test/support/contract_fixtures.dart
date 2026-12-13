import 'dart:convert';
import 'dart:io';

/// The fixtures every SDK in the repo shares, at `contract/fixtures` next to `flutter/`.
/// `flutter test` runs from the package directory.
final Directory contractFixtures = Directory('../contract/fixtures');

Map<String, dynamic> readPayloadCases() =>
    jsonDecode(File('${contractFixtures.path}/payload-cases.json').readAsStringSync())
        as Map<String, dynamic>;

Map<String, String> stringMap(Object? json) => {
  for (final MapEntry(:key, :value) in (json as Map<String, dynamic>).entries) key: value as String,
};

/// One button with [action], as the JSON string FCM carries.
String jsonEncodeButtons(Object? action) => jsonEncode([
  {'label': 'b', 'action': action},
]);
