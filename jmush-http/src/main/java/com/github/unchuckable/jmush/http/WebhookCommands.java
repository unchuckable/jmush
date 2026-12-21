package com.github.unchuckable.jmush.http;

import com.github.unchuckable.jmush.command.CallSequence;
import com.github.unchuckable.jmush.command.CommandAccess;
import com.github.unchuckable.jmush.command.CommandSwitch;
import com.github.unchuckable.jmush.command.MushCommand;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;

/**
 * {@code @webhook}: {@code /add <path>=<object>/<attribute>} (GET) and {@code /post} (POST) map
 * {@code /api/<path>} to an attribute, which runs as a command list for the requesting player;
 * {@code /delete <path>} removes both; {@code /list} (or no switch) lists them. Wizards only; not
 * saved (an {@code @startup} sets them up again, like {@code @addcommand}).
 */
public final class WebhookCommands {

  static final int ADD = 1;
  static final int POST = 2;
  static final int DELETE = 4;
  static final int LIST = 8;

  private WebhookCommands() {}

  @MushCommand(
      name = "@webhook",
      perms = CommandAccess.WIZARD,
      callSequence = CallSequence.TWO_ARG,
      switches = {
        @CommandSwitch(name = "add", minLength = 1, key = ADD),
        @CommandSwitch(name = "delete", minLength = 1, key = DELETE),
        @CommandSwitch(name = "list", minLength = 1, key = LIST),
        @CommandSwitch(name = "post", minLength = 1, key = POST)
      })
  static void webhook(ExecutionContext ctx, MushObject player, int key, String what, String code) {
    HttpApi api = HttpApi.of(ctx.database());
    if (key == 0 || key == LIST) {
      if (api.webhooks().isEmpty()) {
        Notify.notify(ctx, player, "No webhooks.");
        return;
      }
      for (HttpApi.Webhook hook : api.webhooks()) {
        Notify.notify(
            ctx,
            player,
            hook.method()
                + " "
                + ApiRoute.PREFIX
                + hook.path().substring(1)
                + " -> "
                + hook.object()
                + "/"
                + hook.attribute().name());
      }
      return;
    }
    String path = HttpApi.path(what == null ? "" : what);
    if (path == null) {
      Notify.notify(ctx, player, "Bad webhook path.");
      return;
    }
    if (key == DELETE) {
      Notify.notify(
          ctx, player, api.removeWebhooks(path) == 0 ? "No such webhook." : "Webhook deleted.");
      return;
    }
    Matching.Target target = code == null ? null : Matching.parseAttrib(ctx, code);
    if (target == null || target.attribute() == null) {
      Notify.notify(ctx, player, "No such attribute.");
      return;
    }
    api.addWebhook(
        new HttpApi.Webhook(
            key == POST ? "POST" : "GET", path, target.thing().getDbRef(), target.attribute()));
    Notify.notify(ctx, player, "Webhook added.");
  }
}
