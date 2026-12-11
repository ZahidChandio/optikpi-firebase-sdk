package com.optikpi.push;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import androidx.core.app.NotificationManagerCompat;

/** A `dismiss` button: closes the notification without opening the app. Not a click. */
public final class DismissReceiver extends BroadcastReceiver {
  static final String EXTRA_NOTIFICATION_ID = "optikpi_push_notification_id";

  static PendingIntent intent(Context context, int notificationId) {
    Intent intent = new Intent(context, DismissReceiver.class)
        .setData(PushNotifier.intentId(notificationId, -2))
        .putExtra(EXTRA_NOTIFICATION_ID, notificationId);
    return PendingIntent.getBroadcast(
        context, notificationId, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  @Override
  public void onReceive(Context context, Intent intent) {
    NotificationManagerCompat.from(context)
        .cancel(PushNotifier.TAG, intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1));
  }
}
