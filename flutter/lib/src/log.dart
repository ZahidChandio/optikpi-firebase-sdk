import 'package:flutter/foundation.dart';

/// Set through `OptikpiPush.debug`.
bool pushDebugLogging = false;

/// What the SDK does (pushes, taps, reports). Off by default.
void pushLog(String message) {
  if (pushDebugLogging) debugPrint('[OptikpiPush] $message');
}

/// Something the app should know about (a failed report, a target nobody opens). Always shown.
void pushWarn(String message) => debugPrint('[OptikpiPush] $message');
