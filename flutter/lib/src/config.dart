import 'dart:convert';

/// What `OptikpiPush.init` was given that a push handled in the background also needs. Stored,
/// because a background message runs in its own isolate, which never sees `init`.
final class PushConfig {
  const PushConfig({
    this.trackUrl,
    this.appLinks = const {},
    this.customActionRoutes = const {},
    this.trackingHeaders = const {},
    this.androidIcon = defaultAndroidIcon,
  });

  /// The app's launcher icon. A monochrome drawable looks better in the status bar.
  static const String defaultAndroidIcon = '@mipmap/ic_launcher';

  /// Your server's tracking endpoint; it forwards to OptiKPI with your ingest token.
  final String? trackUrl;

  /// `app://<name>` button links → paths, e.g. `deposit` → `/wallet/deposit`.
  final Map<String, String> appLinks;

  /// Custom button action types → paths, e.g. `wallet` → `/wallet`.
  final Map<String, String> customActionRoutes;

  /// Extra headers on each tracking report, e.g. your environment header.
  final Map<String, String> trackingHeaders;

  /// The status-bar icon on Android, as a resource name (`@mipmap/…` or `@drawable/…`).
  final String androidIcon;

  String toJson() => jsonEncode({
    'trackUrl': trackUrl,
    'appLinks': appLinks,
    'customActionRoutes': customActionRoutes,
    'trackingHeaders': trackingHeaders,
    'androidIcon': androidIcon,
  });

  /// The stored config; an unreadable one is the default (no tracking).
  static PushConfig fromJson(String? json) {
    if (json == null) return const PushConfig();
    try {
      final map = jsonDecode(json) as Map<String, dynamic>;
      Map<String, String> strings(Object? value) =>
          value is Map ? value.map((key, value) => MapEntry('$key', '$value')) : const {};
      final trackUrl = map['trackUrl'];
      final icon = map['androidIcon'];
      return PushConfig(
        trackUrl: trackUrl is String && trackUrl.isNotEmpty ? trackUrl : null,
        appLinks: strings(map['appLinks']),
        customActionRoutes: strings(map['customActionRoutes']),
        trackingHeaders: strings(map['trackingHeaders']),
        androidIcon: icon is String && icon.isNotEmpty ? icon : defaultAndroidIcon,
      );
    } on Object {
      return const PushConfig();
    }
  }
}
