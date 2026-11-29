package com.github.unchuckable.jmush.model;

/**
 * {@code attrs.h}'s {@code AF_*} attribute flags. The same set serves as an attribute
 * <em>definition</em>'s flags ({@link AttributeDefinition#flags()}) and an individual stored
 * value's <em>instance</em> flags ({@link AttributeValue#flags()}) -- C distinguishes the two only
 * by where they're stored, and permission checks consult both. {@link #bit()} is C's bit value,
 * kept for the flatfile.
 */
public enum AttributeFlag {
  /** players other than the owner can't see it. */
  ODARK(0x1),
  /** no one can see it. */
  DARK(0x2),
  /** only wizards can change it. */
  WIZARD(0x4),
  /** only wizards can see it (dark to mortals). */
  MDARK(0x8),
  /** not shown even to #1. */
  INTERNAL(0x10),
  /** no @-command for it. */
  NOCMD(0x20),
  /** the attribute is locked. */
  LOCK(0x40),
  /** to be ignored. */
  DELETED(0x80),
  /** no $-commands from it. */
  NOPROG(0x100),
  /** only #1 can change it. */
  GOD(0x200),
  /** it is a lock. */
  IS_LOCK(0x400),
  /** anyone can see it. */
  VISUAL(0x800),
  /** not inherited by children. */
  PRIVATE(0x1000),
  /** not HTML-escaped in did_it(). */
  HTML(0x2000),
  /** not evaluated when checking $-commands. */
  NOPARSE(0x4000),
  /** regexp rather than wildcard $-matching. */
  REGEXP(0x8000),
  /** not copied by @clone. */
  NOCLONE(0x10000),
  /** no one can change it (set by the server). */
  CONST(0x20000);

  private final int bit;

  AttributeFlag(int bit) {
    this.bit = bit;
  }

  /** The C {@code AF_*} bit value. */
  public int bit() {
    return bit;
  }
}
