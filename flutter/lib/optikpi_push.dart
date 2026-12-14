/// OptiKPI push notifications for Flutter apps. See README.md for the integration steps.
library;

import 'dart:async';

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

/// A background message handler that draws OptiKPI's data-only pushes and ignores every other
/// message. [OptikpiPush.init] registers it only when asked to (`registerBackgroundHandler:
/// true`); an app with its own handler calls [OptikpiPush.handleBackgroundMessage] from it.
@pragma('vm:entry-point')
Future<void> optikpiPushBackgroundHandler(RemoteMessage message) async {
  await OptikpiPush.handleBackgroundMessage(message);
}

/// A dismiss button tapped while the app is closed: it only closes the push.
@pragma('vm:entry-point')
void optikpiPushBackgroundResponse(NotificationResponse response) {}

abstract final class OptikpiPush {
  static const String _configKey = 'optikpi_push.config';
  static const String _ownsPluginKey = 'optikpi_push.owns_local_notifications';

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
  static bool _ownsPlugin = true;
  static ValueChanged<NotificationResponse>? _onOtherResponse;
  // The tap that launched the app is handled once, even if init runs again (hot restart aside).
  static bool _isLaunchHandled = false;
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
  /// [trackingHeaders] are added to each report, and the push's [reportFields] (data keys such as
  /// `environment`) to its body. [onNewToken] gets each new FCM token: send it to
  /// your server while a player is logged in.
  ///
  /// The SDK only ever acts on OptiKPI's pushes (those with a tracking id or `optikpiKey`); other
  /// messages and notifications are left to the app. It takes over nothing of the app's unless
  /// asked:
  /// - [registerBackgroundHandler]: true registers [optikpiPushBackgroundHandler] with
  ///   `FirebaseMessaging.onBackgroundMessage`. Firebase keeps one background handler per app,
  ///   so an app with its own leaves this false and calls [handleBackgroundMessage] from it.
  /// - [initializeLocalNotifications]: true (the default) lets the SDK initialize
  ///   flutter_local_notifications, which keeps one tap callback per app. Taps on the app's own
  ///   notifications then go to [onOtherNotificationResponse]. An app that initializes the plugin
  ///   itself passes false and calls [handleNotificationResponse] from its own callback, and with
  ///   the plugin's launch details.
  /// - The launch tap: Firebase hands out `getInitialMessage()` once, so when another sender's
  ///   push launched the app, [onOtherInitialMessage] gets it.
  /// - iOS foreground presentation: left as the app set it. Keep Firebase's default (no alert),
  ///   or OptiKPI pushes in the foreground show twice.
  static Future<void> init({
    String? trackUrl,
    PushOpenHandler? onOpen,
    Map<String, String> appLinks = const {},
    Map<String, String> customActionRoutes = const {},
    Map<String, String> trackingHeaders = const {},
    List<String> reportFields = const [],
    String androidIcon = PushConfig.defaultAndroidIcon,
    ValueChanged<String>? onNewToken,
    bool registerBackgroundHandler = false,
    bool initializeLocalNotifications = true,
    ValueChanged<NotificationResponse>? onOtherNotificationResponse,
    ValueChanged<RemoteMessage>? onOtherInitialMessage,
  }) async {
    _config = PushConfig(
      trackUrl: trackUrl,
      appLinks: Map.unmodifiable(appLinks),
      customActionRoutes: Map.unmodifiable(customActionRoutes),
      trackingHeaders: Map.unmodifiable(trackingHeaders),
      reportFields: List.unmodifiable(reportFields),
      androidIcon: androidIcon,
    );
    _onOpen = onOpen;
    _ownsPlugin = initializeLocalNotifications;
    _onOtherResponse = onOtherNotificationResponse;
    // A background isolate never sees this call: it reads the stored copies.
    final prefs = SharedPreferencesAsync();
    await prefs.setString(_configKey, _config.toJson());
    await prefs.setBool(_ownsPluginKey, initializeLocalNotifications);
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

    // A tap that launched the app: on a push the SDK drew (when the app owns the plugin, it
    // passes that one on itself), or on one the OS drew.
    if (!_isLaunchHandled) {
      _isLaunchHandled = true;
      if (_ownsPlugin) {
        final launch = await plugin.getNotificationAppLaunchDetails();
        final response = launch?.notificationResponse;
        if (launch?.didNotificationLaunchApp == true && response != null) {
          _onResponse(response, isLaunch: true);
        }
      }
      final initial = await messaging.getInitialMessage();
      if (initial != null && !_onSystemTap(initial, isLaunch: true)) {
        onOtherInitialMessage?.call(initial);
      }
    }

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

  /// Whether an FCM message's data is an OptiKPI push (it has a tracking id or `optikpiKey`).
  static bool isOptikpiPush(Map<String, dynamic> data) =>
      PushPayload.isOptikpiPush(PushPayload.fromMessageData(data));

  /// Draws an OptiKPI push that arrived while the app is in the foreground, and reports its
  /// impression. False for any other message, which is left to the app. [init] listens for
  /// these; call it yourself only for messages you receive another way.
  static Future<bool> handleMessage(RemoteMessage message) async {
    if (!isOptikpiPush(message.data)) return false;
    final plugin = await _initPlugin(isForeground: true);
    await _draw(message, plugin, _config, _tracker ?? _newTracker(_config));
    return true;
  }

  /// Draws an OptiKPI data-only push that arrived in the background, and reports its impression.
  /// False for any other message, which is left to the app. A push with a `notification` block
  /// is drawn by the OS; its impression is reported when tapped.
  static Future<bool> handleBackgroundMessage(RemoteMessage message) async {
    if (!isOptikpiPush(message.data)) return false;
    if (message.notification != null) return true;
    final prefs = SharedPreferencesAsync();
    final config = PushConfig.fromJson(await prefs.getString(_configKey));
    _ownsPlugin = await prefs.getBool(_ownsPluginKey) ?? true;
    final plugin = await _initPlugin(isForeground: false);
    await _draw(message, plugin, config, _newTracker(config));
    return true;
  }

  /// For an app that initializes flutter_local_notifications itself
  /// (`initializeLocalNotifications: false`): pass every response from its
  /// `onDidReceiveNotificationResponse`, and the one in `getNotificationAppLaunchDetails` with
  /// [isLaunch] true. Handles a tap on a push the SDK drew and returns true; false for the app's
  /// own notifications.
  static bool handleNotificationResponse(NotificationResponse response, {bool isLaunch = false}) =>
      _onResponse(response, isLaunch: isLaunch);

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
    // An app that owns the plugin has initialized it in its own isolate; a background isolate
    // still needs it initialized to draw, without the tap callbacks, which stay the app's.
    if (!_ownsPlugin && isForeground) {
      _plugin = plugin;
      return plugin;
    }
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
      onDidReceiveNotificationResponse: _ownsPlugin ? (response) => _onResponse(response) : null,
      onDidReceiveBackgroundNotificationResponse: _ownsPlugin
          ? optikpiPushBackgroundResponse
          : null,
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

  /// A tap on a notification: handled when the SDK drew it, passed on to the app otherwise.
  static bool _onResponse(NotificationResponse response, {bool isLaunch = false}) {
    final data = PushNotifier.decodePayload(response.payload);
    if (data == null) {
      if (_ownsPlugin) _onOtherResponse?.call(response);
      return false;
    }
    _finishTap(
      handleTap(
        data: data,
        config: _config,
        tracker: _tracker ?? _newTracker(_config),
        buttonIndex: buttonIndexOf(response.actionId, PushNotifier.buttonActionPrefix),
      ),
      isLaunch: isLaunch,
    );
    return true;
  }

  /// A tap on a push the OS drew (the app was in the background). Other apps' and services'
  /// pushes are left to the app.
  /// False for another sender's push, which is left to the app.
  static bool _onSystemTap(RemoteMessage message, {bool isLaunch = false}) {
    final data = PushPayload.fromMessageData(message.data);
    if (!PushPayload.isOptikpiPush(data)) return false;
    _finishTap(
      handleTap(data: data, config: _config, tracker: _tracker ?? _newTracker(_config)),
      isLaunch: isLaunch,
    );
    return true;
  }

  /// Opens the target first; the reports go out alongside and never hold it up.
  static void _finishTap(TapResult result, {required bool isLaunch}) {
    _open(result.target, isLaunch: isLaunch);
    unawaited(result.reports.catchError((Object error) => pushWarn('Report failed: $error')));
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
