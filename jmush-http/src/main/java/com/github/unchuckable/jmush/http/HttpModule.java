package com.github.unchuckable.jmush.http;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.module.ConnectionListener;
import com.github.unchuckable.jmush.module.ModuleContext;
import com.github.unchuckable.jmush.module.MushModule;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;

/**
 * The HTTP API (DESIGN.md's HTTP API decision): connected players get a key with {@code apikey()},
 * wizards map paths to attributes with {@code @webhook}, and a request to {@code /api/<path>} runs
 * the attribute as a command list for the key's player, answering with what the player was told.
 * Served by the server's {@code http_listen} listener; jmush-only, so nothing of it is C's.
 */
public final class HttpModule implements MushModule {

  @Override
  public String name() {
    return "http";
  }

  @Override
  public void install(ModuleContext context) {
    HttpApi api =
        new HttpApi(
            CNumbers.atoi(
                context.setting(
                    "http_timeout",
                    "10",
                    "jmush only (module http): seconds an API request may run before the client"
                        + " gets 504")),
            yes(
                context.setting(
                    "http_privileged_keys",
                    "no",
                    "jmush only (module http): whether wizards and royalty get keys from apikey()")),
            CNumbers.atoi(
                context.setting(
                    "http_open_requests",
                    "4",
                    "jmush only (module http): the most API requests open at once per key")),
            context.setting(
                "http_cors_origins",
                "",
                "jmush only (module http): origins (scheme://host[:port]) browsers may call the API"
                    + " from, separated by spaces; * for any"));
    context.state(HttpApi.class, api);
    context.persistent(new HttpSection());
    context.commands(WebhookCommands.class);
    context.functions(HttpFunctions.class);
    context.connectionListener(
        new ConnectionListener() {
          @Override
          public void disconnected(ExecutionContext ctx, MushObject player) {
            api.revoke(player.getDbRef());
          }
        });
    context.http(ApiRoute.PREFIX, new ApiRoute(api, context.database()));
  }

  /** A switch's value: {@code yes}/{@code true}, or a non-zero number. */
  private static boolean yes(String value) {
    String v = CLocale.toLower(value.strip());
    return v.equals("yes") || v.equals("true") || CNumbers.atoi(v) != 0;
  }
}
