package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * How text -- as opposed to MUSH syntax -- behaves: case mapping and case-insensitive comparison of
 * what players write and name things, and the encoding of bytes at the server's boundaries. One
 * instance per server, chosen by the jmush-only {@code text_mode} directive ({@link
 * Database#text()}).
 *
 * <p>MUSH syntax stays C-locale ASCII in every mode ({@link CLocale}): {@code %}-letters, digits
 * and numbers, whitespace, and flag/attribute/function names.
 *
 * <p>{@link #COMPATIBLE} is TinyMUSH's behavior: bytes are ISO-8859-1 (one byte, one character,
 * lossless for any byte, so even UTF-8 from clients passes through byte for byte), and only ASCII
 * letters have case. A Unicode mode is planned; besides implementing these methods, it has to
 * decide what length means ({@code strlen}/{@code mid}/LBUF: code points or grapheme clusters),
 * case folding in {@code WildcardMatcher}, and collation for {@code comp}/{@code sort} -- those are
 * still ASCII-only and need routing through here when it's built.
 */
public interface TextRules {

  /** Uppercased text ({@code ucstr}); {@code s} itself if nothing changes. */
  String toUpper(String s);

  /** Lowercased text ({@code lcstr}); {@code s} itself if nothing changes. */
  String toLower(String s);

  /** {@code s} with its first character uppercased ({@code capstr}, {@code %N}). */
  String capitalize(String s);

  /** One character case-folded, for comparing names and text without regard to case. */
  char fold(char c);

  /** Whether {@code c} belongs to a word, for word-prefix name matching ({@code string_match}). */
  boolean isWordChar(char c);

  /** Text equal without regard to case. */
  default boolean equalsIgnoreCase(String a, String b) {
    if (a.length() != b.length()) {
      return false;
    }
    for (int i = 0; i < a.length(); i++) {
      if (fold(a.charAt(i)) != fold(b.charAt(i))) {
        return false;
      }
    }
    return true;
  }

  /** The encoding of bytes on connections and in the flatfile. */
  Charset charset();

  /**
   * What of a line typed on a connection reaches the server ({@code bsd.c}'s {@code
   * process_input}). In compatible mode only printable ASCII (codes 32-126) is kept -- tab, every
   * other control character and every byte from 128 up are dropped, so non-ASCII text can only come
   * from the database itself -- backspace and DEL delete the character before them, and at most
   * {@link #MAX_INPUT_LINE} characters are kept.
   */
  String filterInput(String line);

  /**
   * {@code process_input}'s line buffer: {@code LBUF_SIZE} (8000) minus the command block header (8
   * bytes in a 64-bit build) minus the terminating NUL.
   */
  int MAX_INPUT_LINE = 8000 - 8 - 1;

  /** TinyMUSH's behavior: ISO-8859-1, and the C locale's ASCII-only character rules. */
  TextRules COMPATIBLE =
      new TextRules() {
        @Override
        public String toUpper(String s) {
          return CLocale.toUpper(s);
        }

        @Override
        public String toLower(String s) {
          return CLocale.toLower(s);
        }

        @Override
        public String capitalize(String s) {
          if (s.isEmpty() || !(s.charAt(0) >= 'a' && s.charAt(0) <= 'z')) {
            return s;
          }
          return CLocale.toUpper(s.charAt(0)) + s.substring(1);
        }

        @Override
        public char fold(char c) {
          return CLocale.toLower(c);
        }

        @Override
        public boolean isWordChar(char c) {
          return CLocale.isAlnum(c);
        }

        @Override
        public Charset charset() {
          return StandardCharsets.ISO_8859_1;
        }

        @Override
        public String filterInput(String line) {
          StringBuilder kept = null;
          for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            boolean keep = c >= ' ' && c < 127;
            if (keep && kept == null) {
              continue; // still a prefix of the input, unchanged
            }
            if (kept == null) {
              kept = new StringBuilder(line.length()).append(line, 0, i);
            }
            if (c == '\b' || c == 127) {
              if (kept.length() > 0) {
                kept.setLength(kept.length() - 1);
              }
            } else if (keep && kept.length() < MAX_INPUT_LINE) {
              kept.append(c);
            }
          }
          if (kept == null) {
            return line.length() <= MAX_INPUT_LINE ? line : line.substring(0, MAX_INPUT_LINE);
          }
          return kept.toString();
        }

        @Override
        public String toString() {
          return "compatible";
        }
      };
}
