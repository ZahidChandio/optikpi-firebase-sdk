package com.optikpi.push;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reads an OptiKPI push's FCM data (see contract/push-payload.md). Pure: no Android calls. */
public final class PushPayload {
  /** Android shows at most 3 notification actions. */
  public static final int MAX_BUTTONS = 3;

  private static final Set<String> BUTTON_TYPES =
      new HashSet<>(Arrays.asList("deeplink", "url", "dismiss", "custom"));

  private PushPayload() {}

  /** One action button from `data.buttons`. */
  public static final class Button {
    @NonNull public final String label;
    /** `deeplink`, `url`, `dismiss` or `custom`. */
    @NonNull public final String type;
    @NonNull public final String value;
    @NonNull public final Map<String, String> customData;

    Button(String label, String type, String value, Map<String, String> customData) {
      this.label = label;
      this.type = type;
      this.value = value;
      this.customData = Collections.unmodifiableMap(customData);
    }
  }

  @Nullable
  public static String read(@Nullable Map<String, String> data, @NonNull String key) {
    if (data == null) return null;
    String value = data.get(key);
    if (value == null) return null;
    value = value.trim();
    return value.isEmpty() ? null : value;
  }

  /** The id sent with impression and click: the analytics label, else `notification_id`. */
  @Nullable
  public static String trackingId(@Nullable Map<String, String> data) {
    return first(
        read(data, "analyticsLabel"),
        read(data, "analytics_label"),
        read(data, "google.analytics.label"),
        read(data, "gcm.analytics_label"),
        read(data, "trackingId"),
        read(data, "notification_id"));
  }

  @Nullable
  public static String title(@Nullable Map<String, String> data) {
    return read(data, "title");
  }

  /** `message` or `body`, with `supplemental` under it (except on betting pushes, where it's a path). */
  @Nullable
  public static String body(@Nullable Map<String, String> data) {
    String primary = first(read(data, "message"), read(data, "body"));
    String type = read(data, "type");
    String supplemental =
        type != null && type.equalsIgnoreCase("betting") ? null : read(data, "supplemental");
    if (primary != null && supplemental != null) return primary + "\n" + supplemental;
    return primary != null ? primary : supplemental;
  }

  /** The picture, drawn as the notification's large icon. http(s) only. */
  @Nullable
  public static String imageUrl(@Nullable Map<String, String> data) {
    return webUrlOrNull(first(read(data, "imageUrl"), read(data, "image")));
  }

  /** The banner shown when the notification is expanded; else the first carousel image. */
  @Nullable
  public static String bannerUrl(@Nullable Map<String, String> data) {
    String banner = webUrlOrNull(read(data, "bannerImageUrl"));
    return banner != null ? banner : firstCarouselImage(data);
  }

  @Nullable
  static String firstCarouselImage(@Nullable Map<String, String> data) {
    String raw = read(data, "carousel");
    if (raw == null) return null;
    try {
      JSONArray images = new JSONObject(raw).optJSONArray("images");
      if (images == null) return null;
      for (int i = 0; i < images.length(); i++) {
        String url = webUrlOrNull(images.optString(i, "").trim());
        if (url != null) return url;
      }
    } catch (Exception ignored) {
      // Not JSON: no carousel.
    }
    return null;
  }

  /** Where a tap on the notification goes: a path, an http(s) URL, or null (just opens the app). */
  @Nullable
  public static String tapTarget(@Nullable Map<String, String> data) {
    return first(
        read(data, "url"), read(data, "click_action"), read(data, "clickLink"), read(data, "ctaLink"));
  }

  /**
   * OptiKPI's campaign link (`clickLink`, `ctaLink`) is a redirect that records the click itself,
   * so a tap that opens it isn't tracked again.
   */
  public static boolean shouldTrackTapClick(@Nullable Map<String, String> data) {
    String target = tapTarget(data);
    return target == null
        || (!target.equals(read(data, "clickLink")) && !target.equals(read(data, "ctaLink")));
  }

  /** The push's buttons, in order (at most 3); entries without a label or known type are left out. */
  @NonNull
  public static List<Button> buttons(@Nullable Map<String, String> data) {
    List<Button> buttons = new ArrayList<>();
    String raw = read(data, "buttons");
    if (raw == null) return buttons;
    JSONArray items;
    try {
      items = new JSONArray(raw);
    } catch (Exception e) {
      return buttons;
    }
    for (int i = 0; i < items.length() && buttons.size() < MAX_BUTTONS; i++) {
      JSONObject item = items.optJSONObject(i);
      JSONObject action = item == null ? null : item.optJSONObject("action");
      String label = item == null ? "" : item.optString("label", "").trim();
      String type = action == null ? "" : action.optString("type", "");
      if (label.isEmpty() || !BUTTON_TYPES.contains(type)) continue;

      Map<String, String> customData = new HashMap<>();
      JSONArray entries = action.optJSONArray("customData");
      for (int j = 0; entries != null && j < entries.length(); j++) {
        JSONObject entry = entries.optJSONObject(j);
        String key = entry == null ? "" : entry.optString("key", "");
        if (!key.isEmpty()) customData.put(key, entry.optString("value", ""));
      }
      String value = action.isNull("value") ? "" : action.optString("value", "").trim();
      buttons.add(new Button(label, type, value, customData));
    }
    return buttons;
  }

  /**
   * Where a button leads: a path, an http(s) URL, or null (only closes).
   *
   * @param appLinks `app://<name>` → path
   * @param customActionRoutes custom action `type` → path
   */
  @Nullable
  public static String buttonTarget(
      @NonNull Button button,
      @NonNull Map<String, String> appLinks,
      @NonNull Map<String, String> customActionRoutes) {
    switch (button.type) {
      case "deeplink":
        return deepLinkTarget(button.value, appLinks);
      case "url":
        return isWebUrl(button.value) ? button.value : null;
      case "custom":
        String type = button.customData.containsKey("type") ? button.customData.get("type").trim() : "";
        if (type.equals("openHtmlLink")) {
          String link = button.customData.getOrDefault("supplemental", "").trim();
          return isWebUrl(link) ? link : null;
        }
        return customActionRoutes.get(type);
      default:
        return null;
    }
  }

  @Nullable
  private static String deepLinkTarget(@NonNull String link, @NonNull Map<String, String> appLinks) {
    if (link.isEmpty()) return null;
    if (link.startsWith("/") || isWebUrl(link)) return link;
    try {
      URI uri = new URI(link);
      if ("app".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null) {
        return appLinks.get(uri.getHost().toLowerCase());
      }
      String path = uri.getPath();
      return path == null || path.isEmpty() ? null : path;
    } catch (Exception e) {
      return null;
    }
  }

  static boolean isWebUrl(@Nullable String value) {
    return webUrlOrNull(value) != null;
  }

  @Nullable
  private static String webUrlOrNull(@Nullable String value) {
    if (value == null || value.isEmpty()) return null;
    try {
      URI uri = new URI(value);
      String scheme = uri.getScheme();
      boolean isWeb = ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
          && uri.getHost() != null && !uri.getHost().isEmpty();
      return isWeb ? value : null;
    } catch (Exception e) {
      return null;
    }
  }

  @Nullable
  private static String first(String... values) {
    for (String value : values) {
      if (value != null) return value;
    }
    return null;
  }
}
