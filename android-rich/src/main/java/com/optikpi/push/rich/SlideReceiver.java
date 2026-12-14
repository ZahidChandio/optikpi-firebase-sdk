package com.optikpi.push.rich;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Shows another carousel slide: on an arrow tap (which stops the automatic rotation) and on each
 * automatic flip. Register it in the manifest of the SDK that uses {@link RichPush}.
 */
public final class SlideReceiver extends BroadcastReceiver {
  static final String EXTRA_TAG = "optikpi_push_rich_tag";
  static final String EXTRA_ID = "optikpi_push_rich_id";
  static final String EXTRA_SLIDE = "optikpi_push_rich_slide";
  static final String EXTRA_AUTO_FLIPS_LEFT = "optikpi_push_rich_auto_flips_left";

  @Override
  public void onReceive(Context context, Intent intent) {
    if (!intent.hasExtra(EXTRA_ID)) return;
    String tag = intent.getStringExtra(EXTRA_TAG);
    int id = intent.getIntExtra(EXTRA_ID, 0);
    int autoFlipsLeft = intent.getIntExtra(EXTRA_AUTO_FLIPS_LEFT, 0);
    Context app = context.getApplicationContext();
    // An arrow: the player took over.
    if (!intent.getData().getPath().endsWith("/auto")) RichPush.cancelAutoFlip(app, tag, id);
    // Small files from the cache: quick enough for a receiver.
    RichPush.show(app, tag, id, intent.getIntExtra(EXTRA_SLIDE, 0), autoFlipsLeft);
  }
}
