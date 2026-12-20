package com.github.unchuckable.jmush.flatfile.api;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import java.util.function.Function;

/**
 * C's {@code getboolexp1}: a lock in a flatfile's (or {@code comsys.db}'s) saved syntax. Attribute
 * keys define unknown names, like C's {@code mkattr}.
 */
public final class LockReader {

  private final FlatfileInput in;
  private final Database names;
  private final Function<String, FlatfileException> error;

  public LockReader(FlatfileInput in, Database names, Function<String, FlatfileException> error) {
    this.in = in;
    this.names = names;
    this.error = error;
  }

  /** One lock, {@code null} for none; the newline after it is left unread. */
  public Boolexp getboolexp1(String where) {
    int c = in.getc();
    switch (c) {
      case '\n' -> {
        in.ungetc(c);
        return null;
      }
      case FlatfileInput.EOF -> throw error.apply(where + ": the file ends in a lock");
      case '(' -> {
        c = in.getc();
        Boolexp b;
        switch (c) {
          case '!' -> b = new Boolexp.Not(getboolexp1(where));
          case '@' -> b = new Boolexp.Indirect(constant(where, getboolexp1(where)));
          case '=' -> b = new Boolexp.Is(getboolexp1(where));
          case '+' -> b = new Boolexp.Carry(getboolexp1(where));
          case '$' -> b = new Boolexp.Owner(constant(where, getboolexp1(where)));
          default -> {
            in.ungetc(c);
            Boolexp left = getboolexp1(where);
            c = nextSkippingNewline();
            if (c == '&') {
              b = new Boolexp.And(left, getboolexp1(where));
            } else if (c == '|') {
              b = new Boolexp.Or(left, getboolexp1(where));
            } else {
              throw error.apply(where + ": bad lock operator '" + (char) c + "'");
            }
          }
        }
        if (nextSkippingNewline() != ')') {
          throw error.apply(where + ": a lock's ( isn't closed");
        }
        return b;
      }
      case '-' -> {
        // the obsolete NOTHING key
        while ((c = in.getc()) != '\n') {
          if (c == FlatfileInput.EOF) {
            throw error.apply(where + ": the file ends in a lock");
          }
        }
        in.ungetc(c);
        return null;
      }
      case '"' -> {
        in.ungetc(c);
        String attribute = in.getstring(true);
        c = in.getc();
        if (c != ':' && c != '/') {
          throw error.apply(where + ": a quoted lock attribute without a key");
        }
        return attributeKey(where, attribute, in.getstring(true), c == '/');
      }
      default -> {
        in.ungetc(c);
        if (CLocale.isDigit((char) c)) {
          int number = 0;
          while (CLocale.isDigit((char) (c = in.getc()))) {
            number = number * 10 + (c - '0');
          }
          in.ungetc(c);
          return new Boolexp.Const(DbRef.of(number));
        }
        if (!CLocale.isAlpha((char) c)) {
          throw error.apply(where + ": bad lock character '" + (char) c + "'");
        }
        StringBuilder attribute = new StringBuilder();
        while ((c = in.getc()) != FlatfileInput.EOF && c != '\n' && c != ':' && c != '/') {
          attribute.append((char) c);
        }
        if (c != ':' && c != '/') {
          throw error.apply(where + ": lock attribute " + attribute + " without a key");
        }
        boolean evaluate = c == '/';
        StringBuilder key = new StringBuilder();
        while ((c = in.getc()) != FlatfileInput.EOF
            && c != '\n'
            && c != ')'
            && c != '|'
            && c != '&') {
          key.append((char) c);
        }
        if (c == FlatfileInput.EOF) {
          throw error.apply(where + ": the file ends in a lock");
        }
        in.ungetc(c);
        return attributeKey(where, attribute.toString(), key.toString(), evaluate);
      }
    }
  }

  private int nextSkippingNewline() {
    int c = in.getc();
    return c == '\n' ? in.getc() : c;
  }

  private Boolexp.Const constant(String where, Boolexp b) {
    if (b instanceof Boolexp.Const constant) {
      return constant;
    }
    throw error.apply(where + ": an @ or $ lock of something other than an object");
  }

  /** An attribute key; like C's {@code mkattr}, an unknown name is defined. */
  private Boolexp attributeKey(String where, String name, String key, boolean evaluate) {
    AttributeDefinition definition =
        names
            .attributes()
            .getOrCreate(name)
            .orElseThrow(() -> error.apply(where + ": bad lock attribute name " + name));
    return new Boolexp.Attr(definition, definition.id(), key, evaluate);
  }
}
