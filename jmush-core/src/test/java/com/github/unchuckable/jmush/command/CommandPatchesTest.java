package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.PatchAttributes;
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
 * The command-side production patches ({@code ATTRIB_WILDCARDS}, {@code DECOMPILE_DB}, {@code
 * PEMIT_FIX}, {@code MOVEHOOK}, {@code TELEXIT}; {@code COMSYS_BUG} and {@code MAIL_SEPARATOR} are
 * tested in their modules), built from {@code denver-functions.txt} and read-only probes of
 * production -- no oracle to check them against -- and that each is vanilla with its switch off.
 */
class CommandPatchesTest {

  @TempDir Path dir;

  private Database db;
  private Game game;
  private MushObject god;
  private MushObject mortal;
  private MushObject elsewhere;

  private static final String ALL_ON =
      "attrib_wildcards yes\ndecompile_db yes\npemit_fix yes\nmovehook yes\ntelexit yes\n"
          + "pemit_any_object yes\n";

  private void start(String conf) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, conf);
    db = new Database(ConfigLoader.load(file));
    Players.makeMinimal(db);
    game = Game.assemble(db, List.of());
    god = db.get(Database.GOD);
    mortal = Players.create(db, "Mortal", "secret", false, m -> {});
    Locations.move(db, mortal, Players.startRoom(db));
    elsewhere =
        new MushObject()
            .setDbRef(db.newObjectRef())
            .setName("Elsewhere")
            .setType(ObjectType.ROOM)
            .setOwner(Database.GOD);
    db.add(elsewhere);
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

  private String think(MushObject who, String code) {
    List<String> out = type(who, "think " + code);
    return out.isEmpty() ? "" : out.get(out.size() - 1);
  }

  @Test
  void switchedOffEverythingIsVanilla() throws IOException {
    start("pemit_any_object yes\n");
    assertEquals(
        List.of("Unrecognized switch 'setaccess' for command '@attribute'."),
        type(god, "@attribute/setaccess ST.*=wizard"));
    assertEquals(
        List.of("No such user-named attribute."), type(god, "@attribute/access ST.*=wizard"));
    assertEquals(
        List.of("Unrecognized switch 'db' for command '@decompile'."),
        type(god, "@decompile/db me"));
    // the hook attributes are ordinary user attributes
    type(god, "&COMSYSHOOK me=x");
    assertTrue(type(god, "@decompile me/comsyshook").contains("&COMSYSHOOK me=x"));
    assertEquals(List.of("Huh?  (Type \"help\" for help.)"), type(god, "@movebeforehook me=x"));
    assertEquals("#-1 FUNCTION (telexit) NOT FOUND", think(god, "[telexit(#0,#0)]"));
    assertFalse(type(god, "@list attributes").get(0).contains("HOOK"));
  }

  @Test
  void wildcardAttributesGiveNewAttributesTheirFlags() throws IOException {
    start(ALL_ON);
    assertEquals(
        List.of("Attribute access changed."),
        type(god, "@attribute/access st.*=wizard hidden no_command"));
    assertEquals(
        List.of("ST.* (WILDCARD): hidden no_command wizard"), type(god, "@attribute/info ST.*"));
    type(god, "&ST.KARMA me=5");
    assertEquals(
        Set.of(AttributeFlag.WIZARD, AttributeFlag.MDARK, AttributeFlag.NOPROG),
        db.attributes().userDefined("ST.KARMA").flags());
    assertEquals(
        List.of("ST.KARMA(256): hidden no_command wizard"), type(god, "@attribute/info st.karma"));
    // a mortal can't set them (wizard flag), and other names are unaffected
    type(mortal, "&ST.CASH me=1");
    assertNull(mortal.getAttribute(db.attributes().userDefined("ST.CASH")));
    type(god, "&OTHER me=1");
    assertEquals(Set.of(AttributeFlag.ODARK), db.attributes().userDefined("OTHER").flags());
    // nothing for a pattern that was never set up, nor for an attribute it would cover
    assertEquals(List.of("No such user-named attribute."), type(god, "@attribute/info D.*"));
    assertEquals(List.of("No such user-named attribute."), type(god, "@attribute/info ST.FOO"));
  }

  @Test
  void setaccessAlsoChangesExistingAttributes() throws IOException {
    start(ALL_ON);
    type(god, "&JM.A me=1");
    type(god, "&JMB me=1");
    type(god, "@attribute/access JM.*=no_command");
    assertEquals(Set.of(AttributeFlag.ODARK), db.attributes().userDefined("JM.A").flags());
    assertEquals(
        List.of("Attribute access changed."), type(god, "@attribute/setaccess JM.*=visual"));
    assertEquals(
        Set.of(AttributeFlag.NOPROG, AttributeFlag.VISUAL),
        db.attributes().userDefined("JM.A").flags());
    assertEquals(Set.of(AttributeFlag.ODARK), db.attributes().userDefined("JMB").flags());
    // on a plain name it is /access
    type(god, "@attribute/setaccess JMB=!private");
    assertEquals(Set.of(), db.attributes().userDefined("JMB").flags());
    // God's, as /access
    assertEquals(List.of("Permission denied."), type(mortal, "@attribute/setaccess JM.*=visual"));
  }

  @Test
  void decompileDbNamesTheObjectByDbref() throws IOException {
    start(ALL_ON);
    type(god, "@create Gadget");
    MushObject gadget = db.get(DbRef.of(db.top() - 1));
    type(god, "&NOTE Gadget=hello");
    type(god, "@set Gadget=dark");
    String ref = gadget.getDbRef().toString();
    List<String> out = type(god, "@decompile/db Gadget=Ignored");
    assertEquals(List.of("&NOTE " + ref + "=hello", "@set " + ref + "=DARK"), out);
    assertEquals(List.of("&NOTE " + ref + "=hello"), type(god, "@decompile/db Gadget/NOTE"));
    assertEquals(
        List.of("Illegal combination of switches."), type(god, "@decompile/db/pretty Gadget"));
    // without the switch, as vanilla
    assertEquals("@create Gadget=10", type(god, "@decompile Gadget").get(0));
  }

  @Test
  void pemitListReachesFarObjects() throws IOException {
    start(ALL_ON);
    type(god, "@create Faraway");
    MushObject faraway = db.get(DbRef.of(db.top() - 1));
    Locations.move(db, faraway, elsewhere.getDbRef());
    String ref = faraway.getDbRef().toString();
    assertEquals(List.of("hi"), type(mortal, "@pemit/list " + ref + " me=hi"));
    start("pemit_any_object yes\n");
    type(god, "@create Faraway");
    faraway = db.get(DbRef.of(db.top() - 1));
    Locations.move(db, faraway, elsewhere.getDbRef());
    ref = faraway.getDbRef().toString();
    assertEquals(
        List.of("You cannot do that.", "hi"), type(mortal, "@pemit/list " + ref + " me=hi"));
    // the switch alone doesn't do it: it rides on pemit_any_object
    start("pemit_fix yes\n");
    type(god, "@create Faraway");
    faraway = db.get(DbRef.of(db.top() - 1));
    Locations.move(db, faraway, elsewhere.getDbRef());
    ref = faraway.getDbRef().toString();
    assertEquals(
        List.of("You cannot do that.", "hi"), type(mortal, "@pemit/list " + ref + " me=hi"));
  }

  @Test
  void moveHooksSeeEveryMoveOfThingsAndPlayers() throws IOException {
    start(ALL_ON + "movehook_before 4\nmovehook_after 4\n");
    // the hook object: the next dbref is 4 (#2 the mortal, #3 Elsewhere)
    type(god, "@create Hooks");
    MushObject hooks = db.get(DbRef.of(db.top() - 1));
    assertEquals("Hooks", hooks.getName());
    type(god, "@movebeforehook #4=[pemit(#1,before %0 %1 %2 [name(%!)] [name(%#)])]");
    type(god, "@moveafterhook #4=[pemit(#1,after %0 %1 %2)][setq(0,leaked)]");
    assertTrue(hooks.getAttribute(PatchAttributes.MOVEBEFOREHOOK) != null);
    String m = mortal.getDbRef().toString();
    String e = elsewhere.getDbRef().toString();
    List<String> out = type(god, "@teleport *mortal=" + e);
    assertTrue(out.contains("before " + m + " #0 " + e + " Hooks Mortal"), out.toString());
    assertTrue(out.contains("after " + m + " " + e + " #0"), out.toString());
    assertEquals("", think(god, "[r(0)]"));
    // exits aren't hooked
    type(god, "@open Way");
    out = type(god, "@teleport Way=" + e);
    assertFalse(out.stream().anyMatch(l -> l.startsWith("before")), out.toString());
    start("movehook yes\n");
    assertEquals("-1", think(god, "[config(movehook_before)]"));
  }

  @Test
  void hookAttributesAreBuiltinsWithTheirPatch() throws IOException {
    start(ALL_ON);
    assertTrue(db.attributes().isEnabled(PatchAttributes.MOVEBEFOREHOOK));
    assertFalse(db.attributes().isEnabled(PatchAttributes.COMSYSHOOK));
    String list = type(god, "@list attributes").get(0);
    assertTrue(list.contains(" VZ MOVEBEFOREHOOK MOVEAFTERHOOK VRML_URL "), list);
    type(god, "@moveafterhook me=x");
    assertEquals(List.of("@MOVEAFTERHOOK me=x"), type(god, "@decompile me/moveafterhook"));
    start("comsys_bug 5\n");
    assertTrue(db.attributes().isEnabled(PatchAttributes.COMSYSHOOK));
    assertEquals("5", think(god, "[config(comsys_bug)]"));
  }

  @Test
  void telexitMovesAnExitBetweenRooms() throws IOException {
    start(ALL_ON);
    type(god, "@open Way");
    MushObject way = db.get(DbRef.of(db.top() - 1));
    String w = way.getDbRef().toString();
    String e = elsewhere.getDbRef().toString();
    assertEquals("#-1 FUNCTION (TELEXIT) EXPECTS 2 ARGUMENTS", think(god, "[telexit(" + w + ")]"));
    assertEquals("#-1 NOT FOUND", think(god, "[telexit(#-1,#0)]"));
    assertEquals("#-1 NOT AN EXIT", think(god, "[telexit(#0,#0)]"));
    assertEquals("#-1 NOT A ROOM", think(god, "[telexit(" + w + ",me)]"));
    assertEquals("#-1 PERMISSION DENIED", think(mortal, "[telexit(" + w + "," + e + ")]"));
    assertEquals("#0", think(god, "[home(" + w + ")]"));
    assertEquals("", think(god, "[telexit(" + w + "," + e + ")]"));
    assertEquals(e, think(god, "[home(" + w + ")]"));
    assertEquals(w, think(god, "[lexits(" + e + ")]"));
    assertEquals("", think(god, "[lexits(#0)]"));
  }

  @Test
  void anAccessLineMayNameAPatchSwitch() throws IOException {
    start(ALL_ON + "access @decompile/db wizard\n");
    assertEquals(List.of("Permission denied."), type(mortal, "@decompile/db me"));
  }
}
