package com.github.unchuckable.jmush.mushcode;

/**
 * A node of a parsed mushcode tree, produced by {@link MushcodeParser} and evaluated against an
 * {@link ExecutionContext}. Parsing happens once; a tree may be evaluated many times, against
 * different contexts, so implementations must keep per-evaluation state in the context, never in
 * themselves.
 */
public interface Expression {

  /**
   * Evaluates this node. May read and change {@code context} (e.g. {@code setq()} writes a
   * register), and for a non-constant node the result may differ between calls.
   */
  Value evaluateExpression(ExecutionContext context);

  /**
   * Whether this node always evaluates to the same value without looking at, or changing, any
   * context. The parser relies on this: it evaluates constant nodes at parse time with a {@code
   * null} context (e.g. to fold a literal function name), so a node that returns {@code true} here
   * must evaluate with a {@code null} context, have no side effects, and return the same result
   * every time.
   */
  boolean isConstant();
}
