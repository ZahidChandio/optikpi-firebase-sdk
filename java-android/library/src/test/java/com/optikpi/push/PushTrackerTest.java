package com.optikpi.push;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PushTrackerTest {
  private static final long NOW = 1_767_225_600_000L;

  @Test
  public void sentReportsAreForgottenAfter30Days() {
    assertFalse(PushTracker.isExpired(NOW - 1000, NOW));
    assertFalse(PushTracker.isExpired(NOW - PushTracker.SENT_KEEP_MS, NOW));
    assertTrue(PushTracker.isExpired(NOW - PushTracker.SENT_KEEP_MS - 1, NOW));
  }

  @Test
  public void aKeptReportHoldsOnlyItsIdStatusAndAttempts() throws Exception {
    org.json.JSONObject entry =
        new org.json.JSONObject(PushTracker.pendingEntry("t1", "click", 2, java.util.Collections.emptyMap()));
    assertTrue(entry.length() == 3);
    assertTrue(entry.getString("trackingId").equals("t1"));
    assertTrue(entry.getString("status").equals("click"));
    assertTrue(entry.getInt("attempts") == 2);
  }

  @Test
  public void aKeptReportHoldsThePushsReportFields() throws Exception {
    java.util.Map<String, String> data = new java.util.HashMap<>();
    data.put("analyticsLabel", "t1");
    data.put("environment", "PROD");
    data.put("title", "Hi");
    java.util.Map<String, String> fields =
        PushTracker.reportedFields(data, java.util.Arrays.asList("environment", "missing"));
    assertTrue(fields.equals(java.util.Collections.singletonMap("environment", "PROD")));
    org.json.JSONObject entry = new org.json.JSONObject(PushTracker.pendingEntry("t1", "click", 1, fields));
    assertTrue(entry.getJSONObject("fields").getString("environment").equals("PROD"));
    assertFalse(entry.has("title"));
  }

  @Test
  public void entriesFromOlderBuildsAreForgotten() {
    assertTrue(PushTracker.isExpired(Boolean.TRUE, NOW));
    assertTrue(PushTracker.isExpired(null, NOW));
  }
}
