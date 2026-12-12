package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.config.ConfigDirective;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;

/**
 * Server-information functions: {@code version}, {@code mudname}, {@code config}, {@code doing}.
 * (The server-time ones, {@code starttime}/{@code restarttime}/{@code restarts}, are in {@link
 * TimeFunctions}.)
 */
public final class InfoFunctions {

  /**
   * What {@code version()} reports: C's {@code mudstate.version}, which is build-specific. For now
   * this is the oracle build's exact string, so existing softcode that inspects it sees what it saw
   * before. Production's string (likely different: it's not vanilla 3.0-p4) should replace it,
   * ideally via the configuration layer.
   */
  public static final String SHORT_VERSION = "TinyMUSH 3.0.p4";

  public static final String VERSION = "TinyMUSH version 3.0 patchlevel 4 #2 [05/08/2002]";

  private InfoFunctions() {
    // static provider class, do not instantiate
  }

  /**
   * {@code doing(player)}: the player's {@code @doing} text (its first connection's), empty for
   * anyone not connected.
   */
  @MushFunction(name = "doing")
  public static Value doing(ExecutionContext ctx, Value name) {
    MushObject target =
        ObjectMatching.lookupPlayer(ctx.database(), ctx.getExecutor(), name.asString());
    if (!MushObject.isGood(target) || !target.hasFlag(Flag.CONNECTED)) {
      return Value.of("");
    }
    String doing = ctx.database().connections().doing(target);
    return Value.of(doing == null ? "" : doing);
  }

  /** {@code mudname()}: the {@code mud_name} directive. */
  @MushFunction(name = "mudname")
  public static Value mudname(ExecutionContext ctx) {
    return Value.of(ctx.database().config().mudName());
  }

  /**
   * {@code config(directive)}: a configuration value as C shows it ({@code cf_display}) -- numbers
   * for integer and boolean directives, text for string ones -- if the executor may read it (C's
   * per-directive read permission: public, wizards, God, or disabled for all). {@code #-1 NO MATCH}
   * for an unknown directive, {@code #-1 PERMISSION DENIED} for one the executor may not read or of
   * another kind.
   */
  @MushFunction(name = "config")
  public static Value config(ExecutionContext ctx, Value name) {
    MushConfig.ConfigValue value = ctx.database().config().display(name.asString());
    if (value == null) {
      return Value.of(MushErrors.NO_MATCH);
    }
    MushConfig config = ctx.database().config();
    ConfigDirective.ReadAccess access =
        ConfigDirective.ReadAccess.of(config.readPermissions(value.directive().name()));
    if (!mayRead(ctx, access) || value.value() == null) {
      return Value.of(MushErrors.PERMISSION_DENIED);
    }
    return Value.of(value.value());
  }

  /** {@code check_access} for a directive's read permission ({@code CA_*}). */
  private static boolean mayRead(ExecutionContext ctx, ConfigDirective.ReadAccess access) {
    MushObject player = ctx.getExecutor();
    return switch (access) {
      case PUBLIC -> true;
      case WIZARD -> AttributeAccess.isWizard(ctx.database(), player);
      case GOD -> AttributeAccess.isGod(player);
      case RESTRICTED -> false; // CA_DISABLED, and anything C would need more to grant
    };
  }

  /** {@code version()}: see {@link #VERSION}. */
  @MushFunction(name = "version")
  public static Value version(ExecutionContext ctx) {
    return Value.of(VERSION);
  }
}
