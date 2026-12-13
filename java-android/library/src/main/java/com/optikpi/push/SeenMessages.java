package com.optikpi.push;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * FCM can deliver one message twice (a retry after a lost acknowledgement). The SDK remembers the
 * ids of the messages it drew, so a second delivery isn't drawn again as a second notification.
 */
final class SeenMessages {
  private static final String PREFS = "optikpi_push_seen";
  /** FCM keeps a message for up to 28 days, but retries of one message come within hours. */
  static final long KEEP_MS = 3L * 24 * 60 * 60 * 1000;
  static final int MAX_ENTRIES = 200;

  private SeenMessages() {}

  /** True the first time this message id is seen (or when it has none); records it. */
  static synchronized boolean isFirstDelivery(
      @NonNull Context context, @Nullable String messageId, long now) {
    if (messageId == null || messageId.isEmpty()) return true;
    SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    Map<String, ?> seen = prefs.getAll();
    if (seen.get(messageId) instanceof Long && now - (Long) seen.get(messageId) <= KEEP_MS) {
      return false;
    }
    SharedPreferences.Editor editor = prefs.edit();
    for (String key : toForget(seen, now)) editor.remove(key);
    editor.putLong(messageId, now).apply();
    return true;
  }

  /** Entries to drop before one more is added: the expired ones, then the oldest over the cap. */
  @NonNull
  static List<String> toForget(@NonNull Map<String, ?> seen, long now) {
    List<String> forget = new ArrayList<>();
    List<Map.Entry<String, Long>> kept = new ArrayList<>();
    for (Map.Entry<String, ?> entry : seen.entrySet()) {
      Object value = entry.getValue();
      if (value instanceof Long && now - (Long) value <= KEEP_MS) {
        kept.add(new java.util.AbstractMap.SimpleEntry<>(entry.getKey(), (Long) value));
      } else {
        forget.add(entry.getKey());
      }
    }
    kept.sort((a, b) -> Long.compare(a.getValue(), b.getValue()));
    for (int i = 0; i < kept.size() - (MAX_ENTRIES - 1); i++) forget.add(kept.get(i).getKey());
    return forget;
  }
}
