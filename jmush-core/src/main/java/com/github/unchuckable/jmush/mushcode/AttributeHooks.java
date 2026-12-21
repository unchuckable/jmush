package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.MushObject;
import java.util.List;

/**
 * Hook attributes of production's local patches ({@code MOVEHOOK}'s {@code MOVEBEFOREHOOK}/{@code
 * MOVEAFTERHOOK}, {@code COMSYS_BUG}'s {@code COMSYSHOOK}): a configured object's attribute,
 * evaluated as a function would be for its side effects. Production-verified: the hook object is
 * the executor (its {@code @startup}'s {@code setx(ME,%!)} is what its hooks read back). Guesses:
 * only the object's own attribute counts (no parents, as {@code @hook}), the result is dropped, the
 * enactor is whoever caused the event, and the {@code %q} registers are restored afterwards.
 */
public final class AttributeHooks {

  private AttributeHooks() {
    // static holder class, do not instantiate
  }

  /**
   * Evaluates {@code attribute} of object {@code hookObject} (a dbref number; nothing if it isn't a
   * good object or has no such attribute) with {@code enactor} and {@code args} as {@code %0}...
   */
  public static void call(
      ExecutionContext ctx,
      int hookObject,
      AttributeDefinition attribute,
      MushObject enactor,
      List<Value> args) {
    if (hookObject < 0) {
      return;
    }
    MushObject thing = ctx.database().get(hookObject);
    if (!MushObject.isGood(thing)) {
      return;
    }
    AttributeValue value = thing.getAttribute(attribute);
    if (value == null || value.text().isEmpty()) {
      return;
    }
    CommandState.RegisterSnapshot saved = ctx.command().saveRegisters();
    ctx.parser().evaluate(ctx.withFrame(thing, enactor, args), value.text(), EvalFlags.DEFAULT);
    ctx.command().restoreRegisters(saved);
  }
}
