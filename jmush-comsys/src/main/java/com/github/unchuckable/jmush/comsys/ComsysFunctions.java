package com.github.unchuckable.jmush.comsys;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;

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
  @MushFunction(name = "cwho")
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
    StringBuilder out = new StringBuilder();
    for (Channel.Member m : chp.connected) {
      MushObject x = db.get(m.player);
      if (!Comsys.isPlayer(x)
          || (Comsys.connected(x)
              && (!Comsys.hidden(x) || AttributeAccess.seeHidden(db, player)))) {
        if (!out.isEmpty()) {
          out.append(' ');
        }
        m.player.appendTo(out);
      }
    }
    // safe_chr and safe_tprintf_str cut at the LBUF
    return Value.of(Lbuf.cap(out.toString()));
  }
}
