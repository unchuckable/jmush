package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.Set;

/**
 * {@code look.c}'s attribute display: {@code view_atr} in its three forms ({@code examine}'s plain
 * one, {@code /pretty}'s {@code pretty_print} and {@code /pairs}' {@code pairs_print}).
 */
final class AttributeView {

  /** How a value is shown ({@code view_atr}'s {@code is_special}). */
  enum Mode {
    /** 0: {@code NAME [#owner flags]: text}. */
    PLAIN,
    /** 1: {@code pretty_print}, softcode broken into indented lines. */
    PRETTY,
    /** 2: {@code pairs_print}, matching brackets colored by depth. */
    PAIRS
  }

  private static final String ANSI_RED = Ansi.ESC + "[31m";
  private static final String[] COLORS = {
    Ansi.ESC + "[35m", Ansi.ESC + "[32m", Ansi.ESC + "[33m", Ansi.ESC + "[36m", Ansi.ESC + "[34m"
  };
  private static final String INDENT = "  ";

  private AttributeView() {
    // static helpers, do not instantiate
  }

  /**
   * {@code view_atr}: one attribute of {@code thing} ({@code text} owned by {@code owner}, with the
   * instance {@code flags}), a lock printed {@code examine}-style. Without control of {@code thing}
   * or ownership of the value, no owner or flags; with {@code skipTag}, a {@code Desc} without a
   * tag shows as its bare text.
   */
  static void view(
      ExecutionContext ctx,
      MushObject player,
      MushObject thing,
      AttributeDefinition attribute,
      String text,
      DbRef owner,
      Set<AttributeFlag> flags,
      boolean skipTag,
      Mode mode) {
    if (attribute.hasFlag(AttributeFlag.IS_LOCK)) {
      text = lockText(ctx, player, text);
    }
    boolean bareDesc = skipTag && attribute == BuiltinAttributes.DESC;
    if (!AttributeAccess.controls(ctx, player, thing) && !player.getOwner().equals(owner)) {
      if (!bareDesc) {
        // C's pretty form here has a format with one argument too few; jmush adds nothing
        notify(ctx, player, Ansi.HILITE + attribute.name() + ":" + Ansi.NORMAL, text, mode);
        return;
      }
      // C has no return here: the bare description is shown, then again below
      Notify.notify(ctx, player, text);
    }
    StringBuilder letters = new StringBuilder();
    letter(letters, flags, AttributeFlag.LOCK, '+');
    letter(letters, flags, AttributeFlag.NOPROG, '$');
    letter(letters, flags, AttributeFlag.HTML, 'H');
    letter(letters, flags, AttributeFlag.PRIVATE, 'I');
    letter(letters, flags, AttributeFlag.NOPARSE, 'P');
    letter(letters, flags, AttributeFlag.REGEXP, 'R');
    letter(letters, flags, AttributeFlag.VISUAL, 'V');
    letter(letters, flags, AttributeFlag.DARK, 'd');
    letter(letters, flags, AttributeFlag.GOD, 'g');
    letter(letters, flags, AttributeFlag.MDARK, 'm');
    letter(letters, flags, AttributeFlag.WIZARD, 'w');
    String tag;
    if (!owner.equals(thing.getOwner()) && !owner.equals(DbRef.NOTHING)) {
      tag = Ansi.HILITE + attribute.name() + " [" + owner + letters + "]:" + Ansi.NORMAL;
    } else if (!letters.isEmpty()) {
      tag = Ansi.HILITE + attribute.name() + " [" + letters + "]:" + Ansi.NORMAL;
    } else if (!bareDesc) {
      tag = Ansi.HILITE + attribute.name() + ":" + Ansi.NORMAL;
    } else {
      tag = null;
    }
    notify(ctx, player, tag, text, mode);
  }

  /** A script attribute in {@code examine}: {@code NAME [S...]:}, then its source. */
  static void viewScript(
      ExecutionContext ctx,
      MushObject player,
      MushObject thing,
      AttributeDefinition attribute,
      Resolved value) {
    StringBuilder tag = new StringBuilder(Ansi.HILITE).append(attribute.name()).append(" [");
    if (!value.owner().equals(thing.getOwner()) && !value.owner().equals(DbRef.NOTHING)) {
      tag.append(value.owner());
    }
    tag.append('S');
    letter(tag, value.flags(), AttributeFlag.LOCK, '+');
    letter(tag, value.flags(), AttributeFlag.PRIVATE, 'I');
    letter(tag, value.flags(), AttributeFlag.VISUAL, 'V');
    letter(tag, value.flags(), AttributeFlag.WIZARD, 'w');
    tag.append(' ').append(value.script().language()).append("]:").append(Ansi.NORMAL);
    sourceLines(ctx, player, tag.toString(), value.script().source(), false);
  }

  /**
   * Tells {@code player} {@code head} and {@code source}, several lines to a message (an empty
   * message would be lost); with {@code upload}, as the lines {@code @script} takes.
   */
  static void sourceLines(
      ExecutionContext ctx, MushObject player, String head, String source, boolean upload) {
    StringBuilder out = new StringBuilder(head);
    for (String line : source.split("\n", -1)) {
      if (upload && !line.isEmpty() && line.chars().allMatch(c -> c == '.')) {
        line = "." + line;
      }
      if (!line.isEmpty() && out.length() + line.length() + 2 > 7900) {
        Notify.notify(ctx, player, out.toString());
        out.setLength(0);
        out.append(line);
      } else {
        out.append("\r\n").append(line);
      }
    }
    if (upload) {
      out.append("\r\n.");
    }
    Notify.notify(ctx, player, out.toString());
  }

  private static void notify(
      ExecutionContext ctx, MushObject player, String tag, String text, Mode mode) {
    String line =
        switch (mode) {
          case PRETTY -> prettyPrint(tag == null ? "" : tag, text);
          case PAIRS -> (tag == null ? "" : tag + " ") + pairsPrint(text);
          case PLAIN -> tag == null ? text : tag + " " + text;
        };
    Notify.notify(ctx, player, Lbuf.cap(line));
  }

  private static void letter(
      StringBuilder out, Set<AttributeFlag> flags, AttributeFlag flag, char letter) {
    if (flags.contains(flag)) {
      out.append(letter);
    }
  }

  /**
   * {@code pretty_print}: {@code name}, then {@code text} -- softcode ({@code $}/{@code ^} patterns
   * after their {@code :}, {@code @}/{@code &} commands, {@code #obj command}) broken into lines at
   * {@code ;}, {@code {} and {@code }}, indented by brace depth -- and a closing {@code -} line. A
   * {@code #}-list of dbrefs is left alone, and so is a pattern without {@code :}.
   */
  static String prettyPrint(String name, String text) {
    StringBuilder out = new StringBuilder(name);
    int p = 0;
    char first = text.isEmpty() ? 0 : text.charAt(0);
    switch (first) {
      case '$', '^' -> {
        while (p < text.length() && text.charAt(p) != ':') {
          out.append(text.charAt(p++));
        }
        if (p >= text.length()) {
          return Lbuf.cap(out.toString());
        }
        out.append(':');
        do {
          p++;
        } while (p < text.length() && CLocale.isSpace(text.charAt(p)));
        if (!prettyFormat(out, text, p)) {
          return Lbuf.cap(out.toString());
        }
      }
      case '@', '&' -> {
        if (!prettyFormat(out, text, p)) {
          return Lbuf.cap(out.toString());
        }
      }
      case '#' -> {
        int word = CLocale.skipNonSpace(text, 0);
        word = CLocale.skipSpace(text, word);
        if (word >= text.length() || text.charAt(word) == '#') {
          out.append(text);
          return Lbuf.cap(out.toString());
        }
        if (!prettyFormat(out, text, p)) {
          return Lbuf.cap(out.toString());
        }
      }
      default -> out.append(text);
    }
    if (out.isEmpty() || out.charAt(out.length() - 1) != '\n') {
      out.append("\r\n");
    }
    out.append('-');
    return Lbuf.cap(out.toString());
  }

  /**
   * {@code pretty_format}; false where C stops at a trailing backslash (it copies the NUL that ends
   * the text, so nothing written after it shows).
   */
  private static boolean prettyFormat(StringBuilder out, String text, int p) {
    int indent = 0;
    out.append("\r\n");
    while (p < text.length()) {
      char c = text.charAt(p);
      switch (c) {
        case '\\' -> {
          out.append(c);
          p++;
          if (p >= text.length()) {
            return false;
          }
          out.append(text.charAt(p));
        }
        case '{' -> {
          out.append("\r\n");
          indent(out, indent);
          out.append(c).append("\r\n");
          indent++;
          indent(out, indent);
          p = skipBlanks(text, p);
        }
        case '}' -> {
          if (indent > 0) {
            indent--;
          }
          out.append("\r\n");
          indent(out, indent);
          out.append(c).append("\r\n");
          indent(out, indent);
          p = skipBlanks(text, p);
        }
        case ';' -> {
          out.append(c).append("\r\n");
          indent(out, indent);
          p = skipBlanks(text, p);
        }
        default -> out.append(c);
      }
      p++;
    }
    if (out.charAt(out.length() - 1) != '\n') {
      out.append("\r\n");
    }
    return true;
  }

  private static void indent(StringBuilder out, int levels) {
    for (int i = 0; i < levels; i++) {
      out.append(INDENT);
    }
  }

  /** C's {@code while (p[1] == ' ') p++;}. */
  private static int skipBlanks(String text, int p) {
    while (p + 1 < text.length() && text.charAt(p + 1) == ' ') {
      p++;
    }
    return p;
  }

  /**
   * {@code pairs_print}: the text without color codes, each bracket colored by its depth; at the
   * first closing bracket that matches nothing, that one in bold red and the rest plain. With
   * brackets left open, it colors from the end instead, up to the first opening bracket that
   * matches nothing.
   */
  static String pairsPrint(String atext) {
    String str = Ansi.strip(atext);
    StringBuilder out = new StringBuilder();
    char[] open = new char[str.length() + 1];
    int depth = 0;
    for (int pos = 0; pos < str.length(); pos++) {
      char c = str.charAt(pos);
      boolean escaped = pos > 0 && str.charAt(pos - 1) == '\\';
      switch (c) {
        case '(', '{', '[' -> {
          if (!escaped) {
            depth++;
            open[depth] = c;
            out.append(COLORS[depth % 5]).append(c).append(Ansi.NORMAL);
          } else {
            out.append(c);
          }
        }
        case ']', '}', ')' -> {
          if (escaped) {
            out.append(c);
          } else if ((open[depth] & 96) == (c & 96)) {
            out.append(COLORS[depth % 5]).append(c).append(Ansi.NORMAL);
            depth--;
          } else {
            out.append(Ansi.HILITE).append(ANSI_RED).append(c).append(Ansi.NORMAL);
            out.append(str, pos + 1, str.length());
            return out.toString();
          }
        }
        default -> out.append(c);
      }
    }
    if (depth == 0) {
      return out.toString();
    }
    // too many opening brackets: color from the end (built reversed, like C)
    StringBuilder reversed = new StringBuilder();
    char[] close = new char[str.length() + 1];
    depth = 0;
    for (int pos = str.length() - 1; pos >= 0; pos--) {
      char c = str.charAt(pos);
      switch (c) {
        case ']', '}', ')' -> {
          depth++;
          close[depth] = c;
          reversed.append(reverse(Ansi.NORMAL)).append(c).append(reverse(COLORS[depth % 5]));
        }
        case '(', '{', '[' -> {
          if ((close[depth] & 96) == (c & 96)) {
            reversed.append(reverse(Ansi.NORMAL)).append(c).append(reverse(COLORS[depth % 5]));
            depth--;
          } else {
            reversed.append(reverse(Ansi.NORMAL)).append(c).append(reverse(Ansi.HILITE + ANSI_RED));
            return str.substring(0, pos) + reversed.reverse();
          }
        }
        default -> reversed.append(c);
      }
    }
    return reversed.reverse().toString();
  }

  private static String reverse(String s) {
    return new StringBuilder(s).reverse().toString();
  }

  /**
   * {@code unparse_boolexp} of a lock key in its stored form, as {@code player} sees it: objects
   * named with their dbrefs where {@code player} may see them ({@code unparse_object}).
   */
  static String lockText(ExecutionContext ctx, MushObject player, String key) {
    return Boolexp.unparseExamine(
        ctx.database(),
        Boolexp.parse(ctx, player, key, true, message -> {}),
        ref -> Looking.unparseObject(ctx, player, ref, false));
  }
}
