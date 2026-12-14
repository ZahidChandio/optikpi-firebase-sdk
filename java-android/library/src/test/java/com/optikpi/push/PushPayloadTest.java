package com.optikpi.push;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class PushPayloadTest {
  private static Map<String, String> data(String... pairs) {
    Map<String, String> data = new HashMap<>();
    for (int i = 0; i < pairs.length; i += 2) data.put(pairs[i], pairs[i + 1]);
    return data;
  }

  @Test
  public void buttonsDecodeTheJsonStringAndDropInvalidEntries() {
    List<PushPayload.Button> buttons = PushPayload.buttons(data("buttons",
        "[{\"label\":\" Deposit \",\"action\":{\"type\":\"deeplink\",\"value\":\"app://deposit\"}},"
            + "{\"label\":\"\",\"action\":{\"type\":\"url\",\"value\":\"https://x.example\"}},"
            + "{\"label\":\"Unknown\",\"action\":{\"type\":\"launch\"}},"
            + "{\"label\":\"Wallet\",\"action\":{\"type\":\"custom\",\"customData\":[{\"key\":\"type\",\"value\":\"wallet\"},{\"value\":\"x\"}]}},"
            + "{\"label\":\"Later\",\"action\":{\"type\":\"dismiss\"}},"
            + "{\"label\":\"Fourth\",\"action\":{\"type\":\"dismiss\"}}]"));

    assertEquals(3, buttons.size());
    assertEquals("Deposit", buttons.get(0).label);
    assertEquals("app://deposit", buttons.get(0).value);
    assertEquals(Collections.singletonMap("type", "wallet"), buttons.get(1).customData);
    assertEquals("dismiss", buttons.get(2).type);
    assertTrue(PushPayload.buttons(data("buttons", "not json")).isEmpty());
    assertTrue(PushPayload.buttons(null).isEmpty());
  }

  @Test
  public void buttonTargetsGoThroughTheAppsRoutes() {
    Map<String, String> appLinks = Collections.singletonMap("deposit", "/wallet/deposit");
    Map<String, String> routes = Collections.singletonMap("wallet", "/wallet");
    List<PushPayload.Button> buttons = PushPayload.buttons(data("buttons",
        "[{\"label\":\"a\",\"action\":{\"type\":\"deeplink\",\"value\":\"app://Deposit\"}},"
            + "{\"label\":\"b\",\"action\":{\"type\":\"url\",\"value\":\"javascript:alert(1)\"}},"
            + "{\"label\":\"c\",\"action\":{\"type\":\"custom\",\"customData\":[{\"key\":\"type\",\"value\":\"openHtmlLink\"},{\"key\":\"supplemental\",\"value\":\"https://x.example\"}]}}]"));

    assertEquals("/wallet/deposit", PushPayload.buttonTarget(buttons.get(0), appLinks, routes));
    assertNull(PushPayload.buttonTarget(buttons.get(1), appLinks, routes));
    assertEquals("https://x.example", PushPayload.buttonTarget(buttons.get(2), appLinks, routes));
  }

  @Test
  public void aTapIsTrackedUnlessItOpensTheCampaignRedirect() {
    String link = "https://optikpi.example/r/abc";
    assertFalse(PushPayload.shouldTrackTapClick(data("clickLink", link)));
    assertFalse(PushPayload.shouldTrackTapClick(data("ctaLink", link)));
    assertTrue(PushPayload.shouldTrackTapClick(data("url", "/games", "clickLink", link)));
    assertTrue(PushPayload.shouldTrackTapClick(data()));
    assertEquals("/games", PushPayload.tapTarget(data("url", "/games", "clickLink", link)));
  }

  @Test
  public void bodyTrackingIdAndImagesFollowTheContract() {
    assertEquals("Hi\nExtra", PushPayload.body(data("message", "Hi", "supplemental", "Extra")));
    assertEquals("Hi", PushPayload.body(data("body", "Hi", "type", "Betting", "supplemental", "/bets")));
    assertEquals("t1", PushPayload.trackingId(data("analyticsLabel", " t1 ", "notification_id", "n")));
    assertEquals("n", PushPayload.trackingId(data("notification_id", "n")));
    assertNull(PushPayload.imageUrl(data("imageUrl", "ftp://a/b.png")));
    assertEquals("https://img/b.png", PushPayload.bannerUrl(data("bannerImageUrl", "https://img/b.png")));
    assertEquals("https://img/2.png", PushPayload.bannerUrl(
        data("carousel", "{\"images\":[\"\",\"https://img/2.png\"]}")));
  }

  @Test
  public void imagesAreDecodedNearTheirDrawnSize() {
    assertEquals(1, PushNotifier.sampleSize(256, 256, 256));
    assertEquals(4, PushNotifier.sampleSize(1200, 800, 256));
  }

  @Test
  public void aBannerIsScaledToItsDrawnSize() {
    // 1920×1080 decodes at full size (half would be under 1024), then is scaled down.
    assertEquals(1, PushNotifier.sampleSize(1920, 1080, 1024));
    assertArrayEquals(new int[] {1024, 576}, PushNotifier.fittedSize(1920, 1080, 1024));
    assertArrayEquals(new int[] {800, 600}, PushNotifier.fittedSize(800, 600, 1024));
  }

  @Test
  public void onlyPathsInsideTheAppAreAppPaths() {
    assertTrue(PushPayload.isAppPath("/wallet"));
    assertFalse(PushPayload.isAppPath("//evil.example/x"));
    assertFalse(PushPayload.isAppPath("https://evil.example"));
  }
}
