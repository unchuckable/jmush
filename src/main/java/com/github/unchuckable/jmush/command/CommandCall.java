package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.util.List;

/**
 * One call of a command handler, after {@code process_cmdent} has checked permissions and switches
 * and prepared the arguments the command's calling sequence asks for.
 *
 * @param ctx the command's evaluation context (executor {@link #player}, enactor {@link #cause})
 * @param key the command's key: its table value ORed with the switches' bits
 * @param arg1 the (first) argument; {@code ""} for a command without arguments
 * @param arg2 the second argument of a two-argument command, else {@code ""}
 * @param args the second argument split into a list ({@link CallSequence#ARGV}), else empty
 * @param unparsed the command line as given to {@code process_cmdent}
 */
public record CommandCall(
    ExecutionContext ctx, int key, String arg1, String arg2, List<String> args, String unparsed) {

  /** C's {@code player}: who runs the command, the context's executor. */
  public MushObject player() {
    return ctx.getExecutor();
  }

  /** C's {@code cause}: who caused the command, the context's enactor. */
  public MushObject cause() {
    return ctx.getEnactor();
  }
}
