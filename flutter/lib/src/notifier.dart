import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:math';
import 'dart:typed_data';
import 'dart:ui' as ui;

import 'package:flutter/services.dart';
import 'package:flutter_local_notifications/flutter_local_notifications.dart';
import 'package:http/http.dart' as http;
import 'package:path_provider/path_provider.dart';

import 'config.dart';
import 'log.dart';
import 'payload.dart';

/// The text, images and buttons of one push, ready to draw.
final class PushContent {
  const PushContent({
    required this.id,
    required this.data,
    this.title,
    this.body,
    this.style = PushStyle.plain,
    this.icon,
    this.banner,
    this.bannerFile,
  });

  final int id;
  final Map<String, String> data;
  final String? title;
  final String? body;
  final PushStyle style;

  /// The picture (Android large icon), as PNG bytes.
  final Uint8List? icon;

  /// The banner (Android big picture), as PNG bytes.
  final Uint8List? banner;

  /// The banner saved to a file (iOS attachment).
  final String? bannerFile;
}

/// Draws a push with flutter_local_notifications on channel [channelId].
final class PushNotifier {
  PushNotifier(this._plugin, {http.Client? client, DateTime Function()? now})
    : _client = client ?? http.Client(),
      _now = now ?? DateTime.now;

  static const String channelId = 'optikpi_push';
  static const String channelName = 'Notifications';
  static const String channelDescription = 'Offers and account updates';

  /// Every SDK notification carries this tag on Android, so its ids never clash with the app's.
  static const String tag = 'optikpi_push';

  /// Android: the SDK's native part draws carousel and banner-overlay pushes (android-rich).
  static const MethodChannel _rich = MethodChannel('optikpi_push/rich');

  /// A button's action id is this plus its index in `data.buttons`.
  static const String buttonActionPrefix = 'optikpi_button_';

  /// Both images together; inside the ~20s Android gives an FCM message.
  static const Duration imageDeadline = Duration(seconds: 12);

  /// The picture is a ~48dp icon: 256px covers xxxhdpi. The banner fills the width.
  static const int maxIconSide = 256;
  static const int maxBannerSide = 1024;

  /// Anything larger is skipped.
  static const int maxImageBytes = 5 * 1024 * 1024;

  /// Android's progress bar resolution.
  static const int progressScale = 1000;

  static final Random _random = Random.secure();

  final FlutterLocalNotificationsPlugin _plugin;
  final http.Client _client;
  final DateTime Function() _now;

  /// Draws the push, then calls [onPosted] (the impression). False when it isn't shown: no
  /// text, or a timer push that has already ended. On Android the text is posted first and the
  /// images added when they load, so a slow image host never costs the push.
  Future<bool> show({
    required PushConfig config,
    required TargetPlatform platform,
    required Map<String, String> data,
    String? title,
    String? body,
    String? imageUrl,
    FutureOr<void> Function()? onPosted,
  }) async {
    if (title == null && body == null) return false;
    final style = PushPayload.style(data);
    if (style.type == PushStyleType.timer &&
        style.dismissOnExpire! &&
        style.endsAt! <= _now().millisecondsSinceEpoch) {
      pushLog('timer push arrived after its end; not shown');
      return false;
    }
    if (!await _canShow(platform)) {
      pushLog('notifications are off for this app or its channel; push not shown');
      return false;
    }
    final id = nextId();
    final bannerUrl = PushPayload.bannerUrl(data);
    final isIos = platform == TargetPlatform.iOS;
    final text = PushContent(id: id, data: data, title: title, body: body, style: style);

    if (!isIos) {
      await _show(text, config, platform);
      await onPosted?.call();
      if (imageUrl == null && bannerUrl == null) return true;
    }

    final deadline = Future<void>.delayed(imageDeadline);
    Future<Uint8List?> load(String? url, int maxSide) =>
        Future.any([_download(url, maxSide), deadline.then((_) => null)]);
    final (icon, banner) = await (
      isIos ? Future<Uint8List?>.value() : load(imageUrl, maxIconSide),
      load(bannerUrl ?? (isIos ? imageUrl : null), maxBannerSide),
    ).wait;

    if (isIos) {
      final file = banner == null ? null : await _saveAttachment(id, banner);
      await _show(
        PushContent(id: id, data: data, title: title, body: body, style: style, bannerFile: file),
        config,
        platform,
      );
      await onPosted?.call();
    } else if (icon != null || banner != null) {
      // A timer that ended while the images loaded isn't posted again.
      if (style.type == PushStyleType.timer && style.endsAt! <= _now().millisecondsSinceEpoch) {
        return true;
      }
      // Tapped or dismissed while the images loaded: posting again would bring it back.
      if (!await _isActive(id)) return true;
      await _show(
        PushContent(
          id: id,
          data: data,
          title: title,
          body: body,
          style: style,
          icon: icon,
          banner: banner,
        ),
        config,
        platform,
        isUpdate: true,
      );
    }
    final isRich =
        style.type == PushStyleType.carousel || style.type == PushStyleType.bannerOverlay;
    if (!isIos && isRich && await _isActive(id)) await _drawRich(id, title, body, style, bannerUrl);
    return true;
  }

  /// Posts the push again with its carousel or overlay as the expanded view (native, Android).
  /// Until then, or when it can't, the push shows its first image as a plain banner.
  Future<void> _drawRich(
    int id,
    String? title,
    String? body,
    PushStyle style,
    String? bannerUrl,
  ) async {
    final isCarousel = style.type == PushStyleType.carousel;
    try {
      final isDrawn = await _rich.invokeMethod<bool>('decorate', {
        'tag': tag,
        'id': id,
        'style': isCarousel ? 'carousel' : 'bannerOverlay',
        'title': title,
        'body': body,
        'images': isCarousel ? style.images : [if (bannerUrl != null) bannerUrl],
        'autoRotate': style.autoRotate ?? false,
        'textPosition': style.textPosition,
      });
      pushLog(isDrawn == true ? 'rich push drawn' : 'rich push left as a banner');
    } on MissingPluginException {
      pushLog('rich push left as a banner: no native part (not Android)');
    } catch (error) {
      pushWarn('rich push not drawn: $error');
    }
  }

  /// True while the text notification [id] is still up. Unknown counts as up.
  Future<bool> _isActive(int id) async {
    try {
      final active = await _plugin.getActiveNotifications();
      return active.any((notification) => notification.id == id && notification.tag == tag);
    } catch (error) {
      pushLog('active notifications unknown: $error');
      return true;
    }
  }

  /// False when the player turned notifications off (or denied them), so nothing is posted and
  /// no impression is reported. Unknown counts as allowed.
  Future<bool> _canShow(TargetPlatform platform) async {
    try {
      if (platform == TargetPlatform.iOS) {
        final ios = _plugin
            .resolvePlatformSpecificImplementation<IOSFlutterLocalNotificationsPlugin>();
        final options = await ios?.checkPermissions();
        return options == null || options.isEnabled;
      }
      final android = _plugin
          .resolvePlatformSpecificImplementation<AndroidFlutterLocalNotificationsPlugin>();
      if (android == null) return true;
      if (await android.areNotificationsEnabled() == false) return false;
      final channels = await android.getNotificationChannels() ?? const [];
      return !channels.any((c) => c.id == channelId && c.importance == Importance.none);
    } catch (error) {
      pushLog('notification permission unknown: $error');
      return true;
    }
  }

  Future<void> _show(
    PushContent content,
    PushConfig config,
    TargetPlatform platform, {
    bool isUpdate = false,
  }) => _plugin.show(
    id: content.id,
    title: content.title,
    body: platform == TargetPlatform.iOS
        ? PushPayload.styledBody(content.body, content.style)
        : content.body,
    notificationDetails: details(content, config, now: _now(), isUpdate: isUpdate),
    payload: encodePayload(content.data),
  );

  /// How [content] is drawn. Android: style, buttons, picture and banner. iOS: the banner as
  /// an attachment; iOS can't add buttons per push, and the style's text goes in the body.
  static NotificationDetails details(
    PushContent content,
    PushConfig config, {
    required DateTime now,
    bool isUpdate = false,
  }) {
    final style = content.style;
    final isTimer = style.type == PushStyleType.timer;
    final isProgress = style.type == PushStyleType.progress;
    final isIndeterminate = isProgress && style.progressDirection == 'indeterminate';
    final buttons = PushPayload.buttons(content.data);
    final StyleInformation? styleInformation = content.banner != null
        ? BigPictureStyleInformation(
            ByteArrayAndroidBitmap(content.banner!),
            contentTitle: content.title,
            summaryText: content.body,
            hideExpandedLargeIcon: true,
          )
        : content.body != null
        ? BigTextStyleInformation(content.body!)
        : null;

    return NotificationDetails(
      android: AndroidNotificationDetails(
        channelId,
        channelName,
        channelDescription: channelDescription,
        icon: config.androidIcon,
        importance: Importance.high,
        priority: Priority.high,
        tag: tag,
        autoCancel: true,
        // Adding the images re-posts the push; only the first post makes a sound.
        onlyAlertOnce: isUpdate,
        styleInformation: styleInformation,
        largeIcon: content.icon == null ? null : ByteArrayAndroidBitmap(content.icon!),
        showWhen: true,
        when: isTimer ? style.endsAt : null,
        usesChronometer: isTimer,
        chronometerCountDown: isTimer,
        // Counted from this post, so an update after the images load is set again from now.
        timeoutAfter: isTimer && style.dismissOnExpire!
            ? style.endsAt! - now.millisecondsSinceEpoch
            : null,
        showProgress: isProgress,
        indeterminate: isIndeterminate,
        maxProgress: isProgress ? progressScale : 0,
        progress: isProgress && !isIndeterminate
            ? (style.progressValue! / style.progressMax! * progressScale).round()
            : 0,
        actions: [
          for (final (index, button) in buttons.indexed)
            AndroidNotificationAction(
              '$buttonActionPrefix$index',
              button.label,
              // A dismiss button only closes; the others open the app.
              showsUserInterface: !button.isDismiss,
              cancelNotification: true,
            ),
        ],
      ),
      iOS: DarwinNotificationDetails(
        presentAlert: true,
        presentBanner: true,
        presentList: true,
        presentSound: true,
        attachments: content.bannerFile == null
            ? null
            : [DarwinNotificationAttachment(content.bannerFile!)],
      ),
    );
  }

  /// A random id: two pushes handled at once (or by the app and a background isolate) never
  /// share one. Collisions only matter among the SDK's own notifications, which carry [tag].
  static int nextId() => _random.nextInt(0x7fffffff) + 1;

  /// The key under which a notification's payload holds the push's data, so a tap on one of the
  /// app's own notifications is never taken for an OptiKPI push.
  static const String payloadKey = 'optikpiPush';

  static String encodePayload(Map<String, String> data) => jsonEncode({payloadKey: data});

  /// The push data in a notification payload the SDK wrote, or null.
  static Map<String, String>? decodePayload(String? payload) {
    if (payload == null) return null;
    try {
      final decoded = jsonDecode(payload);
      final data = decoded is Map ? decoded[payloadKey] : null;
      if (data is! Map) return null;
      return data.map((key, value) => MapEntry('$key', '$value'));
    } on Object {
      return null;
    }
  }

  /// The image as PNG, its longer side at most [maxSide]; null when it doesn't load. A response
  /// over [maxImageBytes] is dropped as soon as it's known to be, not after it has downloaded.
  Future<Uint8List?> _download(String? url, int maxSide) async {
    if (url == null) return null;
    try {
      final response = await _client
          .send(http.Request('GET', Uri.parse(url)))
          .timeout(imageDeadline);
      final declared = response.contentLength;
      if (response.statusCode != 200 || (declared != null && declared > maxImageBytes)) {
        pushLog('image not used ($url): HTTP ${response.statusCode}, $declared bytes');
        unawaited(response.stream.listen(null).cancel());
        return null;
      }
      final bytes = await readCapped(response.stream, maxImageBytes).timeout(imageDeadline);
      if (bytes == null || bytes.isEmpty) {
        pushLog('image not used ($url): empty or over $maxImageBytes bytes');
        return null;
      }
      return await fitImage(bytes, maxSide);
    } on Object catch (error) {
      pushLog('image not loaded ($url): $error');
      return null;
    }
  }

  /// The whole stream, or null as soon as it passes [maxBytes] (the rest isn't downloaded).
  static Future<Uint8List?> readCapped(Stream<List<int>> stream, int maxBytes) async {
    final builder = BytesBuilder(copy: false);
    await for (final chunk in stream) {
      builder.add(chunk);
      if (builder.length > maxBytes) return null;
    }
    return builder.takeBytes();
  }

  /// [bytes] decoded and scaled so the longer side is at most [maxSide], as PNG. A notification
  /// carries its bitmaps, and a large one makes Android drop the whole push.
  static Future<Uint8List?> fitImage(Uint8List bytes, int maxSide) async {
    final buffer = await ui.ImmutableBuffer.fromUint8List(bytes);
    final descriptor = await ui.ImageDescriptor.encoded(buffer);
    try {
      final longer = descriptor.width > descriptor.height ? descriptor.width : descriptor.height;
      final scale = longer > maxSide ? maxSide / longer : 1.0;
      final codec = await descriptor.instantiateCodec(
        targetWidth: (descriptor.width * scale).round(),
        targetHeight: (descriptor.height * scale).round(),
      );
      final frame = await codec.getNextFrame();
      final png = await frame.image.toByteData(format: ui.ImageByteFormat.png);
      frame.image.dispose();
      codec.dispose();
      return png?.buffer.asUint8List();
    } finally {
      descriptor.dispose();
      buffer.dispose();
    }
  }

  /// iOS moves an attachment's file into its own store when the push is shown.
  Future<String?> _saveAttachment(int id, Uint8List png) async {
    try {
      final dir = await getTemporaryDirectory();
      final file = File('${dir.path}/optikpi_push_$id.png');
      await file.writeAsBytes(png, flush: true);
      return file.path;
    } on Object catch (error) {
      pushLog('banner not attached: $error');
      return null;
    }
  }
}
