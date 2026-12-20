package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * TinyMUSH's object flags: {@code flags.c}'s {@code gen_flags} table (3.0-p4, built with {@code
 * PUEBLO_SUPPORT}, so {@link #HTML} exists), in the table's order -- which is the order {@code
 * flags()} displays them in -- with each flag's C name, display letter, flag word, listing
 * permission and setting handler. Object <em>types</em> are not flags here (see {@link
 * ObjectType}), matching C: {@code hasflag(me,PLAYER)} is {@code 0}.
 *
 * <p>Ported by hand from the table; {@code FlagTest} pins the order and letters.
 */
public enum Flag {
  ABODE('A', 2, Visibility.PUBLIC, Setter.ANY),
  BLIND('B', 2, Visibility.PUBLIC, Setter.WIZARD),
  CHOWN_OK('C', 1, Visibility.PUBLIC, Setter.ANY),
  DARK('D', 1, Visibility.PUBLIC, Setter.DARK),
  FLOATING('F', 2, Visibility.PUBLIC, Setter.ANY),
  GOING('G', 1, Visibility.PUBLIC, Setter.GOING),
  HAVEN('H', 1, Visibility.PUBLIC, Setter.ANY),
  INHERIT('I', 1, Visibility.PUBLIC, Setter.INHERIT),
  JUMP_OK('J', 1, Visibility.PUBLIC, Setter.ANY),
  KEY('K', 2, Visibility.PUBLIC, Setter.ANY),
  LINK_OK('L', 1, Visibility.PUBLIC, Setter.ANY),
  MONITOR('M', 1, Visibility.PUBLIC, Setter.HEARING),
  NOSPOOF('N', 1, Visibility.WIZARD, Setter.ANY),
  OPAQUE('O', 1, Visibility.PUBLIC, Setter.ANY),
  QUIET('Q', 1, Visibility.PUBLIC, Setter.ANY),
  STICKY('S', 1, Visibility.PUBLIC, Setter.ANY),
  TRACE('T', 1, Visibility.PUBLIC, Setter.ANY),
  UNFINDABLE('U', 2, Visibility.PUBLIC, Setter.ANY),
  VISUAL('V', 1, Visibility.PUBLIC, Setter.ANY),
  WIZARD('W', 1, Visibility.PUBLIC, Setter.GOD),
  ANSI('X', 2, Visibility.PUBLIC, Setter.ANY),
  PARENT_OK('Y', 2, Visibility.PUBLIC, Setter.ANY),
  ROYALTY('Z', 1, Visibility.PUBLIC, Setter.WIZARD),
  AUDIBLE('a', 1, Visibility.PUBLIC, Setter.HEARING),
  BOUNCE('b', 2, Visibility.PUBLIC, Setter.ANY),
  CONNECTED('c', 2, Visibility.PUBLIC, Setter.GOD),
  DESTROY_OK('d', 1, Visibility.PUBLIC, Setter.ANY),
  ENTER_OK('e', 1, Visibility.PUBLIC, Setter.ANY),
  FIXED('f', 2, Visibility.PUBLIC, Setter.RESTRICT_PLAYER),
  UNINSPECTED('g', 2, Visibility.PUBLIC, Setter.WIZ_ROYALTY),
  HALTED('h', 1, Visibility.PUBLIC, Setter.ANY),
  IMMORTAL('i', 1, Visibility.PUBLIC, Setter.WIZARD),
  GAGGED('j', 2, Visibility.PUBLIC, Setter.WIZARD),
  CONSTANT('k', 2, Visibility.PUBLIC, Setter.WIZARD),
  LIGHT('l', 2, Visibility.PUBLIC, Setter.ANY),
  MYOPIC('m', 1, Visibility.PUBLIC, Setter.ANY),
  AUDITORIUM('n', 2, Visibility.PUBLIC, Setter.ANY),
  ZONE('o', 2, Visibility.PUBLIC, Setter.ANY),
  PUPPET('p', 1, Visibility.PUBLIC, Setter.HEARING),
  TERSE('q', 1, Visibility.PUBLIC, Setter.ANY),
  ROBOT('r', 1, Visibility.PUBLIC, Setter.NOT_PLAYER),
  SAFE('s', 1, Visibility.PUBLIC, Setter.ANY),
  TRANSPARENT('t', 1, Visibility.PUBLIC, Setter.ANY),
  SUSPECT('u', 2, Visibility.WIZARD, Setter.WIZARD),
  VERBOSE('v', 1, Visibility.PUBLIC, Setter.ANY),
  STAFF('w', 2, Visibility.PUBLIC, Setter.WIZARD),
  SLAVE('x', 2, Visibility.WIZARD, Setter.WIZARD),
  CONTROL_OK('z', 2, Visibility.PUBLIC, Setter.ANY),
  STOP('!', 2, Visibility.PUBLIC, Setter.WIZARD),
  COMMANDS('$', 2, Visibility.PUBLIC, Setter.ANY),
  NOBLEED('-', 2, Visibility.PUBLIC, Setter.ANY),
  VACATION('|', 2, Visibility.PUBLIC, Setter.RESTRICT_PLAYER),
  HEAD('?', 2, Visibility.PUBLIC, Setter.WIZARD),
  WATCHER('+', 2, Visibility.PUBLIC, Setter.POWER),
  HAS_DAILY('*', 2, Visibility.GOD, Setter.GOD),
  HAS_STARTUP('=', 1, Visibility.GOD, Setter.GOD),
  HAS_FORWARDLIST('&', 2, Visibility.GOD, Setter.GOD),
  HAS_LISTEN('@', 2, Visibility.GOD, Setter.GOD),
  PLAYER_MAILS('^', 2, Visibility.GOD, Setter.GOD),
  HTML('~', 2, Visibility.PUBLIC, Setter.ANY),
  MARKER0('0', 3, Visibility.PUBLIC, Setter.GOD),
  MARKER1('1', 3, Visibility.PUBLIC, Setter.GOD),
  MARKER2('2', 3, Visibility.PUBLIC, Setter.GOD),
  MARKER3('3', 3, Visibility.PUBLIC, Setter.GOD),
  MARKER4('4', 3, Visibility.PUBLIC, Setter.GOD),
  MARKER5('5', 3, Visibility.PUBLIC, Setter.GOD),
  MARKER6('6', 3, Visibility.PUBLIC, Setter.GOD),
  MARKER7('7', 3, Visibility.PUBLIC, Setter.GOD),
  MARKER8('8', 3, Visibility.PUBLIC, Setter.GOD),
  MARKER9('9', 3, Visibility.PUBLIC, Setter.GOD);

  /**
   * Who may see a flag ({@code listperm}): {@code flags()}, {@code hasflag()} and friends hide it
   * from others.
   */
  public enum Visibility {
    PUBLIC,
    WIZARD,
    GOD
  }

  /**
   * Who may set or clear a flag: {@code gen_flags}' handler ({@code fh_*}), applied by {@code
   * @set}. The checks needing the evaluator (hearing changes) are the caller's.
   */
  public enum Setter {
    /** {@code fh_any}: anyone who controls the object (God keeps his own WIZARD). */
    ANY,
    /** {@code fh_god}. */
    GOD,
    /** {@code fh_wiz}. */
    WIZARD,
    /** {@code fh_wizroy}: wizards and royalty. */
    WIZ_ROYALTY,
    /** {@code fh_restrict_player}: on players only wizards. */
    RESTRICT_PLAYER,
    /** {@code fh_privileged}: God, or a player who has it, on anything but players. */
    PRIVILEGED,
    /** {@code fh_inherit}: only those who {@code Inherits}. */
    INHERIT,
    /** {@code fh_dark_bit}: setting it on a player needs a wizard (or a self-hiding player). */
    DARK,
    /** {@code fh_going_bit}: only God, except clearing it on a doomed object. */
    GOING,
    /** {@code fh_hear_bit}: anyone, announcing a change in hearing. */
    HEARING,
    /** {@code fh_player_bit}: never on players. */
    NOT_PLAYER,
    /** {@code fh_power_bit}: WATCHER, by wizards or a same-owner watcher. */
    POWER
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
  private final Setter setter;

  Flag(char symbol, int word, Visibility visibility, Setter setter) {
    this.symbol = symbol;
    this.word = word;
    this.visibility = visibility;
    this.setter = setter;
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

  /** Who may set or clear it ({@code @set}). */
  public Setter setter() {
    return setter;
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
