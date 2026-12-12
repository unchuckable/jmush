package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.SiteRule;
import com.github.unchuckable.jmush.model.Database;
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
 * {@code @admin}: what the corpus ({@code commands-admin.json}) can't keep -- changes that stay on
 * the oracle (aliases, permissions) or reach other players (sites).
 */
class AdminCommandsTest {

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
  void godSetsADirective() throws IOException {
    start("");
    assertEquals(List.of("Set."), type(god, "@admin quotas=yes"));
    assertTrue(db.config().quotas());
    assertEquals(List.of("1"), type(god, "think [config(quotas)]"));
    god.addFlag(Flag.QUIET);
    assertEquals(List.of(), type(god, "@admin quotas=no"));
    assertEquals(false, db.config().quotas());
  }

  @Test
  void permissions() throws IOException {
    start("");
    assertEquals(List.of("Permission denied."), type(bob, "@admin quotas=yes"));
    assertEquals(List.of("Permission denied."), type(wiz, "@admin quotas=yes"));
    assertEquals(List.of("Set."), type(wiz, "@admin lock_recursion_limit=30"));
    assertEquals(List.of("Permission denied."), type(god, "@admin port=4000"));
    assertEquals(List.of("Permission denied."), type(god, "@admin text_mode=compatible"));
    assertEquals(List.of("Config directive QUOTAS not found"), type(god, "@admin QUOTAS=1"));
    assertEquals(List.of("Config directive nosuch not found"), type(god, "@admin nosuch=1"));
  }

  @Test
  void handlerMessages() throws IOException {
    start("");
    assertEquals(List.of("Value exceeds limit of 398"), type(god, "@admin site_chars=999"));
    assertEquals(List.of("Set."), type(god, "@admin site_chars=abc"));
    assertEquals(List.of("25"), type(god, "think [config(site_chars)]"));
    assertEquals(
        List.of("String truncated", "Set."), type(god, "@admin mud_name=" + "x".repeat(70)));
    assertEquals(List.of("x".repeat(63)), type(god, "think [mudname()]"));
  }

  @Test
  void sitesGoFirst() throws IOException {
    start("forbid_site 10.0.0.0/8\n");
    assertEquals(List.of("Set."), type(god, "@admin permit_site=10.1.0.0/16"));
    SiteRule first = db.config().accessSites().get(0);
    assertEquals(0, first.flag());
    assertEquals(2, db.config().accessSites().size());
    assertEquals(
        List.of("Mask bits (33) in CIDR IP prefix out of range."),
        type(god, "@admin forbid_site=1.2.3.4/33"));
  }

  @Test
  void aliases() throws IOException {
    start("");
    assertEquals(List.of("jmadd(1,2)"), type(god, "think jmadd(1,2)"));
    assertEquals(List.of("Set."), type(god, "@admin function_alias=jmadd add"));
    assertEquals(List.of("3"), type(god, "think jmadd(1,2)"));
    assertEquals(List.of("Function NOSUCH not found"), type(god, "@admin function_alias=x nosuch"));
    assertEquals(List.of(), type(god, "@admin function_alias=add sub"));

    assertEquals(List.of("Set."), type(god, "@admin flag_alias=jmshiny dark"));
    type(god, "@set me=jmshiny");
    assertTrue(god.hasFlag(Flag.DARK));
    assertEquals(List.of("Invalid original for alias jmx"), type(god, "@admin flag_alias=jmx"));

    assertEquals(List.of("Set."), type(god, "@admin attr_alias=jmd desc"));
    type(god, "@desc me=shiny");
    assertEquals(List.of("shiny"), type(god, "think [get(me/jmd)]"));
    assertEquals(List.of("Attribute NOSUCH not found"), type(god, "@admin attr_alias=x nosuch"));
  }

  @Test
  void commandAccessAndAliases() throws IOException {
    start("");
    assertEquals(List.of("Set."), type(god, "@admin alias=jmem @emit"));
    type(bob, "jmem hello");
    assertEquals(List.of("Set."), type(god, "@admin access=@emit god"));
    assertEquals(List.of("Permission denied."), type(wiz, "@emit hi"));
    assertEquals(List.of("Permission denied."), type(wiz, "jmem hi"));
    assertEquals(List.of("Entry nosuch not found"), type(god, "@admin access=@emit nosuch"));
    assertEquals(List.of("Nothing to set"), type(god, "@admin access=@emit"));
    assertEquals(List.of("Command nosuch not found"), type(god, "@admin access=nosuch god"));
    assertEquals(
        List.of("Alias __x would cause @addcommand conflict"), type(god, "@admin alias=__x @emit"));
    assertEquals(List.of("Switch nosw not found"), type(god, "@admin alias=x @pemit/nosw"));
    assertEquals(List.of("Set."), type(god, "@admin alias=jmcon @pemit/contents"));
  }

  @Test
  void configAccess() throws IOException {
    start("config_access quotas !god wizard\n");
    assertEquals(List.of("Set."), type(wiz, "@admin quotas=yes"));
    assertEquals(List.of("Permission denied."), type(god, "@admin config_access=port god"));
    assertEquals(List.of("Set."), type(god, "@admin config_read_access=quotas wizard"));
    assertEquals(List.of("#-1 PERMISSION DENIED"), type(bob, "think [config(quotas)]"));
    assertEquals(List.of("1"), type(wiz, "think [config(quotas)]"));
    assertEquals(
        List.of("Config directive nosuch not found"), type(god, "@admin config_access=nosuch god"));
  }
}
