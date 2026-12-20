package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DefaultFlags;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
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
 * {@code @list}, {@code version}, {@code @timecheck}, the configured flag sets and bad names: what
 * the corpus ({@code commands-list.json}) can't record -- lists of tables jmush hasn't fully
 * ported, build information, timing.
 */
class ListCommandsTest {

  @TempDir Path dir;

  private Database db;
  private Game game;
  private MushObject god;
  private MushObject wiz;
  private MushObject bob;

  private void start(String conf) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, conf);
    db = new Database(ConfigLoader.load(file));
    Players.makeMinimal(db);
    game = Game.assemble(db, List.of());
    god = db.get(Database.GOD);
    wiz = Players.create(db, "Wiz", "secret", false, m -> {});
    wiz.addFlag(Flag.WIZARD);
    bob = Players.create(db, "Bob", "secret", false, m -> {});
    Locations.move(db, wiz, Players.startRoom(db));
    Locations.move(db, bob, Players.startRoom(db));
  }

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

  @Test
  void commandsInCsOrderWithLoggedOutOnes() throws IOException {
    start("");
    List<String> lines = type(bob, "@list commands");
    assertEquals(1, lines.size());
    String list = lines.get(0);
    assertTrue(list.startsWith("Commands: @@ @alias @boot @chown"), list);
    assertTrue(
        list.endsWith(" DOING LOGOUT OUTPUTPREFIX OUTPUTSUFFIX QUIT SESSION WHO PUEBLOCLIENT INFO"),
        list);
    // wizard commands aren't listed for a mortal
    assertFalse(list.contains(" @admin "), list);
    assertTrue(type(wiz, "@list commands").get(0).contains(" @admin "));
  }

  @Test
  void switchesAndPermissions() throws IOException {
    start("");
    List<String> switches = type(bob, "@list switches");
    assertTrue(switches.contains("@dig: teleport"), switches.toString());
    List<String> permissions = type(wiz, "@list permissions");
    assertTrue(permissions.contains("@admin: wizard"), permissions.toString());
    // the attribute-setting commands follow, in attr[] order
    assertTrue(permissions.contains("@aahear: no_slave no_guest"), permissions.toString());
  }

  @Test
  void functionsInFlistOrderThenUserFunctions() throws IOException {
    start("");
    String list = type(bob, "@list functions").get(0);
    assertTrue(list.startsWith("Functions: ABS ACOS ADD AFTER"), list);
    assertFalse(list.contains(" BEEP "), list);
    assertTrue(type(wiz, "@list functions").get(0).contains(" BEEP "));
    type(god, "&fn me=x");
    type(god, "@function myfn=me/fn");
    assertTrue(type(bob, "@list functions").get(0).endsWith(" MYFN"));
  }

  @Test
  void unknownAndForbiddenOptions() throws IOException {
    start("");
    List<String> expected =
        List.of(
            "Unknown option.  Use one of: attributes commands config_read_perms costs"
                + " default_flags flags functions options params switches");
    assertEquals(expected, type(bob, "@list nosuch"));
    assertEquals(expected, type(bob, "@list hashstats"));
  }

  @Test
  void cInternals() throws IOException {
    start("");
    List<String> stats = type(wiz, "@list db_stats");
    assertEquals("Database is memory based.", stats.get(0));
    assertEquals(String.format("Objects:     %10d", db.top()), stats.get(1));
    assertTrue(stats.get(2).matches("Attributes: +\\d+ values +\\d+ characters"), stats.get(2));
    String cache = type(wiz, "@list cache").get(0);
    assertTrue(cache.matches("Parsed code: +\\d+ texts +\\d+ characters"), cache);
    assertEquals(List.of(), type(wiz, "@list buffers"));
    assertEquals(
        List.of("Buffer Stats     Size    InUse    Total   Allocs     Lost"),
        type(wiz, "@list allocations"));
    List<String> hash = type(wiz, "@list hashstats");
    assertEquals(
        "Hash Stats       Size Entries Deleted   Empty Lookups    Hits  Checks Longest",
        hash.get(0));
    assertTrue(hash.get(1).startsWith("Commands        "), hash.get(1));
    assertTrue(type(wiz, "@list process").get(0).startsWith("Process ID:  "));
    List<String> users = type(wiz, "@list user_attributes");
    assertEquals("--- User-Defined Attributes ---", users.get(0));
    assertEquals("0 attributes, next=256", users.get(users.size() - 1));
  }

  @Test
  void configPermissionsAreGods() throws IOException {
    start("");
    assertTrue(type(wiz, "@list config_permissions").get(0).startsWith("Unknown option."));
    List<String> lines = type(god, "@list config_permissions");
    assertTrue(lines.contains("port: static"), lines.toString());
    assertTrue(lines.contains("quotas: god"), lines.toString());
  }

  @Test
  void listFile() throws IOException {
    start("");
    assertEquals(
        List.of(
            "Unknown file.  Use one of: badsite_connect connect create_register down full"
                + " guest_motd html_connect motd newuser quit register_connect wizard_motd"),
        type(wiz, "@list_file nosuch"));
    assertEquals(List.of("Permission denied."), type(bob, "@list_file motd"));
  }

  @Test
  void version() throws IOException {
    start("");
    List<String> mortal = type(bob, "version");
    assertEquals(2, mortal.size());
    assertEquals("TinyMUSH version 3.0 patchlevel 4 #2 [05/08/2002]", mortal.get(0));
    assertTrue(mortal.get(1).startsWith("Build date: "));
    List<String> wizard = type(wiz, "version");
    assertEquals(3, wizard.size());
    assertTrue(wizard.get(2).startsWith("Build info: jmush "), wizard.get(2));
  }

  @Test
  void timecheckCountsQueuedCommands() throws IOException {
    start("");
    type(wiz, "@wait 0=think hi");
    new QueueRunner(game.processor()).runTop(10);
    db.addTimeUsed(bob.getDbRef(), 2_500_000);
    List<String> lines = type(wiz, "@timecheck/screen");
    assertTrue(lines.contains("#" + bob.getDbRef().number() + "\t2"), lines.toString());
    assertTrue(lines.get(lines.size() - 1).startsWith("Counted "), lines.toString());
    // /screen alone keeps the counters, no switch clears them
    assertTrue(type(wiz, "@timecheck").contains("#" + bob.getDbRef().number() + "\t2"));
    assertEquals(1, type(wiz, "@timecheck").size());
    assertEquals(List.of("Permission denied."), type(bob, "@timecheck"));
  }

  @Test
  void configuredFlagSets() throws IOException {
    start(
        "player_flags ansi\nthing_flags opaque nosuch\nrobot_flags robot quiet\nstripped_flags wizard\n");
    assertTrue(db.defaultFlags(DefaultFlags.THING).contains(Flag.OPAQUE));
    assertTrue(
        db.config().diagnostics().stream()
            .anyMatch(d -> d.detail().contains("Entry nosuch not found")));
    MushObject carol = Players.create(db, "Carol", "secret", false, m -> {});
    assertTrue(carol.hasFlag(Flag.ANSI));
    Locations.move(db, carol, Players.startRoom(db));
    carol.setPennies(1000);
    type(carol, "@create Box");
    MushObject box = db.get(db.top() - 1);
    assertTrue(box.hasFlag(Flag.OPAQUE));
    assertEquals(
        List.of(
            "Default flags: Players...PX  Rooms...R  Exits...E  Things...O  Robots...PQr "
                + " Stripped...RW"),
        type(wiz, "@list default"));
    // @chown strips only the configured set (and CHOWN_OK)
    box.addFlag(Flag.WIZARD).addFlag(Flag.HAVEN).addFlag(Flag.CHOWN_OK);
    assertEquals(
        List.of("Owner changed."), type(god, "@chown #" + box.getDbRef().number() + "=Wiz"));
    assertFalse(box.hasFlag(Flag.WIZARD));
    assertTrue(box.hasFlag(Flag.HAVEN));
  }

  @Test
  void runtimeFlagSets() throws IOException {
    start("");
    assertEquals(
        List.of("Entry nosuch not found", "Set."), type(god, "@admin room_flags=nosuch abode"));
    assertEquals(List.of(Flag.ABODE), List.copyOf(db.defaultFlags(DefaultFlags.ROOM)));
    assertEquals(List.of("Entry nosuch not found"), type(god, "@admin room_flags=nosuch"));
    assertEquals(List.of(Flag.ABODE), List.copyOf(db.defaultFlags(DefaultFlags.ROOM)));
    assertEquals(List.of("Set."), type(god, "@admin room_flags="));
    assertTrue(db.defaultFlags(DefaultFlags.ROOM).isEmpty());
  }

  @Test
  void badNames() throws IOException {
    start("bad_name fo*\nbad_name bar\ngood_name bar\n");
    assertEquals(List.of("fo*"), db.config().badNames());
    List<String> told = new ArrayList<>();
    assertNull(Players.create(db, "Foozle", "secret", false, told::add));
    assertEquals(List.of("That name is not allowed."), told);
    assertEquals(List.of("You can't use that name."), type(god, "@name *bob=Fool"));
    assertEquals(List.of("That's a silly name for a player!"), type(bob, "@alias me=FOO"));
    assertEquals(List.of("Disallowed names: fo*"), type(wiz, "@list bad_names"));
  }

  @Test
  void logging() throws IOException {
    start("log !bugs\nlog_options owner\n");
    assertEquals(
        List.of(
            "Events Logged: accounting...disabled; all_commands...disabled;"
                + " bad_commands...disabled; buffer_alloc...disabled; bugs...disabled;"
                + " checkpoints...enabled; config_changes...enabled; create...enabled;"
                + " keyboard_commands...disabled; killing...disabled; logins...enabled;"
                + " network...enabled; problems...enabled; security...enabled; shouts...enabled;"
                + " startup...enabled; suspect_commands...disabled; time_usage...enabled;"
                + " wizard...enabled",
            "Information Logged: flags...no; location...yes; owner...yes; timestamp...yes"),
        type(god, "@list logging"));
    assertEquals(List.of("Entry always not found"), type(god, "@admin log=always"));
  }
}
