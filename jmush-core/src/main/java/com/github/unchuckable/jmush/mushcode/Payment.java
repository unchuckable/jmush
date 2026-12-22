package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;

/** Charging a player for a command, with C's usual refusal. */
public final class Payment {

  private Payment() {
    // static helper, do not instantiate
  }

  /**
   * {@link Money#payFor}, telling {@code player} "You don't have enough Pennies." if it can't;
   * whether it paid (or is free).
   */
  public static boolean payOrTell(ExecutionContext ctx, MushObject player, int cost) {
    Database db = ctx.database();
    if (Money.payFor(db, player, cost)) {
      return true;
    }
    Notify.notify(ctx, player, "You don't have enough " + db.config().moneyNamePlural() + ".");
    return false;
  }
}
