/// OptiKPI push notifications for Flutter apps. See README.md for the integration steps.
library;

import 'dart:async';
import 'dart:convert';

import 'package:firebase_messaging/firebase_messaging.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/widgets.dart';
import 'package:flutter_local_notifications/flutter_local_notifications.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:url_launcher/url_launcher.dart';

import 'src/config.dart';
import 'src/log.dart';
import 'src/notifier.dart';
import 'src/payload.dart';
import 'src/taps.dart';
import 'src/seen_messages.dart';
import 'src/tracker.dart';
import 'src/version.dart';

export 'src/config.dart' show PushConfig;
export 'src/payload.dart' show PushButton, PushPayload, PushStyle, PushStyleType;
export 'src/taps.dart' show PushOpenHandler;
export 'src/version.dart' show optikpiPushVersion;

/// Register with `FirebaseMessaging.onBackgroundMessage` when your app has its own background
/// handler; otherwise [OptikpiPush.init] registers it. Draws data-only pushes that arrive while
/// the app is in the background.
@pragma('vm:entry-point')
Future<void> optikpiPushBackgroundHandler(RemoteMessage message) =>
    OptikpiPush.handleBackgroundMessage(message);

/// A dismiss button tapped while the app is closed: it only closes the push.
@pragma('vm:entry-point')
void optikpiPushBackgroundResponse(NotificationResponse response) {}

abstract final class OptikpiPush {
  static const String _configKey = 'optikpi_push.config';

  /// Tracking-id keys, left out of a test push so nothing is reported for it.
  static const List<String> _trackingKeys = [
    'analyticsLabel',
    'analytics_label',
    'google.analytics.label',
    'gcm.analytics_label',
    'trackingId',
    'notification_id',
  ];

  static PushConfig _config = const PushConfig();
  static PushOpenHandler? _onOpen;
  static PushTracker? _tracker;
  static FlutterLocalNotificationsPlugin? _plugin;
  static final List<StreamSubscription<Object?>> _subscriptions = [];

  /// Logs what the SDK does (pushes, taps, reports) with the `[OptikpiPush]` prefix. Off by
  /// default.
  static bool get debug => pushDebugLogging;
  static set debug(bool value) => pushDebugLogging = value;

  /// Call once at app start, after `Firebase.initializeApp()`. Draws pushes in the foreground,
  /// registers the background handler, routes taps (also the one that launched the app) and
  /// sends reports that failed earlier.
  ///
  /// [trackUrl] is your server's tracking endpoint, which forwards to OptiKPI with your ingest
  /// token. [onOpen] opens a tap's target, a path of your app or an http(s) URL; without it
  /// http(s) URLs open in the browser and paths are ignored. A tap that launched the app reaches
  /// [onOpen] after the first frame, so your router is ready. [appLinks] maps `app://<name>`
  /// button links to paths; [customActionRoutes] maps custom button action types to paths.
  /// [trackingHeaders] are added to each report. [onNewToken] gets each new FCM token: send it to
  /// your server while a player is logged in. Set [registerBackgroundHandler] to false when your
  /// app registers its own background handler, and call [handleBackgroundMessage] from it.
  static Future<void> init({
    String? trackUrl,
    PushOpenHandler? onOpen,
    Map<String, String> appLinks = const {},
    Map<String, String> customActionRoutes = const {},
    Map<String, String> trackingHeaders = const {},
    String androidIcon = PushConfig.defaultAndroidIcon,
    ValueChanged<String>? onNewToken,
    bool registerBackgroundHandler = true,
  }) async {
    _config = PushConfig(
      trackUrl: trackUrl,
      appLinks: Map.unmodifiable(appLinks),
      customActionRoutes: Map.unmodifiable(customActionRoutes),
      trackingHeaders: Map.unmodifiable(trackingHeaders),
      androidIcon: androidIcon,
    );
    _onOpen = onOpen;
    // A background isolate never sees this call: it reads the stored copy.
    await SharedPreferencesAsync().setString(_configKey, _config.toJson());
    _tracker = _newTracker(_config);
    final plugin = await _initPlugin(isForeground: true);
    pushLog('init $optikpiPushVersion, trackUrl $trackUrl');

    for (final subscription in _subscriptions) {
      await subscription.cancel();
    }
    _subscriptions.clear();
    final messaging = FirebaseMessaging.instance;
    if (registerBackgroundHandler) {
      FirebaseMessaging.onBackgroundMessage(optikpiPushBackgroundHandler);
    }
    // The SDK draws foreground pushes itself (with buttons and styles), so iOS mustn't too.
    await messaging.setForegroundNotificationPresentationOptions();
    _subscriptions
      ..add(FirebaseMessaging.onMessage.listen(handleMessage))
      ..add(FirebaseMessaging.onMessageOpenedApp.listen((message) => _onSystemTap(message)))
      ..add(
        // OptiKPI sends to FCM registration tokens; onRegistered gives an installation id
        // (FID), a different kind of target.
        // ignore: deprecated_member_use
        messaging.onTokenRefresh.listen((token) {
          if (token.isNotEmpty) onNewToken?.call(token);
        }),
      );

    // A tap that launched the app: on a push the SDK drew, or on one the OS drew.
    final launch = await plugin.getNotificationAppLaunchDetails();
    final response = launch?.notificationResponse;
    if (launch?.didNotificationLaunchApp == true && response != null) {
      unawaited(_onResponse(response, isLaunch: true));
    }
    final initial = await messaging.getInitialMessage();
    if (initial != null) unawaited(_onSystemTap(initial, isLaunch: true));

    // Reports that failed earlier (no network, server down) are sent again.
    unawaited(_tracker!.flush());
  }

  /// Asks the player to allow notifications (iOS, and Android 13 and later). True when allowed.
  static Future<bool> requestPermission() async {
    try {
      final settings = await FirebaseMessaging.instance.requestPermission();
      return settings.authorizationStatus == AuthorizationStatus.authorized ||
          settings.authorizationStatus == AuthorizationStatus.provisional;
    } on Object catch (error) {
      pushWarn('Permission not requested: $error');
      return false;
    }
  }

  /// The player's FCM token, or null when Firebase isn't set up or has no token yet (on iOS,
  /// before APNs has registered the device).
  static Future<String?> getToken() async {
    try {
      // The FCM registration token OptiKPI sends to (register() gives an installation id).
      // ignore: deprecated_member_use
      return await FirebaseMessaging.instance.getToken();
    } on Object catch (error) {
      pushWarn('FCM token unavailable: $error');
      return null;
    }
  }

  /// Call on logout. Deletes the player's FCM token, so it stops receiving pushes; your server
  /// should clear the stored token too. Firebase makes a new token later and passes it to
  /// `onNewToken`: send it to your server only while a player is logged in. True once deleted.
  static Future<bool> logout() async {
    try {
      // Ends the token getToken gave (unregister() ends an installation id).
      // ignore: deprecated_member_use
      await FirebaseMessaging.instance.deleteToken();
      pushLog('logout: token deleted');
      return true;
    } on Object catch (error) {
      pushWarn('FCM token not deleted: $error');
      return false;
    }
  }

  /// Draws a push from sample FCM data (the fields in contract/push-payload.md, e.g. title,
  /// body, imageUrl, bannerImageUrl, buttons, url, style) without Firebase or OptiKPI, to check
  /// how it looks and where its tap and buttons go. Nothing is reported. False when it isn't
  /// shown (no text, or its timer has ended).
  static Future<bool> showTest(Map<String, String> data) async {
    final testData = Map.of(data)..removeWhere((key, _) => _trackingKeys.contains(key));
    final plugin = await _initPlugin(isForeground: true);
    final isShown = await PushNotifier(plugin).show(
      config: _config,
      platform: defaultTargetPlatform,
      data: testData,
      title: PushPayload.title(testData),
      body: PushPayload.body(testData),
      imageUrl: PushPayload.imageUrl(testData),
    );
    if (!isShown) pushWarn('Test push not shown: it has no text, or its timer has ended');
    return isShown;
  }

  /// Draws a push that arrived while the app is in the foreground, and reports its impression.
  /// [init] listens for these; call it yourself only for messages you receive another way.
  static Future<void> handleMessage(RemoteMessage message) async {
    final plugin = await _initPlugin(isForeground: true);
    await _draw(message, plugin, _config, _tracker ?? _newTracker(_config));
  }

  /// Draws a data-only push that arrived in the background, and reports its impression. A push
  /// with a `notification` block is drawn by the OS; its impression is reported when tapped.
  static Future<void> handleBackgroundMessage(RemoteMessage message) async {
    if (message.notification != null) return;
    final config = PushConfig.fromJson(await SharedPreferencesAsync().getString(_configKey));
    final plugin = await _initPlugin(isForeground: false);
    await _draw(message, plugin, config, _newTracker(config));
  }

  static Future<void> _draw(
    RemoteMessage message,
    FlutterLocalNotificationsPlugin plugin,
    PushConfig config,
    PushTracker tracker,
  ) async {
    final data = PushPayload.fromMessageData(message.data);
    final notification = message.notification;
    pushLog('push received, trackingId ${PushPayload.trackingId(data)}');
    if (!await SeenMessages().isFirstDelivery(message.messageId)) {
      pushLog('push ${message.messageId} already drawn: FCM delivered it twice');
      return;
    }
    await PushNotifier(plugin).show(
      config: config,
      platform: defaultTargetPlatform,
      data: data,
      title: notification?.title ?? PushPayload.title(data),
      body: notification?.body ?? PushPayload.body(data),
      imageUrl:
          PushPayload.imageUrl(data) ??
          notification?.android?.imageUrl ??
          notification?.apple?.imageUrl,
      // Only a push the player can see counts as an impression.
      onPosted: () => tracker.track(data, PushTracker.impression),
    );
  }

  static PushTracker _newTracker(PushConfig config) => PushTracker(
    config: config,
    platform: defaultTargetPlatform == TargetPlatform.iOS ? 'ios' : 'android',
  );

  static Future<FlutterLocalNotificationsPlugin> _initPlugin({required bool isForeground}) async {
    final existing = _plugin;
    if (existing != null) return existing;
    final plugin = FlutterLocalNotificationsPlugin();
    final config = isForeground
        ? _config
        : PushConfig.fromJson(await SharedPreferencesAsync().getString(_configKey));
    await plugin.initialize(
      settings: InitializationSettings(
        android: AndroidInitializationSettings(config.androidIcon),
        // Permission is asked through requestPermission, when the app chooses.
        iOS: const DarwinInitializationSettings(
          requestAlertPermission: false,
          requestBadgePermission: false,
          requestSoundPermission: false,
        ),
      ),
      onDidReceiveNotificationResponse: _onResponse,
      onDidReceiveBackgroundNotificationResponse: optikpiPushBackgroundResponse,
    );
    await plugin
        .resolvePlatformSpecificImplementation<AndroidFlutterLocalNotificationsPlugin>()
        ?.createNotificationChannel(
          const AndroidNotificationChannel(
            PushNotifier.channelId,
            PushNotifier.channelName,
            description: PushNotifier.channelDescription,
            importance: Importance.high,
          ),
        );
    // Only the app's own isolate keeps the plugin: a background isolate ends with its message.
    if (isForeground) _plugin = plugin;
    return plugin;
  }

  /// A tap on a push the SDK drew.
  static Future<void> _onResponse(NotificationResponse response, {bool isLaunch = false}) async {
    final payload = response.payload;
    if (payload == null) return;
    Map<String, String> data;
    try {
      data = (jsonDecode(payload) as Map).map((key, value) => MapEntry('$key', '$value'));
    } on Object {
      return;
    }
    final target = await handleTap(
      data: data,
      config: _config,
      tracker: _tracker ?? _newTracker(_config),
      buttonIndex: buttonIndexOf(response.actionId, PushNotifier.buttonActionPrefix),
    );
    _open(target, isLaunch: isLaunch);
  }

  /// A tap on a push the OS drew (the app was in the background).
  static Future<void> _onSystemTap(RemoteMessage message, {bool isLaunch = false}) async {
    final target = await handleTap(
      data: PushPayload.fromMessageData(message.data),
      config: _config,
      tracker: _tracker ?? _newTracker(_config),
    );
    _open(target, isLaunch: isLaunch);
  }

  static void _open(String? target, {required bool isLaunch}) {
    if (target == null) return;
    if (!isLaunch) {
      unawaited(_openNow(target));
      return;
    }
    // The app was launched by the tap: wait until it has drawn, so its router is ready.
    final binding = WidgetsBinding.instance;
    binding.addPostFrameCallback((_) => unawaited(_openNow(target)));
    binding.ensureVisualUpdate();
  }

  static Future<void> _openNow(String target) async {
    final onOpen = _onOpen;
    try {
      if (onOpen != null) {
        await onOpen(target);
      } else if (PushPayload.isWebUrl(target)) {
        await launchUrl(Uri.parse(target), mode: LaunchMode.externalApplication);
      } else {
        pushWarn('No onOpen handler for app path $target');
      }
    } on Object catch (error) {
      pushWarn('Unable to open $target: $error');
    }
  }
}
