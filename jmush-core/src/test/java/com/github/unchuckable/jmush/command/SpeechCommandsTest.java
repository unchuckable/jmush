package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code page} and {@code kill}: what the oracle corpus ({@code commands-communication.json}) can't
 * show -- page costs and locks (with their timed {@code @reject} replies), the page-back check, and
 * a kill that the random draw fails.
 */
class SpeechCommandsTest {

  @TempDir Path dir;

  private Database db;
  private MushObject god;
  private MushObject player;
  private MushObject other;
  private CommandProcessor processor;

  private void start(String conf) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, conf);
    MushConfig config = ConfigLoader.load(file);
    db = new Database(config);
    MushObject room =
        new MushObject()
            .setDbRef(DbRef.of(0))
            .setName("Room")
            .setType(ObjectType.ROOM)
            .setOwner(DbRef.of(1));
    god =
        new MushObject()
            .setDbRef(DbRef.of(1))
            .setName("God")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(1))
            .addFlag(Flag.WIZARD);
    player =
        new MushObject()
            .setDbRef(DbRef.of(2))
            .setName("Player")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(2))
            .setPennies(100);
    other =
        new MushObject()
            .setDbRef(DbRef.of(3))
            .setName("Other")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(3))
            .setPennies(100);
    for (MushObject x : List.of(room, god, player, other)) {
      db.add(x);
    }
    for (MushObject x : List.of(god, player, other)) {
      Locations.move(db, x, room.getDbRef());
      x.addFlag(Flag.CONNECTED);
    }
    processor =
        new CommandProcessor(CommandTable.of(BuiltinCommands.all()), TestParsers.PARSER, db);
  }

  /** What {@code viewer} is told when {@code actor} types {@code line}. */
  private List<String> heard(MushObject actor, String line, MushObject viewer) {
    ExecutionContext ctx = processor.typed(actor, line);
    List<String> out = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      if (n.target().equals(viewer.getDbRef())) {
        out.add(n.message());
      }
    }
    return out;
  }

  private List<String> type(String line) {
    return heard(player, line, player);
  }

  @Test
  void pagesCostPageCostPerRecipientAndGuestsPageFree() throws IOException {
    start("");
    assertEquals(List.of("You paged (Other, God) with 'hi'."), type("page Other God=hi"));
    assertEquals(80, player.getPennies());
    player.setPennies(5);
    assertEquals(
        List.of("You don't have enough pennies.", "No one to page."), type("page Other=hi"));
    player.addPower(Power.GUEST);
    assertEquals(List.of("You paged Other with 'hi'."), type("page Other=hi"));
  }

  @Test
  void aPageLockRefusesWithTheRejectMessage() throws IOException {
    start("page_cost 0\n");
    processor.typed(other, "@lock/page me=me");
    assertEquals(
        List.of("Sorry, Other is not accepting pages.", "No one to page."), type("page Other=hi"));
    other.setAttribute(BuiltinAttributes.REJECT, "Not now, %n.");
    ExecutionContext ctx = processor.typed(player, "page Other=hi");
    List<String> toPlayer = new ArrayList<>();
    List<String> toOther = new ArrayList<>();
    for (CommandState.Notification n : ctx.command().notifications()) {
      (n.target().equals(player.getDbRef()) ? toPlayer : toOther).add(n.message());
    }
    assertEquals(
        List.of("Reject message from Other: Not now, Player.", "No one to page."), toPlayer);
    assertEquals(1, toOther.size());
    assertTrue(
        toOther.get(0).matches("\\[\\d+:\\d\\d\\] Reject message sent to Player\\."),
        toOther.get(0));
    // a hiding player's lock looks like being away
    other.addFlag(Flag.DARK).addPower(Power.HIDE);
    other.setAttribute(BuiltinAttributes.REJECT, "");
    assertEquals(
        List.of("Sorry, Other is not connected.", "No one to page."), type("page Other=hi"));
  }

  @Test
  void onlyWizardsMayPageThoseWhoCantPageBack() throws IOException {
    start("page_cost 0\n");
    processor.typed(player, "@lock/page me=me");
    assertEquals(
        List.of("Sorry, Other can't return your page.", "No one to page."), type("page Other=hi"));
    player.addFlag(Flag.WIZARD);
    assertEquals(
        List.of("Warning: Other can't return your page.", "You paged Other with 'hi'."),
        type("page Other=hi"));
  }

  @Test
  void pageRequiresEqualsRefusesARepage() throws IOException {
    start("page_cost 0\npage_requires_equals 1\n");
    assertEquals(List.of("No one to page."), type("page Other"));
    assertEquals(List.of("You paged Other with 'hi'."), type("page Other=hi"));
  }

  @Test
  void aKillTheDrawFailsCostsMoneyAndSuspectsAreReported() throws IOException {
    start("");
    db.setRandom(() -> 99L << 32); // random() % 100 is 99: a 10-penny kill fails
    player.addFlag(Flag.SUSPECT);
    assertEquals(List.of("Your murder attempt failed."), type("kill Other"));
    assertEquals(90, player.getPennies());
    assertEquals(List.of("Player tried to kill you!"), heard(player, "kill Other=10", other));
    assertEquals(
        List.of("[Suspect] Player tried to kill Other(#3)."), heard(player, "kill Other=10", god));
    // the draw doesn't matter at the guarantee
    player.setPennies(1000);
    assertEquals(
        List.of("Player killed you!", "Your insurance policy pays 50 pennies."),
        heard(player, "kill Other=100", other).subList(0, 2));
    assertEquals(150, other.getPennies());
  }
}
