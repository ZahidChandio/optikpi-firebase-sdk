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
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    List<String> images = carouselImages(data);
    return images.isEmpty() ? null : images.get(0);
  }

  /** At most this many carousel images are drawn. */
  public static final int MAX_CAROUSEL_IMAGES = 5;
  private static final int DEFAULT_CAROUSEL_INTERVAL_MS = 3000;

  /** How a push is drawn (contract/push-payload.md, "Push styles"). */
  public static final class Style {
    public static final String PLAIN = "plain";
    public static final String TIMER = "timer";
    public static final String PROGRESS = "progress";
    public static final String CAROUSEL = "carousel";
    public static final String BANNER_OVERLAY = "bannerOverlay";

    /** One of the constants above. */
    @NonNull public final String type;
    /** {@link #TIMER}: the end, in epoch milliseconds; else 0. */
    public final long endsAt;
    /** {@link #PROGRESS}: the value, already within 0…{@link #progressMax}. */
    public final double progressValue;
    /** {@link #PROGRESS}: above 0; else 0. */
    public final double progressMax;
    /** {@link #CAROUSEL}: 2 to {@link #MAX_CAROUSEL_IMAGES} http(s) images; else empty. */
    @NonNull public final List<String> images;
    /** {@link #CAROUSEL}: time per image, 1000…10000 ms; else 0. */
    public final int intervalMs;

    private Style(String type, long endsAt, double progressValue, double progressMax,
        List<String> images, int intervalMs) {
      this.type = type;
      this.endsAt = endsAt;
      this.progressValue = progressValue;
      this.progressMax = progressMax;
      this.images = Collections.unmodifiableList(images);
      this.intervalMs = intervalMs;
    }

    static final Style PLAIN_STYLE = new Style(PLAIN, 0, 0, 0, new ArrayList<>(), 0);
  }

  /** The push's style; a style whose fields are missing or unusable is {@link Style#PLAIN}. */
  @NonNull
  public static Style style(@Nullable Map<String, String> data) {
    List<String> images = carouselImages(data);
    String requested = read(data, "style");
    String type;
    if (requested == null) {
      type = null;
    } else {
      switch (requested.toLowerCase(java.util.Locale.ROOT)) {
        case "timer": type = Style.TIMER; break;
        case "progress": type = Style.PROGRESS; break;
        case "carousel": type = Style.CAROUSEL; break;
        case "banneroverlay": type = Style.BANNER_OVERLAY; break;
        default: type = null;
      }
    }
    if (type == null) type = images.size() >= 2 ? Style.CAROUSEL : Style.PLAIN;

    switch (type) {
      case Style.TIMER: {
        String end = read(data, "timerEndsAt");
        if (end == null || !end.matches("\\d+") || end.length() > 13) break;
        long value = Long.parseLong(end);
        return new Style(type, end.length() < 12 ? value * 1000 : value, 0, 0, new ArrayList<>(), 0);
      }
      case Style.PROGRESS: {
        Double value = number(read(data, "progressValue"));
        String rawMax = read(data, "progressMax");
        Double max = rawMax == null ? Double.valueOf(100) : number(rawMax);
        if (value == null || max == null || max <= 0) break;
        double clamped = Math.min(max, Math.max(0, value));
        return new Style(type, 0, clamped, max, new ArrayList<>(), 0);
      }
      case Style.CAROUSEL:
        if (images.size() < 2) break;
        return new Style(type, 0, 0, 0, images, carouselInterval(data));
      case Style.BANNER_OVERLAY:
        if (bannerUrl(data) == null) break;
        return new Style(type, 0, 0, 0, new ArrayList<>(), 0);
      default:
        break;
    }
    return Style.PLAIN_STYLE;
  }

  /** {@code ▰▰▰▰▰▰▱▱▱▱ 60%}: 10 cells, then the percentage (for platforms with no progress bar). */
  @NonNull
  public static String progressText(double value, double max) {
    double ratio = Math.min(1, Math.max(0, value / max));
    long filled = Math.round(ratio * 10);
    StringBuilder text = new StringBuilder();
    for (int i = 0; i < 10; i++) text.append(i < filled ? '\u25B0' : '\u25B1');
    return text.append(' ').append(Math.round(ratio * 100)).append('%').toString();
  }

  @Nullable
  private static Double number(@Nullable String value) {
    if (value == null || !value.matches("-?\\d+(\\.\\d+)?")) return null;
    return Double.valueOf(value);
  }

  /** The carousel's first {@link #MAX_CAROUSEL_IMAGES} http(s) images. */
  @NonNull
  static List<String> carouselImages(@Nullable Map<String, String> data) {
    List<String> urls = new ArrayList<>();
    String raw = read(data, "carousel");
    if (raw == null) return urls;
    try {
      JSONArray images = new JSONObject(raw).optJSONArray("images");
      for (int i = 0; images != null && i < images.length() && urls.size() < MAX_CAROUSEL_IMAGES; i++) {
        String url = webUrlOrNull(images.optString(i, "").trim());
        if (url != null) urls.add(url);
      }
    } catch (Exception ignored) {
      // Not JSON: no carousel.
    }
    return urls;
  }

  private static int carouselInterval(@Nullable Map<String, String> data) {
    try {
      Object value = new JSONObject(read(data, "carousel")).opt("intervalMs");
      Double interval = value == null ? null : number(String.valueOf(value).trim());
      double ms = interval == null ? DEFAULT_CAROUSEL_INTERVAL_MS : interval;
      return (int) Math.min(10_000, Math.max(1_000, ms));
    } catch (Exception e) {
      return DEFAULT_CAROUSEL_INTERVAL_MS;
    }
  }

  /** Where a tap on the notification goes: a path, an http(s) URL, or null (just opens the app). */
  @Nullable
  public static String tapTarget(@Nullable Map<String, String> data) {
    for (String value : new String[] {
        read(data, "url"), read(data, "click_action"), read(data, "clickLink"), read(data, "ctaLink")}) {
      if (value != null && isSafeTarget(value)) return value;
    }
    return null;
  }

  /** Schemes a tap or button must never open: they run code or reach into the device. */
  private static final Set<String> UNSAFE_SCHEMES = new HashSet<>(Arrays.asList(
      "javascript", "data", "vbscript", "file", "blob", "about", "intent", "content"));
  private static final Pattern SCHEME = Pattern.compile("^([a-zA-Z][a-zA-Z0-9+.-]*):");

  /**
   * False for a target the SDK won't open: an unsafe scheme, or `//host` (a link to another
   * site that looks like a path).
   */
  static boolean isSafeTarget(@NonNull String value) {
    if (value.startsWith("//") || value.startsWith("\\")) return false;
    Matcher matcher = SCHEME.matcher(value);
    return !matcher.find() || !UNSAFE_SCHEMES.contains(matcher.group(1).toLowerCase(Locale.ROOT));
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
    if (link.startsWith("//")) return null;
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
