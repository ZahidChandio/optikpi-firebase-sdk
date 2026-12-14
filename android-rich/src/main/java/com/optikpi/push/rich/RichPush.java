package com.optikpi.push.rich;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.RemoteViews;
import com.optikpi.push.R;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Carousel and banner-overlay pushes on Android, shared by the Java, Flutter and React Native
 * SDKs. Their notification libraries post the push as usual (text, icon, first image, buttons,
 * taps); {@link #decorate} then posts that same notification again with a custom expanded view.
 * Only the expanded view changes, so taps, buttons and reports stay with the SDK that posted it.
 *
 * <p>A carousel shows one slide with arrows and dots. Arrows, and every {@link #FLIP_MS} for an
 * {@code auto} carousel, post it again on another slide: notification views stop flipping on
 * their own on Android 11+. Slides are kept as files so a flip needs no download.
 */
public final class RichPush {
  public static final String CAROUSEL = "carousel";
  public static final String BANNER_OVERLAY = "bannerOverlay";

  private static final String TAG = "OptikpiPush";
  /** How long each slide shows in an {@code auto} carousel. */
  static final long FLIP_MS = 3_000;
  /** About a minute of rotation, then it stays (the arrows still work). */
  static final int MAX_AUTO_FLIPS = 20;
  private static final int MAX_SLIDES = 5;
  /** RGB_565 at this size stays well under the ~1MB a notification can carry. */
  private static final int MAX_SIDE = 720;
  private static final long DOWNLOAD_SECONDS = 10;
  private static final long MAX_BYTES = 5L * 1024 * 1024;
  /** Slides of pushes nobody dismissed are cleared after a day. */
  private static final long KEEP_FILES_MS = 24L * 60 * 60 * 1000;
  private static final ExecutorService DOWNLOADS = Executors.newCachedThreadPool();

  private RichPush() {}

  /**
   * Gives the posted notification ({@code tag}, {@code id}) its carousel or overlay view. Blocks
   * while the images download: call it off the main thread. False when it is left as posted (the
   * notification is gone, the style is unknown, or too few images loaded).
   */
  public static boolean decorate(
      Context context,
      String tag,
      int id,
      String style,
      String title,
      String body,
      List<String> imageUrls,
      boolean autoRotate,
      String textPosition) {
    Context app = context.getApplicationContext();
    boolean isCarousel = CAROUSEL.equals(style);
    if (!isCarousel && !BANNER_OVERLAY.equals(style)) return false;
    StatusBarNotification posted = find(app, tag, id);
    if (posted == null) return false;
    deleteOldFiles(app);
    // Kept as a file: once drawn, the notification no longer carries it as its large icon.
    Bitmap icon = largeIcon(app, posted.getNotification());
    File iconFile = iconFile(app, tag, id);
    if (icon == null || !savePng(iconFile, icon)) iconFile.delete();

    List<String> urls = imageUrls.subList(0, Math.min(imageUrls.size(), isCarousel ? MAX_SLIDES : 1));
    List<Future<Bitmap>> downloads = new ArrayList<>();
    for (String url : urls) downloads.add(DOWNLOADS.submit(() -> download(url)));
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(DOWNLOAD_SECONDS);
    int count = 0;
    for (Future<Bitmap> download : downloads) {
      Bitmap bitmap;
      try {
        bitmap = download.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
      } catch (Exception error) {
        download.cancel(true);
        bitmap = null;
      }
      // A slide that didn't load is skipped; the others keep their order.
      if (bitmap != null && save(slideFile(app, tag, id, count), bitmap)) count++;
    }
    if (count < (isCarousel ? 2 : 1)) return false;

    try {
      JSONObject spec = new JSONObject()
          .put("style", style)
          .put("title", title == null ? "" : title)
          .put("body", body == null ? "" : body)
          .put("count", count)
          .put("position", textPosition == null ? "bottom" : textPosition);
      write(specFile(app, tag, id), spec.toString());
    } catch (Exception error) {
      Log.w(TAG, "rich push not kept: " + error);
      return false;
    }
    return show(app, tag, id, 0, isCarousel && autoRotate ? MAX_AUTO_FLIPS : 0);
  }

  /** Posts the notification again on slide {@code index}; false (and cleans up) once it's gone. */
  static boolean show(Context context, String tag, int id, int index, int autoFlipsLeft) {
    StatusBarNotification posted = find(context, tag, id);
    JSONObject spec = readSpec(context, tag, id);
    if (posted == null || spec == null) {
      deleteFiles(context, tag, id);
      return false;
    }
    boolean isCarousel = CAROUSEL.equals(spec.optString("style"));
    int count = spec.optInt("count");
    int slide = ((index % count) + count) % count;
    Bitmap image = BitmapFactory.decodeFile(slideFile(context, tag, id, slide).getPath());
    if (image == null) return false;

    Notification notification = posted.getNotification();
    RemoteViews view = new RemoteViews(context.getPackageName(),
        isCarousel ? R.layout.optikpi_push_rich_carousel : R.layout.optikpi_push_rich_overlay);
    view.setImageViewBitmap(R.id.optikpi_push_rich_image, image);
    view.setTextViewText(R.id.optikpi_push_rich_title, spec.optString("title"));
    view.setTextViewText(R.id.optikpi_push_rich_body, spec.optString("body"));
    Bitmap icon = BitmapFactory.decodeFile(iconFile(context, tag, id).getPath());
    if (icon != null) {
      view.setImageViewBitmap(R.id.optikpi_push_rich_icon, icon);
      view.setViewVisibility(R.id.optikpi_push_rich_icon, View.VISIBLE);
    }
    if (isCarousel) {
      carousel(context, view, tag, id, slide, count);
    } else {
      overlay(view, spec.optString("position"));
    }

    Notification.Builder builder = Notification.Builder.recoverBuilder(context, notification)
        .setStyle(new Notification.DecoratedCustomViewStyle())
        .setCustomBigContentView(view)
        .setOnlyAlertOnce(true);
    // The banner style's summary would otherwise show in the header.
    builder.getExtras().remove(Notification.EXTRA_SUMMARY_TEXT);
    if (icon != null) {
      // Android keeps the large icon's column in the expanded view too, narrowing the picture:
      // the icon is drawn in these views instead, collapsed and beside the title.
      builder.setLargeIcon((Icon) null);
      RemoteViews collapsed = new RemoteViews(context.getPackageName(), R.layout.optikpi_push_rich_collapsed);
      collapsed.setTextViewText(R.id.optikpi_push_rich_title, spec.optString("title"));
      collapsed.setTextViewText(R.id.optikpi_push_rich_body, spec.optString("body"));
      collapsed.setImageViewBitmap(R.id.optikpi_push_rich_icon, icon);
      builder.setCustomContentView(collapsed);
    }
    try {
      notificationManager(context).notify(tag, id, builder.build());
    } catch (RuntimeException error) {
      // A view the system refuses (too large) leaves the push as the library posted it.
      Log.w(TAG, "rich push not shown: " + error);
      return false;
    }
    if (isCarousel && autoFlipsLeft > 0) scheduleFlip(context, tag, id, slide + 1, autoFlipsLeft - 1);
    return true;
  }

  private static void carousel(Context context, RemoteViews view, String tag, int id, int slide, int count) {
    int[] dots = {
      R.id.optikpi_push_rich_dot_0, R.id.optikpi_push_rich_dot_1, R.id.optikpi_push_rich_dot_2,
      R.id.optikpi_push_rich_dot_3, R.id.optikpi_push_rich_dot_4,
    };
    for (int dot = 0; dot < dots.length; dot++) {
      view.setViewVisibility(dots[dot], dot < count ? View.VISIBLE : View.GONE);
      view.setImageViewResource(dots[dot],
          dot == slide ? R.drawable.optikpi_push_rich_dot_active : R.drawable.optikpi_push_rich_dot);
    }
    view.setOnClickPendingIntent(R.id.optikpi_push_rich_previous,
        slideIntent(context, tag, id, slide - 1, "previous", 0));
    view.setOnClickPendingIntent(R.id.optikpi_push_rich_next,
        slideIntent(context, tag, id, slide + 1, "next", 0));
  }

  private static void overlay(RemoteViews view, String position) {
    int gravity;
    int fade;
    if ("top".equals(position)) {
      gravity = Gravity.TOP;
      fade = R.drawable.optikpi_push_rich_scrim_top;
    } else if ("center".equals(position)) {
      gravity = Gravity.CENTER_VERTICAL;
      fade = R.drawable.optikpi_push_rich_scrim_center;
    } else {
      gravity = Gravity.BOTTOM;
      fade = R.drawable.optikpi_push_rich_scrim_bottom;
    }
    view.setInt(R.id.optikpi_push_rich_overlay_box, "setGravity", gravity);
    view.setInt(R.id.optikpi_push_rich_overlay_text, "setBackgroundResource", fade);
  }

  /** An arrow (kind previous/next) or the next automatic flip (kind auto). */
  static PendingIntent slideIntent(
      Context context, String tag, int id, int slide, String kind, int autoFlipsLeft) {
    Intent intent = new Intent(context, SlideReceiver.class)
        // One per push and kind: a newer one replaces it, and auto can be cancelled.
        .setData(Uri.parse("optikpi-push-rich://" + Uri.encode(String.valueOf(tag)) + "/" + id + "/" + kind))
        .putExtra(SlideReceiver.EXTRA_TAG, tag)
        .putExtra(SlideReceiver.EXTRA_ID, id)
        .putExtra(SlideReceiver.EXTRA_SLIDE, slide)
        .putExtra(SlideReceiver.EXTRA_AUTO_FLIPS_LEFT, autoFlipsLeft);
    return PendingIntent.getBroadcast(
        context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
  }

  private static void scheduleFlip(Context context, String tag, int id, int slide, int autoFlipsLeft) {
    AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
    PendingIntent flip = slideIntent(context, tag, id, slide, "auto", autoFlipsLeft);
    long at = System.currentTimeMillis() + FLIP_MS;
    // RTC, not RTC_WAKEUP: rotating slides is no reason to wake a sleeping phone. Exact only when
    // the app may: otherwise Android delivers it a little later.
    try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarms.canScheduleExactAlarms()) {
        alarms.set(AlarmManager.RTC, at, flip);
      } else {
        alarms.setExact(AlarmManager.RTC, at, flip);
      }
    } catch (SecurityException error) {
      alarms.set(AlarmManager.RTC, at, flip);
    }
  }

  /** The player took over with an arrow: no more automatic flips. */
  static void cancelAutoFlip(Context context, String tag, int id) {
    AlarmManager alarms = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
    alarms.cancel(slideIntent(context, tag, id, 0, "auto", 0));
  }

  private static StatusBarNotification find(Context context, String tag, int id) {
    try {
      for (StatusBarNotification posted : notificationManager(context).getActiveNotifications()) {
        if (posted.getId() == id && Objects.equals(posted.getTag(), tag)) return posted;
      }
    } catch (RuntimeException error) {
      Log.w(TAG, "active notifications unknown: " + error);
    }
    return null;
  }

  private static NotificationManager notificationManager(Context context) {
    return (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
  }

  private static Bitmap largeIcon(Context context, Notification notification) {
    Icon icon = notification.getLargeIcon();
    if (icon == null) return null;
    Drawable drawable = icon.loadDrawable(context);
    if (drawable instanceof BitmapDrawable) return ((BitmapDrawable) drawable).getBitmap();
    if (drawable == null || drawable.getIntrinsicWidth() <= 0 || drawable.getIntrinsicHeight() <= 0) {
      return null;
    }
    Bitmap bitmap = Bitmap.createBitmap(
        drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight(), Bitmap.Config.ARGB_8888);
    drawable.setBounds(0, 0, bitmap.getWidth(), bitmap.getHeight());
    drawable.draw(new Canvas(bitmap));
    return bitmap;
  }

  /** An http(s) picture, scaled down to {@link #MAX_SIDE}; null when it doesn't load. */
  private static Bitmap download(String url) {
    if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) return null;
    HttpURLConnection connection = null;
    try {
      connection = (HttpURLConnection) new URL(url).openConnection();
      connection.setConnectTimeout(5_000);
      connection.setReadTimeout(8_000);
      if (connection.getResponseCode() / 100 != 2) return null;
      byte[] bytes = readAll(connection.getInputStream());
      if (bytes == null) return null;
      BitmapFactory.Options bounds = new BitmapFactory.Options();
      bounds.inJustDecodeBounds = true;
      BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
      BitmapFactory.Options options = new BitmapFactory.Options();
      options.inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, MAX_SIDE);
      options.inPreferredConfig = Bitmap.Config.RGB_565;
      Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
      if (bitmap == null) return null;
      float scale = Math.min(1f, (float) MAX_SIDE / Math.max(bitmap.getWidth(), bitmap.getHeight()));
      if (scale >= 1f) return bitmap;
      return Bitmap.createScaledBitmap(bitmap,
          Math.max(1, Math.round(bitmap.getWidth() * scale)),
          Math.max(1, Math.round(bitmap.getHeight() * scale)), true);
    } catch (Exception error) {
      Log.w(TAG, "push image not loaded: " + error);
      return null;
    } finally {
      if (connection != null) connection.disconnect();
    }
  }

  /** The largest power of two that keeps the decoded picture at least {@code maxSide}. */
  static int sampleSize(int width, int height, int maxSide) {
    int sample = 1;
    while (Math.max(width, height) / (sample * 2) >= maxSide) sample *= 2;
    return sample;
  }

  private static byte[] readAll(InputStream input) throws java.io.IOException {
    try (InputStream in = input; java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
      byte[] buffer = new byte[16 * 1024];
      int read;
      while ((read = in.read(buffer)) != -1) {
        out.write(buffer, 0, read);
        if (out.size() > MAX_BYTES) return null;
      }
      return out.toByteArray();
    }
  }

  private static File dir(Context context) {
    File dir = new File(context.getCacheDir(), "optikpi_push_rich");
    //noinspection ResultOfMethodCallIgnored
    dir.mkdirs();
    return dir;
  }

  private static String key(String tag, int id) {
    return Uri.encode(String.valueOf(tag)) + "_" + id;
  }

  private static File slideFile(Context context, String tag, int id, int slide) {
    return new File(dir(context), key(tag, id) + "_" + slide + ".jpg");
  }

  private static File iconFile(Context context, String tag, int id) {
    return new File(dir(context), key(tag, id) + "_icon.png");
  }

  private static boolean savePng(File file, Bitmap bitmap) {
    try (OutputStream out = new FileOutputStream(file)) {
      return bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
    } catch (Exception error) {
      return false;
    }
  }

  private static File specFile(Context context, String tag, int id) {
    return new File(dir(context), key(tag, id) + ".json");
  }

  private static boolean save(File file, Bitmap bitmap) {
    try (OutputStream out = new FileOutputStream(file)) {
      return bitmap.compress(Bitmap.CompressFormat.JPEG, 88, out);
    } catch (Exception error) {
      return false;
    }
  }

  private static void write(File file, String text) throws java.io.IOException {
    try (OutputStream out = new FileOutputStream(file)) {
      out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
  }

  private static JSONObject readSpec(Context context, String tag, int id) {
    File file = specFile(context, tag, id);
    if (!file.exists()) return null;
    try (InputStream in = new java.io.FileInputStream(file)) {
      byte[] bytes = readAll(in);
      return bytes == null ? null : new JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
    } catch (Exception error) {
      return null;
    }
  }

  private static void deleteFiles(Context context, String tag, int id) {
    File[] files = dir(context).listFiles();
    if (files == null) return;
    String prefix = key(tag, id);
    for (File file : files) {
      String name = file.getName();
      if (name.equals(prefix + ".json") || name.startsWith(prefix + "_")) {
        //noinspection ResultOfMethodCallIgnored
        file.delete();
      }
    }
  }

  private static void deleteOldFiles(Context context) {
    File[] files = dir(context).listFiles();
    if (files == null) return;
    long before = System.currentTimeMillis() - KEEP_FILES_MS;
    for (File file : files) {
      //noinspection ResultOfMethodCallIgnored
      if (file.lastModified() < before) file.delete();
    }
  }
}
