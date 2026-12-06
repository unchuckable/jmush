package com.github.unchuckable.jmush.mail;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.command.CommandEntry;
import com.github.unchuckable.jmush.command.CommandScanner;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.module.ConnectionListener;
import com.github.unchuckable.jmush.module.ModuleContext;
import com.github.unchuckable.jmush.module.MushModule;
import com.github.unchuckable.jmush.module.ObjectListener;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.util.List;

/**
 * TinyMUSH 3.0's built-in {@code @mail} ({@code mail.c}, a {@code USE_MAIL} build) as a module:
 * {@code @mail}, {@code @malias}, the {@code -}/{@code ~} lead-ins that build a message, and {@code
 * mail()}/{@code mailfrom()}. Enabled with {@code module mail}; reads C's {@code have_mailer} (off:
 * the commands say "Mailer is disabled." and the lead-ins aren't there, as C removes them at
 * startup) and {@code mail_expiration}. Its state is saved as the module's section ({@link
 * MailSection}); {@code mail_database} stays unhonored.
 */
public final class MailModule implements MushModule {

  @Override
  public String name() {
    return "mail";
  }

  @Override
  public void install(ModuleContext context) {
    String have = context.setting("have_mailer");
    String expiration = context.setting("mail_expiration");
    Mail mail =
        new Mail(
            CNumbers.atoi(have, 0, have.length()) != 0,
            CNumbers.atoi(expiration, 0, expiration.length()));
    context.state(Mail.class, mail);
    context.persistent(new MailSection());
    List<CommandEntry> commands = CommandScanner.scan(MailCommands.class);
    for (CommandEntry entry : commands) {
      if (mail.enabled || !(entry.name().equals("-") || entry.name().equals("~"))) {
        context.commands(entry);
      }
    }
    context.functions(MailFunctions.class);
    context.connectionListener(
        new ConnectionListener() {
          @Override
          public void loggedIn(ExecutionContext ctx, MushObject player) {
            if (mail.enabled) {
              MailCommands.checkMail(ctx, mail, player, 0, false);
            }
          }

          @Override
          public void disconnecting(ExecutionContext ctx, MushObject player) {
            if (mail.enabled) {
              MailCommands.purge(ctx, mail, player);
            }
          }
        });
    // destroy_player clears and purges the victim's mail whether or not the mailer is on
    context.objectListener(
        new ObjectListener() {
          @Override
          public void playerDestroyed(ExecutionContext ctx, MushObject victim, MushObject heir) {
            MailCommands.flags(ctx, mail, victim, "", Mail.M_CLEARED, false);
            MailCommands.purge(ctx, mail, victim);
          }
        });
    context.dumpListener(ctx -> MailCommands.expire(ctx.database(), mail));
  }
}
