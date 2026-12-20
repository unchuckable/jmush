package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.model.AttributeFlag;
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
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The {@code *_access} directives where {@code commands-access.json} can't go: as lines of the
 * configuration file, on {@code @function}s and aliases (which stay on the oracle), and in {@code
 * @list}.
 */
class AccessDirectivesTest {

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
  void fileLinesApply() throws IOException {
    start(
        """
        function_access add wizard
        list_access flags wizard
        logout_cmd_access WHO wizard
        flag_access ansi wizard
        power_access idle god
        user_attr_access !private visual
        attr_cmd_access no_haven
        attr_access nosuch wizard
        """);
    assertEquals(List.of("#-1 PERMISSION DENIED"), type(bob, "think [add(1,2)]"));
    assertEquals(List.of("3"), type(wiz, "think [add(1,2)]"));
    assertFalse(type(bob, "@list functions").get(0).contains(" ADD "));
    assertTrue(type(wiz, "@list functions").get(0).contains(" ADD "));
    assertTrue(type(bob, "@list flags").get(0).startsWith("Unknown option."));
    String commands = type(bob, "@list commands").get(0);
    assertTrue(commands.endsWith(" SESSION PUEBLOCLIENT INFO"), commands);
    assertTrue(type(wiz, "@list commands").get(0).endsWith(" SESSION WHO PUEBLOCLIENT INFO"));
    assertFalse(AccessDirectives.mayUseLoggedOut(db, "WHO"));
    assertTrue(AccessDirectives.mayUseLoggedOut(db, "QUIT"));
    assertEquals(List.of("Permission denied."), type(bob, "@set me=ansi"));
    assertEquals(List.of("Permission denied."), type(wiz, "@power me=idle"));
    assertEquals(Set.of(AttributeFlag.VISUAL), db.attributes().newFlags());
    bob.addFlag(Flag.HAVEN);
    assertEquals(List.of("Permission denied."), type(bob, "@desc me=x"));
    assertTrue(
        db.config().diagnostics().stream()
            .anyMatch(d -> d.toString().contains("Attribute nosuch not found")));
  }

  @Test
  void anAtFunctionHasPermissionsThatOutliveItsRedefinition() throws IOException {
    start("");
    type(god, "&FN me=hi");
    type(god, "@function foofn=me/FN");
    assertEquals(List.of("hi"), type(bob, "think [foofn()]"));
    assertEquals(List.of("Set."), type(god, "@admin function_access=foofn wizard"));
    assertEquals(List.of("#-1 PERMISSION DENIED"), type(bob, "think [foofn()]"));
    assertFalse(type(bob, "@list functions").get(0).contains(" FOOFN"));
    assertTrue(type(wiz, "@list functions").get(0).contains(" FOOFN"));
    type(god, "@function foofn=me/FN");
    assertEquals(List.of("#-1 PERMISSION DENIED"), type(bob, "think [foofn()]"));
    assertEquals(List.of("hi"), type(wiz, "think [foofn()]"));
    type(god, "@admin function_access=foofn !wizard");
    assertEquals(List.of("hi"), type(bob, "think [foofn()]"));
  }

  @Test
  void anAliasSharesItsFunctionsPermissions() throws IOException {
    start("function_alias plus add\n");
    assertEquals(List.of("3"), type(bob, "think [plus(1,2)]"));
    assertEquals(
        List.of("Function plus not found"), type(god, "@admin function_access=plus wizard"));
    type(god, "@admin function_access=add wizard");
    assertEquals(List.of("#-1 PERMISSION DENIED"), type(bob, "think [plus(1,2)]"));
    type(god, "@admin function_access=add !wizard");
    assertEquals(List.of("3"), type(bob, "think [plus(1,2)]"));
  }
}
