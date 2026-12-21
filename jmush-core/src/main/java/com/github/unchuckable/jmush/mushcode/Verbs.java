package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import java.util.List;

/**
 * Verbs -- an object's message, other-message and action attribute triples ({@code Succ}/{@code
 * Osucc}/{@code Asucc}, {@code Drop}/{@code Odrop}/{@code Adrop}, ...), as C's {@code did_it}
 * performs them: what {@code player} doing something to {@code thing} shows and starts -- {@code
 * thing}'s message attribute to {@code player}, its other-message to everyone else in {@code
 * player}'s location (after {@code player}'s name), and its action attribute.
 *
 * <p>The action is queued ({@link Queue#waitQue}) for {@code thing}, caused by {@code player}, with
 * the registers as they are once the messages' are restored; {@code Charges}, once used up, make
 * {@code Runout} the action.
 */
public final class Verbs {

  private Verbs() {
    // static helpers, do not instantiate
  }

  /**
   * Starts a {@code did_it}: {@code player} acting on {@code thing}, then {@link DidIt#perform}.
   */
  public static DidIt didIt(ExecutionContext ctx, MushObject player, MushObject thing) {
    return new DidIt(ctx, player, thing);
  }

  /**
   * {@code did_it(player, thing, what, def, owhat, odef, awhat, args)}: a {@code null} attribute is
   * C's {@code A_NULL} (nothing, not even the default); a {@code null} default means none. Each
   * part is optional: the actor's message ({@link #message}), the others' ({@link #others}), the
   * action ({@link #action}) and its arguments ({@link #args}).
   */
  public static final class DidIt {
    private final ExecutionContext ctx;
    private final MushObject player;
    private final MushObject thing;
    private AttributeDefinition what;
    private String def;
    private AttributeDefinition owhat;
    private String odef;
    private AttributeDefinition awhat;
    private List<String> args = List.of();

    private DidIt(ExecutionContext ctx, MushObject player, MushObject thing) {
      this.ctx = ctx;
      this.player = player;
      this.thing = thing;
    }

    /** What the actor sees: {@code what}'s text, else {@code def} (either may be null). */
    public DidIt message(AttributeDefinition what, String def) {
      this.what = what;
      this.def = def;
      return this;
    }

    /** What the others in the location see, after the actor's name. */
    public DidIt others(AttributeDefinition owhat, String odef) {
      this.owhat = owhat;
      this.odef = odef;
      return this;
    }

    /** The action attribute, queued for {@code thing}. */
    public DidIt action(AttributeDefinition awhat) {
      this.awhat = awhat;
      return this;
    }

    /** The action's {@code %0}-{@code %9}. */
    public DidIt args(List<String> args) {
      this.args = args;
      return this;
    }

    public void perform() {
      Verbs.perform(ctx, player, thing, what, def, owhat, odef, awhat, args, false);
    }
  }

  /**
   * {@code did_it} as {@code @verb} calls it: a {@code null} message attribute is C's {@code -1}
   * rather than {@code A_NULL}, so its default (if any) is shown; a {@code null} action is none.
   */
  public static void performVerb(
      ExecutionContext ctx,
      MushObject player,
      MushObject thing,
      AttributeDefinition what,
      String def,
      AttributeDefinition owhat,
      String odef,
      AttributeDefinition awhat,
      List<String> args) {
    perform(ctx, player, thing, what, def, owhat, odef, awhat, args, true);
  }

  private static void perform(
      ExecutionContext ctx,
      MushObject player,
      MushObject thing,
      AttributeDefinition what,
      String def,
      AttributeDefinition owhat,
      String odef,
      AttributeDefinition awhat,
      List<String> args,
      boolean nullShowsDefault) {
    Database db = ctx.database();
    CommandState.RegisterSnapshot saved = null;
    if (what != null) {
      Resolved message = AttributeAccess.getInherited(db, thing, what);
      if (!message.text().isEmpty()) {
        saved = ctx.command().saveRegisters();
        String text = evaluate(ctx, thing, player, message.text(), args);
        if (message.flags().contains(AttributeFlag.HTML) && player.hasFlag(Flag.HTML)) {
          Notify.notifyCheck(
              ctx,
              player,
              player,
              text + "\r\n",
              Notify.PUP_ALWAYS | Notify.ME_ALL | Notify.F_DOWN | Notify.HTML);
        } else {
          Notify.notify(ctx, player, text);
        }
      } else if (def != null) {
        Notify.notify(ctx, player, def);
      }
    } else if (nullShowsDefault && def != null) {
      Notify.notify(ctx, player, def);
    }
    MushObject loc = db.get(player.getLocation());
    if (owhat != null && player.getType().hasLocation() && MushObject.isGood(loc)) {
      String text = AttributeAccess.getInherited(db, thing, owhat).text();
      if (!text.isEmpty()) {
        if (saved == null) {
          saved = ctx.command().saveRegisters();
        }
        String evaluated = evaluate(ctx, thing, player, text, args);
        if (!evaluated.isEmpty()) {
          Notify.notifyExcept2(ctx, loc, player, player, thing, player.getName() + " " + evaluated);
        }
      } else if (odef != null) {
        Notify.notifyExcept2(ctx, loc, player, player, thing, player.getName() + " " + odef);
      }
    } else if (owhat == null
        && nullShowsDefault
        && odef != null
        && player.getType().hasLocation()
        && MushObject.isGood(loc)) {
      Notify.notifyExcept2(ctx, loc, player, player, thing, player.getName() + " " + odef);
    }
    if (saved != null) {
      ctx.command().restoreRegisters(saved);
    }
    if (awhat != null) {
      action(ctx, player, thing, awhat, args);
    }
  }

  /** {@code did_it} with no arguments ({@code (char **)NULL, 0}). */

  /**
   * The action attribute: with {@code Charges} set, one is used up per action, and once none are
   * left {@code Runout} is the action instead (none at all without one).
   */
  private static void action(
      ExecutionContext ctx,
      MushObject player,
      MushObject thing,
      AttributeDefinition awhat,
      List<String> args) {
    Database db = ctx.database();
    String act = AttributeAccess.getInherited(db, thing, awhat).text();
    if (act.isEmpty()) {
      return;
    }
    String charges = AttributeAccess.getInherited(db, thing, BuiltinAttributes.CHARGES).text();
    if (!charges.isEmpty()) {
      int count = CNumbers.atoi(charges);
      if (count > 0) {
        // atr_add_raw: no owner, no flags
        thing.setAttribute(
            BuiltinAttributes.CHARGES, AttributeValue.of(Integer.toString(count - 1)));
      } else {
        act = AttributeAccess.getInherited(db, thing, BuiltinAttributes.RUNOUT).text();
        if (act.isEmpty()) {
          return;
        }
      }
    }
    Queue.add(ctx, thing, player, act, args, ctx.command().registerTexts());
  }

  /** {@code exec(thing, player, EV_EVAL | EV_FIGNORE | EV_TOP, text, args)}. */
  private static String evaluate(
      ExecutionContext ctx, MushObject thing, MushObject player, String text, List<String> args) {
    ExecutionContext frame = ctx.withFrame(thing, player, args.stream().map(Value::of).toList());
    return ctx.parser().evaluate(frame, text, EvalFlags.FIGNORE).asString();
  }
}
