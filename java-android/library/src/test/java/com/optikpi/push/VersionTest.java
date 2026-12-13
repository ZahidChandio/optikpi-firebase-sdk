package com.optikpi.push;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class VersionTest {
  @Test
  public void versionMatchesTheChangelog() throws Exception {
    // Gradle runs unit tests in java-android/library.
    Path changelog = Path.of(System.getProperty("user.dir")).getParent().resolve("CHANGELOG.md");
    String text = new String(Files.readAllBytes(changelog), StandardCharsets.UTF_8);
    Matcher latest = Pattern.compile("(?m)^## (\\S+)").matcher(text);
    assertTrue("CHANGELOG.md has a version heading", latest.find());
    assertEquals(latest.group(1), OptikpiPush.VERSION);
  }
}
