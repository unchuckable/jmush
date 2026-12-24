package com.github.unchuckable.jmush.lua;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LuaWarmUpTest {

  @TempDir Path dir;

  private Game game(String conf) throws IOException {
    Database db = new Database(TestGames.config(dir, conf));
    Players.makeMinimal(db);
    return Game.assemble(db, List.of(new LuaModule()));
  }

  /** A script that failed half-way would warm up little, and nothing else would say so. */
  @Test
  void theScriptRunsToItsEnd() throws Exception {
    Game game = game("");
    LuaEngine engine = LuaEngine.of(context(game));
    assertTrue(CNumbers.atoi(LuaWarmUp.round(engine, game, game.database().get(1))) > 200);
  }

  @Test
  void theGameIsAsBefore() throws Exception {
    Game game = game("");
    Database db = game.database();
    int attributes = db.attributes().nextId();
    int values = db.get(1).getAttributes().size();
    int top = db.top();
    game.modules().installed().forEach(module -> module.starting(game));
    assertEquals(attributes, db.attributes().nextId());
    assertEquals(values, db.get(1).getAttributes().size());
    assertEquals(top, db.top());
  }

  @Test
  void aForbiddenFunctionIsNoProblem() throws Exception {
    Game game = game("function_access lattr disabled\n");
    game.modules().installed().forEach(module -> module.starting(game));
  }

  private static ExecutionContext context(Game game) {
    return ExecutionContext.builder()
        .parser(game.parser())
        .database(game.database())
        .player(game.database().get(1))
        .build();
  }
}
