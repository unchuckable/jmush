package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.config.ConfigDirective;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Connections.Connected;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.ListValue;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.ResultKind;
import java.util.ArrayList;
import java.util.List;

/**
 * Server-information functions: {@code version}, {@code mudname}, {@code config}, and the
 * connections' ({@code doing}, {@code lwho}, {@code ports}, {@code conn}, {@code idle}). (The
 * server-time ones, {@code starttime}/{@code restarttime}/{@code restarts}, are in {@link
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

  /**
   * {@code lwho()}: the players on every logged-in connection, newest first -- one with several
   * connections that often; DARK ones only for See_Hidden.
   */
  @MushFunction(name = "lwho", returns = ResultKind.LIST)
  public static Value lwho(ExecutionContext ctx) {
    boolean seeHidden = AttributeAccess.seeHidden(ctx.database(), ctx.getExecutor());
    List<DbRef> found = new ArrayList<>();
    for (Connected c : ctx.database().connections().connected()) {
      if (seeHidden || !c.player().hasFlag(Flag.DARK)) {
        found.add(c.player().getDbRef());
      }
    }
    return ListValue.ofDbRefs(found);
  }

  /** {@code ports(player)}: the descriptor numbers of a player's connections, for wizards. */
  @MushFunction(name = "ports", returns = ResultKind.LIST)
  public static Value ports(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    if (!AttributeAccess.isWizard(db, ctx.getExecutor())) {
      return Value.of("");
    }
    MushObject target = ObjectMatching.lookupPlayer(db, ctx.getExecutor(), name.asString());
    List<String> found = new ArrayList<>();
    for (Connected c : db.connections().connected()) {
      if (c.player() == target) {
        found.add(Integer.toString(c.port()));
      }
    }
    return ListValue.ofNumbers(found);
  }

  /** {@code conn(player)}: seconds since the player's oldest connection logged in, or -1. */
  @MushFunction(name = "conn", returns = ResultKind.NUMBER)
  public static Value conn(ExecutionContext ctx, Value name) {
    MushObject target = visiblePlayer(ctx, name);
    long now = ctx.database().clock().instant().getEpochSecond();
    long longest = -1;
    for (Connected c : ctx.database().connections().connected()) {
      if (c.player() == target) {
        longest = Math.max(longest, now - c.connectedAt());
      }
    }
    return Value.ofInt((int) longest);
  }

  /** {@code idle(player)}: seconds since the player typed on any connection, or -1. */
  @MushFunction(name = "idle", returns = ResultKind.NUMBER)
  public static Value idle(ExecutionContext ctx, Value name) {
    MushObject target = visiblePlayer(ctx, name);
    long now = ctx.database().clock().instant().getEpochSecond();
    long shortest = -1;
    for (Connected c : ctx.database().connections().connected()) {
      if (c.player() == target) {
        long idle = now - c.lastTime();
        shortest = shortest == -1 ? idle : Math.min(shortest, idle);
      }
    }
    return Value.ofInt((int) shortest);
  }

  /** {@code lookup_player}, DARK players only for See_Hidden; or null. */
  private static MushObject visiblePlayer(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject target = ObjectMatching.lookupPlayer(db, ctx.getExecutor(), name.asString());
    return target != null
            && target.hasFlag(Flag.DARK)
            && !AttributeAccess.seeHidden(db, ctx.getExecutor())
        ? null
        : target;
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
      return ctx.command().refuse(Value.of(MushErrors.PERMISSION_DENIED));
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
