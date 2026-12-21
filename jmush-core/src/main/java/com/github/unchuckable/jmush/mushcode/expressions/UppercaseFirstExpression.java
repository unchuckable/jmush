package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;

/**
 * Wraps a %-substitution expression to capitalize the first character of its result -- the
 * uppercase-substitution-letter convention (%N vs %n, %Q vs %q, ...) from eval.c -- by the server's
 * text rules (ASCII-only in compatible mode, as C's {@code toupper}).
 */
public final class UppercaseFirstExpression implements Expression {

  private final Expression inner;

  public UppercaseFirstExpression(Expression inner) {
    this.inner = inner;
  }

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    return Value.of(
        context.database().text().capitalize(inner.evaluateExpression(context).asString()));
  }

  /** Never constant: capitalizing depends on the database's text rules. */
  @Override
  public boolean isConstant() {
    return false;
  }

  /**
   * A debugging form: the inner substitution's with its letter uppercased ({@code %N}, {@code
   * %Q0}).
   */
  @Override
  public String toString() {
    String text = inner.toString();
    return text.length() > 1 && text.charAt(0) == '%'
        ? "%" + CLocale.toUpper(text.charAt(1)) + text.substring(2)
        : text;
  }
}
