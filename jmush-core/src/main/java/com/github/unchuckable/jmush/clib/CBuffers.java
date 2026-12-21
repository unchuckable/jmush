package com.github.unchuckable.jmush.clib;

/**
 * C's buffer sizes ({@code alloc.h}): where C cuts a string at its buffer, jmush cuts it at the
 * same length.
 */
public final class CBuffers {

  /** {@code SBUF_SIZE}: names and short words. */
  public static final int SBUF_SIZE = 64;

  /** {@code MBUF_SIZE}: medium texts, e.g. a {@code @doing} or a folder name. */
  public static final int MBUF_SIZE = 400;

  /** {@code LBUF_SIZE}: a softcode value or a line. */
  public static final int LBUF_SIZE = 8000;

  private CBuffers() {}
}
