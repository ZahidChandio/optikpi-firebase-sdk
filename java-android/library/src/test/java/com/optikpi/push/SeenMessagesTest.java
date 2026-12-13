package com.optikpi.push;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.Test;

public class SeenMessagesTest {
  private static final long NOW = 1_767_225_600_000L;

  @Test
  public void forgetsExpiredAndForeignEntries() {
    Map<String, Object> seen = new HashMap<>();
    seen.put("recent", NOW - 1000);
    seen.put("old", NOW - SeenMessages.KEEP_MS - 1);
    seen.put("foreign", "text");
    List<String> forget = SeenMessages.toForget(seen, NOW);
    assertEquals(2, forget.size());
    assertTrue(forget.contains("old"));
    assertTrue(forget.contains("foreign"));
  }

  @Test
  public void keepsRoomForOneMoreUnderTheCap() {
    Map<String, Object> seen = new HashMap<>();
    for (int i = 0; i < SeenMessages.MAX_ENTRIES; i++) seen.put("m" + i, NOW - 1000 + i);
    List<String> forget = SeenMessages.toForget(seen, NOW);
    assertEquals(List.of("m0"), forget);
  }
}
