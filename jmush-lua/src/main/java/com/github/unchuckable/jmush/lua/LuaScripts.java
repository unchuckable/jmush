package com.github.unchuckable.jmush.lua;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.ReadCheck;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import java.util.List;

/** Finding a script by {@code obj/attr} and calling a function of it. */
final class LuaScripts {

  private LuaScripts() {}

  /**
   * {@code function} of the script {@code spec} names ({@code obj/attr}, or an attribute of the
   * executor), with that object as the executor; whoever may read it may call it, as with {@code
   * u()}.
   */
  static String call(ExecutionContext ctx, String spec, String function, List<String> args)
      throws LuaEngine.Failed {
    Matching.Target target = Matching.parseAttrib(ctx, spec);
    if (target == null && spec.indexOf('/') < 0) {
      AttributeDefinition own = ctx.database().attributes().lookup(spec);
      if (own != null) {
        target =
            new Matching.Target(
                ctx.getExecutor(),
                own,
                AttributeAccess.getInherited(ctx.database(), ctx.getExecutor(), own));
      }
    }
    if (target == null || target.attribute() == null || target.resolved().isEmpty()) {
      throw new LuaEngine.Failed("no such script");
    }
    ReadCheck check =
        AttributeAccess.checkRead(
            ctx, ctx.getExecutor(), target.thing(), target.attribute(), target.resolved());
    if (check != ReadCheck.ALLOWED) {
      throw new LuaEngine.Failed("permission denied");
    }
    var script = target.resolved().script();
    if (script == null || !script.language().equals("lua")) {
      throw new LuaEngine.Failed("not a lua script");
    }
    return LuaCall.function(
        LuaEngine.of(ctx),
        ctx.withFrame(target.thing(), List.of()),
        target.thing().getDbRef() + "/" + target.attribute().name(),
        script.source(),
        function,
        args);
  }
}
