package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Quotas being checked and charged ({@code quotas}, {@code typed_quotas}): the oracle runs with
 * them off, so its corpus ({@code commands-quota.json}) only covers {@code @quota} itself.
 */
class QuotaCommandsTest {

  @TempDir Path dir;

  private Database db;
  private Game game;
  private MushObject god;
  private MushObject bob;

  private void start(String conf) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, conf);
    db = new Database(ConfigLoader.load(file));
    Players.makeMinimal(db);
    game = Game.assemble(db, List.of());
    god = db.get(Database.GOD);
    bob = Players.create(db, "Bob", "secret", false, m -> {});
    Locations.move(db, bob, Players.startRoom(db));
    bob.setPennies(10000);
  }

  /** What {@code who} was told while typing {@code line}. */
  private List<String> type(MushObject who, String line) {
    ExecutionContext ctx = game.processor().typed(who, line);
    List<String> lines = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(who.getDbRef())) {
        lines.add(n.message());
      }
    }
    return lines;
  }

  private static String quota(MushObject x) {
    return x.getAttribute(BuiltinAttributes.QUOTA).text();
  }

  private static String remaining(MushObject x) {
    return x.getAttribute(BuiltinAttributes.RQUOTA).text();
  }

  private MushObject thing(String name) {
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x != null && x.getType() != ObjectType.GARBAGE && x.getName().equals(name)) {
        return x;
      }
    }
    return null;
  }

  @Test
  void aNewPlayerPaysForItself() throws IOException {
    start("quotas yes\nstarting_quota 5\nstarting_room_quota 4\nplayer_quota 2\n");
    assertEquals("5 4 20 20 20", quota(bob));
    assertEquals("3 4 20 20 20", remaining(bob));
  }

  @Test
  void typedQuotasChargeTheTypeToo() throws IOException {
    start("quotas yes\ntyped_quotas yes\n");
    assertEquals("19 20 20 20 19", remaining(bob));
    type(bob, "@create Hat");
    type(bob, "@dig Cellar");
    assertEquals("17 19 20 19 19", remaining(bob));
  }

  @Test
  void withQuotasOffNothingIsCharged() throws IOException {
    start("");
    assertEquals("20 20 20 20 20", remaining(bob));
    type(bob, "@create Hat");
    assertEquals("20 20 20 20 20", remaining(bob));
  }

  @Test
  void anExhaustedContractRefusesAndChargesNothing() throws IOException {
    start("quotas yes\nthing_quota 2\n");
    bob.setAttribute(BuiltinAttributes.RQUOTA, "3 0 0 0 0");
    assertEquals(List.of("Hat created as object #" + db.top()), type(bob, "@create Hat"));
    assertEquals("1 0 0 0 0", remaining(bob));
    int pennies = bob.getPennies();
    int top = db.top();
    assertEquals(List.of("Sorry, your building contract has run out."), type(bob, "@create Cap"));
    assertEquals(top, db.top());
    assertEquals(pennies, bob.getPennies());
    assertEquals("1 0 0 0 0", remaining(bob));
  }

  @Test
  void aTypedQuotaRunsOutOnItsOwn() throws IOException {
    start("quotas yes\ntyped_quotas yes\n");
    bob.setAttribute(BuiltinAttributes.RQUOTA, "10 0 5 5 5");
    assertEquals(List.of("Sorry, your building contract has run out."), type(bob, "@dig Cellar"));
    assertNull(thing("Cellar"));
    type(bob, "@create Hat");
    assertEquals("9 0 5 4 5", remaining(bob));
  }

  @Test
  void wizardsBuildPastTheirQuota() throws IOException {
    start("quotas yes\n");
    god.setAttribute(BuiltinAttributes.RQUOTA, "0 0 0 0 0");
    type(god, "@create Crown");
    assertNotNull(thing("Crown"));
    assertEquals("-1 0 0 0 0", remaining(god));
  }

  @Test
  void destroyingRefundsTheQuota() throws IOException {
    start("quotas yes\n");
    type(bob, "@create Hat");
    assertEquals("18 20 20 20 20", remaining(bob));
    type(bob, "@destroy Hat");
    type(god, "@dbck");
    assertEquals("19 20 20 20 20", remaining(bob));
  }

  @Test
  void chownMovesTheQuota() throws IOException {
    start("quotas yes\n");
    type(bob, "@create Hat");
    MushObject hat = thing("Hat");
    Locations.move(db, hat, god.getDbRef());
    god.setAttribute(BuiltinAttributes.RQUOTA, "5 0 0 0 0");
    type(god, "@chown Hat=me");
    assertEquals(god.getDbRef(), hat.getOwner());
    assertEquals("4 0 0 0 0", remaining(god));
    assertEquals("19 20 20 20 20", remaining(bob));
  }

  @Test
  void chownToAnExhaustedPlayerIsRefused() throws IOException {
    start("quotas yes\n");
    type(god, "@create Crown");
    MushObject crown = thing("Crown");
    bob.setAttribute(BuiltinAttributes.RQUOTA, "0 0 0 0 0");
    assertEquals(
        List.of("Sorry, that player's building contract has run out."),
        type(god, "@chown Crown=Bob"));
    assertEquals(god.getDbRef(), crown.getOwner());
  }

  @Test
  void chownallMovesEveryTypesQuota() throws IOException {
    start("quotas yes\ntyped_quotas yes\n");
    type(bob, "@create Hat");
    type(bob, "@dig Cellar");
    assertEquals("17 19 20 19 19", remaining(bob));
    god.setAttribute(BuiltinAttributes.RQUOTA, "10 10 10 10 10");
    type(god, "@chownall Bob");
    assertEquals("8 9 10 9 10", remaining(god));
    assertEquals("19 20 20 20 19", remaining(bob));
  }

  @Test
  void pcreateChargesTheCreatorTheStartingQuota() throws IOException {
    start("quotas yes\n");
    god.setAttribute(BuiltinAttributes.RQUOTA, "30 0 0 0 0");
    type(god, "@pcreate Carol=secret");
    assertEquals("10 0 0 0 0", remaining(god));
    MushObject carol = db.playerByName("Carol");
    assertEquals("19 20 20 20 20", remaining(carol));
  }

  @Test
  void aRobotCostsItsCreatorThePlayerQuota() throws IOException {
    start("quotas yes\nplayer_quota 3\n");
    bob.addFlag(Flag.INHERIT);
    assertEquals("17 20 20 20 20", remaining(bob));
    type(bob, "@robot Robby=secret");
    MushObject robby = db.playerByName("Robby");
    assertEquals("3 20 20 20 20", quota(robby));
    assertEquals("3 20 20 20 20", remaining(robby));
    assertEquals("14 20 20 20 20", remaining(bob));
  }

  @Test
  void quotaShowsTypedColumnsWhenTyped() throws IOException {
    start("quotas yes\ntyped_quotas yes\n");
    String header = "Name            : Quot - Lim  Room - Lim  Exit - Lim  Thin - Lim  Play - Lim";
    assertEquals(
        List.of(
            header, "Bob             :    1 -  20     0 -  20     0 -  20     0 -  20     1 -  20"),
        type(bob, "@quota"));
    bob.addPower(Power.FREE_QUOTA);
    assertEquals(
        List.of(
            header, "Bob             :    1 - N/A     0 - N/A     0 - N/A     0 - N/A     1 - N/A"),
        type(god, "@quota Bob"));
  }

  @Test
  void mortalsSeeOnlyTheirOwnWithQuotasOn() throws IOException {
    start("quotas yes\n");
    assertEquals(
        List.of("Name            : Quot - Lim", "Bob             :    1 -  20"),
        type(bob, "@quota"));
    assertEquals(List.of("Permission denied."), type(bob, "@quota Wizard"));
    assertEquals(List.of("Permission denied."), type(bob, "@quota me=5"));
  }

  @Test
  void quotaAllListsAndSetsEveryPlayer() throws IOException {
    start("");
    assertEquals(
        List.of(
            "Name            : Quot - Lim",
            "Wizard          :    0 - N/A",
            "Bob             :    0 -   7"),
        type(god, "@quota/all 7"));
    assertEquals("7 20 20 20 20", quota(god));
    assertEquals("7 20 20 20 20", remaining(god));
    assertEquals("7 20 20 20 20", quota(bob));
    assertEquals("7 20 20 20 20", remaining(bob));
  }
}
