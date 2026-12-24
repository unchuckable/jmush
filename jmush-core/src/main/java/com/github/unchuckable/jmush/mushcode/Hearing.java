package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Gender;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectNames;
import com.github.unchuckable.jmush.model.ObjectType;
import java.util.Map;

/**
 * Whether an object hears ({@code Hearer}) and the announcement when that changes ({@code
 * handle_ears}), around anything that sets flags or attributes.
 */
public final class Hearing {

  private Hearing() {
    // static helpers, do not instantiate
  }

  /**
   * {@code Hearer(thing)}: connected or a puppet, has its own {@code Listen}, or is MONITOR with an
   * own {@code ^}-attribute that may run (C means to require a {@code :} in it too, but its test is
   * always true, so any {@code ^} text counts). In a piped command, the piping object hears.
   */
  public static boolean isHearer(ExecutionContext ctx, MushObject thing) {
    if (ctx.command().pipesFor(thing.getDbRef())) {
      return true;
    }
    if (thing.hasFlag(Flag.CONNECTED) || thing.hasFlag(Flag.PUPPET)) {
      return true;
    }
    if (thing.getAttribute(BuiltinAttributes.LISTEN) != null) {
      return true;
    }
    if (!thing.hasFlag(Flag.MONITOR)) {
      return false; // every write to an attribute asks, so most objects' aren't walked through
    }
    for (Map.Entry<AttributeDefinition, AttributeValue> entry : thing.getAttributes().entrySet()) {
      AttributeDefinition attribute = entry.getKey();
      if (!attribute.hasFlag(AttributeFlag.NOPROG)
          && !entry.getValue().hasFlag(AttributeFlag.NOPROG)
          && entry.getValue().text().startsWith("^")) {
        return true;
      }
    }
    return false;
  }

  /**
   * {@code handle_ears}: when {@code thing} started or stopped hearing, it tells itself, its
   * neighbors, its location and its contents ("{@code X is now listening.}"; an exit by its first
   * name, a plural one "{@code are}").
   */
  public static void handleEars(ExecutionContext ctx, MushObject thing, boolean couldHear) {
    boolean canHear = isHearer(ctx, thing);
    if (couldHear == canHear) {
      return;
    }
    String name = thing.getName();
    if (thing.getType() == ObjectType.EXIT) {
      name = ObjectNames.firstName(name);
    }
    String verb = Gender.of(ctx.database(), thing) == Gender.PLURAL ? "are" : "is";
    String message = name + " " + verb + (canHear ? " now listening." : " no longer listening.");
    Notify.notifyCheck(
        ctx, thing, thing, message, Notify.ME | Notify.NBR | Notify.LOC | Notify.INV);
  }
}
