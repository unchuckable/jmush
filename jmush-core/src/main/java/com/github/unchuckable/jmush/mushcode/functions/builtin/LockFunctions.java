package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.Matching.matchThing;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.ResultKind;

/**
 * Lock functions: {@code lock} and {@code elock} -- {@code functions.c}'s bodies over {@link
 * Boolexp} and {@link Locks}.
 */
public final class LockFunctions {

  private LockFunctions() {
    // static provider class, do not instantiate
  }

  private static final Value NOT_FOUND = Value.of(MushErrors.NOT_FOUND);
  private static final Value LOCK_NOT_FOUND = Value.of("#-1 LOCK NOT FOUND");

  /**
   * An object and one of its locks, as {@code get_obj_and_lock} finds them -- or, when that fails,
   * just C's error text.
   */
  private record ObjectLock(MushObject thing, AttributeDefinition lock, Value error) {
    static ObjectLock failed(Value error) {
      return new ObjectLock(null, null, error);
    }
  }

  /**
   * {@code get_obj_and_lock}: {@code obj/locktype} ({@code parse_thing_slash}, quietly, then the
   * lock type by name) or just {@code obj} (noisily) for the default lock.
   */
  private static ObjectLock objectAndLock(ExecutionContext ctx, String spec) {
    int slash = spec.indexOf('/');
    if (slash >= 0) {
      MushObject thing = ObjectMatching.match(ctx, ctx.getExecutor(), spec.substring(0, slash));
      if (thing != null) {
        AttributeDefinition lock = Locks.lockType(spec.substring(slash + 1));
        return lock == null ? ObjectLock.failed(LOCK_NOT_FOUND) : new ObjectLock(thing, lock, null);
      }
    }
    MushObject thing = matchThing(ctx, spec);
    if (!MushObject.isGood(thing)) {
      return ObjectLock.failed(NOT_FOUND);
    }
    return new ObjectLock(thing, BuiltinAttributes.LOCK, null);
  }

  /**
   * {@code lock(obj[/locktype])}: the lock's key in {@code @lock} syntax ({@code *Name} for
   * players, {@code #n} for other objects), if the executor may read it ({@code Read_attr}); else
   * {@code ""}. {@code #-1 NOT FOUND} or {@code #-1 LOCK NOT FOUND} if those don't resolve.
   */
  @MushFunction(name = "lock")
  public static Value lock(ExecutionContext ctx, Value spec) {
    ObjectLock target = objectAndLock(ctx, spec.asString());
    if (target.error() != null) {
      return target.error();
    }
    Database db = ctx.database();
    Resolved resolved = AttributeAccess.get(target.thing(), target.lock());
    if (!AttributeAccess.readAttr(
        ctx,
        ctx.getExecutor(),
        target.thing(),
        target.lock(),
        resolved.owner(),
        resolved.flags())) {
      return Value.of("");
    }
    Boolexp key = Boolexp.parse(ctx, ctx.getExecutor(), resolved.text(), true, message -> {});
    return Value.of(Boolexp.unparseFunction(db, key));
  }

  /**
   * {@code elock(obj[/locktype], victim)}: {@code 1} if {@code victim} passes the lock. The
   * executor must control or be near one of the two ({@code #-1 TOO FAR AWAY}); a lock attribute is
   * always readable for this, any other one only per {@code Read_attr} ({@code 0} otherwise).
   * PASS_LOCKS passes everything.
   */
  @MushFunction(name = "elock", returns = ResultKind.BOOLEAN)
  public static Value elock(ExecutionContext ctx, Value spec, Value victimName) {
    ObjectLock target = objectAndLock(ctx, spec.asString());
    if (target.error() != null) {
      return target.error();
    }
    MushObject player = ctx.getExecutor();
    MushObject victim = matchThing(ctx, victimName.asString());
    if (!MushObject.isGood(victim)) {
      return NOT_FOUND;
    }
    if (!AttributeAccess.nearbyOrControl(ctx, player, victim)
        && !AttributeAccess.nearbyOrControl(ctx, player, target.thing())) {
      return Value.of("#-1 TOO FAR AWAY");
    }
    Resolved resolved = AttributeAccess.get(target.thing(), target.lock());
    if (!target.lock().hasFlag(AttributeFlag.IS_LOCK)
        && !AttributeAccess.readAttr(
            ctx, player, target.thing(), target.lock(), resolved.owner(), resolved.flags())) {
      return Value.ofInt(0);
    }
    if (victim.hasPower(Power.PASS_LOCKS)) {
      return Value.ofInt(1);
    }
    Boolexp key = Boolexp.parse(ctx, player, resolved.text(), true, message -> {});
    return Value.ofInt(Locks.eval(ctx, victim, target.thing(), target.thing(), key) ? 1 : 0);
  }
}
