package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Value;

/**
 * One scan (C's {@code exec()} call) of a traced parse ({@code EvalFlags.trace}): evaluated by a
 * {@code TRACE} executor, it reports {@code Name(#n)} 'text' -> 'result'} to the executor's owner
 * when the result differs from the text, as {@code eval.c}'s trace cache does -- collected through
 * the whole outermost traced scan and shown newest first with {@code trace_topdown}, else after
 * each scan; past {@code trace_output_limit} lines they're dropped and counted.
 *
 * <p>The text is the scan's raw source, not C's {@code parse_to}-transformed copy, so escapes and
 * space runs can show differently -- a deliberate, cosmetic divergence (DESIGN.md).
 */
public final class TraceExpression implements Expression {

  private final String source;
  private final Expression inner;

  public TraceExpression(String source, Expression inner) {
    this.source = source;
    this.inner = inner;
  }

  @Override
  public Value evaluateExpression(ExecutionContext context) {
    MushObject executor = context.getExecutor();
    if (!executor.hasFlag(Flag.TRACE)) {
      return inner.evaluateExpression(context);
    }
    CommandState state = context.command();
    boolean top = state.traceBegin();
    Value result;
    try {
      result = inner.evaluateExpression(context);
    } catch (RuntimeException e) {
      if (top) {
        state.traceFinish();
      }
      throw e;
    }
    int limit = context.database().config().traceOutputLimit();
    state.traceAdd(source, result.asString(), limit);
    int discarded = state.traceCount() - limit;
    if (top || !context.database().config().traceTopdown()) {
      MushObject owner = context.database().get(executor.getOwner());
      String prefix = executor.getName() + "(" + executor.getDbRef() + ")} '";
      for (String[] line : state.traceFinish()) {
        if (owner != null) {
          Notify.notify(context, owner, prefix + line[0] + "' -> '" + line[1] + "'");
        }
      }
    }
    if (top && discarded > 0) {
      Notify.notify(context, executor, discarded + " lines of trace output discarded.");
    }
    return result;
  }

  @Override
  public boolean isConstant() {
    return false;
  }

  /** A debugging form: the traced scan's. */
  @Override
  public String toString() {
    return inner.toString();
  }
}
