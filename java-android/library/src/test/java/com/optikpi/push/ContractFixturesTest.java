package com.optikpi.push;

import static org.junit.Assert.assertEquals;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Runs the payload cases every push SDK shares: contract/fixtures/payload-cases.json. */
public class ContractFixturesTest {
  /** Gradle runs unit tests in java-android/library. */
  private static final Path FIXTURES = Path.of(System.getProperty("user.dir"))
      .getParent().getParent().resolve("contract/fixtures/payload-cases.json");

  private static JSONObject cases() throws Exception {
    return new JSONObject(new String(Files.readAllBytes(FIXTURES), StandardCharsets.UTF_8));
  }

  private static Map<String, String> stringMap(JSONObject json) throws Exception {
    Map<String, String> map = new HashMap<>();
    for (Iterator<String> keys = json.keys(); keys.hasNext(); ) {
      String key = keys.next();
      map.put(key, json.getString(key));
    }
    return map;
  }

  private static String expectedString(JSONObject testCase) throws Exception {
    return testCase.isNull("expected") ? null : testCase.getString("expected");
  }

  @Test
  public void buttons() throws Exception {
    JSONArray all = cases().getJSONArray("buttons");
    for (int i = 0; i < all.length(); i++) {
      JSONObject testCase = all.getJSONObject(i);
      String name = testCase.getString("name");
      List<PushPayload.Button> buttons = PushPayload.buttons(stringMap(testCase.getJSONObject("data")));
      JSONArray expected = testCase.getJSONArray("expected");
      assertEquals(name, expected.length(), buttons.size());
      for (int j = 0; j < expected.length(); j++) {
        JSONObject want = expected.getJSONObject(j);
        PushPayload.Button got = buttons.get(j);
        assertEquals(name, want.getString("label"), got.label);
        assertEquals(name, want.getString("type"), got.type);
        assertEquals(name, want.getString("value"), got.value);
        assertEquals(name, stringMap(want.getJSONObject("customData")), got.customData);
      }
    }
  }

  @Test
  public void buttonTargets() throws Exception {
    JSONObject section = cases().getJSONObject("buttonTargets");
    Map<String, String> appLinks = stringMap(section.getJSONObject("appLinks"));
    Map<String, String> routes = stringMap(section.getJSONObject("customActionRoutes"));
    JSONArray all = section.getJSONArray("cases");
    for (int i = 0; i < all.length(); i++) {
      JSONObject testCase = all.getJSONObject(i);
      JSONObject action = testCase.getJSONObject("action");
      JSONArray json = new JSONArray().put(new JSONObject().put("label", "b").put("action", action));
      Map<String, String> data = new HashMap<>();
      data.put("buttons", json.toString());
      PushPayload.Button button = PushPayload.buttons(data).get(0);
      assertEquals(action.toString(), expectedString(testCase),
          PushPayload.buttonTarget(button, appLinks, routes));
    }
  }

  @Test
  public void tapTarget() throws Exception {
    JSONArray all = cases().getJSONArray("tapTarget");
    for (int i = 0; i < all.length(); i++) {
      JSONObject testCase = all.getJSONObject(i);
      JSONObject data = testCase.getJSONObject("data");
      assertEquals(data.toString(), expectedString(testCase), PushPayload.tapTarget(stringMap(data)));
    }
  }

  @Test
  public void trackTapClick() throws Exception {
    JSONArray all = cases().getJSONArray("trackTapClick");
    for (int i = 0; i < all.length(); i++) {
      JSONObject testCase = all.getJSONObject(i);
      assertEquals(testCase.getString("name"), testCase.getBoolean("expected"),
          PushPayload.shouldTrackTapClick(stringMap(testCase.getJSONObject("data"))));
    }
  }

  @Test
  public void trackingId() throws Exception {
    JSONArray all = cases().getJSONArray("trackingId");
    for (int i = 0; i < all.length(); i++) {
      JSONObject testCase = all.getJSONObject(i);
      JSONObject data = testCase.getJSONObject("data");
      assertEquals(data.toString(), expectedString(testCase), PushPayload.trackingId(stringMap(data)));
    }
  }

  @Test
  public void carouselImage() throws Exception {
    JSONArray all = cases().getJSONArray("carouselImage");
    for (int i = 0; i < all.length(); i++) {
      JSONObject testCase = all.getJSONObject(i);
      JSONObject data = testCase.getJSONObject("data");
      assertEquals(data.toString(), expectedString(testCase),
          PushPayload.firstCarouselImage(stringMap(data)));
    }
  }

  @Test
  public void pushStyle() throws Exception {
    JSONArray all = cases().getJSONArray("pushStyle");
    for (int i = 0; i < all.length(); i++) {
      JSONObject testCase = all.getJSONObject(i);
      String name = testCase.getString("name");
      JSONObject want = testCase.getJSONObject("expected");
      PushPayload.Style got = PushPayload.style(stringMap(testCase.getJSONObject("data")));
      assertEquals(name, want.getString("type"), got.type);
      assertEquals(name, want.isNull("endsAt") ? 0 : want.getLong("endsAt"), got.endsAt);
      assertEquals(name, want.isNull("progressValue") ? 0 : want.getDouble("progressValue"), got.progressValue, 0);
      assertEquals(name, want.isNull("progressMax") ? 0 : want.getDouble("progressMax"), got.progressMax, 0);
      JSONArray images = want.getJSONArray("images");
      assertEquals(name, images.length(), got.images.size());
      for (int j = 0; j < images.length(); j++) assertEquals(name, images.getString(j), got.images.get(j));
      assertEquals(name, !want.isNull("dismissOnExpire") && want.getBoolean("dismissOnExpire"), got.dismissOnExpire);
      assertEquals(name, want.isNull("progressDirection") ? null : want.getString("progressDirection"), got.progressDirection);
      assertEquals(name, !want.isNull("autoRotate") && want.getBoolean("autoRotate"), got.autoRotate);
      assertEquals(name, want.isNull("textPosition") ? null : want.getString("textPosition"), got.textPosition);
    }
  }

  @Test
  public void isOptikpiPush() throws Exception {
    JSONArray all = cases().getJSONArray("isOptikpiPush");
    for (int i = 0; i < all.length(); i++) {
      JSONObject testCase = all.getJSONObject(i);
      assertEquals(testCase.toString(), testCase.getBoolean("expected"),
          PushPayload.isOptikpiPush(stringMap(testCase.getJSONObject("data"))));
    }
  }

  @Test
  public void progressText() throws Exception {
    JSONArray all = cases().getJSONArray("progressText");
    for (int i = 0; i < all.length(); i++) {
      JSONObject testCase = all.getJSONObject(i);
      assertEquals(testCase.toString(), testCase.getString("expected"),
          PushPayload.progressText(testCase.getDouble("value"), testCase.getDouble("max")));
    }
  }
}
