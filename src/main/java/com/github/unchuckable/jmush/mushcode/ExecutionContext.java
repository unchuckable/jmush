package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.MushObject;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Per-evaluation state: the enactor ({@code %#}), the {@code %q0}-{@code %q9} registers, and the
 * {@code iter()} loop-frame stack.
 */
public class ExecutionContext {

  /** Number of {@code %q} registers modeled: the digit registers {@code %q0}-{@code %q9}. */
  public static final int REGISTER_COUNT = 10;

  /**
   * The enactor ({@code %#}/{@code %n}) -- the object whose action caused this evaluation. Real
   * TinyMUSH also distinguishes the executor ({@code %!}) and caller ({@code %@}); jmush doesn't
   * model them yet, so for now this one object stands in wherever the C code would use any of them.
   */
  private MushObject enactor;

  /** Unset slots are {@code null}; {@link #getRegister} hides that as {@code ""}. */
  private final Value[] registers = new Value[REGISTER_COUNT];

  /**
   * Active {@code iter()} loop frames, innermost on top -- mirrors eval.c's {@code
   * mudstate.loop_token}/{@code loop_number}, saved/restored around each nested loop call. An empty
   * stack means "not currently in a loop," which is the runtime signal {@code
   * LoopTokenExpression}/{@code LoopIndexExpression}/{@code LoopDepthExpression} (the {@code
   * ##}/{@code #@}/{@code #!} substitutions) use to fall back to literal text.
   */
  private final Deque<LoopFrame> loopStack = new ArrayDeque<>();

  public ExecutionContext setEnactor(MushObject enactor) {
    this.enactor = enactor;
    return this;
  }

  public MushObject getEnactor() {
    return enactor;
  }

  /** Whether {@code index} names a modeled register, i.e. {@code 0 <= index < REGISTER_COUNT}. */
  public static boolean isValidRegister(long index) {
    return index >= 0 && index < REGISTER_COUNT;
  }

  /**
   * Returns register {@code %q<index>}, or {@code ""} if it was never set.
   *
   * @throws IndexOutOfBoundsException if {@code index} isn't {@link #isValidRegister valid}
   */
  public Value getRegister(int index) {
    Value value = registers[checkRegister(index)];
    return value != null ? value : Value.of("");
  }

  /**
   * Sets register {@code %q<index>}.
   *
   * @throws IndexOutOfBoundsException if {@code index} isn't {@link #isValidRegister valid}
   */
  public void setRegister(int index, Value value) {
    registers[checkRegister(index)] = value;
  }

  private static int checkRegister(int index) {
    if (!isValidRegister(index)) {
      throw new IndexOutOfBoundsException("No such register: %q" + index);
    }
    return index;
  }

  public void pushLoop(Value token, long index) {
    loopStack.push(new LoopFrame(token, index));
  }

  public void popLoop() {
    loopStack.pop();
  }

  public LoopFrame peekLoop() {
    return loopStack.peek();
  }

  public int loopDepth() {
    return loopStack.size();
  }

  /**
   * One {@code iter()} frame: the current element ({@code ##}) and its 1-based index ({@code #@}).
   */
  public static final class LoopFrame {
    public final Value token;
    public final long index;

    public LoopFrame(Value token, long index) {
      this.token = token;
      this.index = index;
    }
  }
}
