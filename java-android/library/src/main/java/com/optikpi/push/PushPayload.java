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

  /**
   * True for a push OptiKPI sent: it has a tracking id or OptiKPI's `optikpiKey`. The SDK leaves
   * every other push (the app's own backend, another CRM) to the app.
   */
  public static boolean isOptikpiPush(@Nullable Map<String, String> data) {
    return trackingId(data) != null || read(data, "optikpiKey") != null;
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
    /** {@link #TIMER}: remove the notification at the end (`dismiss_on_expire`, default true). */
    public final boolean dismissOnExpire;

    private Style(String type, long endsAt, double progressValue, double progressMax,
        List<String> images, int intervalMs, boolean dismissOnExpire) {
      this.type = type;
      this.endsAt = endsAt;
      this.progressValue = progressValue;
      this.progressMax = progressMax;
      this.images = Collections.unmodifiableList(images);
      this.intervalMs = intervalMs;
      this.dismissOnExpire = dismissOnExpire;
    }

    static final Style PLAIN_STYLE = new Style(PLAIN, 0, 0, 0, new ArrayList<>(), 0, true);
  }

  /** The push's style; a style whose fields are missing or unusable is {@link Style#PLAIN}. */
  @NonNull
  public static Style style(@Nullable Map<String, String> data) {
    List<String> images = carouselImages(data);
    // OptiKPI's sender names timer and progress pushes in `notification_type`; `style` covers the
    // rest (and older test pushes).
    String type = styleType(read(data, "notification_type"));
    if (type == null) type = styleType(read(data, "style"));
    if (type == null) type = images.size() >= 2 ? Style.CAROUSEL : Style.PLAIN;

    switch (type) {
      case Style.TIMER: {
        Long endsAt = timerEnd(first(read(data, "timer_end_at"), read(data, "timerEndsAt")));
        if (endsAt == null) break;
        String dismiss = read(data, "dismiss_on_expire");
        boolean dismissOnExpire = dismiss == null
            || !(dismiss.equalsIgnoreCase("false") || dismiss.equals("0"));
        return new Style(type, endsAt, 0, 0, new ArrayList<>(), 0, dismissOnExpire);
      }
      case Style.PROGRESS: {
        Double value = number(first(read(data, "progress_current"), read(data, "progressValue")));
        String rawMax = first(read(data, "progress_max"), read(data, "progressMax"));
        Double max = rawMax == null ? Double.valueOf(100) : number(rawMax);
        if (value == null || max == null || max <= 0) break;
        double clamped = Math.min(max, Math.max(0, value));
        return new Style(type, 0, clamped, max, new ArrayList<>(), 0, true);
      }
      case Style.CAROUSEL:
        if (images.size() < 2) break;
        return new Style(type, 0, 0, 0, images, carouselInterval(data), true);
      case Style.BANNER_OVERLAY:
        if (bannerUrl(data) == null) break;
        return new Style(type, 0, 0, 0, new ArrayList<>(), 0, true);
      default:
        break;
    }
    return Style.PLAIN_STYLE;
  }

  @Nullable
  private static String styleType(@Nullable String requested) {
    if (requested == null) return null;
    switch (requested.toLowerCase(Locale.ROOT)) {
      case "timer": return Style.TIMER;
      case "progress":
      case "progress_bar": return Style.PROGRESS;
      case "carousel": return Style.CAROUSEL;
      case "banneroverlay": return Style.BANNER_OVERLAY;
      default: return null;
    }
  }

  private static final Pattern ISO_TIME = Pattern.compile(
      "(\\d{4})-(\\d{2})-(\\d{2})T(\\d{2}):(\\d{2})(?::(\\d{2})(?:\\.(\\d{1,9}))?)?(Z|z|([+-])(\\d{2}):?(\\d{2}))");

  /**
   * The timer's end in epoch milliseconds: epoch milliseconds or seconds (digits only, at most 13;
   * fewer than 12 means seconds), or an ISO 8601 time with `Z` or an offset. Else null.
   */
  @Nullable
  static Long timerEnd(@Nullable String end) {
    if (end == null) return null;
    if (end.matches("\\d+")) {
      if (end.length() > 13) return null;
      long value = Long.parseLong(end);
      return end.length() < 12 ? value * 1000 : value;
    }
    Matcher iso = ISO_TIME.matcher(end);
    if (!iso.matches()) return null;
    int year = Integer.parseInt(iso.group(1));
    int month = Integer.parseInt(iso.group(2));
    int day = Integer.parseInt(iso.group(3));
    int hour = Integer.parseInt(iso.group(4));
    int minute = Integer.parseInt(iso.group(5));
    int second = iso.group(6) == null ? 0 : Integer.parseInt(iso.group(6));
    String fraction = iso.group(7) == null ? "" : iso.group(7);
    int millis = fraction.isEmpty() ? 0 : Integer.parseInt((fraction + "00").substring(0, 3));
    int offsetMinutes = 0;
    if (iso.group(9) != null) {
      int offsetHours = Integer.parseInt(iso.group(10));
      int offsetMins = Integer.parseInt(iso.group(11));
      if (offsetHours > 18 || offsetMins > 59) return null;
      offsetMinutes = (iso.group(9).equals("-") ? -1 : 1) * (offsetHours * 60 + offsetMins);
    }
    if (month < 1 || month > 12 || day < 1 || day > daysInMonth(year, month)
        || hour > 23 || minute > 59 || second > 59) {
      return null;
    }
    long days = daysFromCivil(year, month, day);
    long utcMillis = ((days * 24 + hour) * 60 + minute) * 60_000L + second * 1000L + millis;
    return utcMillis - offsetMinutes * 60_000L;
  }

  private static int daysInMonth(int year, int month) {
    if (month == 2) return (year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)) ? 29 : 28;
    return month == 4 || month == 6 || month == 9 || month == 11 ? 30 : 31;
  }

  /** Days since 1970-01-01 (Howard Hinnant's days_from_civil). */
  private static long daysFromCivil(long year, long month, long day) {
    year -= month <= 2 ? 1 : 0;
    long era = Math.floorDiv(year, 400);
    long yearOfEra = year - era * 400;
    long dayOfYear = (153 * (month + (month > 2 ? -3 : 9)) + 2) / 5 + day - 1;
    long dayOfEra = yearOfEra * 365 + yearOfEra / 4 - yearOfEra / 100 + dayOfYear;
    return era * 146097 + dayOfEra - 719468;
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
        return appLinks.get(uri.getHost().toLowerCase(Locale.ROOT));
      }
      String path = uri.getPath();
      return path == null || path.isEmpty() ? null : path;
    } catch (Exception e) {
      return null;
    }
  }

  /** A path inside the app: starts with `/`, but not `//` (another site). */
  static boolean isAppPath(@NonNull String value) {
    return value.startsWith("/") && !value.startsWith("//");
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
