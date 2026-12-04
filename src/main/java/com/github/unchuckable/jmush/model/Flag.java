package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * TinyMUSH's object flags: {@code flags.c}'s {@code gen_flags} table (3.0-p4, built with {@code
 * PUEBLO_SUPPORT}, so {@link #HTML} exists), in the table's order -- which is the order {@code
 * flags()} displays them in -- with each flag's C name, display letter, flag word and listing
 * permission. Object <em>types</em> are not flags here (see {@link ObjectType}), matching C: {@code
 * hasflag(me,PLAYER)} is {@code 0}.
 *
 * <p>Ported by hand from the table; {@code FlagTest} pins the order and letters.
 */
public enum Flag {
  ABODE('A', 2, Visibility.PUBLIC),
  BLIND('B', 2, Visibility.PUBLIC),
  CHOWN_OK('C', 1, Visibility.PUBLIC),
  DARK('D', 1, Visibility.PUBLIC),
  FLOATING('F', 2, Visibility.PUBLIC),
  GOING('G', 1, Visibility.PUBLIC),
  HAVEN('H', 1, Visibility.PUBLIC),
  INHERIT('I', 1, Visibility.PUBLIC),
  JUMP_OK('J', 1, Visibility.PUBLIC),
  KEY('K', 2, Visibility.PUBLIC),
  LINK_OK('L', 1, Visibility.PUBLIC),
  MONITOR('M', 1, Visibility.PUBLIC),
  NOSPOOF('N', 1, Visibility.WIZARD),
  OPAQUE('O', 1, Visibility.PUBLIC),
  QUIET('Q', 1, Visibility.PUBLIC),
  STICKY('S', 1, Visibility.PUBLIC),
  TRACE('T', 1, Visibility.PUBLIC),
  UNFINDABLE('U', 2, Visibility.PUBLIC),
  VISUAL('V', 1, Visibility.PUBLIC),
  WIZARD('W', 1, Visibility.PUBLIC),
  ANSI('X', 2, Visibility.PUBLIC),
  PARENT_OK('Y', 2, Visibility.PUBLIC),
  ROYALTY('Z', 1, Visibility.PUBLIC),
  AUDIBLE('a', 1, Visibility.PUBLIC),
  BOUNCE('b', 2, Visibility.PUBLIC),
  CONNECTED('c', 2, Visibility.PUBLIC),
  DESTROY_OK('d', 1, Visibility.PUBLIC),
  ENTER_OK('e', 1, Visibility.PUBLIC),
  FIXED('f', 2, Visibility.PUBLIC),
  UNINSPECTED('g', 2, Visibility.PUBLIC),
  HALTED('h', 1, Visibility.PUBLIC),
  IMMORTAL('i', 1, Visibility.PUBLIC),
  GAGGED('j', 2, Visibility.PUBLIC),
  CONSTANT('k', 2, Visibility.PUBLIC),
  LIGHT('l', 2, Visibility.PUBLIC),
  MYOPIC('m', 1, Visibility.PUBLIC),
  AUDITORIUM('n', 2, Visibility.PUBLIC),
  ZONE('o', 2, Visibility.PUBLIC),
  PUPPET('p', 1, Visibility.PUBLIC),
  TERSE('q', 1, Visibility.PUBLIC),
  ROBOT('r', 1, Visibility.PUBLIC),
  SAFE('s', 1, Visibility.PUBLIC),
  TRANSPARENT('t', 1, Visibility.PUBLIC),
  SUSPECT('u', 2, Visibility.WIZARD),
  VERBOSE('v', 1, Visibility.PUBLIC),
  STAFF('w', 2, Visibility.PUBLIC),
  SLAVE('x', 2, Visibility.WIZARD),
  CONTROL_OK('z', 2, Visibility.PUBLIC),
  STOP('!', 2, Visibility.PUBLIC),
  COMMANDS('$', 2, Visibility.PUBLIC),
  NOBLEED('-', 2, Visibility.PUBLIC),
  VACATION('|', 2, Visibility.PUBLIC),
  HEAD('?', 2, Visibility.PUBLIC),
  WATCHER('+', 2, Visibility.PUBLIC),
  HAS_DAILY('*', 2, Visibility.GOD),
  HAS_STARTUP('=', 1, Visibility.GOD),
  HAS_FORWARDLIST('&', 2, Visibility.GOD),
  HAS_LISTEN('@', 2, Visibility.GOD),
  PLAYER_MAILS('^', 2, Visibility.GOD),
  HTML('~', 2, Visibility.PUBLIC),
  MARKER0('0', 3, Visibility.PUBLIC),
  MARKER1('1', 3, Visibility.PUBLIC),
  MARKER2('2', 3, Visibility.PUBLIC),
  MARKER3('3', 3, Visibility.PUBLIC),
  MARKER4('4', 3, Visibility.PUBLIC),
  MARKER5('5', 3, Visibility.PUBLIC),
  MARKER6('6', 3, Visibility.PUBLIC),
  MARKER7('7', 3, Visibility.PUBLIC),
  MARKER8('8', 3, Visibility.PUBLIC),
  MARKER9('9', 3, Visibility.PUBLIC);

  /**
   * Who may see a flag ({@code listperm}): {@code flags()}, {@code hasflag()} and friends hide it
   * from others.
   */
  public enum Visibility {
    PUBLIC,
    WIZARD,
    GOD
  }

  /** {@code MARK_FLAG_SEP}: written before a marker flag that would otherwise start the list. */
  public static final char MARK_FLAG_SEPARATOR = '_';

  private static final Map<Character, Flag> BY_SYMBOL = new HashMap<>();
  private static final Map<String, Flag> BY_NAME = new HashMap<>();

  static {
    for (Flag flag : values()) {
      if (BY_SYMBOL.put(flag.symbol, flag) != null) {
        throw new IllegalStateException("duplicate flag symbol: " + flag.symbol);
      }
      BY_NAME.put(CLocale.toLower(flag.name()), flag);
    }
  }

  private final char symbol;
  private final int word;
  private final Visibility visibility;

  Flag(char symbol, int word, Visibility visibility) {
    this.symbol = symbol;
    this.word = word;
    this.visibility = visibility;
  }

  /** The flag's display character (case-sensitive: {@code W} and {@code w} are different flags). */
  public char getSymbol() {
    return this.symbol;
  }

  /** Which of C's three flag words holds it (1-3); for the flatfile. */
  public int word() {
    return word;
  }

  public Visibility visibility() {
    return visibility;
  }

  /** True for the {@code MARKER0}-{@code MARKER9} flags. */
  public boolean isMarker() {
    return name().startsWith("MARKER");
  }

  /** The flag displayed as {@code symbol}, or empty if no flag uses that character. */
  public static Optional<Flag> forSymbol(char symbol) {
    return Optional.ofNullable(BY_SYMBOL.get(symbol));
  }

  /** {@code find_flag}: exact C name, case-insensitive (no prefix matching, no type names). */
  public static Optional<Flag> forName(String name) {
    return Optional.ofNullable(BY_NAME.get(CLocale.toLower(name)));
  }
}
