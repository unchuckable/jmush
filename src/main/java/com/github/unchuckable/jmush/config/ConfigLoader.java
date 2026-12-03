package com.github.unchuckable.jmush.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Reads a {@code netmush.conf} the way {@code conf.c}'s {@code cf_include} does: a line starting
 * with {@code #} is a comment; otherwise the directive is the first word (after leading whitespace)
 * and the value is the rest, with a trailing {@code #} comment and trailing whitespace removed.
 * {@code include <file>} reads another file there and then; jmush resolves it relative to the
 * including file's directory (C uses the working directory, which is the game directory the config
 * lives in -- the same thing in practice). Files are read as ISO-8859-1, like the C server.
 *
 * <p>Lines are what C's {@code fgets(buf, LBUF_SIZE, fp)} loop sees: only {@code \n} ends a line (a
 * {@code \r} is trailing white space), a line longer than 7999 characters is read as several, a NUL
 * ends the line's text, and a last line without a newline is never read -- the loop tests {@code
 * feof} before using what {@code fgets} returned (reported as {@code IGNORED_LINE}).
 *
 * <p><b>Deliberate divergence:</b> C follows {@code include}s without any limit, so a file that
 * includes itself recurses until the server runs out of file descriptors or stack. jmush refuses an
 * include of a file already being read (compared by real path), nesting deeper than {@value
 * #MAX_INCLUDE_DEPTH} and more than {@value #MAX_INCLUDES} includes in all (which bounds the work
 * of a file included many times over); each is reported as {@code INCLUDE_FAILED}.
 */
public final class ConfigLoader {

  static final int MAX_INCLUDE_DEPTH = 16;
  static final int MAX_INCLUDES = 256;

  /** C's {@code LBUF_SIZE}: {@code fgets} reads at most one less per call. */
  private static final int LBUF_SIZE = 8000;

  private final MushConfig config = new MushConfig();

  /** Real paths of the files being read, innermost last. */
  private final Deque<Path> chain = new ArrayDeque<>();

  private int includes;

  private ConfigLoader() {}

  /** Loads {@code file} (and its includes) over C's defaults. */
  public static MushConfig load(Path file) {
    ConfigLoader loader = new ConfigLoader();
    loader.read(file, new MushConfig.Source(displayName(file), 0));
    return loader.config;
  }

  private static String displayName(Path file) {
    Path name = file.getFileName();
    return name == null ? file.toString() : name.toString();
  }

  private void read(Path file, MushConfig.Source from) {
    String text;
    Path real;
    try {
      real = file.toRealPath();
      text = new String(Files.readAllBytes(real), StandardCharsets.ISO_8859_1);
    } catch (IOException | SecurityException e) {
      config.includeFailed(file.toString(), from);
      return;
    }
    if (chain.contains(real)) {
      config.includeFailed(file + " (include cycle)", from);
      return;
    }
    chain.addLast(real);
    try {
      readLines(text, displayName(file));
    } finally {
      chain.removeLast();
    }
  }

  /** {@code cf_include}'s {@code fgets}/{@code feof} loop over {@code text}. */
  private void readLines(String text, String name) {
    int pos = 0;
    int lineNumber = 1;
    while (pos < text.length()) {
      // fgets: through the next newline, at most LBUF_SIZE - 1 characters
      int limit = Math.min(text.length(), pos + LBUF_SIZE - 1);
      int newline = text.indexOf('\n', pos);
      boolean complete = newline >= 0 && newline < limit;
      int end = complete ? newline + 1 : limit;
      String chunk = text.substring(pos, end);
      MushConfig.Source source = new MushConfig.Source(name, lineNumber);
      pos = end;
      if (complete) {
        lineNumber++;
      } else if (end == text.length() && chunk.length() < LBUF_SIZE - 1) {
        // fgets ran into the end of the file: feof is set, and the loop stops before the line
        String directive = directiveOf(chunk);
        if (!chunk.startsWith("#") && !directive.isEmpty()) {
          config.ignoredLine(directive, chunk, source);
        }
        return;
      }
      line(chunk, source);
    }
  }

  private void line(String chunk, MushConfig.Source source) {
    if (chunk.startsWith("#")) {
      return;
    }
    String line = chunk;
    for (int i = 0; i < line.length(); i++) {
      if (line.charAt(i) == '\n' || line.charAt(i) == '\0') {
        line = line.substring(0, i);
        break;
      }
    }
    int start = skipSpace(line, 0);
    int space = start;
    while (space < line.length() && !CText.isSpace(line.charAt(space))) {
      space++;
    }
    String directive = line.substring(start, space);
    String value = line.substring(skipSpace(line, space));
    int comment = value.indexOf('#');
    if (comment >= 0) {
      value = value.substring(0, comment);
    }
    value = value.substring(0, endWithoutSpace(value));
    if (directive.isEmpty()) {
      return; // C would log a "not found" for the empty directive; nothing to record
    }
    if (directive.equals("include")) {
      include(value, source);
    } else {
      config.set(directive, value, source);
    }
  }

  private void include(String value, MushConfig.Source source) {
    if (chain.size() > MAX_INCLUDE_DEPTH) {
      config.includeFailed(value + " (include nesting too deep)", source);
      return;
    }
    if (++includes > MAX_INCLUDES) {
      config.includeFailed(value + " (more than " + MAX_INCLUDES + " includes)", source);
      return;
    }
    Path target;
    try {
      target = chain.getLast().resolveSibling(value);
    } catch (InvalidPathException e) {
      config.includeFailed(value + " (" + e.getReason() + ")", source);
      return;
    }
    read(target, source);
  }

  private static String directiveOf(String chunk) {
    int start = skipSpace(chunk, 0);
    int end = start;
    while (end < chunk.length() && !CText.isSpace(chunk.charAt(end))) {
      end++;
    }
    return chunk.substring(start, end);
  }

  private static int skipSpace(String s, int i) {
    while (i < s.length() && CText.isSpace(s.charAt(i))) {
      i++;
    }
    return i;
  }

  private static int endWithoutSpace(String s) {
    int end = s.length();
    while (end > 0 && CText.isSpace(s.charAt(end - 1))) {
      end--;
    }
    return end;
  }
}
