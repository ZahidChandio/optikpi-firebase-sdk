package com.optikpi.push;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Reports impression and click to the app's tracking URL, once per push and status (remembered
 * across restarts). Runs on its own thread.
 */
final class PushTracker {
  static final String IMPRESSION = "impression";
  static final String CLICK = "click";

  private static final String PREFS = "optikpi_push_tracking";
  private static final int TIMEOUT_MS = 10_000;
  private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

  private PushTracker() {}

  /** Queues the report; the returned Future completes when it's sent (null: nothing to send). */
  @Nullable
  static Future<?> track(@NonNull Context context, @NonNull Map<String, String> data, @NonNull String status) {
    String trackingId = PushPayload.trackingId(data);
    OptikpiPush.Config config = OptikpiPush.config();
    if (trackingId == null || config.trackUrl == null) return null;
    // One thread, in order: an impression is sent before the click of the same tap.
    return EXECUTOR.submit(() -> send(context, config, data, trackingId, status));
  }

  private static void send(
      Context context, OptikpiPush.Config config, Map<String, String> data, String trackingId, String status) {
    SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    String key = status + "_" + trackingId;
    if (prefs.contains(key)) return;

    HttpURLConnection connection = null;
    try {
      JSONObject body = new JSONObject()
          .put("trackingId", trackingId)
          .put("status", status)
          .put("platform", "android");
      connection = (HttpURLConnection) new URL(config.trackUrl).openConnection();
      connection.setRequestMethod("POST");
      connection.setConnectTimeout(TIMEOUT_MS);
      connection.setReadTimeout(TIMEOUT_MS);
      connection.setDoOutput(true);
      connection.setRequestProperty("Content-Type", "application/json");
      if (config.trackingHeaders != null) {
        for (Map.Entry<String, String> header : config.trackingHeaders.headers(data).entrySet()) {
          connection.setRequestProperty(header.getKey(), header.getValue());
        }
      }
      try (OutputStream out = connection.getOutputStream()) {
        out.write(body.toString().getBytes(StandardCharsets.UTF_8));
      }
      int code = connection.getResponseCode();
      if (code >= 200 && code < 300) {
        prefs.edit().putBoolean(key, true).apply();
      } else {
        Log.w(OptikpiPush.TAG, status + " tracking failed: HTTP " + code);
      }
    } catch (Exception e) {
      Log.w(OptikpiPush.TAG, status + " tracking error: " + e.getMessage());
    } finally {
      if (connection != null) connection.disconnect();
    }
  }
}
