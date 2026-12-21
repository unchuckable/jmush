package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;

/**
 * An argument of a {@code rawArgs} function: evaluates like the parsed argument it wraps, and also
 * carries {@code text}, the argument as C hands it to an {@code FN_NO_EVAL} function ({@code
 * parse_arglist}'s {@code parse_to} pass: escapes stripped, braces and spaces as the ambient flags
 * say -- see {@link com.github.unchuckable.jmush.mushcode.MushcodeParser#noEvalText}).
 */
public record RawArgument(String text, Expression parsed) implements Expression {

  /** The {@link #text} of {@code argument}, which a {@code rawArgs} function knows is one. */
  public static String textOf(Expression argument) {
    return ((RawArgument) argument).text();
  }

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    return parsed.evaluateExpression(context);
  }

  @Override
  public boolean isConstant() {
    return parsed.isConstant();
  }

  /** A debugging form: the text the function gets. */
  @Override
  public String toString() {
    return text;
  }
}
