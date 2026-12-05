package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Search;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;

/**
 * {@code search()} and {@code stats()}: {@code @search}'s and {@code @stats}' walks as functions
 * ({@code mushcode.Search}), costing {@code search_cost} like the commands.
 */
public final class SearchFunctions {

  private SearchFunctions() {
    // static helpers, do not instantiate
  }

  /**
   * {@code search([player] [class]=[restriction][,low[,high]])}: the matching dbrefs, by number;
   * {@code #-1 ERROR DURING SEARCH} after {@code @search}'s message. The argument is evaluated
   * first, and an {@code eval} restriction again per object.
   */
  @MushFunction(name = "search", catenateArgs = true)
  public static Value search(ExecutionContext ctx, Value arg) {
    Search search = Search.setup(ctx, arg.asString());
    if (search == null) {
      return Value.of("#-1 ERROR DURING SEARCH");
    }
    StringBuilder out = new StringBuilder();
    boolean first = true;
    for (MushObject x : search.perform(ctx)) {
      Lbuf.appendSafeStr(out, first ? x.getDbRef().toString() : " " + x.getDbRef());
      first = false;
    }
    return Value.of(out.toString());
  }

  /**
   * {@code stats([player])}: total, rooms, exits, things, players, unknown, going and garbage
   * objects, of the whole database (empty or {@code all}) or one player's.
   */
  @MushFunction(name = "stats")
  public static Value stats(ExecutionContext ctx, Value arg) {
    Database db = ctx.database();
    String name = arg.asString();
    MushObject who = null;
    if (!name.isEmpty() && !NameMatching.stringCompare(db.text(), name, "all")) {
      who = ObjectMatching.lookupPlayer(db, ctx.getExecutor(), name);
      if (who == null) {
        return Value.of("#-1 NOT FOUND");
      }
    }
    Search.Stats s = Search.stats(ctx, who);
    if (s == null) {
      return Value.of("#-1 ERROR GETTING STATS");
    }
    return Value.of(
        s.total()
            + " "
            + s.rooms()
            + " "
            + s.exits()
            + " "
            + s.things()
            + " "
            + s.players()
            + " "
            + s.unknown()
            + " "
            + s.going()
            + " "
            + s.garbage());
  }
}
