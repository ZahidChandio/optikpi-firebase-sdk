package com.optikpi.push.flutter;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import com.optikpi.push.rich.RichPush;
import io.flutter.embedding.engine.plugins.FlutterPlugin;
import io.flutter.plugin.common.MethodCall;
import io.flutter.plugin.common.MethodChannel;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Draws carousel and banner-overlay pushes ({@link RichPush}) after the Dart side posted them with
 * flutter_local_notifications. Also registered in the background isolate's engine.
 */
public final class OptikpiPushPlugin implements FlutterPlugin, MethodChannel.MethodCallHandler {
  private static final ExecutorService WORKER = Executors.newCachedThreadPool();
  private final Handler main = new Handler(Looper.getMainLooper());
  private MethodChannel channel;
  private Context context;

  @Override
  public void onAttachedToEngine(FlutterPluginBinding binding) {
    context = binding.getApplicationContext();
    channel = new MethodChannel(binding.getBinaryMessenger(), "optikpi_push/rich");
    channel.setMethodCallHandler(this);
  }

  @Override
  public void onDetachedFromEngine(FlutterPluginBinding binding) {
    channel.setMethodCallHandler(null);
  }

  @Override
  public void onMethodCall(MethodCall call, MethodChannel.Result result) {
    if (!"decorate".equals(call.method)) {
      result.notImplemented();
      return;
    }
    String tag = call.argument("tag");
    Integer id = call.argument("id");
    String style = call.argument("style");
    String title = call.argument("title");
    String body = call.argument("body");
    List<String> images = call.argument("images");
    Boolean autoRotate = call.argument("autoRotate");
    String textPosition = call.argument("textPosition");
    // Downloads the images: off the main thread.
    WORKER.execute(() -> {
      boolean isDrawn = id != null && RichPush.decorate(context, tag, id, style, title, body,
          images == null ? Collections.emptyList() : images,
          Boolean.TRUE.equals(autoRotate), textPosition);
      main.post(() -> result.success(isDrawn));
    });
  }
}
