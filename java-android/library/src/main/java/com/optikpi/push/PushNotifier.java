package com.optikpi.push;

import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import com.optikpi.push.rich.RichPush;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Draws a push on channel {@link #CHANNEL_ID}, with its picture, banner and buttons. */
final class PushNotifier {
  static final String CHANNEL_ID = "optikpi_push";
  /** Every SDK notification carries this tag, so its ids never clash with the app's own. */
  static final String TAG = "optikpi_push";

  /** The picture is drawn as a ~48dp icon: 256px covers xxxhdpi. */
  private static final int MAX_ICON_SIDE = 256;
  /** The banner fills the expanded notification's width. */
  private static final int MAX_BANNER_SIDE = 1024;
  /** Both images together; well inside the ~20s Android gives a service to handle an FCM message. */
  static final int IMAGE_DEADLINE_MS = 12_000;
  /** setProgress resolution. */
  private static final int PROGRESS_SCALE = 1000;
  /** Big enough for a ~1MB banner; anything larger is skipped. */
  private static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;

  private static final ExecutorService IMAGE_EXECUTOR = Executors.newCachedThreadPool();
  private static final String PREFS = "optikpi_push";
  private static final String KEY_LAST_ID = "last_notification_id";

  private PushNotifier() {}

  static void ensureChannel(@NonNull Context context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
    NotificationManager manager = context.getSystemService(NotificationManager.class);
    if (manager == null) return;
    NotificationChannel channel = new NotificationChannel(
        CHANNEL_ID,
        context.getString(R.string.optikpi_push_channel_name),
        NotificationManager.IMPORTANCE_HIGH);
    channel.setDescription(context.getString(R.string.optikpi_push_channel_description));
    manager.createNotificationChannel(channel);
  }

  /**
   * Posts the push, then adds its picture and banner when they load in time. False when it
   * couldn't be shown (notifications off or not allowed, or a timer push that has ended).
   * Blocking: up to {@link #IMAGE_DEADLINE_MS}.
   */
  static boolean show(
      @NonNull Context context,
      @Nullable String title,
      @Nullable String body,
      @Nullable String imageUrl,
      @NonNull Map<String, String> data,
      @NonNull Runnable onPosted) {
    NotificationManagerCompat manager = NotificationManagerCompat.from(context);
    if (!canShow(context, manager)) return false;
    PushPayload.Style style = PushPayload.style(data);
    long now = System.currentTimeMillis();
    // An offer that has already ended isn't shown, and isn't an impression.
    if (style.type.equals(PushPayload.Style.TIMER) && style.dismissOnExpire && style.endsAt <= now) {
      OptikpiPush.debug("timer push arrived after its end; not shown");
      return false;
    }
    ensureChannel(context);

    OptikpiPush.Config config = OptikpiPush.config();
    int id = nextId(context);
    String payload = new JSONObject(data).toString();

    NotificationCompat.Builder builder = new NotificationCompat.Builder(context, CHANNEL_ID)
        // Not the app icon: Android 8.0 rejects an adaptive launcher icon here.
        .setSmallIcon(config.smallIcon != 0 ? config.smallIcon : R.drawable.optikpi_push_ic_notification)
        .setContentTitle(title)
        .setContentText(body)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setAutoCancel(true)
        .setContentIntent(openIntent(context, config, payload, -1, id));

    if (body != null) builder.setStyle(new NotificationCompat.BigTextStyle().bigText(body));
    applyStyle(builder, style, now);

    List<PushPayload.Button> buttons = PushPayload.buttons(data);
    for (int index = 0; index < buttons.size(); index++) {
      PushPayload.Button button = buttons.get(index);
      PendingIntent action = button.type.equals("dismiss")
          ? DismissReceiver.intent(context, id)
          : openIntent(context, config, payload, index, id);
      builder.addAction(0, button.label, action);
    }

    // Post the text first: a slow image host then costs only the images, never the push.
    if (!post(manager, id, builder)) return false;
    onPosted.run();

    boolean isCarousel = style.type.equals(PushPayload.Style.CAROUSEL);
    boolean isOverlay = style.type.equals(PushPayload.Style.BANNER_OVERLAY);
    // A carousel's first image is its banner until RichPush draws the slides.
    String bannerUrl = PushPayload.bannerUrl(data);
    if (imageUrl == null && bannerUrl == null) return true;
    // All at once, under one deadline that fits FCM's time limit for handling a message.
    long deadline = System.currentTimeMillis() + IMAGE_DEADLINE_MS;
    Future<Bitmap> iconDownload = IMAGE_EXECUTOR.submit(() -> download(imageUrl, MAX_ICON_SIDE));
    Future<Bitmap> bannerDownload = IMAGE_EXECUTOR.submit(() -> download(bannerUrl, MAX_BANNER_SIDE));
    Bitmap icon = await(iconDownload, deadline);
    Bitmap banner = await(bannerDownload, deadline);
    if (icon == null && banner == null) return true;

    if (icon != null) builder.setLargeIcon(icon);
    if (banner != null) {
      builder.setStyle(new NotificationCompat.BigPictureStyle().bigPicture(banner).setSummaryText(body));
    }
    // A timer's removal counts from this post, so set it again from now; an offer that ended
    // while the images loaded isn't posted again.
    if (style.type.equals(PushPayload.Style.TIMER)) {
      long left = style.endsAt - System.currentTimeMillis();
      if (left <= 0) return true;
      if (style.dismissOnExpire) builder.setTimeoutAfter(left);
    }
    // A push the player already tapped or dismissed stays gone; otherwise the update replaces it
    // silently.
    if (isActive(context, id)) post(manager, id, builder.setOnlyAlertOnce(true));
    // Carousel and banner overlay: the same notification again, with their expanded view.
    if ((isCarousel || isOverlay) && isActive(context, id)) {
      List<String> images = isCarousel ? style.images : Collections.singletonList(bannerUrl);
      RichPush.decorate(context, TAG, id, style.type, title, body, images, style.autoRotate,
          style.textPosition);
    }
    return true;
  }

  /**
   * Timer: a countdown in the header, removed at the end unless {@code dismiss_on_expire} is false.
   * Progress: a progress bar.
   */
  private static void applyStyle(NotificationCompat.Builder builder, PushPayload.Style style, long now) {
    if (style.type.equals(PushPayload.Style.TIMER)) {
      builder.setWhen(style.endsAt)
          .setShowWhen(true)
          .setUsesChronometer(true)
          .setChronometerCountDown(true);
      if (style.dismissOnExpire) builder.setTimeoutAfter(style.endsAt - now);
    } else if ("indeterminate".equals(style.progressDirection)) {
      builder.setProgress(0, 0, true);
    } else if (style.type.equals(PushPayload.Style.PROGRESS)) {
      // setProgress takes whole numbers: scale, so 2.5 of 4 still draws as 62.5%.
      builder.setProgress(PROGRESS_SCALE,
          (int) Math.round(style.progressValue / style.progressMax * PROGRESS_SCALE), false);
    }
  }

  private static boolean canShow(Context context, NotificationManagerCompat manager) {
    if (!manager.areNotificationsEnabled()) return false;
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true;
    NotificationManager system = context.getSystemService(NotificationManager.class);
    NotificationChannel channel = system == null ? null : system.getNotificationChannel(CHANNEL_ID);
    return channel == null || channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
  }

  /**
   * A notification id no other of this app's pushes has. Saved, so ids stay unique after Android
   * restarts the process while earlier pushes are still showing.
   */
  private static synchronized int nextId(Context context) {
    SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    // Kept below 2^29: the id is multiplied by 4 for the buttons' request codes.
    int id = (prefs.getInt(KEY_LAST_ID, 0) + 1) % (1 << 29);
    prefs.edit().putInt(KEY_LAST_ID, id).commit();
    return id;
  }

  private static boolean isActive(Context context, int id) {
    NotificationManager manager = context.getSystemService(NotificationManager.class);
    if (manager == null) return false;
    for (StatusBarNotification active : manager.getActiveNotifications()) {
      if (active.getId() == id && TAG.equals(active.getTag())) return true;
    }
    return false;
  }

  @SuppressWarnings("MissingPermission") // Checked through areNotificationsEnabled.
  private static boolean post(NotificationManagerCompat manager, int id, NotificationCompat.Builder builder) {
    try {
      manager.notify(TAG, id, builder.build());
      return true;
    } catch (SecurityException e) {
      // POST_NOTIFICATIONS revoked between the check and the call.
      return false;
    }
  }

  @Nullable
  private static Bitmap await(Future<Bitmap> download, long deadline) {
    try {
      return download.get(Math.max(0, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
    } catch (Exception e) {
      download.cancel(true);
      return null;
    }
  }

  private static PendingIntent openIntent(
      Context context, OptikpiPush.Config config, String payload, int buttonIndex, int notificationId) {
    // No FLAG_ACTIVITY_CLEAR_TOP: a tap while the app is open must not close the screen the
    // player is on (a game, a bet slip).
    Intent intent = launchIntent(context, config.launchActivity)
        .setData(intentId(notificationId, buttonIndex))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(OptikpiPush.EXTRA_PAYLOAD, payload)
        .putExtra(LaunchSecret.EXTRA, LaunchSecret.get(context))
        .putExtra(OptikpiPush.EXTRA_BUTTON_INDEX, buttonIndex)
        .putExtra(DismissReceiver.EXTRA_NOTIFICATION_ID, notificationId);
    // Each button of each notification needs its own request code, or the extras are shared.
    int requestCode = notificationId * 4 + buttonIndex + 1;
    return PendingIntent.getActivity(
        context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  static final String INTENT_SCHEME = "optikpi-push";

  /**
   * Makes the SDK's PendingIntents distinct from the app's own: Android ignores extras when it
   * matches them, so an app intent with the same request code would otherwise share one.
   */
  static Uri intentId(int notificationId, int buttonIndex) {
    return Uri.parse(INTENT_SCHEME + "://notification/" + notificationId + "/" + buttonIndex);
  }

  private static Intent launchIntent(Context context, @Nullable Class<? extends Activity> activity) {
    if (activity != null) return new Intent(context, activity);
    Intent launcher = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
    return launcher != null ? launcher : new Intent();
  }

  /** The image scaled to at most {@code maxSide}, or null when it can't be fetched in time. */
  @Nullable
  private static Bitmap download(@Nullable String url, int maxSide) {
    if (url == null) return null;
    HttpURLConnection connection = null;
    try {
      connection = (HttpURLConnection) new URL(url).openConnection();
      connection.setConnectTimeout(IMAGE_DEADLINE_MS);
      connection.setReadTimeout(IMAGE_DEADLINE_MS);
      if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
      byte[] bytes = readAll(connection.getInputStream());
      if (bytes == null) return null;

      // Decode at a reduced size: a full-size photo could run out of memory.
      BitmapFactory.Options bounds = new BitmapFactory.Options();
      bounds.inJustDecodeBounds = true;
      BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
      BitmapFactory.Options options = new BitmapFactory.Options();
      options.inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxSide);
      Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
      return decoded == null ? null : fitSide(decoded, maxSide);
    } catch (Exception e) {
      Log.w(OptikpiPush.TAG, "Push image not loaded: " + e.getMessage());
      return null;
    } finally {
      if (connection != null) connection.disconnect();
    }
  }

  @Nullable
  private static byte[] readAll(InputStream input) throws java.io.IOException {
    try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buffer = new byte[16 * 1024];
      int read;
      while ((read = in.read(buffer)) != -1) {
        out.write(buffer, 0, read);
        if (out.size() > MAX_IMAGE_BYTES) return null;
      }
      return out.toByteArray();
    }
  }

  /**
   * Scaled down so the longest side is at most {@code maxSide}: a 1920×1080 banner would
   * otherwise stay an 8MB bitmap, and Android drops a notification view that large.
   */
  private static Bitmap fitSide(Bitmap bitmap, int maxSide) {
    int[] size = fittedSize(bitmap.getWidth(), bitmap.getHeight(), maxSide);
    if (size[0] == bitmap.getWidth() && size[1] == bitmap.getHeight()) return bitmap;
    Bitmap scaled = Bitmap.createScaledBitmap(bitmap, size[0], size[1], true);
    if (scaled != bitmap) bitmap.recycle();
    return scaled;
  }

  /** Width and height with the longest side at most {@code maxSide}, keeping the shape. */
  static int[] fittedSize(int width, int height, int maxSide) {
    int longest = Math.max(width, height);
    if (longest <= maxSide) return new int[] {width, height};
    double scale = (double) maxSide / longest;
    return new int[] {Math.max(1, (int) Math.round(width * scale)), Math.max(1, (int) Math.round(height * scale))};
  }

  /** The largest power of two that keeps the longest side at or above {@code maxSide}. */
  static int sampleSize(int width, int height, int maxSide) {
    int sample = 1;
    while (Math.max(width, height) / (sample * 2) >= maxSide) sample *= 2;
    return sample;
  }
}
