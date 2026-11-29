package com.github.unchuckable.jmush.model;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * TinyMUSH's single-character object flags (e.g. {@code WIZARD} is {@code W}, {@code DARK} is
 * {@code D}), as shown in an object's flag list.
 */
public enum Flag {
  ABODE('A'),
  BLIND('B'),
  CHOWN_OK('C'),
  DARK('D'),
  EXIT('E'),
  FLOATING('F'),
  GOING('G'),
  HAVEN('H'),
  INHERIT('I'),
  JUMP_OK('J'),
  KEY('K'),
  LINK_OK('L'),
  MONITOR('M'),
  NOSPOOF('N'),
  OPAQUE('O'),
  PLAYER('P'),
  QUIET('Q'),
  ROOM('R'),
  STICKY('S'),
  TRACE('T'),
  UNFINDABLE('U'),
  VISUAL('V'),
  WIZARD('W'),
  ANSI('X'),
  PARENT_OKAY('Y'),
  ROYALTY('Z'),
  AUDIBLE('a'),
  BOUNCE('b'),
  CONNECTED('c'),
  DESTROY_OK('d'),
  ENTER_OK('e'),
  FIXED('f'),
  UNINSPECTED('g'),
  HALTED('h'),
  IMMORTAL('i'),
  GAGGED('j'),
  CONSTANT('k'),
  LIGHT('l'),
  MYOPIC('m'),
  AUDITORIUM('n'),
  ZONE('o'),
  PUPPET('p'),
  TERSE('q'),
  ROBOT('r'),
  SAFE('s'),
  TRANSPARENT('t'),
  SUSPECT('u'),
  VERBOSE('v'),
  STAFF('w'),
  SLAVE('x'),
  CONTROL_OK('z'),
  STOP('!'),
  COMMANDS('$'),
  NOBLEED('-'),
  HTML('~'),
  HEAD('?'),
  VACATION('|'),
  WATCHER('+');

  private static final Map<Character, Flag> BY_SYMBOL = new HashMap<>();

  static {
    for (Flag flag : values()) {
      if (BY_SYMBOL.put(flag.symbol, flag) != null) {
        throw new IllegalStateException("duplicate flag symbol: " + flag.symbol);
      }
    }
  }

  private final char symbol;

  Flag(char symbol) {
    this.symbol = symbol;
  }

  /** The flag's display character (case-sensitive: {@code W} and {@code w} are different flags). */
  public char getSymbol() {
    return this.symbol;
  }

  /** The flag displayed as {@code symbol}, or empty if no flag uses that character. */
  public static Optional<Flag> forSymbol(char symbol) {
    return Optional.ofNullable(BY_SYMBOL.get(symbol));
  }
}
