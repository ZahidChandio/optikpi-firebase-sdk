package com.optikpi.push;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * A random secret made once per install. The SDK puts it in the intents of the notifications it
 * draws and checks it in {@link OptikpiPush#handleIntent}, so another app that starts the launch
 * activity with a made-up push can't make the app open a URL of its choice.
 */
final class LaunchSecret {
  static final String EXTRA = "optikpi_push_secret";
  private static final String PREFS = "optikpi_push_secret";
  private static final String KEY = "secret";

  @Nullable private static volatile String cached;

  private LaunchSecret() {}

  @NonNull
  static synchronized String get(@NonNull Context context) {
    String current = cached;
    if (current != null) return current;
    SharedPreferences prefs = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    current = prefs.getString(KEY, null);
    if (current == null) {
      byte[] bytes = new byte[32];
      new SecureRandom().nextBytes(bytes);
      current = Base64.encodeToString(bytes, Base64.NO_WRAP);
      prefs.edit().putString(KEY, current).commit();
    }
    cached = current;
    return current;
  }

  /** True when {@code given} is this install's secret (compared in constant time). */
  static boolean matches(@NonNull Context context, @Nullable String given) {
    if (given == null) return false;
    return MessageDigest.isEqual(
        get(context).getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8));
  }
}
