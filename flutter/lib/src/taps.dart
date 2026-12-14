import 'dart:async';

import 'config.dart';
import 'log.dart';
import 'payload.dart';
import 'tracker.dart';

/// Opens a push's target: a path of your app (e.g. `/wallet/deposit`) or an http(s) URL.
typedef PushOpenHandler = FutureOr<void> Function(String target);

/// What a tap on a push leads to: its [target] (null: just opens the app) and its [reports].
final class TapResult {
  const TapResult(this.target, this.reports);

  final String? target;

  /// Completes once the impression and click are sent or kept for later. Open [target] first:
  /// the reports never hold up the tap.
  final Future<void> reports;
}

/// Handles a tap on a push: starts its reports and returns where it leads.
///
/// [buttonIndex] is the tapped button's index in `data.buttons`, or null for the push itself.
/// The impression is reported too, since a push the OS drew never reached the SDK (OptiKPI
/// counts it once, so a push the SDK drew isn't counted twice). A dismiss button is not a
/// click.
TapResult handleTap({
  required Map<String, String> data,
  required PushConfig config,
  required PushTracker tracker,
  int? buttonIndex,
}) {
  pushLog('push tapped, button $buttonIndex, trackingId ${PushPayload.trackingId(data)}');
  String? target;
  var isClick = false;
  if (buttonIndex != null) {
    final buttons = PushPayload.buttons(data);
    if (buttonIndex >= 0 && buttonIndex < buttons.length && !buttons[buttonIndex].isDismiss) {
      target = PushPayload.buttonTarget(
        buttons[buttonIndex],
        appLinks: config.appLinks,
        customActionRoutes: config.customActionRoutes,
      );
      isClick = true;
    }
  } else {
    target = PushPayload.tapTarget(data);
    isClick = PushPayload.shouldTrackTapClick(data);
  }
  final reports = Future.wait([
    tracker.track(data, PushTracker.impression),
    if (isClick) tracker.track(data, PushTracker.click),
  ]);
  return TapResult(target, reports);
}

/// The button index in a notification action id (`optikpi_button_<index>`), or null.
int? buttonIndexOf(String? actionId, String prefix) {
  if (actionId == null || !actionId.startsWith(prefix)) return null;
  return int.tryParse(actionId.substring(prefix.length));
}
