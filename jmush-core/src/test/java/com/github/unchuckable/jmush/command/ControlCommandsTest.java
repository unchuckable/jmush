package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.config.ConfigLoader;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import com.github.unchuckable.jmush.mushcode.functions.UserFunction;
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
 * {@link ControlCommands}: what the oracle corpus ({@code commands-control.json}) can't show --
 * configuration, the parse cache and the function table.
 */
class ControlCommandsTest {

  @TempDir Path dir;

  private Database db;
  private MushObject god;
  private MushObject player;
  private MushObject widget;
  private MushcodeParser parser;
  private CommandProcessor processor;
  private QueueRunner queue;

  private void start(String conf) throws IOException {
    Path file = dir.resolve("netmush.conf");
    Files.writeString(file, conf);
    MushConfig config = ConfigLoader.load(file);
    db = new Database(config);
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
            .setPennies(1000);
    player =
        new MushObject()
            .setDbRef(DbRef.of(2))
            .setName("Player")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(2))
            .setPennies(1000);
    widget = new MushObject().setDbRef(DbRef.of(3)).setName("Widget").setOwner(DbRef.of(1));
    for (MushObject x : List.of(room, god, player, widget)) {
      db.add(x);
    }
    Locations.move(db, god, room.getDbRef());
    Locations.move(db, player, room.getDbRef());
    Locations.move(db, widget, room.getDbRef());
    setAttribute("DOUBLE", "[mul(%0,2)]");
    setAttribute("FIRST", "%0");
    setAttribute("LATE", "jmlate(5)");
    // a registry of its own: @function definitions must not leak into other tests
    parser = new MushcodeParser(TestParsers.BUILTINS.forConfig(config), config);
    processor = new CommandProcessor(CommandTable.of(BuiltinCommands.all()), parser, db);
    queue = new QueueRunner(processor);
  }

  private void setAttribute(String name, String text) {
    db.attributes()
        .getOrCreate(name)
        .ifPresent(a -> widget.setAttribute(a, AttributeValue.of(text)));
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

  @Test
  void switchRunsEveryMatchUnlessConfiguredOtherwise() throws IOException {
    start("");
    assertEquals(List.of("one", "two"), type(player, "@switch abc=a*,think one,*c,think two"));
    start("switch_default_all no\n");
    assertEquals(List.of("one"), type(player, "@switch abc=a*,think one,*c,think two"));
    assertEquals(List.of("one", "two"), type(player, "@switch/all abc=a*,think one,*c,think two"));
  }

  @Test
  void dolistNotifyQueuesASemaphoreNotification() throws IOException {
    start("");
    assertEquals(List.of("a", "b", "Notified."), type(player, "@dolist/notify a b=think ##"));
    assertEquals("-1", player.getAttribute(BuiltinAttributes.SEMAPHORE).text());
  }

  @Test
  void aFunctionDefinedLaterIsCalledByTextsParsedBefore() throws IOException {
    start("");
    assertEquals(List.of("jmlate(5)"), type(god, "think u(#3/late)"));
    assertEquals(List.of("Function jmlate defined."), type(god, "@function jmlate=#3/double"));
    assertEquals(List.of("10"), type(god, "think u(#3/late)"));
    // a redefinition can change how the arguments parse
    type(god, "@function/noeval jmlate=#3/first");
    assertEquals(List.of("5"), type(god, "think u(#3/late)"));
    assertEquals(List.of("add(1,2)"), type(god, "think jmlate(add(1,2))"));
  }

  @Test
  void functionsKeepTheOrderOfTheirFirstDefinition() throws IOException {
    start("");
    type(god, "@function jmb=#3/double");
    type(god, "@function jma=#3/double");
    type(god, "@function jmb=#3/first");
    assertEquals(
        List.of("JMB", "JMA"),
        parser.functions().userFunctions().stream().map(UserFunction::name).toList());
  }

  @Test
  void aQuietDefinerIsNotTold() throws IOException {
    start("");
    god.addFlag(Flag.QUIET);
    assertEquals(List.of(), type(god, "@function jmq=#3/double"));
    assertEquals(List.of("8"), type(god, "think jmq(4)"));
  }

  @Test
  void aGoingInvokerIsRefused() throws IOException {
    start("");
    type(god, "@function jmg=#3/double");
    widget.addFlag(Flag.GOING);
    ExecutionContext ctx =
        ExecutionContext.builder().parser(parser).database(db).player(widget).build();
    assertEquals("#-1 BAD INVOKER", parser.parse("jmg(2)").evaluateExpression(ctx).asString());
  }
}
