package com.github.unchuckable.jmush.http;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;

/** The HTTP API's functions. */
public final class HttpFunctions {

  static final String PERMISSION_DENIED = "#-1 PERMISSION DENIED";

  private HttpFunctions() {}

  /**
   * {@code apikey()}: the executor's API key -- only for a connected player that is also the
   * enactor (so code evaluated as somebody else's can't fetch it), and not for wizards or royalty
   * unless {@code http_privileged_keys}. The key lasts until the player's last connection closes.
   */
  @MushFunction(name = "apikey")
  public static Value apikey(ExecutionContext ctx) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    HttpApi api = HttpApi.of(db);
    if (player.getType() != ObjectType.PLAYER
        || !player.hasFlag(Flag.CONNECTED)
        || !player.getDbRef().equals(ctx.getEnactor().getDbRef())) {
      return Value.of(PERMISSION_DENIED);
    }
    if (!api.privilegedKeys
        && (AttributeAccess.isWizard(db, player) || AttributeAccess.isRoyalty(player))) {
      return Value.of(PERMISSION_DENIED);
    }
    return Value.of(api.key(player.getDbRef()));
  }

  /** {@code httparg(<name>)}: the request's argument (any case), empty outside a request. */
  @MushFunction(name = "httparg")
  public static Value httparg(ExecutionContext ctx, Value name) {
    if (ctx.command().request() instanceof ApiRequest request) {
      return Value.of(request.args.getOrDefault(CLocale.toLower(name.asString()), ""));
    }
    return Value.of("");
  }

  /** {@code httpmethod()}: {@code GET} or {@code POST} in a request, else empty. */
  @MushFunction(name = "httpmethod")
  public static Value httpmethod(ExecutionContext ctx) {
    if (ctx.command().request() instanceof ApiRequest request) {
      return Value.of(request.method);
    }
    return Value.of("");
  }
}
