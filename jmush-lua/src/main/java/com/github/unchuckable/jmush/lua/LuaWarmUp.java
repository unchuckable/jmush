package com.github.unchuckable.jmush.lua;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.util.List;

/**
 * Runs a small script a few times when the server starts. The first scripts in a new JVM load and
 * interpret everything they touch and take a hundred times as long as later ones, which on a busy
 * machine is over {@code lua_time_limit}: the first player to use one would get an error.
 */
final class LuaWarmUp {

  private static final int ROUNDS = 40;

  /** Rounds stop after this long, however slow the machine. */
  private static final long MAX_NANOS = 1_000_000_000L;

  /** What scripts commonly do; it only reads, so the game can't tell it ran. */
  private static final String SCRIPT =
      """
      local M = {}
      local fn, text = mush.fn, mush.text

      local function split(s, d)
        local t = {}
        for w in (s .. d):gmatch('([^' .. d .. ']*)%' .. d) do t[#t + 1] = w end
        return t
      end

      function M.run(...)
        local out, seen = { ... }, {}
        for i = 1, 20 do
          local key = ('%04d^%s^'):format((i * 7) % 20, 'x')
          out[#out + 1] = key
          seen[key] = { fn.add(i, 0.5), fn.strlen(key), tonumber(text.mul(i, 2)) }
        end
        table.sort(out)
        table.sort(out, function(a, b) return a > b end)
        for i, key in ipairs(out) do
          local fields = split(key, '^')
          local n = math.floor((seen[key][1] / 3) ^ 2 + 0.5)
          out[i] = fields[1]:gsub('0+$', '') .. fn.ansi('hg', fields[2]:upper():rep(3)) .. n
        end
        local me = mush.executor
        if fn.hasflag(me, 'WIZARD') and fn.loc(me) then out[#out + 1] = fn.name(me) end
        for _, object in ipairs(fn.lcon(me)) do out[#out + 1] = object end
        for name, value in mush.iterAttr(me, '*') do out[#out + 1] = name .. (value or '') end
        out[#out + 1] = mush.get(me, 'LAST') or ''
        out[#out + 1] = mush.names({ me })[1]
        out[#out + 1] = mush.eval('[center(x,20,-)]')
        out[#out + 1] = tostring(pcall(error, 'x'))
        return #table.concat(out, ' ')
      end

      return M
      """;

  private LuaWarmUp() {
    // static helper class, do not instantiate
  }

  static void run(Game game) {
    MushObject god = game.database().get(1);
    if (god == null) {
      return;
    }
    // an engine of its own: nothing here counts against a script's limits
    LuaEngine engine =
        new LuaEngine(
            game.database(),
            new LuaEngine.Limits(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE),
            List.of());
    long start = System.nanoTime();
    try {
      for (int i = 0; i < ROUNDS && System.nanoTime() - start < MAX_NANOS; i++) {
        round(engine, game, god);
      }
    } catch (LuaEngine.Failed e) {
      // the config may forbid a function the script uses: then the server is just less warm
    }
  }

  /** One round; its result, which only the test looks at. */
  static String round(LuaEngine engine, Game game, MushObject god) throws LuaEngine.Failed {
    ExecutionContext frame =
        ExecutionContext.builder()
            .parser(game.parser())
            .database(game.database())
            .player(god)
            .build();
    return LuaCall.function(engine, frame, "warm-up", SCRIPT, "run", List.of());
  }
}
