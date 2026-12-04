package com.github.unchuckable.jmush.oracle;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.comsys.ComsysModule;
import java.util.List;

/**
 * The comsys corpus ({@code src/test/resources/oracle/comsys/}), run with core's oracle harness in
 * games with the comsys module installed.
 */
class ComsysOracleTest extends CompatibilityOracleTest {

  @Override
  protected String corpusDirectory() {
    return "/oracle/comsys";
  }

  @Override
  protected CommandProcessor processor(OracleWorld.Built built) {
    return Game.assemble(built.database(), List.of(new ComsysModule())).processor();
  }
}
