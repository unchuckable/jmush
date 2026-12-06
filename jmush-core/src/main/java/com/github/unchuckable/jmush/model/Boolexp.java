package com.github.unchuckable.jmush.model;

import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A lock key: {@code boolexp.c}'s parse tree. Immutable; {@link #parse} reads one (C's {@code
 * parse_boolexp}), {@link #unparseStored} and {@link #unparseFunction} write it back ({@code
 * unparse.c}'s quiet and function formats). Evaluating one runs softcode for {@code attr/value}
 * keys, so that lives with the evaluator ({@code mushcode.Locks}).
 *
 * <p>The grammar, loosest first: {@code E -> T | T '|' E}; {@code T -> F | F '&' T}; {@code F ->
 * '!'F | '@'L | '='L | '+'L | '$'L | L}; {@code L -> '(' E ')' | attr ':' pattern | attr '/' value
 * | object}. An unparsable key is C's {@code TRUE_BOOLEXP} -- {@code null} here -- which passes
 * everyone, as does an empty one; text after a complete expression is ignored, as in C.
 *
 * <p>Two modes, like C's {@code internal} flag: a <em>stored</em> key (what a lock attribute holds)
 * names objects only by dbref, as {@code (#123)}; a key as <em>typed</em> into {@code @lock} names
 * them any way {@code match.c} understands, matched as the locker (preferring things), with C's
 * messages when that fails.
 *
 * <p>Depth: chains of one operator ({@code a|b|c}, {@code a&b&c}, {@code !!a}) are parsed, printed
 * and evaluated iteratively, so their length doesn't matter; what still nests is parentheses, cut
 * off at {@link #MAX_DEPTH} levels. C has no such limit (its stack holds what fits in an LBUF,
 * Java's may not); past it a key doesn't parse, so it is C's {@code TRUE_BOOLEXP} like any other
 * unparsable key: a typed one is refused, and a stored one -- which jmush can only have written
 * after the same check, so only an imported key could be that deep -- passes, as an unparsable
 * stored key does in C. A tree built by hand deeper than {@link #MAX_TREE_DEPTH} is cut off when
 * printed and fails as a whole when evaluated. A deliberate divergence (DESIGN.md).
 */
public sealed interface Boolexp {

  /** How deep parenthesized keys may nest (see the interface javadoc). */
  int MAX_DEPTH = 256;

  /**
   * How deep a key tree may nest for printing and evaluation: above anything {@link #parse} builds
   * (each parenthesis level adds at most an {@code |}, an {@code &} and a {@code !} level).
   */
  int MAX_TREE_DEPTH = 4 * MAX_DEPTH + 8;

  /** {@code a & b}. */
  record And(Boolexp left, Boolexp right) implements Boolexp {}

  /** {@code a | b}. */
  record Or(Boolexp left, Boolexp right) implements Boolexp {}

  /** {@code !a}. */
  record Not(Boolexp operand) implements Boolexp {}

  /** An object: passes the object itself and whoever carries it. */
  record Const(DbRef object) implements Boolexp {}

  /**
   * {@code attr:pattern} (or, with {@code evaluate}, {@code attr/value}): {@code attribute} is
   * {@code null} when only God's numeric form named it and no attribute has that number.
   */
  record Attr(AttributeDefinition attribute, int number, String key, boolean evaluate)
      implements Boolexp {}

  /** {@code @obj}: whatever {@code obj}'s default lock says. */
  record Indirect(Const object) implements Boolexp {}

  /** {@code =obj} or {@code =attr:pattern}: only the object itself, not its carrier. */
  record Is(Boolexp operand) implements Boolexp {}

  /** {@code +obj} or {@code +attr:pattern}: only something carried. */
  record Carry(Boolexp operand) implements Boolexp {}

  /** {@code $obj}: anything with the same owner. */
  record Owner(Const object) implements Boolexp {}

  /**
   * {@code parse_boolexp(player, text, internal)}: the key, or {@code null} (C's {@code
   * TRUE_BOOLEXP}) if it's empty or doesn't parse. {@code notify} gets C's messages to {@code
   * player} about objects that don't match (typed keys only).
   */
  public static Boolexp parse(
      Perspective pv, MushObject player, String text, boolean stored, Consumer<String> notify) {
    if (text == null || text.isEmpty()) {
      return null;
    }
    return new BoolexpParser(pv, player, text, stored, notify).parse();
  }

  /** The stored form, as {@code unparse_boolexp_quiet} writes it into a lock attribute. */
  public static String unparseStored(Database db, Boolexp b) {
    StringBuilder out = new StringBuilder();
    unparse(db, b, null, ref -> quiet(ref.number()), out, 0);
    return out.toString();
  }

  /**
   * {@code unparse_boolexp(player, b)}, C's {@code F_EXAMINE} form: each object as {@code object}
   * writes it ({@code unparse_object(player, thing, 0)}: {@code Name(#n...)}), and {@code
   * *UNLOCKED*} for no key.
   */
  public static String unparseExamine(Database db, Boolexp b, Function<DbRef, String> object) {
    if (b == null) {
      return "*UNLOCKED*";
    }
    StringBuilder out = new StringBuilder();
    unparse(db, b, null, object, out, 0);
    return out.toString();
  }

  /**
   * {@code unparse_boolexp_decompile}, C's {@code F_DECOMPILE} form: players as {@code *Name},
   * things as {@code Name}, everything else as {@code #n}; nothing for no key.
   */
  public static String unparseDecompile(Database db, Boolexp b) {
    StringBuilder out = new StringBuilder();
    unparse(
        db,
        b,
        null,
        ref -> {
          MushObject object = db.get(ref);
          ObjectType type = object == null ? null : object.getType();
          if (type == ObjectType.PLAYER) {
            return "*" + object.getName();
          }
          return type == ObjectType.THING ? object.getName() : ref.toString();
        },
        out,
        0);
    return out.toString();
  }

  /** {@code unparse_object_quiet}. */
  private static String quiet(int n) {
    return n == -1 ? "-1" : n == -3 ? "-3" : "(#" + n + ")";
  }

  /**
   * The form {@code lock()} returns ({@code unparse_boolexp_function}): players as {@code *Name},
   * other objects as {@code #n}, attributes by name.
   */
  static String unparseFunction(Database db, Boolexp b) {
    StringBuilder out = new StringBuilder();
    unparse(
        db,
        b,
        null,
        ref -> {
          MushObject object = db.get(ref);
          return object != null && object.getType() == ObjectType.PLAYER
              ? "*" + object.getName()
              : ref.toString();
        },
        out,
        0);
    return out.toString();
  }

  private static void unparse(
      Database db,
      Boolexp b,
      Class<?> outer,
      Function<DbRef, String> object,
      StringBuilder out,
      int depth) {
    if (depth > MAX_TREE_DEPTH) {
      return;
    }
    int inner = depth + 1;
    switch (b) {
      case null -> {
        // TRUE_BOOLEXP prints nothing in these formats
      }
      case And and -> {
        boolean parens = outer == Not.class;
        open(parens, out);
        // a chain a&b&c is right-nested; walked as a loop, so its length costs no stack
        Boolexp rest = and;
        while (rest instanceof And link) {
          unparse(db, link.left(), And.class, object, out, inner);
          out.append('&');
          rest = link.right();
        }
        unparse(db, rest, And.class, object, out, inner);
        close(parens, out);
      }
      case Or or -> {
        boolean parens = outer == Not.class || outer == And.class;
        open(parens, out);
        Boolexp rest = or;
        while (rest instanceof Or link) {
          unparse(db, link.left(), Or.class, object, out, inner);
          out.append('|');
          rest = link.right();
        }
        unparse(db, rest, Or.class, object, out, inner);
        close(parens, out);
      }
      case Not not -> {
        Boolexp rest = not;
        while (rest instanceof Not link) {
          out.append('!');
          rest = link.operand();
        }
        unparse(db, rest, Not.class, object, out, inner);
      }
      case Indirect indirect -> {
        out.append('@');
        unparse(db, indirect.object(), Indirect.class, object, out, inner);
      }
      case Is is -> {
        out.append('=');
        unparse(db, is.operand(), Is.class, object, out, inner);
      }
      case Carry carry -> {
        out.append('+');
        unparse(db, carry.operand(), Carry.class, object, out, inner);
      }
      case Owner owner -> {
        out.append('$');
        unparse(db, owner.object(), Owner.class, object, out, inner);
      }
      case Const c -> out.append(object.apply(c.object()));
      case Attr attr -> {
        if (attr.attribute() != null) {
          out.append(attr.attribute().name());
        } else {
          out.append(attr.number());
        }
        out.append(attr.evaluate() ? '/' : ':').append(attr.key());
      }
    }
  }

  private static void open(boolean parens, StringBuilder out) {
    if (parens) {
      out.append('(');
    }
  }

  private static void close(boolean parens, StringBuilder out) {
    if (parens) {
      out.append(')');
    }
  }
}
