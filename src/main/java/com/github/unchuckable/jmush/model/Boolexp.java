package com.github.unchuckable.jmush.model;

import java.util.function.Consumer;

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
 */
public sealed interface Boolexp {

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
  static Boolexp parse(
      Perspective pv, MushObject player, String text, boolean stored, Consumer<String> notify) {
    if (text == null || text.isEmpty()) {
      return null;
    }
    return new Parser(pv, player, text, stored, notify).parseE();
  }

  /** The stored form, as {@code unparse_boolexp_quiet} writes it into a lock attribute. */
  static String unparseStored(Database db, Boolexp b) {
    StringBuilder out = new StringBuilder();
    unparse(db, b, null, false, out);
    return out.toString();
  }

  /**
   * The form {@code lock()} returns ({@code unparse_boolexp_function}): players as {@code *Name},
   * other objects as {@code #n}, attributes by name.
   */
  static String unparseFunction(Database db, Boolexp b) {
    StringBuilder out = new StringBuilder();
    unparse(db, b, null, true, out);
    return out.toString();
  }

  private static void unparse(
      Database db, Boolexp b, Class<?> outer, boolean function, StringBuilder out) {
    switch (b) {
      case null -> {
        // TRUE_BOOLEXP prints nothing in these formats
      }
      case And and -> {
        boolean parens = outer == Not.class;
        open(parens, out);
        unparse(db, and.left(), And.class, function, out);
        out.append('&');
        unparse(db, and.right(), And.class, function, out);
        close(parens, out);
      }
      case Or or -> {
        boolean parens = outer == Not.class || outer == And.class;
        open(parens, out);
        unparse(db, or.left(), Or.class, function, out);
        out.append('|');
        unparse(db, or.right(), Or.class, function, out);
        close(parens, out);
      }
      case Not not -> {
        out.append('!');
        unparse(db, not.operand(), Not.class, function, out);
      }
      case Indirect indirect -> {
        out.append('@');
        unparse(db, indirect.object(), Indirect.class, function, out);
      }
      case Is is -> {
        out.append('=');
        unparse(db, is.operand(), Is.class, function, out);
      }
      case Carry carry -> {
        out.append('+');
        unparse(db, carry.operand(), Carry.class, function, out);
      }
      case Owner owner -> {
        out.append('$');
        unparse(db, owner.object(), Owner.class, function, out);
      }
      case Const c -> {
        int n = c.object().getNumber();
        if (!function) {
          // unparse_object_quiet
          out.append(n == -1 ? "-1" : n == -3 ? "-3" : "(#" + n + ")");
        } else {
          MushObject object = db.get(c.object());
          if (object != null && object.getType() == ObjectType.PLAYER) {
            out.append('*').append(object.getName());
          } else {
            c.object().appendTo(out);
          }
        }
      }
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

  /** C's recursive-descent parser over one key; {@code null} results are {@code TRUE_BOOLEXP}. */
  final class Parser {
    private final Perspective pv;
    private final Database db;
    private final MushObject player;
    private final String text;
    private final boolean stored;
    private final Consumer<String> notify;
    private int pos;

    private Parser(
        Perspective pv, MushObject player, String text, boolean stored, Consumer<String> notify) {
      this.pv = pv;
      this.db = pv.database();
      this.player = player;
      this.text = text;
      this.stored = stored;
      this.notify = notify;
    }

    private char peek() {
      return pos < text.length() ? text.charAt(pos) : 0;
    }

    private void skipWhitespace() {
      while (pos < text.length() && CLocale.isSpace(text.charAt(pos))) {
        pos++;
      }
    }

    /** E -> T | T '|' E. */
    Boolexp parseE() {
      Boolexp b = parseT();
      if (b != null) {
        skipWhitespace();
        if (peek() == '|') {
          pos++;
          Boolexp right = parseE();
          return right == null ? null : new Or(b, right);
        }
      }
      return b;
    }

    /** T -> F | F '&' T. */
    private Boolexp parseT() {
      Boolexp b = parseF();
      if (b != null) {
        skipWhitespace();
        if (peek() == '&') {
          pos++;
          Boolexp right = parseT();
          return right == null ? null : new And(b, right);
        }
      }
      return b;
    }

    /** F -> '!'F | '@'L | '='L | '+'L | '$'L | L. */
    private Boolexp parseF() {
      skipWhitespace();
      switch (peek()) {
        case '!' -> {
          pos++;
          Boolexp operand = parseF();
          return operand == null ? null : new Not(operand);
        }
        case '@' -> {
          pos++;
          return parseL() instanceof Const c ? new Indirect(c) : null;
        }
        case '=' -> {
          pos++;
          Boolexp operand = parseL();
          return operand instanceof Const || operand instanceof Attr ? new Is(operand) : null;
        }
        case '+' -> {
          pos++;
          Boolexp operand = parseL();
          return operand instanceof Const || operand instanceof Attr ? new Carry(operand) : null;
        }
        case '$' -> {
          pos++;
          return parseL() instanceof Const c ? new Owner(c) : null;
        }
        default -> {
          return parseL();
        }
      }
    }

    /** L -> '(' E ')' | attribute key | object. */
    private Boolexp parseL() {
      skipWhitespace();
      if (peek() == '(') {
        pos++;
        Boolexp b = parseE();
        skipWhitespace();
        char next = peek();
        pos++; // consumed even when it isn't the ')', as in C
        return b == null || next != ')' ? null : b;
      }
      int start = pos;
      while (pos < text.length() && "&|)".indexOf(text.charAt(pos)) < 0) {
        pos++;
      }
      int end = pos;
      while (end > start && CLocale.isSpace(text.charAt(end - 1))) {
        end--;
      }
      String name = text.substring(start, end);
      Boolexp attr = testAttr(name);
      if (attr != null) {
        return attr;
      }
      MushObject found;
      if (stored) {
        // stored keys name objects by dbref only
        if (name.isEmpty() || name.charAt(0) != '#') {
          return null;
        }
        found = db.get(atoi(name, 1));
        return found != null && found.getType().isGood() ? new Const(found.getDbRef()) : null;
      }
      ObjectMatching md = ObjectMatching.init(pv, player, name, ObjectType.THING);
      md.matchEverything(ObjectMatching.EXIT_PARENTS);
      found = md.result();
      if (md.isAmbiguous()) {
        notify.accept("I don't know which " + name + " you mean!");
        return null;
      }
      if (found == null) {
        notify.accept("I don't see " + name + " here.");
        return null;
      }
      return new Const(found.getDbRef());
    }

    /**
     * {@code test_atr}: {@code attr:pattern} or {@code attr/value} with a known attribute (or, for
     * God only, an attribute number), else {@code null} -- then it's an object name.
     */
    private Boolexp testAttr(String s) {
      int sep = 0;
      while (sep < s.length() && s.charAt(sep) != ':' && s.charAt(sep) != '/') {
        sep++;
      }
      if (sep == s.length()) {
        return null;
      }
      boolean evaluate = s.charAt(sep) == '/';
      String left = s.substring(0, sep);
      String key = s.substring(sep + 1);
      AttributeDefinition attribute = db.attributes().lookup(left);
      if (attribute != null) {
        return new Attr(attribute, 0, key, evaluate);
      }
      if (!AttributeAccess.isGod(player)) {
        return null;
      }
      for (int i = 0; i < left.length(); i++) {
        if (!CLocale.isDigit(left.charAt(i))) {
          return null;
        }
      }
      int number = atoi(left, 0);
      return new Attr(db.attributes().byId(number).orElse(null), number, key, evaluate);
    }

    /** C's {@code atoi} from {@code from}: leading digits (with a sign), wrapping like an int. */
    private static int atoi(String s, int from) {
      int i = from;
      while (i < s.length() && CLocale.isSpace(s.charAt(i))) {
        i++;
      }
      boolean negative = false;
      if (i < s.length() && (s.charAt(i) == '-' || s.charAt(i) == '+')) {
        negative = s.charAt(i) == '-';
        i++;
      }
      long value = 0;
      while (i < s.length() && CLocale.isDigit(s.charAt(i))) {
        value = Math.min(value * 10 + (s.charAt(i++) - '0'), Long.MAX_VALUE / 20);
      }
      return (int) (negative ? -value : value);
    }
  }
}
