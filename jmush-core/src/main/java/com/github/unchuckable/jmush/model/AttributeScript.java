package com.github.unchuckable.jmush.model;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * A script stored as an attribute value: its language and plain source. The value's ordinary text
 * is {@link #encoded()} ({@code <language>:1:<base64 of the deflated source>}), which holds nothing
 * mushcode evaluates and matches no {@code $} or {@code ^} pattern -- so every path that only knows
 * about text is harmless. Only code that asks for the script sees the source. jmush-only.
 */
public record AttributeScript(String language, String source) {

  /** The most characters of source, and of the encoded form (C's LBUF, for the flatfile). */
  public static final int MAX_LENGTH = 8000;

  private static final Pattern ENCODED = Pattern.compile("([a-z][a-z0-9_]*):1:([A-Za-z0-9+/=]+)");

  /** The value's text: the language, the encoding's version and the encoded source. */
  public String encoded() {
    Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
    try {
      deflater.setInput(source.getBytes(StandardCharsets.ISO_8859_1));
      deflater.finish();
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[1024];
      while (!deflater.finished()) {
        out.write(buffer, 0, deflater.deflate(buffer));
      }
      return language + ":1:" + Base64.getEncoder().encodeToString(out.toByteArray());
    } finally {
      deflater.end();
    }
  }

  /** The script {@code text} encodes, if it is one of at most {@link #MAX_LENGTH} characters. */
  public static Optional<AttributeScript> decode(String text) {
    var match = ENCODED.matcher(text);
    if (!match.matches()) {
      return Optional.empty();
    }
    Inflater inflater = new Inflater();
    try {
      inflater.setInput(Base64.getDecoder().decode(match.group(2)));
      byte[] source = new byte[MAX_LENGTH + 1];
      int length = 0;
      while (!inflater.finished() && length < source.length) {
        int n = inflater.inflate(source, length, source.length - length);
        if (n == 0) {
          break;
        }
        length += n;
      }
      if (!inflater.finished() || length > MAX_LENGTH) {
        return Optional.empty();
      }
      return Optional.of(
          new AttributeScript(
              match.group(1), new String(source, 0, length, StandardCharsets.ISO_8859_1)));
    } catch (DataFormatException | IllegalArgumentException e) {
      return Optional.empty();
    } finally {
      inflater.end();
    }
  }
}
