package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.config.SiteRule;
import com.github.unchuckable.jmush.model.Connections.LoggedOutCommand;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.io.IOException;
import java.nio.file.Path;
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
    db = new Database(TestGames.config(dir, conf));
    Players.makeMinimal(db);
    game = Game.assemble(db, List.of());
    god = db.get(Database.GOD);
    wiz = TestGames.player(db, "Wiz");
    wiz.addFlag(Flag.WIZARD);
    bob = TestGames.player(db, "Bob");
    Locations.move(db, bob, Players.startRoom(db));
  }

  private List<String> type(MushObject who, String line) {
    ExecutionContext ctx = game.processor().typed(who, line);
    return TestGames.told(ctx, who);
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

  @Test
  void flagNameRenamesAMarkerFlag() throws IOException {
    start(
        "flag_name 0 helper\nflag_name 10 x\nflag_name 1 no-good\nflag_alias aide _helper\n"
            + "thing_flags _helper\n");
    List<String> problems =
        db.config().diagnostics().stream()
            .filter(d -> d.directive().equals("flag_name"))
            .map(d -> d.detail())
            .toList();
    assertEquals(
        List.of(
            "10 x: Not a marker flag 10 not found", "1 no-good: Illegal marker flag name: no-good"),
        problems);
    // both names set it, the new one is shown
    assertEquals(List.of("Set."), type(god, "@set me=_helper"));
    assertEquals(
        List.of("1 1 1"),
        type(god, "think hasflag(me,_HELPER) [hasflag(me,marker0)] [hasflag(me,aide)]"));
    god.addFlag(Flag.CONNECTED); // examine only tells who can hear
    assertTrue(type(god, "examine me").toString().contains(" _HELPER"));
    assertTrue(type(god, "@decompile me").contains("@set me=_HELPER"));
    assertTrue(type(god, "@list flags").get(0).contains(" _HELPER(0) MARKER1(1)"));
    type(god, "@create Box");
    assertEquals(List.of("1"), type(god, "think hasflag(Box,_helper)"));

    assertEquals(List.of("Set."), type(god, "@admin flag_name=1 judge"));
    assertEquals(List.of("Marker flag name in use: Judge"), type(god, "@admin flag_name=2 Judge"));
    assertEquals(List.of("Marker flag % not found"), type(god, "@admin flag_name=\\% x"));
    assertEquals(
        List.of("Marker flag name too long: " + "a".repeat(31)),
        type(god, "@admin flag_name=2 " + "a".repeat(31)));
    assertEquals(List.of("Illegal marker flag name: (null)"), type(god, "@admin flag_name=2"));
    // given a new name, the old one still works
    assertEquals(List.of("Set."), type(god, "@admin flag_name=0 aid"));
    assertEquals(List.of("1 1"), type(god, "think hasflag(me,_helper) [hasflag(me,_aid)]"));
  }

  @Test
  void loggedOutCommandAliases() throws IOException {
    start("logout_cmd_alias w who\nlogout_cmd_alias x nosuch\nlogout_cmd_alias QUIT who\n");
    assertEquals(LoggedOutCommand.WHO, AccessDirectives.loggedOutCommand(db, "W"));
    assertEquals(null, AccessDirectives.loggedOutCommand(db, "w"));
    assertEquals(LoggedOutCommand.QUIT, AccessDirectives.loggedOutCommand(db, "QUIT"));
    assertEquals(
        2,
        db.config().diagnostics().stream()
            .filter(d -> d.directive().equals("logout_cmd_alias"))
            .count());
    assertEquals(List.of("Set."), type(god, "@admin logout_cmd_alias=bye quit"));
    assertEquals(LoggedOutCommand.QUIT, AccessDirectives.loggedOutCommand(db, "BYE"));
    assertEquals(List.of(), type(god, "@admin logout_cmd_alias=bye who"));
    assertEquals(LoggedOutCommand.QUIT, AccessDirectives.loggedOutCommand(db, "BYE"));
  }

  @Test
  void commandsForPartsJmushDoesNotHaveOnlyAnswer() throws IOException {
    start("");
    assertEquals(List.of("Resized."), type(god, "@hashresize"));
    assertEquals(List.of("Permission denied."), type(wiz, "@hashresize"));
    assertEquals(List.of(), type(wiz, "@startslave"));
    assertEquals(List.of("Permission denied."), type(bob, "@startslave"));
    assertEquals(List.of("Permission denied."), type(bob, "@shutdown/abort"));
  }
}
