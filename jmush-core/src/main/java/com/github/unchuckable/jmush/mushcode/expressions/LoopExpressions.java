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
   * less than the number of active {@code iter()} frames; outside loops but inside a {@code
   * switch()}, the switch nesting depth (C: "nesting level of loop takes precedence over switch").
   */
  DEPTH {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      int depth = context.command().loopDepth();
      if (depth > 0) {
        return Value.ofInt(depth - 1);
      }
      int switches = context.command().switchDepth();
      return switches > 0 ? Value.ofInt(switches) : Value.of("#!");
    }
  },

  /** {@code #$} -- the innermost {@code switch()}/{@code switchall()} subject. */
  SWITCH_TOKEN {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      Value subject = context.command().peekSwitch();
      return subject != null ? subject : Value.of("#$");
    }
  };

  @Override
  public boolean isConstant() {
    return false;
  }

  /** A debugging form: the token as written. */
  @Override
  public String toString() {
    return switch (this) {
      case TOKEN -> "##";
      case INDEX -> "#@";
      case DEPTH -> "#!";
      case SWITCH_TOKEN -> "#$";
    };
  }
}
