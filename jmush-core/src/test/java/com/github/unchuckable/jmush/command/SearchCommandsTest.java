package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.config.MushConfig;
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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@link SearchCommands} and the {@code access} directive: what the oracle corpus ({@code
 * commands-search.json}) can't show -- the oracle's configuration disables {@code @find}, and
 * {@code @stats} without arguments reports the whole database's size.
 */
class SearchCommandsTest {

  @TempDir Path dir;

  private Database db;
  private MushConfig config;
  private MushObject player;
  private MushObject god;
  private CommandProcessor processor;

  private void start(String conf) throws IOException {
    config = TestGames.config(dir, conf);
    db = new Database(config);
    MushObject room = TestGames.object(0, "Room", ObjectType.ROOM, 1);
    god = TestGames.object(1, "God", ObjectType.PLAYER, 1);
    player = TestGames.object(2, "Player", ObjectType.PLAYER, 2).setPennies(1000);
    MushObject other = TestGames.object(3, "Other", ObjectType.PLAYER, 3);
    MushObject exit = TestGames.object(4, "North;n", ObjectType.EXIT, 2);
    MushObject ball = TestGames.object(5, "Red Ball", ObjectType.THING, 2);
    MushObject bat = TestGames.object(6, "Bat", ObjectType.THING, 3);
    for (MushObject x : List.of(room, god, player, other, exit, ball, bat)) {
      db.add(x);
    }
    for (MushObject x : List.of(god, player, other, ball, bat)) {
      Locations.move(db, x, room.getDbRef());
    }
    Locations.addExit(room, exit);
    god.addFlag(Flag.CONNECTED).addFlag(Flag.WIZARD);
    player.addFlag(Flag.CONNECTED);
    processor =
        new CommandProcessor(
            CommandTable.of(BuiltinCommands.all(), config), TestParsers.PARSER, db);
  }

  private List<String> type(MushObject who, String line) {
    ExecutionContext ctx = processor.typed(who, line);
    return TestGames.told(ctx, who);
  }

  @Test
  void findListsWhatOneControlsByNameWordExitsAside() throws IOException {
    start("");
    assertEquals(
        List.of("Player(#2Pc)", "Red Ball(#5)", "***End of List***"), type(player, "@find"));
    assertEquals(List.of("Red Ball(#5)", "***End of List***"), type(player, "@find ba"));
    assertEquals(List.of("***End of List***"), type(player, "@find all"));
    assertEquals(List.of("Red Ball(#5)", "***End of List***"), type(player, "@find ,5,9"));
    assertEquals(1000 - 4 * 100, player.getPennies());
  }

  /** The first class a word is the start of, in C's order, and whose objects it searches. */
  @Test
  void classesMayBeAbbreviated() throws IOException {
    start("");
    db.get(6).setParent(DbRef.of(5)).setZone(DbRef.of(5));
    Map<String, String> found = new LinkedHashMap<>();
    found.put("e=North", "#4"); // exits
    found.put("ev=1", "#2 #4 #5");
    found.put("ep=1", "#2");
    found.put("er=1", "");
    found.put("eo=1", "#5");
    found.put("et=1", "#5");
    found.put("ee=1", "#4");
    found.put("f=P", "#2");
    found.put("n=Red", "#5");
    found.put("o=R", "#5");
    found.put("p=O", "#3"); // players, everyone's
    found.put("pa=red ball", "#6");
    found.put("po=search", "");
    found.put("r=R", "");
    found.put("t=pl", "#1 #2 #3"); // type
    found.put("t=o", "#5");
    found.put("th=R", "#5");
    found.put("z=red ball", "#6");
    for (Map.Entry<String, String> e : found.entrySet()) {
      player.setPennies(100);
      List<String> told = type(player, "think search(" + e.getKey() + ")");
      assertEquals(e.getValue(), String.join("|", told), e.getKey());
    }
  }

  /** {@code ##} is the object's dbref wherever it is in an eval, whichever way it's evaluated. */
  @Test
  void evalsSeeEachObjectsDbref() throws IOException {
    start("");
    Map<String, String> found = new LinkedHashMap<>();
    found.put("\\[strmatch(name(##),*a*)\\]", "#2 #5"); // Player, Red Ball
    found.put("\\[strmatch(##,#5)\\]", "#5");
    found.put("\\[iter(a,strmatch(##,#4))\\]", "#4"); // the object's, not the loop's
    found.put("\\[strmatch(lit(##),#5)\\]", "#5"); // these need the text itself
    found.put("\\[parse(a,strmatch(##,#4))\\]", "#4");
    for (Map.Entry<String, String> e : found.entrySet()) {
      player.setPennies(100);
      List<String> told = type(player, "think search(eval=" + e.getKey() + ")");
      assertEquals(e.getValue(), String.join("|", told), e.getKey());
    }
  }

  /** The texts a search evaluates would push everything else out of the parse cache. */
  @Test
  void evalsStayOutOfTheParseCache() throws IOException {
    start("");
    for (String eval : List.of("\\[strlen(name(##))\\]", "\\[strlen(lit(##))\\]")) {
      player.setPennies(100);
      int cached = TestParsers.PARSER.cachedTexts();
      assertEquals(List.of("#2 #4 #5"), type(player, "think search(eval=" + eval + ")"));
      assertEquals(cached, TestParsers.PARSER.cachedTexts(), eval);
    }
  }

  @Test
  void findCosts() throws IOException {
    start("");
    player.setPennies(99);
    assertEquals(List.of("You don't have enough pennies."), type(player, "@find"));
  }

  @Test
  void statsWithoutArgumentsCountsTheUniverse() throws IOException {
    start("");
    assertEquals(
        List.of("The universe contains 7 objects (next free is #7)."), type(player, "@stats"));
    assertEquals(
        List.of(
            "7 objects = 1 rooms, 1 exits, 2 things, 3 players. (0 unknown, 0 going, 0 garbage)"),
        type(god, "@stats/all"));
  }

  @Test
  void accessDisablesACommandUnderEveryName() throws IOException {
    start("access @find disabled\nalias @fi @find\n");
    assertEquals(List.of("Permission denied."), type(player, "@find"));
    assertEquals(List.of("Permission denied."), type(player, "@fi"));
    assertEquals(List.of("Permission denied."), type(player, "__@find"));
  }

  @Test
  void accessNegatesAndRestrictsSwitches() throws IOException {
    start("access @stats/all wizard\naccess @entrances !no_guest god\n");
    assertEquals(List.of("Permission denied."), type(player, "@stats/all"));
    assertTrue(type(god, "@stats/all").get(0).startsWith("7 objects"));
    assertEquals(List.of("Permission denied."), type(player, "@entrances"));
  }

  @Test
  void accessReportsWhatItCannotResolve() throws IOException {
    start("access @find dark !nosuch disabled\naccess @nothere wizard\naccess @stats/bogus god\n");
    List<String> details = new ArrayList<>();
    for (MushConfig.Diagnostic d : config.diagnostics()) {
      if (d.directive().equals("access")) {
        details.add(d.detail());
      }
    }
    assertEquals(
        List.of(
            "@find dark !nosuch disabled: Entry dark not found",
            "@find dark !nosuch disabled: Entry nosuch not found",
            "@nothere wizard: Command @nothere not found",
            "@stats/bogus god: Entry bogus not found"),
        details);
    // the names it did resolve still apply
    assertEquals(List.of("Permission denied."), type(player, "@find"));
  }

  @Test
  void applyMarkedQueuesPerMarkedObjectWithThePlayersNumberForPosition() throws IOException {
    start("");
    assertEquals(List.of("Disabled."), type(god, "@disable cleaning"));
    assertEquals(List.of("1 objects marked"), type(god, "@mark type=things,5,5"));
    assertEquals(List.of("1 objects marked"), type(god, "@mark type=things,6,6"));
    assertEquals(List.of("Done."), type(god, "@apply_marked think ##:#@"));
    List<String> out = new ArrayList<>();
    for (ExecutionContext ran : runQueue()) {
      for (CommandState.Notification n : ran.command().notifications()) {
        out.add(n.message());
      }
    }
    assertEquals(List.of("#5:1", "#6:1"), out);
  }

  private List<ExecutionContext> runQueue() {
    List<ExecutionContext> ran = new ArrayList<>();
    new QueueRunner(processor).runTop(100, ran);
    return ran;
  }

  @Test
  void markAllCoversWholeBytesSoTheNextObjectsStartMarked() throws IOException {
    start("");
    type(god, "@disable cleaning");
    assertEquals(List.of("Done."), type(god, "@mark_all"));
    // seven objects: C's Mark_all sets the whole first byte, #7 included
    assertEquals(8, db.marks().cardinality());
    assertTrue(db.marks().get(7));
    assertEquals(List.of("Done."), type(god, "@mark_all/clear"));
    assertTrue(db.marks().isEmpty());
  }

  @Test
  void dbckLeavesTheReachablePlacesMarked() throws IOException {
    start("");
    type(god, "@disable cleaning");
    type(god, "@mark type=things,5,6");
    Destruction.dbck(processor.context(god), null);
    // check_floating's walk from the starting room: only Room #0, which has no exits elsewhere
    assertEquals("{0}", db.marks().toString());
  }

  @Test
  void disabledDequeueingKeepsTheQueue() throws IOException {
    start("");
    assertEquals(List.of("Disabled."), type(god, "@disable dequeueing"));
    type(god, "@wait 0=think later");
    db.queue().second(db, Long.MAX_VALUE);
    assertTrue(runQueue().isEmpty());
    type(god, "@enable dequeueing");
    db.queue().second(db, Long.MAX_VALUE);
    assertEquals(1, runQueue().size());
  }

  @Test
  void poorCapsEveryPlayersPennies() throws IOException {
    start("");
    god.setPennies(5000);
    assertEquals(List.of(), type(god, "@poor 200"));
    assertEquals(200, player.getPennies());
    assertEquals(200, god.getPennies());
    assertEquals(List.of(), type(god, "@poor lots"));
    assertEquals(200, player.getPennies());
  }

  @Test
  void cutEndsTheListAfterTheObject() throws IOException {
    start("");
    MushObject ball = db.get(DbRef.of(5));
    MushObject bat = db.get(DbRef.of(6));
    // the room's contents, newest first: Bat, Red Ball, Other, ...
    assertEquals(ball.getDbRef(), bat.getNext());
    assertEquals(List.of("Cut."), type(god, "@cut #6"));
    assertEquals(DbRef.NOTHING, bat.getNext());
    assertEquals(List.of("I don't see that here.", "No match."), type(god, "@cut nosuch"));
  }

  @Test
  void disabledBuildingStopsAllButBuilders() throws IOException {
    start("");
    type(god, "@disable building");
    assertEquals(List.of("Sorry, building is not allowed now."), type(player, "@create Thing"));
    player.addPower(Power.BUILDER);
    assertEquals("Thing created as object #7", type(player, "@create Thing").get(0));
  }
}
