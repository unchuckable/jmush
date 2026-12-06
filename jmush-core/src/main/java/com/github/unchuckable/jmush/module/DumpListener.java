package com.github.unchuckable.jmush.module;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;

/**
 * Told before each dump, where C 3.0's {@code fork_and_dump} calls {@code check_mail_expiration}:
 * at checkpoints and {@code @dump}, after {@code dump_message} went out and before the dump itself
 * (not at shutdown, as C's shutdown dump doesn't call it). {@code ctx} is God's.
 */
public interface DumpListener {

  void beforeDump(ExecutionContext ctx);
}
