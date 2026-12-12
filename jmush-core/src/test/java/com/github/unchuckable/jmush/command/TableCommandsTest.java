package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import com.github.unchuckable.jmush.mushcode.Value;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * {@code @addcommand}/{@code @delcommand}/{@code @listcommands}/{@code @hook}: what the corpus
 * ({@code commands-addcommand.json}) can't show -- after hooks and preserved registers (the oracle
 * clears registers between typed commands), hooks on exits and enter/leave aliases, the {@code
 * addcommands_*} directives, and tables changing independently.
 */
class TableCommandsTest {

  @TempDir Path dir;

  private Database db;
  private MushObject god;
  private MushObject player;
  private MushObject widget;
  private CommandProcessor processor;
  private QueueRunner queue;

  private void start(String conf) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, "pemit_any_object 1\n" + conf);
    db = new Database(ConfigLoader.load(file));
    db.setClock(Clock.fixed(Instant.ofEpochSecond(1_000_000), ZoneOffset.UTC));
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
            .setPennies(1000);
    widget = new MushObject().setDbRef(DbRef.of(3)).setName("Widget").setOwner(DbRef.of(1));
    MushObject elsewhere =
        new MushObject()
            .setDbRef(DbRef.of(4))
            .setName("Elsewhere")
            .setType(ObjectType.ROOM)
            .setOwner(DbRef.of(1));
    for (MushObject x : List.of(room, god, player, widget, elsewhere)) {
      db.add(x);
    }
    Locations.move(db, god, room.getDbRef());
    Locations.move(db, player, room.getDbRef());
    Locations.move(db, widget, room.getDbRef());
    set(widget, "FOO", "$foo *:@pemit %#=foo <%0>");
    set(widget, "HB", "[setq(0,%q0B)]");
    set(widget, "HA", "[setq(0,%q0A)]");
    processor =
        new CommandProcessor(CommandTable.of(BuiltinCommands.all()), TestParsers.PARSER, db);
    queue = new QueueRunner(processor);
  }

  private void set(MushObject thing, String name, String text) {
    db.attributes()
        .getOrCreate(name)
        .ifPresent(a -> thing.setAttribute(a, AttributeValue.of(text)));
  }

  /** What {@code who} was told by {@code line} and the queue runs after it. */
  private List<String> type(MushObject who, String line) {
    List<ExecutionContext> ran = new ArrayList<>();
    ran.add(processor.typed(who, line));
    queue.runTop(100, ran);
    List<String> out = new ArrayList<>();
    for (ExecutionContext ctx : ran) {
      for (CommandState.Notification n : ctx.command().notifications()) {
        if (n.target().equals(who.getDbRef())) {
          out.add(n.message());
        }
      }
    }
    return out;
  }

  /** {@code %q0} once {@code who}'s {@code line} has run (hooks included), before the queue. */
  private String register0(MushObject who, String line) {
    return processor.typed(who, line).command().registerTexts()[0];
  }

  @Test
  void theAfterHookRunsOnceTheCommandHas() throws IOException {
    start("");
    type(god, "@hook/before think=#3/HB");
    type(god, "@hook/after think=#3/HA");
    ExecutionContext ctx = processor.typed(player, "think [r(0)]");
    assertEquals("B", ctx.command().notifications().get(0).message());
    assertEquals("BA", ctx.command().registerTexts()[0]);
  }

  @Test
  void preservingHooksPutTheRegistersBack() throws IOException {
    start("isolated_registers 1\n");
    type(god, "@hook/before think=#3/HB");
    type(god, "@hook/after think=#3/HA");
    type(god, "@hook/preserve think");
    assertEquals("", register0(player, "think [r(0)]"));
    assertEquals("x", register0(player, "think [setq(0,x)]"));
  }

  @Test
  void hooksSeeTheCommandsArguments() throws IOException {
    start("");
    set(widget, "HARG", "[setq(0,%0-%1)]");
    type(god, "@hook/before think=#3/HARG");
    ExecutionContext ctx =
        processor.process(player, player, false, "think", List.of(Value.of("a"), Value.of("b")));
    assertEquals("a-b", ctx.command().registerTexts()[0]);
  }

  @Test
  void exitsRunTheGotoHooksAndAliasesTheEnterAndLeaveHooks() throws IOException {
    start("isolated_registers 1\n");
    type(god, "@open north=#4");
    set(widget, "HG", "[setq(0,G%#)]");
    type(god, "@hook/before goto=#3/HG");
    assertEquals("G#2", register0(player, "north"));
    assertEquals(DbRef.of(4), player.getLocation());
    Locations.move(db, player, DbRef.of(0));

    MushObject box = new MushObject().setDbRef(DbRef.of(6)).setName("Box").setOwner(DbRef.of(1));
    db.add(box);
    Locations.move(db, box, DbRef.of(0));
    box.addFlag(Flag.ENTER_OK);
    set(box, "EALIAS", "in");
    set(box, "LALIAS", "out");
    set(widget, "HE", "[setq(0,E)]");
    set(widget, "HL", "[setq(0,L)]");
    type(god, "@hook/after enter=#3/HE");
    type(god, "@hook/before leave=#3/HL");
    assertEquals("E", register0(player, "in"));
    assertEquals(box.getDbRef(), player.getLocation());
    assertEquals("L", register0(player, "out"));
    assertEquals(DbRef.of(0), player.getLocation());
  }

  @Test
  void anAddedGotoLeavesExitsAndTheirHooksAlone() throws IOException {
    start("isolated_registers 1\n");
    type(god, "@open north=#4");
    set(widget, "HG", "[setq(0,G)]");
    type(god, "@hook/before goto=#3/HG");
    set(widget, "GOTO", "$goto *:@pemit %#=goto <%0>");
    type(god, "@addcommand goto=#3/GOTO");
    assertEquals(List.of("goto <north>"), type(player, "goto north"));
    assertEquals("G", register0(player, "north"));
    assertEquals(DbRef.of(4), player.getLocation());
  }

  @Test
  void useLocksAndStopAreIgnoredUnlessConfigured() throws IOException {
    start("");
    MushObject other =
        new MushObject().setDbRef(DbRef.of(5)).setName("Other").setOwner(DbRef.of(1));
    db.add(other);
    set(other, "FOO", "$foo *:@pemit %#=other <%0>");
    type(god, "@lock/use #3=#1");
    other.addFlag(Flag.STOP);
    type(god, "@addcommand foo=#3/FOO");
    type(god, "@addcommand foo=#5/FOO");
    assertEquals(List.of("other <x>", "foo <x>"), type(player, "foo x"));

    start("addcommands_obey_uselocks 1\naddcommands_match_blindly 0\n");
    type(god, "@lock/use #3=#1");
    type(god, "@addcommand foo=#3/FOO");
    assertEquals(List.of(CommandProcessor.HUH_MESSAGE), type(player, "foo x"));
    assertEquals(List.of("foo <x>"), type(god, "foo x"));

    start("addcommands_obey_stop 1\n");
    other = new MushObject().setDbRef(DbRef.of(5)).setName("Other").setOwner(DbRef.of(1));
    db.add(other);
    set(other, "FOO", "$foo *:@pemit %#=other <%0>");
    other.addFlag(Flag.STOP);
    type(god, "@addcommand foo=#3/FOO");
    type(god, "@addcommand foo=#5/FOO");
    assertEquals(List.of("other <x>"), type(player, "foo x"));
  }

  @Test
  void listingOneCommandNamesIt() throws IOException {
    start("");
    type(god, "@addcommand foo=#3/FOO");
    type(god, "@addcommand foo=#3/HB");
    assertEquals(List.of("foo: #3/HB", "foo: #3/FOO"), type(god, "@listcommands FOO"));
  }

  @Test
  void aCopiedTableChangesOnItsOwn() {
    CommandTable table = CommandTable.of(BuiltinCommands.all());
    CommandTable copy = table.copy();
    AddedCommand.Source source =
        new AddedCommand.Source(
            DbRef.of(3), com.github.unchuckable.jmush.model.BuiltinAttributes.VA);
    copy.addCommand("foo", source);
    copy.hooksFor(copy.lookup("look")).preserve = true;
    assertNull(table.lookup("foo"));
    assertNull(table.hooks(table.lookup("look")));

    CommandTable second = copy.copy();
    second.addCommand("foo", new AddedCommand.Source(DbRef.of(4), source.attribute()));
    assertEquals(1, ((AddedCommand) copy.lookup("foo").handler()).size());
    assertEquals(2, ((AddedCommand) second.lookup("foo").handler()).size());
    assertNotNull(second.hooks(second.lookup("look")));
  }

  @Test
  void changedPermissionsKeepTheHooks() throws IOException {
    start("");
    type(god, "@hook/before look=#3/HB");
    CommandEntry before = processor.table().lookup("look");
    processor.table().access("look wizard", message -> {});
    CommandEntry after = processor.table().lookup("look");
    assertNotNull(processor.table().hooks(after));
    assertSame(after, processor.table().lookup("__look"));
    assertNull(processor.table().hooks(before));
  }
}
