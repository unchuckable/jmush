package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@code @attribute/info}, whose attribute numbers differ on the oracle (its database has defined
 * many), and the flags' effects ({@code commands-attribute.json} has the rest).
 */
class AttributeCommandsTest {

  private Database db;
  private Game game;
  private MushObject god;
  private MushObject wiz;

  @BeforeEach
  void start() {
    db = new Database();
    Players.makeMinimal(db);
    game = Game.assemble(db, List.of());
    god = db.get(Database.GOD);
    wiz = TestGames.player(db, "Wiz");
    wiz.addFlag(Flag.WIZARD);
  }

  private List<String> type(MushObject who, String line) {
    ExecutionContext ctx = game.processor().typed(who, line);
    return TestGames.told(ctx, who);
  }

  @Test
  void infoListsNumberAndFlags() {
    type(god, "&JMA me=1");
    type(god, "&JMB me=2");
    assertEquals(List.of("JMB(257): private"), type(wiz, "@attribute/info jmb"));
    type(god, "@attribute/access jmb=!private dark no_command const");
    // a wizard sees the wizard-only names too; nametab order
    assertEquals(List.of("JMB(257): const dark no_command"), type(wiz, "@attribute/info jmb"));
    type(god, "@attribute/access jmb=!dark !no_command !const");
    assertEquals(List.of("JMB(257):"), type(god, "@attribute/info jmb"));
  }

  @Test
  void flagsReachEveryValue() {
    type(god, "@create Gadget");
    type(god, "@set Gadget=commands");
    type(god, "&CMD Gadget=$jmhello:think hi");
    // matched: queued, no Huh?
    assertEquals(List.of(), type(god, "jmhello"));
    assertEquals(
        List.of("Attribute access changed."), type(god, "@attribute/access cmd=no_command"));
    assertTrue(db.attributes().userDefined("cmd").hasFlag(AttributeFlag.NOPROG));
    assertEquals(List.of("Huh?  (Type \"help\" for help.)"), type(god, "jmhello"));
  }

  @Test
  void renameAndDelete() {
    type(god, "&JMOLD me=kept");
    assertEquals(List.of("Attribute renamed."), type(god, "@attribute/rename jmold=jmnew"));
    assertEquals(List.of("kept"), type(god, "think [get(me/jmnew)]"));
    assertEquals(
        List.of("An attribute with that name already exists."),
        type(god, "@attribute/rename jmnew=Desc"));
    assertEquals(List.of("Attribute deleted."), type(god, "@attribute/delete jmnew"));
    assertEquals(List.of("No such user-named attribute."), type(god, "@attribute/info jmnew"));
  }
}
