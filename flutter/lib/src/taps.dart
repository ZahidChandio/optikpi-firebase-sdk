import 'dart:async';

import 'config.dart';
import 'log.dart';
import 'payload.dart';
import 'tracker.dart';

/// Opens a push's target: a path of your app (e.g. `/wallet/deposit`) or an http(s) URL.
typedef PushOpenHandler = FutureOr<void> Function(String target);

/// Handles a tap on a push: reports it and returns where it leads (null: just opens the app).
///
/// [buttonIndex] is the tapped button's index in `data.buttons`, or null for the push itself.
/// The impression is reported too, since a push the OS drew never reached the SDK (OptiKPI
/// counts it once, so a push the SDK drew isn't counted twice). A dismiss button is not a
/// click.
Future<String?> handleTap({
  required Map<String, String> data,
  required PushConfig config,
  required PushTracker tracker,
  int? buttonIndex,
}) async {
  pushLog('push tapped, button $buttonIndex, trackingId ${PushPayload.trackingId(data)}');
  final reports = <Future<void>>[tracker.track(data, PushTracker.impression)];
  String? target;
  if (buttonIndex != null) {
    final buttons = PushPayload.buttons(data);
    if (buttonIndex < 0 || buttonIndex >= buttons.length) {
      await Future.wait(reports);
      return null;
    }
    final button = buttons[buttonIndex];
    if (button.isDismiss) {
      await Future.wait(reports);
      return null;
    }
    target = PushPayload.buttonTarget(
      button,
      appLinks: config.appLinks,
      customActionRoutes: config.customActionRoutes,
    );
    reports.add(tracker.track(data, PushTracker.click));
  } else {
    target = PushPayload.tapTarget(data);
    if (PushPayload.shouldTrackTapClick(data)) reports.add(tracker.track(data, PushTracker.click));
  }
  await Future.wait(reports);
  return target;
}

/// The button index in a notification action id (`optikpi_button_<index>`), or null.
int? buttonIndexOf(String? actionId, String prefix) {
  if (actionId == null || !actionId.startsWith(prefix)) return null;
  return int.tryParse(actionId.substring(prefix.length));
}
