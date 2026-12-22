package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.model.ControlFlag;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@code @kick} and {@code @timewarp} with dequeueing disabled, which the oracle harness can't do
 * ({@code commands-timewarp.json} has the rest).
 */
class KickCommandsTest {

  private Database db;
  private Game game;
  private MushObject wiz;

  @BeforeEach
  void start() {
    db = new Database();
    Players.makeMinimal(db);
    game = Game.assemble(db, List.of());
    wiz = TestGames.player(db, "Wiz");
    wiz.addFlag(Flag.WIZARD);
  }

  private List<String> type(MushObject who, String line) {
    ExecutionContext ctx = game.processor().typed(who, line);
    return TestGames.told(ctx, who);
  }

  @Test
  void kickRunsTheQueueEvenWhenDequeueingIsOff() {
    db.setEnabled(ControlFlag.DEQUEUEING, false);
    type(wiz, "@wait 0=think queued");
    assertEquals(
        List.of("Warning: automatic dequeueing is disabled.", "queued", "1 commands processed."),
        type(wiz, "@kick 10"));
    assertFalse(db.isEnabled(ControlFlag.DEQUEUEING));
  }

  @Test
  void timewarpReleasesWaitsOnePerSecond() {
    db.setEnabled(ControlFlag.DEQUEUEING, false);
    type(wiz, "@wait 100=think a");
    type(wiz, "@wait 200=think b");
    assertEquals(
        List.of("Warning: automatic dequeueing is disabled.", "WaitQ timer advanced 1 seconds."),
        type(wiz, "@timewarp 1"));
    // one released (to the player queue), the other due but still waiting
    assertEquals(1, db.queue().playerQueue().size());
    assertEquals(1, db.queue().waitQueue().size());
    assertEquals(-1, db.queue().waitQueue().get(0).waitUntil());
  }
}
