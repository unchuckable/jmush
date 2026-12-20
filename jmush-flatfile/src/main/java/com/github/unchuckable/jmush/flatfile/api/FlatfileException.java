package com.github.unchuckable.jmush.flatfile.api;

/** A flatfile that can't be read: the wrong format, or damaged. */
public final class FlatfileException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public FlatfileException(String message) {
    super(message);
  }
}
