package com.github.unchuckable.jmush.lua;

import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.util.ArrayList;
import java.util.List;

/** {@code lua()}. */
public final class LuaFunctions {

  private LuaFunctions() {}

  /** {@code lua(obj/attr, function, args...)}: the function's first result, or {@code #-1 ...}. */
  @MushFunction(name = "lua", minArgs = 2)
  public static Value lua(ExecutionContext ctx, List<Value> args) {
    List<String> texts = new ArrayList<>(args.size() - 2);
    for (Value arg : args.subList(2, args.size())) {
      texts.add(arg.asString());
    }
    try {
      return Value.of(LuaScripts.call(ctx, args.get(0).asString(), args.get(1).asString(), texts));
    } catch (LuaEngine.Failed e) {
      return ctx.command().refuse(Value.of("#-1 LUA ERROR: " + e.getMessage()));
    }
  }
}
