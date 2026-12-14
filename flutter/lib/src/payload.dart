import 'dart:convert';

/// Reads an OptiKPI push's FCM data, as `contract/push-payload.md` describes. Pure: no plugin
/// calls, so the shared contract fixtures run against it.
abstract final class PushPayload {
  /// Android shows at most 3 notification actions.
  static const int maxButtons = 3;

  /// At most this many carousel images are used.
  static const int maxCarouselImages = 5;

  static const Set<String> _progressDirections = {
    'increment',
    'decrement',
    'static',
    'indeterminate',
  };
  static const Set<String> _bannerTextPositions = {'top', 'center', 'bottom'};
  static const Set<String> _buttonTypes = {'deeplink', 'url', 'dismiss', 'custom'};
  static final RegExp _number = RegExp(r'^-?\d+(\.\d+)?$');
  static final RegExp _digits = RegExp(r'^\d+$');

  /// FCM data values are strings; anything else is turned into one.
  static Map<String, String> fromMessageData(Map<String, dynamic>? data) => {
    for (final MapEntry(:key, :value) in (data ?? const <String, dynamic>{}).entries)
      if (value != null) key: value is String ? value : jsonEncode(value),
  };

  /// The trimmed value of [key], or null when it's missing or blank.
  static String? read(Map<String, String>? data, String key) {
    final value = data?[key]?.trim();
    return value == null || value.isEmpty ? null : value;
  }

  /// The id sent with impression and click: the analytics label, else `notification_id`.
  static String? trackingId(Map<String, String>? data) => _first([
    read(data, 'analyticsLabel'),
    read(data, 'analytics_label'),
    read(data, 'google.analytics.label'),
    read(data, 'gcm.analytics_label'),
    read(data, 'trackingId'),
    read(data, 'notification_id'),
  ]);

  /// True for a push OptiKPI sent: it has a tracking id or OptiKPI's `optikpiKey`. The SDK leaves
  /// every other push (the app's own backend, another CRM) to the app.
  static bool isOptikpiPush(Map<String, String>? data) =>
      trackingId(data) != null || (data?.containsKey('optikpiKey') ?? false);

  static String? title(Map<String, String>? data) => read(data, 'title');

  /// `message` or `body`, with `supplemental` under it (except on betting pushes, where it's a
  /// path).
  static String? body(Map<String, String>? data) {
    final primary = _first([read(data, 'message'), read(data, 'body')]);
    final isBetting = read(data, 'type')?.toLowerCase() == 'betting';
    final supplemental = isBetting ? null : read(data, 'supplemental');
    if (primary != null && supplemental != null) return '$primary\n$supplemental';
    return primary ?? supplemental;
  }

  /// The picture, drawn as the notification's large icon. http(s) only.
  static String? imageUrl(Map<String, String>? data) =>
      _webUrlOrNull(_first([read(data, 'imageUrl'), read(data, 'image')]));

  /// The banner shown when the notification is expanded; else the first carousel image.
  static String? bannerUrl(Map<String, String>? data) =>
      _webUrlOrNull(read(data, 'bannerImageUrl')) ?? firstCarouselImage(data);

  static String? firstCarouselImage(Map<String, String>? data) {
    final images = carouselImages(data);
    return images.isEmpty ? null : images.first;
  }

  /// The carousel's first [maxCarouselImages] http(s) images.
  static List<String> carouselImages(Map<String, String>? data) {
    final images = _carousel(data)?['images'];
    if (images is! List) return const [];
    final urls = <String>[];
    for (final image in images) {
      if (urls.length >= maxCarouselImages) break;
      final url = _webUrlOrNull(image is String ? image.trim() : null);
      if (url != null) urls.add(url);
    }
    return urls;
  }

  static Map<String, dynamic>? _carousel(Map<String, String>? data) {
    final raw = read(data, 'carousel');
    if (raw == null) return null;
    try {
      final decoded = jsonDecode(raw);
      return decoded is Map<String, dynamic> ? decoded : null;
    } on FormatException {
      return null;
    }
  }

  /// The push's style, from OptiKPI's fields: `notification_type` (timer, progress_bar) wins over
  /// the picture styles, and a carousel wins over a banner overlay. A style whose fields are
  /// missing or unusable is [PushStyleType.plain].
  static PushStyle style(Map<String, String>? data) {
    switch (read(data, 'notification_type')?.toLowerCase()) {
      case 'timer':
        final endsAt = timerEnd(read(data, 'timer_end_at'));
        if (endsAt == null) return PushStyle.plain;
        return PushStyle._(
          PushStyleType.timer,
          endsAt: endsAt,
          dismissOnExpire: _flag(read(data, 'dismiss_on_expire'), fallback: true),
        );
      case 'progress_bar':
        final max = (_numberOrNull(read(data, 'progress_max')) ?? 100.0).clamp(1, double.infinity);
        final value = (_numberOrNull(read(data, 'progress_current')) ?? 0).clamp(0, max);
        final direction = read(data, 'progress_direction')?.toLowerCase();
        return PushStyle._(
          PushStyleType.progress,
          progressValue: value.toDouble(),
          progressMax: max.toDouble(),
          progressDirection: _progressDirections.contains(direction) ? direction : 'static',
        );
    }
    final images = carouselImages(data);
    if (images.length >= 2) {
      final transition = _carousel(data)?['transition'];
      return PushStyle._(
        PushStyleType.carousel,
        images: images,
        autoRotate: transition is String && transition.trim().toLowerCase() == 'auto',
      );
    }
    if (_flag(read(data, 'bannerTextOverlay'), fallback: false) && bannerUrl(data) != null) {
      final position = read(data, 'bannerTextPosition')?.toLowerCase();
      return PushStyle._(
        PushStyleType.bannerOverlay,
        textPosition: _bannerTextPositions.contains(position) ? position : 'bottom',
      );
    }
    return PushStyle.plain;
  }

  /// `true`, `1` or `yes` (any case); missing is [fallback].
  static bool _flag(String? value, {required bool fallback}) {
    if (value == null) return fallback;
    return const {'true', '1', 'yes'}.contains(value.toLowerCase());
  }

  static final RegExp _isoTime = RegExp(
    r'^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2})(?:\.(\d{1,9}))?)?(Z|z|([+-])(\d{2}):?(\d{2}))$',
  );

  /// The timer's end in epoch milliseconds: epoch milliseconds or seconds (digits only, at most
  /// 13; fewer than 12 means seconds), or an ISO 8601 time with `Z` or an offset. Else null.
  static int? timerEnd(String? end) {
    if (end == null) return null;
    if (_digits.hasMatch(end)) {
      if (end.length > 13) return null;
      final value = int.parse(end);
      return end.length < 12 ? value * 1000 : value;
    }
    final match = _isoTime.firstMatch(end);
    if (match == null) return null;
    int part(int group) => int.parse(match.group(group)!);
    final (year, month, day, hour, minute) = (part(1), part(2), part(3), part(4), part(5));
    final second = match.group(6) == null ? 0 : part(6);
    final fraction = match.group(7) ?? '';
    final millis = fraction.isEmpty ? 0 : int.parse('${fraction}00'.substring(0, 3));
    var offsetMinutes = 0;
    if (match.group(9) != null) {
      final (offsetHours, offsetMins) = (part(10), part(11));
      if (offsetHours > 18 || offsetMins > 59) return null;
      offsetMinutes = (match.group(9) == '-' ? -1 : 1) * (offsetHours * 60 + offsetMins);
    }
    if (month < 1 || month > 12 || hour > 23 || minute > 59 || second > 59) return null;
    final utc = DateTime.utc(year, month, day, hour, minute, second, millis);
    // DateTime.utc rolls an impossible day (February 30) into the next month.
    if (utc.month != month || utc.day != day) return null;
    return utc.millisecondsSinceEpoch - offsetMinutes * 60000;
  }

  /// `▰▰▰▰▰▰▱▱▱▱ 60%`: 10 cells, then the percentage (where there's no progress bar).
  static String progressText(double value, double max) {
    final ratio = (value / max).clamp(0, 1).toDouble();
    final filled = (ratio * 10).round();
    final cells = List.generate(10, (i) => i < filled ? '▰' : '▱').join();
    return '$cells ${(ratio * 100).round()}%';
  }

  /// `⏱ HH:mm`: the end's local clock time.
  static String timerText(int endsAt) {
    final end = DateTime.fromMillisecondsSinceEpoch(endsAt);
    String two(int n) => n.toString().padLeft(2, '0');
    return '⏱ ${two(end.hour)}:${two(end.minute)}';
  }

  /// The body plus the style's text line, for platforms that can't draw the style (iOS).
  static String? styledBody(String? body, PushStyle style) {
    final extra = switch (style.type) {
      PushStyleType.progress when style.progressDirection != 'indeterminate' => progressText(
        style.progressValue!,
        style.progressMax!,
      ),
      PushStyleType.timer => timerText(style.endsAt!),
      _ => null,
    };
    if (extra == null) return body;
    return body == null ? extra : '$body\n$extra';
  }

  /// Where a tap on the notification goes: a path, an http(s) URL, or null (just opens the app).
  static String? tapTarget(Map<String, String>? data) => [
    read(data, 'url'),
    read(data, 'click_action'),
    read(data, 'clickLink'),
    read(data, 'ctaLink'),
  ].firstWhere((value) => value != null && isSafeTarget(value), orElse: () => null);

  /// Schemes a tap or button must never open: they run code or reach into the device.
  static const Set<String> _unsafeSchemes = {
    'javascript',
    'data',
    'vbscript',
    'file',
    'blob',
    'about',
    'intent',
    'content',
  };
  static final RegExp _scheme = RegExp(r'^([a-z][a-z0-9+.-]*):', caseSensitive: false);

  /// False for a target the SDK won't open: an unsafe scheme, or `//host` (a link to another
  /// site that looks like a path).
  static bool isSafeTarget(String value) {
    if (value.startsWith('//') || value.startsWith('\\')) return false;
    final scheme = _scheme.firstMatch(value)?.group(1);
    return scheme == null || !_unsafeSchemes.contains(scheme.toLowerCase());
  }

  /// OptiKPI's campaign link (`clickLink`, `ctaLink`) is a redirect that records the click
  /// itself, so a tap that opens it isn't tracked again.
  static bool shouldTrackTapClick(Map<String, String>? data) {
    final target = tapTarget(data);
    return target == null || (target != read(data, 'clickLink') && target != read(data, 'ctaLink'));
  }

  /// The push's buttons, in order (at most [maxButtons]); entries without a label or a known
  /// type are left out.
  static List<PushButton> buttons(Map<String, String>? data) {
    final raw = read(data, 'buttons');
    if (raw == null) return const [];
    Object? items;
    try {
      items = jsonDecode(raw);
    } on FormatException {
      return const [];
    }
    if (items is! List) return const [];
    final buttons = <PushButton>[];
    for (final item in items) {
      if (buttons.length >= maxButtons) break;
      if (item is! Map) continue;
      final action = item['action'];
      final label = _string(item['label']).trim();
      final type = action is Map ? _string(action['type']) : '';
      if (label.isEmpty || !_buttonTypes.contains(type)) continue;
      action as Map;
      final customData = <String, String>{};
      final entries = action['customData'];
      if (entries is List) {
        for (final entry in entries) {
          final key = entry is Map ? _string(entry['key']) : '';
          if (key.isNotEmpty) customData[key] = _string((entry as Map)['value']);
        }
      }
      buttons.add(
        PushButton(
          label: label,
          type: type,
          value: _string(action['value']).trim(),
          customData: customData,
        ),
      );
    }
    return buttons;
  }

  /// Where [button] leads: a path, an http(s) URL, or null (only closes).
  ///
  /// [appLinks] maps `app://<name>` to a path; [customActionRoutes] maps a custom action's
  /// `type` to a path.
  static String? buttonTarget(
    PushButton button, {
    Map<String, String> appLinks = const {},
    Map<String, String> customActionRoutes = const {},
  }) {
    switch (button.type) {
      case 'deeplink':
        return _deepLinkTarget(button.value, appLinks);
      case 'url':
        return isWebUrl(button.value) ? button.value : null;
      case 'custom':
        final type = (button.customData['type'] ?? '').trim();
        if (type == 'openHtmlLink') {
          final link = (button.customData['supplemental'] ?? '').trim();
          return isWebUrl(link) ? link : null;
        }
        return customActionRoutes[type];
      default:
        return null;
    }
  }

  static String? _deepLinkTarget(String link, Map<String, String> appLinks) {
    if (link.isEmpty || !isSafeTarget(link)) return null;
    if (link.startsWith('/') || isWebUrl(link)) return link;
    final uri = Uri.tryParse(link);
    if (uri == null) return null;
    if (uri.scheme.toLowerCase() == 'app' && uri.host.isNotEmpty) {
      return appLinks[uri.host.toLowerCase()];
    }
    return uri.path.isEmpty ? null : uri.path;
  }

  /// True for an http(s) URL with a host.
  static bool isWebUrl(String? value) => _webUrlOrNull(value) != null;

  /// A path inside the app: starts with `/`, but not `//` (another site).
  static bool isAppPath(String value) => value.startsWith('/') && !value.startsWith('//');

  static String? _webUrlOrNull(String? value) {
    if (value == null || value.isEmpty) return null;
    final uri = Uri.tryParse(value);
    if (uri == null) return null;
    final scheme = uri.scheme.toLowerCase();
    return (scheme == 'http' || scheme == 'https') && uri.host.isNotEmpty ? value : null;
  }

  static double? _numberOrNull(String? value) =>
      value == null || !_number.hasMatch(value) ? null : double.parse(value);

  static String _string(Object? value) => switch (value) {
    null => '',
    String() => value,
    num() || bool() => '$value',
    _ => '',
  };

  static String? _first(List<String?> values) {
    for (final value in values) {
      if (value != null) return value;
    }
    return null;
  }
}

/// One action button from `data.buttons`.
final class PushButton {
  const PushButton({
    required this.label,
    required this.type,
    required this.value,
    this.customData = const {},
  });

  final String label;

  /// `deeplink`, `url`, `dismiss` or `custom`.
  final String type;
  final String value;
  final Map<String, String> customData;

  bool get isDismiss => type == 'dismiss';
}

enum PushStyleType { plain, timer, progress, carousel, bannerOverlay }

/// How a push is drawn (contract/push-payload.md, "Push styles").
final class PushStyle {
  const PushStyle._(
    this.type, {
    this.endsAt,
    this.dismissOnExpire,
    this.progressValue,
    this.progressMax,
    this.progressDirection,
    this.images = const [],
    this.autoRotate,
    this.textPosition,
  });

  static const PushStyle plain = PushStyle._(PushStyleType.plain);

  final PushStyleType type;

  /// [PushStyleType.timer]: the end, in epoch milliseconds.
  final int? endsAt;

  /// [PushStyleType.timer]: remove the notification at the end (`dismiss_on_expire`).
  final bool? dismissOnExpire;

  /// [PushStyleType.progress]: the value, already within 0…[progressMax].
  final double? progressValue;

  /// [PushStyleType.progress]: at least 1.
  final double? progressMax;

  /// [PushStyleType.progress]: increment, decrement, static or indeterminate.
  final String? progressDirection;

  /// [PushStyleType.carousel]: 2 to [PushPayload.maxCarouselImages] http(s) images.
  final List<String> images;

  /// [PushStyleType.carousel]: `transition` is `auto`.
  final bool? autoRotate;

  /// [PushStyleType.bannerOverlay]: top, center or bottom.
  final String? textPosition;

  /// The contract's name for [type], as `contract/fixtures` writes it.
  String get name => type.name;
}
