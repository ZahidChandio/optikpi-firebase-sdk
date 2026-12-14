package com.optikpi.push;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationManagerCompat;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.RemoteMessage;

import org.json.JSONObject;

import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * OptiKPI push for Java Android apps: draws OptiKPI pushes (text, picture, banner, action
 * buttons), routes taps, and reports impression and click. Call {@link #init} in
 * {@code Application.onCreate}. See the README.
 */
public final class OptikpiPush {
  /** Kept equal to java-android/CHANGELOG.md and the release tag (`java-android-v…`, see VersionTest). */
  public static final String VERSION = "0.1.0";
  static final String TAG = "OptikpiPush";
  static final String EXTRA_PAYLOAD = "optikpi_push_payload";
  static final String EXTRA_BUTTON_INDEX = "optikpi_push_button";
  /** After the images' 12s, this keeps handling a message inside Android's ~20s. */
  private static final long IMPRESSION_WAIT_MS = 5_000;

  /** Opens a push's target: a path of your app (e.g. "/wallet/deposit") or an http(s) URL. */
  public interface OpenListener {
    void onOpen(@NonNull Activity activity, @NonNull String target);
  }

  /** Called when Firebase issues a new token: send it to your server. */
  public interface TokenListener {
    void onNewToken(@NonNull String token);
  }

  /**
   * Headers for the tracking call, e.g. your environment header. Runs off the main thread. A
   * report sent again after a failure has only {@code trackingId} in {@code pushData}.
   */
  public interface TrackingHeaders {
    @NonNull
    Map<String, String> headers(@NonNull Map<String, String> pushData);
  }

  public static final class Config {
    @Nullable final String trackUrl;
    @DrawableRes final int smallIcon;
    @Nullable final Class<? extends Activity> launchActivity;
    final Map<String, String> appLinks;
    final Map<String, String> customActionRoutes;
    @Nullable final OpenListener openListener;
    @Nullable final TokenListener tokenListener;
    @Nullable final TrackingHeaders trackingHeaders;
    final List<String> reportFields;

    private Config(Builder builder) {
      trackUrl = builder.trackUrl;
      smallIcon = builder.smallIcon;
      launchActivity = builder.launchActivity;
      appLinks = Collections.unmodifiableMap(new HashMap<>(builder.appLinks));
      customActionRoutes = Collections.unmodifiableMap(new HashMap<>(builder.customActionRoutes));
      openListener = builder.openListener;
      tokenListener = builder.tokenListener;
      trackingHeaders = builder.trackingHeaders;
      reportFields = Collections.unmodifiableList(new java.util.ArrayList<>(builder.reportFields));
    }

    public static final class Builder {
      private String trackUrl;
      private int smallIcon;
      private Class<? extends Activity> launchActivity;
      private Map<String, String> appLinks = Collections.emptyMap();
      private Map<String, String> customActionRoutes = Collections.emptyMap();
      private OpenListener openListener;
      private TokenListener tokenListener;
      private TrackingHeaders trackingHeaders;
      private List<String> reportFields = Collections.emptyList();

      /** Your server's tracking endpoint; it forwards to OptiKPI with your ingest token. */
      public Builder trackUrl(@Nullable String url) { trackUrl = url; return this; }
      /** Status-bar icon (white on transparent). Defaults to the app icon. */
      public Builder smallIcon(@DrawableRes int icon) { smallIcon = icon; return this; }
      /** The activity a tap opens; it must call {@link #handleIntent}. Defaults to the launcher. */
      public Builder launchActivity(@Nullable Class<? extends Activity> activity) { launchActivity = activity; return this; }
      /** `app://<name>` button links → paths, e.g. "deposit" → "/wallet/deposit". */
      public Builder appLinks(@NonNull Map<String, String> links) { appLinks = links; return this; }
      /** Custom button action types → paths, e.g. "wallet" → "/wallet". */
      public Builder customActionRoutes(@NonNull Map<String, String> routes) { customActionRoutes = routes; return this; }
      /** Opens targets; without it http(s) URLs open in the browser and paths are ignored. */
      public Builder onOpen(@Nullable OpenListener listener) { openListener = listener; return this; }
      public Builder onNewToken(@Nullable TokenListener listener) { tokenListener = listener; return this; }
      public Builder trackingHeaders(@Nullable TrackingHeaders headers) { trackingHeaders = headers; return this; }
      /**
       * Push data keys copied into each report's body, e.g. "environment", so a report goes where
       * its push came from. Kept with reports that wait for a resend.
       */
      public Builder reportFields(@NonNull List<String> keys) { reportFields = keys; return this; }

      @NonNull
      public Config build() { return new Config(this); }
    }
  }

  @Nullable private static volatile Config config;
  private static volatile boolean isDebug;

  /** Tracking-id keys, left out of a test push so nothing is reported for it. */
  private static final String[] TRACKING_KEYS = {
      "analyticsLabel", "analytics_label", "google.analytics.label", "gcm.analytics_label",
      "trackingId", "notification_id"};

  private OptikpiPush() {}

  /** Call in {@code Application.onCreate}: pushes can arrive before any activity starts. */
  public static void init(@NonNull Context context, @NonNull Config pushConfig) {
    config = pushConfig;
    Context appContext = context.getApplicationContext();
    PushNotifier.ensureChannel(appContext);
    // Reports that failed earlier (no network, server down) are sent again.
    PushTracker.flush(appContext);
    debug("init " + VERSION + ", trackUrl " + pushConfig.trackUrl);
  }

  /** Logs what the SDK does (pushes, taps, reports) with the tag {@value #TAG}. Off by default. */
  public static void setDebug(boolean value) {
    isDebug = value;
  }

  public static boolean isDebug() {
    return isDebug;
  }

  static void debug(@NonNull String message) {
    if (isDebug) Log.d(TAG, message);
  }

  /**
   * Call on logout. Deletes the player's FCM token, so it stops receiving pushes; your server
   * should clear the stored token too. Firebase makes a new token later and passes it to
   * {@code onNewToken}: send it to your server only while a player is logged in. The callback
   * gets true once the token is deleted (on the main thread).
   */
  public static void logout(@Nullable LogoutCallback callback) {
    try {
      FirebaseMessaging.getInstance().deleteToken().addOnCompleteListener(task -> {
        debug("logout: token deleted " + task.isSuccessful());
        if (callback != null) callback.onLogout(task.isSuccessful());
      });
    } catch (Exception e) {
      Log.w(TAG, "FCM token not deleted: " + e.getMessage());
      if (callback != null) callback.onLogout(false);
    }
  }

  public interface LogoutCallback {
    void onLogout(boolean isTokenDeleted);
  }

  /**
   * Draws a push from sample FCM data (the fields in contract/push-payload.md, e.g. title, body,
   * imageUrl, bannerImageUrl, buttons, url) without Firebase or OptiKPI, to check how it looks
   * and where its tap and buttons go. Nothing is reported. Runs in the background.
   */
  public static void showTest(@NonNull Context context, @NonNull Map<String, String> data) {
    Context appContext = context.getApplicationContext();
    Map<String, String> testData = new HashMap<>(data);
    for (String key : TRACKING_KEYS) testData.remove(key);
    new Thread(() -> {
      boolean isShown = PushNotifier.show(appContext, PushPayload.title(testData),
          PushPayload.body(testData), PushPayload.imageUrl(testData), testData, () -> {});
      if (!isShown) Log.w(TAG, "Test push not shown: notifications are off or not allowed, or its timer has ended");
    }, "optikpi-push-test").start();
  }

  @NonNull
  static Config config() {
    Config current = config;
    return current != null ? current : new Config.Builder().build();
  }

  /** The player's FCM token, or null when Firebase isn't set up or has no token yet. */
  public static void getToken(@NonNull TokenCallback callback) {
    try {
      FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task ->
          callback.onToken(task.isSuccessful() ? task.getResult() : null));
    } catch (Exception e) {
      Log.w(TAG, "FCM token unavailable: " + e.getMessage());
      callback.onToken(null);
    }
  }

  public interface TokenCallback {
    void onToken(@Nullable String token);
  }

  /**
   * For apps with their own FirebaseMessagingService: call from its onMessageReceived.
   * Draws an OptiKPI push and, once it's shown, tracks its impression. Blocking, up to ~17s
   * (images, then the impression): call it there only. Returns false, without doing anything,
   * for a push that isn't OptiKPI's (no tracking id or {@code optikpiKey}): handle that one
   * yourself.
   */
  public static boolean handleMessage(@NonNull Context context, @NonNull RemoteMessage message) {
    Context appContext = context.getApplicationContext();
    Map<String, String> data = new HashMap<>(message.getData());
    if (!PushPayload.isOptikpiPush(data)) return false;
    RemoteMessage.Notification notification = message.getNotification();
    String title = notification != null && notification.getTitle() != null
        ? notification.getTitle() : PushPayload.title(data);
    String body = notification != null && notification.getBody() != null
        ? notification.getBody() : PushPayload.body(data);
    debug("push received, trackingId " + PushPayload.trackingId(data));
    if (body == null && title == null) return true;
    if (!SeenMessages.isFirstDelivery(appContext, message.getMessageId(), System.currentTimeMillis())) {
      debug("push " + message.getMessageId() + " already drawn: FCM delivered it twice");
      return true;
    }

    String imageUrl = PushPayload.imageUrl(data);
    if (imageUrl == null && notification != null && notification.getImageUrl() != null) {
      imageUrl = notification.getImageUrl().toString();
    }
    // Only a push the player can see counts as an impression. It's sent as soon as the push is
    // posted, alongside the image downloads.
    AtomicReference<Future<?>> impression = new AtomicReference<>();
    PushNotifier.show(appContext, title, body, imageUrl, data,
        () -> impression.set(PushTracker.track(appContext, data, PushTracker.IMPRESSION)));
    // Android may end the process once this callback returns: let the report finish first.
    Future<?> pending = impression.get();
    if (pending != null) {
      try {
        pending.get(IMPRESSION_WAIT_MS, TimeUnit.MILLISECONDS);
      } catch (Exception e) {
        Log.w(TAG, "Impression still sending when the message handling ended");
      }
    }
    return true;
  }

  /** For apps with their own FirebaseMessagingService: call from its onNewToken. */
  public static void handleNewToken(@NonNull String token) {
    TokenListener listener = config().tokenListener;
    if (listener != null && !token.isEmpty()) listener.onNewToken(token);
  }

  /**
   * Call from the launch activity's onCreate (with getIntent(), only when savedInstanceState is
   * null) and onNewIntent (with its intent, after setIntent). Returns true when the intent was
   * an OptiKPI push tap (then handled: its target opened, then tracked).
   *
   * <p>Any app can start the launch activity, so only a tap on a notification this SDK drew
   * (it carries a per-install secret) may open a URL. A tap on a push Android drew itself in the
   * background can't carry the secret: it opens only paths inside the app.
   */
  public static boolean handleIntent(@NonNull Activity activity, @Nullable Intent intent) {
    // Reopened from recent apps, Android hands back the intent the tap already used.
    if (intent == null || (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) {
      return false;
    }
    Context appContext = activity.getApplicationContext();
    boolean isDrawnBySdk = intent.hasExtra(EXTRA_PAYLOAD);
    String secret = intent.getStringExtra(LaunchSecret.EXTRA);
    intent.removeExtra(LaunchSecret.EXTRA);
    if (isDrawnBySdk && !LaunchSecret.matches(appContext, secret)) {
      intent.removeExtra(EXTRA_PAYLOAD);
      intent.removeExtra(EXTRA_BUTTON_INDEX);
      intent.removeExtra(DismissReceiver.EXTRA_NOTIFICATION_ID);
      Log.w(TAG, "Ignored a launch intent with push data that this SDK didn't create");
      return false;
    }
    Map<String, String> data = consumePushData(intent);
    if (data == null) return false;
    int buttonIndex = isDrawnBySdk ? intent.getIntExtra(EXTRA_BUTTON_INDEX, -1) : -1;
    int notificationId = isDrawnBySdk ? intent.getIntExtra(DismissReceiver.EXTRA_NOTIFICATION_ID, -1) : -1;
    intent.removeExtra(EXTRA_BUTTON_INDEX);
    intent.removeExtra(DismissReceiver.EXTRA_NOTIFICATION_ID);
    // The SDK's own data URI (PushNotifier.intentId) isn't a link for the app to open.
    if (intent.getData() != null && PushNotifier.INTENT_SCHEME.equals(intent.getData().getScheme())) {
      intent.setData(null);
    }

    // Android closes a notification on a tap of its body (auto-cancel), not of its buttons.
    if (notificationId != -1) NotificationManagerCompat.from(appContext).cancel(PushNotifier.TAG, notificationId);

    debug("push tapped, button " + buttonIndex + ", trackingId " + PushPayload.trackingId(data));
    Config current = config();
    String target;
    boolean isClick;
    if (buttonIndex >= 0) {
      List<PushPayload.Button> buttons = PushPayload.buttons(data);
      if (buttonIndex >= buttons.size()) return true;
      target = PushPayload.buttonTarget(
          buttons.get(buttonIndex), current.appLinks, current.customActionRoutes);
      isClick = true;
    } else {
      target = PushPayload.tapTarget(data);
      isClick = PushPayload.shouldTrackTapClick(data);
    }
    if (target != null && !isDrawnBySdk && !PushPayload.isAppPath(target)) {
      debug("not opening " + target + ": a tap on a push Android drew opens only app paths");
      target = null;
    }
    // Open first: the reports go out in the background and never hold up the tap.
    if (target != null) open(activity, target, current.openListener);
    // A push Android drew itself never reached handleMessage: record its impression now.
    PushTracker.track(appContext, data, PushTracker.IMPRESSION);
    if (isClick) PushTracker.track(appContext, data, PushTracker.CLICK);
    return true;
  }

  private static void open(@NonNull Activity activity, @NonNull String target, @Nullable OpenListener listener) {
    if (listener != null) {
      listener.onOpen(activity, target);
      return;
    }
    if (!PushPayload.isWebUrl(target)) {
      Log.w(TAG, "No onOpen listener for app path " + target);
      return;
    }
    try {
      activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(target)));
    } catch (Exception e) {
      Log.w(TAG, "Unable to open " + target + ": " + e.getMessage());
    }
  }

  /**
   * The push data in a launch intent, or null when it isn't an OptiKPI push tap. Extras are
   * removed, so a rotation or re-delivery doesn't handle the tap twice.
   */
  @Nullable
  private static Map<String, String> consumePushData(@NonNull Intent intent) {
    Bundle extras = intent.getExtras();
    if (extras == null) return null;

    Map<String, String> data = new HashMap<>();
    String payload = extras.getString(EXTRA_PAYLOAD);
    if (payload != null) {
      try {
        JSONObject json = new JSONObject(payload);
        for (Iterator<String> keys = json.keys(); keys.hasNext(); ) {
          String key = keys.next();
          data.put(key, json.optString(key));
        }
      } catch (Exception e) {
        Log.w(TAG, "Invalid push payload: " + e.getMessage());
      }
      intent.removeExtra(EXTRA_PAYLOAD);
      return data;
    }
    if (!extras.containsKey("google.message_id") && !extras.containsKey("google.sent_time")) {
      return null;
    }
    // A notification Android drew while the app was in the background: data keys are extras.
    for (String key : extras.keySet()) {
      Object value = extras.get(key);
      if (value instanceof String && !key.startsWith("google.") && !key.startsWith("gcm.")
          && !key.equals("from") && !key.equals("collapse_key")) {
        data.put(key, (String) value);
      }
    }
    // Another sender's push is the app's to handle: its extras stay.
    if (!PushPayload.isOptikpiPush(data)) return null;
    intent.replaceExtras((Bundle) null);
    return data;
  }
}
