package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;

/**
 * {@code %v<A-Z>} variable-attribute substitution -- reads the executor's {@code V<letter>}
 * attribute (e.g. {@code %va} reads {@code VA}) the way eval.c does: with {@code atr_pget}, so an
 * ancestor's value is inherited, and with no permission check. Case-insensitive on the letter and
 * empty (not a literal) when unset, oracle-verified.
 */
public final class AttributeExpression implements Expression {

  private final AttributeDefinition attribute;

  public AttributeExpression(AttributeDefinition attribute) {
    this.attribute = attribute;
  }

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    return Value.of(
        AttributeAccess.getInherited(context.database(), context.getExecutor(), attribute).text());
  }

  @Override
  public boolean isConstant() {
    return false;
  }

  /** A debugging form: {@code %v} and the attribute's letter. */
  @Override
  public String toString() {
    String name = attribute.name();
    return "%v" + (name.length() > 1 ? CLocale.toLower(name.charAt(1)) : '?');
  }
}
