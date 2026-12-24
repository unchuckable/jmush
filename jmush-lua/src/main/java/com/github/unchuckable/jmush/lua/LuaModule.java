package com.github.unchuckable.jmush.lua;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.module.ModuleContext;
import com.github.unchuckable.jmush.module.MushModule;
import java.util.ArrayList;
import java.util.List;

/**
 * Lua scripting (jmush-only): scripts are attributes uploaded with {@code @script
 * obj/attr=lua}, each a module returning a table of functions, run by {@code lua()} and {@code
 * @lua} with the permissions of the object holding them.
 */
public final class LuaModule implements MushModule {

  @Override
  public String name() {
    return "lua";
  }

  @Override
  public void install(ModuleContext context) {
    LuaEngine.Limits limits =
        new LuaEngine.Limits(
            number(context, "lua_instruction_limit", 1_000_000, "Lua instructions"),
            number(context, "lua_time_limit", 200, "milliseconds of Lua"),
            number(context, "lua_memory_limit", 32 << 20, "bytes allocated by Lua"));
    String libraries =
        context.setting(
            "lua_library",
            "",
            "jmush only (module lua): numbers, without #, of the objects whose scripts anyone can"
                + " require()");
    List<Integer> dbrefs = new ArrayList<>();
    for (String word : libraries.split(" ")) {
      if (!word.isEmpty()) {
        dbrefs.add(CNumbers.atoi(word)); // bare numbers: # starts a comment in the file
      }
    }
    LuaEngine engine = new LuaEngine(context.database(), limits, List.copyOf(dbrefs));
    context.state(LuaEngine.class, engine);
    context.functions(LuaFunctions.class);
    context.commands(LuaCommands.class);
    context.scriptLanguage(engine);
  }

  @Override
  public void starting(Game game) {
    LuaWarmUp.run(game);
  }

  private static int number(ModuleContext context, String name, int standard, String what) {
    int value =
        CNumbers.atoi(
            context.setting(
                name,
                Integer.toString(standard),
                "jmush only (module lua): the most " + what + " per queue slot"));
    return value > 0 ? value : standard;
  }
}
