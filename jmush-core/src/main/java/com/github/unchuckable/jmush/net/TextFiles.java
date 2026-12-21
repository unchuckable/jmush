package com.github.unchuckable.jmush.net;

import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Connections.TextFile;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;

/**
 * {@code file_c.c}'s cached text files ({@code fcache}): the connect screens, MOTDs, the new-user,
 * guest and quit texts and the site screens, read at startup (and {@code @readcache}) from the
 * config's {@code *_file} paths, relative to the game directory. A file that can't be read shows
 * nothing, as in C (which logs it).
 */
public final class TextFiles {

  private static final byte[] NOTHING = new byte[0];

  private final Map<TextFile, byte[]> files = new EnumMap<>(TextFile.class);
  private final Map<TextFile, Integer> sizes = new EnumMap<>(TextFile.class);
  private final MushConfig config;
  private final Path gameDirectory;

  private TextFiles(MushConfig config, Path gameDirectory) {
    this.config = config;
    this.gameDirectory = gameDirectory;
  }

  /** No files: every dump shows nothing. */
  public static TextFiles none() {
    return new TextFiles(null, null);
  }

  /** Reads the config's files relative to {@code gameDirectory}. */
  public static TextFiles load(MushConfig config, Path gameDirectory) {
    TextFiles result = new TextFiles(config, gameDirectory);
    result.reload();
    return result;
  }

  /**
   * {@code fcache_load}: reads every file again; C's report of what each holds ("File sizes:
   * Conn...554 Conn/Badsite...130 ..."), -1 for a file it couldn't open.
   */
  public String reload() {
    StringBuilder report = new StringBuilder();
    for (TextFile kind : TextFile.values()) {
      int size = gameDirectory == null ? sizes.getOrDefault(kind, -1) : read(kind);
      report.append(report.isEmpty() ? "File sizes: " : "  ");
      report.append(kind.description()).append("...").append(size);
    }
    return report.toString();
  }

  /** Sets a file's text directly (tests), converted as if read from disk. */
  public TextFiles with(TextFile kind, String text) {
    byte[] converted = convert(text.getBytes(StandardCharsets.ISO_8859_1));
    files.put(kind, converted);
    sizes.put(kind, converted.length);
    return this;
  }

  private int read(TextFile kind) {
    try {
      byte[] converted = convert(Files.readAllBytes(gameDirectory.resolve(kind.path(config))));
      files.put(kind, converted);
      sizes.put(kind, converted.length);
      return converted.length;
    } catch (IOException e) {
      files.remove(kind);
      sizes.remove(kind);
      return -1;
    }
  }

  /** {@code fcache_read}: newlines become CRLF, CRs and NULs vanish. */
  private static byte[] convert(byte[] raw) {
    ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length + raw.length / 16);
    for (byte b : raw) {
      switch (b) {
        case '\n' -> {
          out.write('\r');
          out.write('\n');
        }
        case '\r', 0 -> {
          // dropped
        }
        default -> out.write(b);
      }
    }
    return out.toByteArray();
  }

  /** {@code fcache_dump}: the file's bytes, or none. */
  byte[] get(TextFile kind) {
    return files.getOrDefault(kind, NOTHING);
  }
}
