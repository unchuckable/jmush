package com.github.unchuckable.jmush.comsys;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.ListValue;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.ResultKind;
import java.util.ArrayList;
import java.util.List;

/** The comsys functions ({@code funceval.c}'s {@code fun_cwho}). */
public final class ComsysFunctions {

  private ComsysFunctions() {
    // function provider, do not instantiate
  }

  /**
   * {@code cwho(channel)} ({@code make_cwho}): the dbrefs of the channel's members that can hear,
   * players only while connected and, if DARK, to those who may see hidden players. For the
   * channel's owner and COMM_ALL.
   */
  @MushFunction(name = "cwho", returns = ResultKind.LIST)
  public static Value cwho(ExecutionContext ctx, Value channel) {
    Database db = ctx.database();
    Comsys comsys = Comsys.of(db);
    Channel chp = comsys.channel(channel.asString());
    if (chp == null) {
      return Value.of("#-1 CHANNEL NOT FOUND");
    }
    MushObject player = ctx.getExecutor();
    if (!comsys.enabled || (!Comsys.commAll(db, player) && !player.getDbRef().equals(chp.owner))) {
      return Value.of("#-1 NO PERMISSION TO USE");
    }
    List<DbRef> found = new ArrayList<>();
    for (Channel.Member m : chp.connected) {
      MushObject x = db.get(m.player);
      if (!Comsys.isPlayer(x)
          || (Comsys.connected(x)
              && (!Comsys.hidden(x) || AttributeAccess.seeHidden(db, player)))) {
        found.add(m.player);
      }
    }
    return ListValue.ofDbRefs(found);
  }
}
