package com.github.unchuckable.jmush.mushcode;

/** {@code html_escape}'s four entities, shared by the function and Pueblo delivery. */
public final class Html {

  private Html() {
    // static helpers, do not instantiate
  }

  /** {@code < > & "} as entities, nothing else; {@code s} itself when it has none of them. */
  public static String escape(String s) {
    int i = 0;
    while (i < s.length() && entity(s.charAt(i)) == null) {
      i++;
    }
    if (i == s.length()) {
      return s;
    }
    StringBuilder out = new StringBuilder(s.length() + 16).append(s, 0, i);
    for (; i < s.length(); i++) {
      char c = s.charAt(i);
      String e = entity(c);
      if (e == null) {
        out.append(c);
      } else {
        out.append(e);
      }
    }
    return out.toString();
  }

  private static String entity(char c) {
    return switch (c) {
      case '<' -> "&lt;";
      case '>' -> "&gt;";
      case '&' -> "&amp;";
      case '"' -> "&quot;";
      default -> null;
    };
  }
}
