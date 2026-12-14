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
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Reports impression and click to the app's tracking URL, once per push and status (remembered
 * across restarts). Runs on its own thread. A report that fails is kept and sent again after the
 * next report that gets through, or at the next {@link OptikpiPush#init}; OptiKPI counts each trackingId + status
 * once, so a resend is safe.
 */
final class PushTracker {
  static final String IMPRESSION = "impression";
  static final String CLICK = "click";

  private static final String PREFS = "optikpi_push_tracking";
  private static final String PENDING_PREFS = "optikpi_push_pending";
  private static final int TIMEOUT_MS = 10_000;
  /** A kept report is dropped after this many failed sends, or when this many are waiting. */
  static final int MAX_ATTEMPTS = 10;
  static final int MAX_PENDING = 100;
  /**
   * How long a sent report is remembered, so a re-delivered push isn't reported twice. OptiKPI
   * dedupes too; this only keeps the list from growing forever.
   */
  static final long SENT_KEEP_MS = 30L * 24 * 60 * 60 * 1000;
  private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();

  private PushTracker() {}

  /** Queues the report; the returned Future completes when it's sent (null: nothing to send). */
  @Nullable
  static Future<?> track(@NonNull Context context, @NonNull Map<String, String> data, @NonNull String status) {
    String trackingId = PushPayload.trackingId(data);
    OptikpiPush.Config config = OptikpiPush.config();
    if (trackingId == null || config.trackUrl == null) return null;
    Context appContext = context.getApplicationContext();
    // One thread, in order: an impression is sent before the click of the same tap. The new
    // report goes first (Android may end the process soon after a push is handled). When it
    // gets through, the kept ones follow; while the endpoint is down they wait, rather than
    // each new report retrying all of them.
    return EXECUTOR.submit(() -> {
      Map<String, String> fields = reportedFields(data, config.reportFields);
      if (deliver(appContext, config, data, fields, trackingId, status, 1)) {
        sendPending(appContext, config, status + "_" + trackingId);
      }
    });
  }

  /** Sends the reports kept after a failure, and forgets sent reports older than 30 days. */
  static void flush(@NonNull Context context) {
    Context appContext = context.getApplicationContext();
    EXECUTOR.submit(() -> forgetOldSent(appContext, System.currentTimeMillis()));
    OptikpiPush.Config config = OptikpiPush.config();
    if (config.trackUrl == null) return;
    EXECUTOR.submit(() -> sendPending(appContext, config, null));
  }

  private static void forgetOldSent(Context context, long now) {
    SharedPreferences sent = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    SharedPreferences.Editor editor = sent.edit();
    boolean isChanged = false;
    for (Map.Entry<String, ?> entry : sent.getAll().entrySet()) {
      if (isExpired(entry.getValue(), now)) {
        editor.remove(entry.getKey());
        isChanged = true;
      }
    }
    if (isChanged) editor.apply();
  }

  /** A sent-report entry holds its send time; anything else is from an older build. */
  static boolean isExpired(@Nullable Object sentAt, long now) {
    return !(sentAt instanceof Long) || now - (Long) sentAt > SENT_KEEP_MS;
  }

  /**
   * True when the report is sent (now or earlier). It's kept before the send and removed once
   * sent, so Android ending the process mid-send doesn't lose it. A kept report holds only the
   * tracking id, status, attempts and the push's {@code reportFields}, never its text or links.
   */
  private static boolean deliver(Context context, OptikpiPush.Config config, Map<String, String> data,
      Map<String, String> fields, String trackingId, String status, int attempt) {
    SharedPreferences sent = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    SharedPreferences pending = context.getSharedPreferences(PENDING_PREFS, Context.MODE_PRIVATE);
    String key = status + "_" + trackingId;
    if (sent.contains(key)) {
      pending.edit().remove(key).apply();
      return true;
    }
    boolean isKept = pending.contains(key) || pending.getAll().size() < MAX_PENDING;
    if (isKept) {
      try {
        pending.edit().putString(key, pendingEntry(trackingId, status, attempt, fields)).commit();
      } catch (Exception e) {
        Log.w(OptikpiPush.TAG, "Unable to keep a report: " + e.getMessage());
      }
    }
    if (send(config, data, fields, trackingId, status)) {
      sent.edit().putLong(key, System.currentTimeMillis()).apply();
      pending.edit().remove(key).apply();
      OptikpiPush.debug(status + " sent for " + trackingId);
      return true;
    }
    if (!isKept || attempt >= MAX_ATTEMPTS) {
      pending.edit().remove(key).apply();
      Log.w(OptikpiPush.TAG, status + " for " + trackingId + " dropped after " + attempt + " tries");
    }
    return false;
  }

  /** What's kept of a report: `{"trackingId", "status", "attempts"}`, plus `fields` when any. */
  static String pendingEntry(String trackingId, String status, int attempts, Map<String, String> fields)
      throws org.json.JSONException {
    JSONObject entry = new JSONObject()
        .put("trackingId", trackingId)
        .put("status", status)
        .put("attempts", attempts);
    if (!fields.isEmpty()) entry.put("fields", new JSONObject(fields));
    return entry.toString();
  }

  /** The push's {@code keys} that hold text, sent in the report as they were in the push. */
  static Map<String, String> reportedFields(Map<String, String> data, List<String> keys) {
    Map<String, String> fields = new HashMap<>();
    for (String key : keys) {
      String value = data.get(key);
      if (value != null && !value.isEmpty()) fields.put(key, value);
    }
    return fields;
  }

  private static void sendPending(Context context, OptikpiPush.Config config, @Nullable String skipKey) {
    SharedPreferences pending = context.getSharedPreferences(PENDING_PREFS, Context.MODE_PRIVATE);
    for (Map.Entry<String, ?> stored : new HashMap<>(pending.getAll()).entrySet()) {
      if (stored.getKey().equals(skipKey)) continue;
      try {
        JSONObject entry = new JSONObject(String.valueOf(stored.getValue()));
        String trackingId = entry.optString("trackingId", "").trim();
        int attempts = entry.optInt("attempts", entry.optInt("attempt", 1));
        // Kept by an older build, with the whole push: only its tracking id is used.
        JSONObject oldData = entry.optJSONObject("data");
        if (trackingId.isEmpty() && oldData != null) {
          Map<String, String> data = new HashMap<>();
          for (Iterator<String> keys = oldData.keys(); keys.hasNext(); ) {
            String key = keys.next();
            data.put(key, oldData.optString(key));
          }
          String id = PushPayload.trackingId(data);
          trackingId = id == null ? "" : id;
        }
        if (trackingId.isEmpty()) {
          pending.edit().remove(stored.getKey()).apply();
          continue;
        }
        if (oldData != null) pending.edit().remove(stored.getKey()).apply();
        // A resend no longer has the push: trackingHeaders gets just its tracking id and kept fields.
        Map<String, String> fields = new HashMap<>();
        JSONObject kept = entry.optJSONObject("fields");
        if (kept != null) {
          for (Iterator<String> keys = kept.keys(); keys.hasNext(); ) {
            String key = keys.next();
            Object value = kept.opt(key);
            if (value instanceof String) fields.put(key, (String) value);
          }
        }
        Map<String, String> data = new HashMap<>(fields);
        data.put("trackingId", trackingId);
        // The endpoint is down again: the rest wait for the next report or init.
        if (!deliver(context, config, data, fields, trackingId, entry.getString("status"), attempts + 1)) {
          return;
        }
      } catch (Exception e) {
        pending.edit().remove(stored.getKey()).apply();
      }
    }
  }

  /** True on a 2xx answer. */
  private static boolean send(OptikpiPush.Config config, Map<String, String> data,
      Map<String, String> fields, String trackingId, String status) {
    HttpURLConnection connection = null;
    try {
      JSONObject body = new JSONObject(fields)
          .put("trackingId", trackingId)
          .put("status", status)
          .put("platform", "android");
      connection = (HttpURLConnection) new URL(config.trackUrl).openConnection();
      connection.setRequestMethod("POST");
      connection.setConnectTimeout(TIMEOUT_MS);
      connection.setReadTimeout(TIMEOUT_MS);
      connection.setDoOutput(true);
      connection.setRequestProperty("Content-Type", "application/json");
      connection.setRequestProperty("x-sdk-version", "optikpi_push-java-android/" + OptikpiPush.VERSION);
      if (config.trackingHeaders != null) {
        for (Map.Entry<String, String> header : config.trackingHeaders.headers(data).entrySet()) {
          connection.setRequestProperty(header.getKey(), header.getValue());
        }
      }
      try (OutputStream out = connection.getOutputStream()) {
        out.write(body.toString().getBytes(StandardCharsets.UTF_8));
      }
      int code = connection.getResponseCode();
      if (code >= 200 && code < 300) return true;
      Log.w(OptikpiPush.TAG, status + " tracking failed: HTTP " + code);
    } catch (Exception e) {
      Log.w(OptikpiPush.TAG, status + " tracking error: " + e.getMessage());
    } finally {
      if (connection != null) connection.disconnect();
    }
    return false;
  }
}
