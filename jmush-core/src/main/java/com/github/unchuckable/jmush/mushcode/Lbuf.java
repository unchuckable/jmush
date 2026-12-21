package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.clib.CBuffers;

/**
 * C's large buffer ({@code LBUF}, {@code alloc.h}): every string an evaluation builds -- {@code
 * exec()}'s output, a function's result, an argument, a {@code %q} register -- lives in one, so no
 * value ever exceeds {@link #MAX_LENGTH} characters. The two ways C's writers cut at its end are
 * here too: {@link #appendTruncating} ({@code safe_chr} loops, {@code safe_known_str}, {@code
 * exec()}'s copy of literal text: cut wherever the buffer ends) and {@link #appendSafeStr} ({@code
 * safe_str}: a string that doesn't fit is cut only while more than 7 characters of room remain,
 * else dropped whole).
 */
public final class Lbuf {

  /** {@code LBUF_SIZE}. */
  public static final int SIZE = CBuffers.LBUF_SIZE;

  /** {@code LBUF_SIZE - 1}: the longest string an LBUF holds (the last byte is the NUL). */
  public static final int MAX_LENGTH = SIZE - 1;

  /** {@code SBUF_SIZE}. */
  public static final int SBUF_SIZE = CBuffers.SBUF_SIZE;

  /**
   * How full a buffer may be when a nested {@code exec()} starts writing into it: past this, C
   * evaluates into a fresh LBUF and copies the result back with {@code safe_str} ({@code eval.c}'s
   * "extend the buffer" step, {@code LBUF_SIZE - SBUF_SIZE}).
   */
  public static final int NESTED_EXEC_THRESHOLD = SIZE - SBUF_SIZE;

  /**
   * {@code safe_str}'s threshold: a string that doesn't fit is cut only while more than this many
   * characters of room remain, else dropped whole.
   */
  private static final int SAFE_STR_MIN_CUT_ROOM = 7;

  private Lbuf() {}

  /** {@code value} cut to {@link #MAX_LENGTH} characters; {@code value} itself if it fits. */
  public static Value cap(Value value) {
    String s = value.asString();
    return s.length() <= MAX_LENGTH ? value : Value.of(s.substring(0, MAX_LENGTH));
  }

  /** {@code s} cut to {@link #MAX_LENGTH} characters; {@code s} itself if it fits. */
  public static String cap(String s) {
    return s.length() <= MAX_LENGTH ? s : s.substring(0, MAX_LENGTH);
  }

  /**
   * Appends as much of {@code s} as fits, cut wherever the buffer ends (C's {@code safe_chr} loops,
   * and {@code safe_ltos} near the end of the buffer): unlike {@link #appendSafeStr}, a string that
   * doesn't fit is cut wherever the buffer ends.
   */
  public static void appendTruncating(StringBuilder buf, CharSequence s) {
    appendTruncating(buf, s, 0, s.length());
  }

  /** {@link #appendTruncating(StringBuilder, CharSequence)} on {@code s[from, to)}. */
  public static void appendTruncating(StringBuilder buf, CharSequence s, int from, int to) {
    appendTruncating(buf, s, from, to, MAX_LENGTH);
  }

  /**
   * {@link #appendTruncating(StringBuilder, CharSequence, int, int)} into a buffer that ends at
   * {@code maxLength} instead of {@link #MAX_LENGTH}.
   */
  public static void appendTruncating(
      StringBuilder buf, CharSequence s, int from, int to, int maxLength) {
    int room = maxLength - buf.length();
    if (room > 0) {
      buf.append(s, from, Math.min(to, from + room));
    }
  }

  /**
   * C's {@code safe_str} ({@code stringutil.c}'s {@code safe_copy_str}): appends {@code s} whole if
   * it fits. If it doesn't, C first copies up to 7 characters <i>without</i> advancing the buffer
   * pointer and only commits them if a bulk copy follows -- so the cut prefix survives only when
   * more than 7 characters of room remain; with 7 or fewer, <i>nothing</i> is written.
   * Oracle-verified via {@code rjust}, which pads first and then {@code safe_str}s its argument:
   * {@code strlen(rjust(abcdefghij,8001))} is {@code 7999} (8 characters of room, {@code abcdefgh}
   * kept), {@code strlen(rjust(abcdefghij,8002))} is {@code 7992} (7 characters of room, string
   * dropped), and {@code rjust(hi,8000)} is 7998 spaces with no {@code h}.
   *
   * @return {@code true} if {@code s} didn't fit whole (C {@code safe_str}'s nonzero return, which
   *     e.g. {@code lnum()} uses to stop generating)
   */
  public static boolean appendSafeStr(StringBuilder buf, String s) {
    return appendSafeStr(buf, s, MAX_LENGTH);
  }

  /**
   * {@link #appendSafeStr(StringBuilder, String)} into a buffer that ends at {@code maxLength}
   * instead of {@link #MAX_LENGTH}.
   */
  public static boolean appendSafeStr(StringBuilder buf, String s, int maxLength) {
    int room = maxLength - buf.length();
    if (s.length() <= room) {
      buf.append(s);
      return false;
    }
    if (room > SAFE_STR_MIN_CUT_ROOM) {
      buf.append(s, 0, room);
    }
    return true;
  }
}
