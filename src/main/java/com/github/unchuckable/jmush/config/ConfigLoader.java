package com.github.unchuckable.jmush.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Reads a {@code netmush.conf} the way {@code conf.c}'s {@code cf_include} does: a line starting
 * with {@code #} is a comment; otherwise the directive is the first word (after leading whitespace)
 * and the value is the rest, with a trailing {@code #} comment and trailing whitespace removed.
 * {@code include <file>} reads another file there and then; jmush resolves it relative to the
 * including file's directory (C uses the working directory, which is the game directory the config
 * lives in -- the same thing in practice). Files are read as ISO-8859-1, like the C server.
 */
public final class ConfigLoader {

  private static final int MAX_INCLUDE_DEPTH = 16;

  private ConfigLoader() {
    // static helpers, do not instantiate
  }

  /** Loads {@code file} (and its includes) over C's defaults. */
  public static MushConfig load(Path file) {
    MushConfig config = new MushConfig();
    read(config, file, new MushConfig.Source(file.getFileName().toString(), 0), 0);
    return config;
  }

  private static void read(MushConfig config, Path file, MushConfig.Source from, int depth) {
    List<String> lines;
    try {
      lines = Files.readAllLines(file, StandardCharsets.ISO_8859_1);
    } catch (IOException e) {
      config.includeFailed(file.toString(), from);
      return;
    }
    String name = file.getFileName().toString();
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i);
      if (line.startsWith("#")) {
        continue;
      }
      String trimmed = line.substring(skipSpace(line, 0));
      int space = 0;
      while (space < trimmed.length() && !isSpace(trimmed.charAt(space))) {
        space++;
      }
      String directive = trimmed.substring(0, space);
      String value = trimmed.substring(skipSpace(trimmed, space));
      int comment = value.indexOf('#');
      if (comment >= 0) {
        value = value.substring(0, comment);
      }
      value = value.substring(0, endWithoutSpace(value));
      if (directive.isEmpty()) {
        continue; // C would log a "not found" for the empty directive; nothing to record
      }
      MushConfig.Source source = new MushConfig.Source(name, i + 1);
      if (directive.equals("include")) {
        if (depth >= MAX_INCLUDE_DEPTH) {
          config.includeFailed(value + " (include nesting too deep)", source);
        } else {
          read(config, file.resolveSibling(value), source, depth + 1);
        }
        continue;
      }
      config.set(directive, value, source);
    }
  }

  /** C's {@code isspace} in the C locale (Java's whitespace rules also take codes 28-31). */
  private static boolean isSpace(char c) {
    return c == ' ' || (c >= '\t' && c <= '\r');
  }

  private static int skipSpace(String s, int i) {
    while (i < s.length() && isSpace(s.charAt(i))) {
      i++;
    }
    return i;
  }

  private static int endWithoutSpace(String s) {
    int end = s.length();
    while (end > 0 && isSpace(s.charAt(end - 1))) {
      end--;
    }
    return end;
  }
}
