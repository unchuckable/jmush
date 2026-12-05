package com.github.unchuckable.jmush.net;

import com.github.unchuckable.jmush.config.MushConfig;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;

/**
 * {@code file_c.c}'s cached text files ({@code fcache}): the connect screen, MOTDs, the new-user
 * and quit texts, read once at startup from the config's {@code *_file} paths (relative to the game
 * directory). A file that can't be read shows nothing, as in C (which logs it).
 */
public final class TextFiles {

  /** The files jmush shows so far (C's {@code FC_*}). */
  public enum Kind {
    CONNECT,
    MOTD,
    WIZMOTD,
    NEWUSER,
    QUIT,
    DOWN,
    FULL,
    HTMLCONN
  }

  private static final byte[] NOTHING = new byte[0];

  private final Map<Kind, byte[]> files = new EnumMap<>(Kind.class);

  private TextFiles() {}

  /** No files: every dump shows nothing. */
  public static TextFiles none() {
    return new TextFiles();
  }

  /** Reads the config's files relative to {@code gameDirectory}. */
  public static TextFiles load(MushConfig config, Path gameDirectory) {
    TextFiles result = new TextFiles();
    result.read(Kind.CONNECT, gameDirectory.resolve(config.connectFile()));
    result.read(Kind.MOTD, gameDirectory.resolve(config.motdFile()));
    result.read(Kind.WIZMOTD, gameDirectory.resolve(config.wizardMotdFile()));
    result.read(Kind.NEWUSER, gameDirectory.resolve(config.newuserFile()));
    result.read(Kind.QUIT, gameDirectory.resolve(config.quitFile()));
    result.read(Kind.DOWN, gameDirectory.resolve(config.downFile()));
    result.read(Kind.FULL, gameDirectory.resolve(config.fullFile()));
    result.read(Kind.HTMLCONN, gameDirectory.resolve(config.htmlConnectFile()));
    return result;
  }

  /** Sets a file's text directly (tests), converted as if read from disk. */
  public TextFiles with(Kind kind, String text) {
    files.put(kind, convert(text.getBytes(StandardCharsets.ISO_8859_1)));
    return this;
  }

  private void read(Kind kind, Path path) {
    try {
      files.put(kind, convert(Files.readAllBytes(path)));
    } catch (IOException e) {
      files.remove(kind);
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
  byte[] get(Kind kind) {
    return files.getOrDefault(kind, NOTHING);
  }
}
