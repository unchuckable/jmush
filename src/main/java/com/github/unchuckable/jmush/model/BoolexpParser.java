package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BinaryOperator;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * {@code boolexp.c}'s recursive-descent parser over one key, behind {@link Boolexp#parse}; {@code
 * null} results are {@code TRUE_BOOLEXP}. Chains of one operator are read in loops rather than C's
 * right recursion, and parentheses nest at most {@link Boolexp#MAX_DEPTH} deep (see {@link
 * Boolexp}'s javadoc).
 */
final class BoolexpParser {
  private final Perspective pv;
  private final Database db;
  private final MushObject player;
  private final String text;
  private final boolean stored;
  private final Consumer<String> notify;
  private int pos;
  private int depth;

  BoolexpParser(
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
    pos = CLocale.skipSpace(text, pos);
  }

  /** The key, or {@code null}. */
  Boolexp parse() {
    return parseE();
  }

  /** E -> T | T '|' E, as a loop: any term failing fails the whole. */
  private Boolexp parseE() {
    return parseChain('|', this::parseT, Boolexp.Or::new);
  }

  /** T -> F | F '&' T, as a loop like {@link #parseE}. */
  private Boolexp parseT() {
    return parseChain('&', this::parseF, Boolexp.And::new);
  }

  /**
   * A chain of {@code operand}s joined by {@code op}, combined right-associatively as C's right
   * recursion builds it; {@code null} if any operand fails.
   */
  private Boolexp parseChain(char op, Supplier<Boolexp> operand, BinaryOperator<Boolexp> combine) {
    Boolexp b = operand.get();
    if (b == null) {
      return null;
    }
    skipWhitespace();
    if (peek() != op) {
      return b;
    }
    List<Boolexp> operands = new ArrayList<>();
    operands.add(b);
    while (peek() == op) {
      pos++;
      Boolexp next = operand.get();
      if (next == null) {
        return null;
      }
      operands.add(next);
      skipWhitespace();
    }
    Boolexp result = operands.get(operands.size() - 1);
    for (int i = operands.size() - 2; i >= 0; i--) {
      result = combine.apply(operands.get(i), result);
    }
    return result;
  }

  /** F -> '!'F | '@'L | '='L | '+'L | '$'L | L, with the {@code !}s counted in a loop. */
  private Boolexp parseF() {
    int nots = 0;
    skipWhitespace();
    while (peek() == '!') {
      pos++;
      nots++;
      skipWhitespace();
    }
    Boolexp b = parsePrefixed();
    if (b == null) {
      return null;
    }
    for (int i = 0; i < nots; i++) {
      b = new Boolexp.Not(b);
    }
    return b;
  }

  /** F without its {@code !}s. */
  private Boolexp parsePrefixed() {
    switch (peek()) {
      case '@' -> {
        pos++;
        return parseL() instanceof Boolexp.Const c ? new Boolexp.Indirect(c) : null;
      }
      case '=' -> {
        pos++;
        Boolexp operand = parseL();
        return operand instanceof Boolexp.Const || operand instanceof Boolexp.Attr
            ? new Boolexp.Is(operand)
            : null;
      }
      case '+' -> {
        pos++;
        Boolexp operand = parseL();
        return operand instanceof Boolexp.Const || operand instanceof Boolexp.Attr
            ? new Boolexp.Carry(operand)
            : null;
      }
      case '$' -> {
        pos++;
        return parseL() instanceof Boolexp.Const c ? new Boolexp.Owner(c) : null;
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
      if (depth >= Boolexp.MAX_DEPTH) {
        return null; // too deep: unparsable (see Boolexp's javadoc)
      }
      depth++;
      Boolexp b = parseE();
      depth--;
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
      found = db.get(CNumbers.atoi(name, 1, name.length()));
      return found != null && found.getType().isGood() ? new Boolexp.Const(found.getDbRef()) : null;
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
    return new Boolexp.Const(found.getDbRef());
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
      return new Boolexp.Attr(attribute, 0, key, evaluate);
    }
    if (!AttributeAccess.isGod(player)) {
      return null;
    }
    for (int i = 0; i < left.length(); i++) {
      if (!CLocale.isDigit(left.charAt(i))) {
        return null;
      }
    }
    int number = CNumbers.atoi(left);
    return new Boolexp.Attr(db.attributes().byId(number).orElse(null), number, key, evaluate);
  }
}
