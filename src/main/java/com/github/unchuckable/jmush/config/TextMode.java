package com.github.unchuckable.jmush.config;

/**
 * The jmush-only {@code text_mode} directive: how text behaves (see {@code model.TextRules}). Not a
 * TinyMUSH setting -- C always behaves as {@link #COMPATIBLE}.
 */
public enum TextMode {
  /** TinyMUSH's behavior: ISO-8859-1 bytes, C-locale ASCII-only character rules. The default. */
  COMPATIBLE,
  /** Unicode text (planned, not implemented yet: the directive reports it and stays compatible). */
  UNICODE
}
