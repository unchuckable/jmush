package com.github.unchuckable.jmush.comsys;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.module.ConnectionListener;
import com.github.unchuckable.jmush.module.ModuleContext;
import com.github.unchuckable.jmush.module.MushModule;
import com.github.unchuckable.jmush.module.ObjectListener;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;

/**
 * TinyMUSH 3.0's built-in comsys ({@code comsys.c}, a {@code USE_COMSYS} build) as a module:
 * channels, per-player aliases typed as {@code <alias> <message>}, the {@code @c...} administration
 * commands and {@code cwho()}. Enabled with {@code module comsys}; reads C's {@code have_comsys},
 * {@code public_channel}/{@code guests_channel} and {@code public_calias}/{@code guests_calias}.
 * Its state is saved as the module's section ({@link ComsysSection}; {@code comsys_database} stays
 * unhonored); a new game starts with C's fresh {@code make_vanilla_comsys} state, the public and
 * guests channels.
 */
public final class ComsysModule implements MushModule {

  @Override
  public String name() {
    return "comsys";
  }

  @Override
  public void install(ModuleContext context) {
    String have = context.setting("have_comsys");
    Comsys comsys =
        new Comsys(
            CNumbers.atoi(have, 0, have.length()) != 0,
            context.setting("public_channel"),
            context.setting("guests_channel"),
            context.setting("public_calias"),
            context.setting("guests_calias"));
    // COMSYS_BUG: production's comsys_bug, a core directive (the hook attribute is a core one)
    comsys.bugObject = context.database().config().comsysBug();
    // NEWBIE_CHANNEL: likewise core directives, which production's config() shows
    comsys.newbieChannel = context.database().config().newbieChannel();
    comsys.newbieAlias = context.database().config().newbieAlias();
    // make_vanilla_comsys: do_ccreate as God, then PUBLIC set (the newbie channel: a guess)
    for (String name :
        new String[] {comsys.publicChannel, comsys.guestsChannel, comsys.newbieChannel}) {
      if (Comsys.okChannelString(name, 20, true) && comsys.channel(name) == null) {
        comsys.create(name, Database.GOD).flags |= Channel.PUBLIC;
      }
    }
    context.state(Comsys.class, comsys);
    context.persistent(new ComsysSection());
    context.commands(ComsysCommands.class);
    context.functions(ComsysFunctions.class);
    // do_comsys runs for non-SLAVE players when the comsys is on
    context.lineHandler(
        (ctx, line) -> {
          MushObject player = ctx.getExecutor();
          return comsys.enabled
              && !player.hasFlag(Flag.SLAVE)
              && comsys.handleLine(ctx, player, line);
        });
    context.connectionListener(
        new ConnectionListener() {
          @Override
          public void connected(ExecutionContext ctx, MushObject player) {
            if (comsys.enabled) {
              comsys.connected(ctx, player);
            }
          }

          @Override
          public void disconnected(ExecutionContext ctx, MushObject player) {
            if (comsys.enabled) {
              comsys.disconnected(ctx, player);
            }
          }
        });
    context.playerListener(
        (ctx, player, guest) -> {
          if (comsys.enabled) {
            comsys.playerCreated(ctx, player, guest);
          }
        });
    // as C, regardless of have_comsys: the mess is cleaned up either way
    context.objectListener(
        new ObjectListener() {
          @Override
          public void destroyed(ExecutionContext ctx, MushObject object) {
            comsys.clear(ctx, object);
          }

          @Override
          public void playerDestroyed(ExecutionContext ctx, MushObject victim, MushObject heir) {
            comsys.chown(victim.getDbRef(), heir.getDbRef());
          }
        });
  }
}
