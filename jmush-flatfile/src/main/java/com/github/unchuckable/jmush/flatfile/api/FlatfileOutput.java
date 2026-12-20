package com.github.unchuckable.jmush.flatfile.api;

import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Perspective;

/**
 * C's flatfile writers ({@code db.c}'s {@code putref}/{@code putstring}, {@code db_rw.c}'s {@code
 * putboolexp}), collecting text to be written as ISO-8859-1.
 */
public final class FlatfileOutput {

  private final StringBuilder out = new StringBuilder();

  /** Plain text, as C's {@code fprintf}s. */
  public FlatfileOutput raw(String text) {
    out.append(text);
    return this;
  }

  /** {@code putref}: the number and a newline. */
  public FlatfileOutput putref(int number) {
    out.append(number).append('\n');
    return this;
  }

  public FlatfileOutput putref(DbRef ref) {
    return putref(ref.number());
  }

  /**
   * {@code putstring}: quoted, with backslashes before backslashes and quotes, and a newline;
   * {@code null} (C's NULL) as an empty string.
   */
  public FlatfileOutput putstring(String s) {
    out.append('"');
    if (s != null) {
      for (int i = 0; i < s.length(); i++) {
        char c = s.charAt(i);
        if (c == '\\' || c == '"') {
          out.append('\\');
        }
        out.append(c);
      }
    }
    out.append("\"\n");
    return this;
  }

  /**
   * {@code putboolexp} of a lock in its stored form (as jmush keeps lock attributes and channel
   * locks): the key and a newline, only the newline for none. Object numbers are bare, and an
   * {@code attr/value} key, or one naming an attribute number nothing has, gets a newline of its
   * own, as C writes them ({@code getboolexp} reads both back).
   */
  public FlatfileOutput putboolexp(Database db, String stored) {
    Boolexp key =
        stored == null
            ? null
            : Boolexp.parse(
                Perspective.withoutLocks(db), db.get(Database.GOD), stored, true, m -> {});
    if (key != null) {
      putboolSubexp(key);
    }
    out.append('\n');
    return this;
  }

  /** {@code putbool_subexp}. */
  private void putboolSubexp(Boolexp b) {
    switch (b) {
      case Boolexp.Is is -> unary('=', is.operand());
      case Boolexp.Carry carry -> unary('+', carry.operand());
      case Boolexp.Indirect indirect -> unary('@', indirect.object());
      case Boolexp.Owner owner -> unary('$', owner.object());
      case Boolexp.Not not -> unary('!', not.operand());
      case Boolexp.And and -> binary(and.left(), '&', and.right());
      case Boolexp.Or or -> binary(or.left(), '|', or.right());
      case Boolexp.Const c -> out.append(c.object().number());
      case Boolexp.Attr a -> {
        if (a.attribute() != null) {
          out.append(a.attribute().name()).append(a.evaluate() ? '/' : ':').append(a.key());
          if (a.evaluate()) {
            out.append('\n');
          }
        } else {
          out.append(a.number()).append(a.evaluate() ? '/' : ':').append(a.key()).append('\n');
        }
      }
    }
  }

  private void unary(char token, Boolexp operand) {
    out.append('(').append(token);
    putboolSubexp(operand);
    out.append(')');
  }

  private void binary(Boolexp left, char token, Boolexp right) {
    out.append('(');
    putboolSubexp(left);
    out.append(token);
    putboolSubexp(right);
    out.append(')');
  }

  @Override
  public String toString() {
    return out.toString();
  }
}
