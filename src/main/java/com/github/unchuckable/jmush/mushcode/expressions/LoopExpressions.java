package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;

/**
 * {@code iter()}'s loop substitutions, read from {@link ExecutionContext}'s loop-frame stack.
 * Outside any loop each one is its own literal text (oracle-verified: bare {@code ##} evaluates to
 * {@code "##"}, not empty), matching eval.c, which only substitutes when {@code mudstate.in_loop}
 * is set. Stateless, so the parser shares these singletons rather than allocating a node per token.
 */
public enum LoopExpressions implements Expression {
  /** {@code ##} -- the current element. */
  TOKEN {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      CommandState.LoopFrame frame = context.command().peekLoop();
      return frame != null ? frame.token() : Value.of("##");
    }
  },

  /** {@code #@} -- the current element's 1-based index. */
  INDEX {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      CommandState.LoopFrame frame = context.command().peekLoop();
      return frame != null ? Value.ofInt(frame.index()) : Value.of("#@");
    }
  },

  /**
   * {@code #!} -- the nesting depth of the <i>enclosing</i> loop (0 if there is none), i.e. one
   * less than the number of active {@code iter()} frames.
   */
  DEPTH {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      int depth = context.command().loopDepth();
      return depth > 0 ? Value.ofInt(depth - 1) : Value.of("#!");
    }
  };

  @Override
  public boolean isConstant() {
    return false;
  }
}
