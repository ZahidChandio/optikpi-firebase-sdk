package com.optikpi.push;

import androidx.annotation.NonNull;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

/**
 * Receives FCM messages: foreground ones, and data-only ones in any state. (A push with a
 * `notification` block in the background is drawn by Android; its tap reaches
 * {@link OptikpiPush#handleIntent}.)
 */
public class OptikpiPushMessagingService extends FirebaseMessagingService {
  @Override
  public void onMessageReceived(@NonNull RemoteMessage message) {
    OptikpiPush.handleMessage(this, message);
  }

  @Override
  public void onNewToken(@NonNull String token) {
    OptikpiPush.handleNewToken(token);
  }
}
