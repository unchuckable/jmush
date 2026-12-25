package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.TestParsers;
import com.github.unchuckable.jmush.mushcode.functions.UserFunction;
import java.io.IOException;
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
    MushConfig config = TestGames.config(dir, conf);
    db = new Database(config);
    db.setClock(Clock.fixed(Instant.ofEpochSecond(1_000_000), ZoneOffset.UTC));
    MushObject room = TestGames.object(0, "Room", ObjectType.ROOM, 1);
    god = TestGames.object(1, "God", ObjectType.PLAYER, 1).setPennies(1000);
    player = TestGames.object(2, "Player", ObjectType.PLAYER, 2).setPennies(1000);
    widget = TestGames.object(3, "Widget", ObjectType.THING, 1);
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
    return TestGames.told(ran, who);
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

  /** Softcode checks its caller's permissions by {@code %@}: it mustn't be a caller before. */
  @Test
  void aFunctionSeesItsCallerAsTheInvoker() throws IOException {
    start("save_invoker yes\n");
    setAttribute("WHO", "%@");
    setAttribute("INNER", "[u(#3/first,x)]");
    type(god, "@function/priv jmw=#3/who");
    type(god, "@function jmu=#3/who");
    type(god, "@function/priv jmi=#3/inner");
    type(god, "@set #3/who=visual");
    // jmi()'s u() leaves the widget as %@, for the whole game
    assertEquals(List.of("x #3 #2"), type(player, "think [jmi()] %@ [jmw()]"));
    assertEquals(List.of("x #3 #2"), type(player, "think [jmi()] %@ [jmu()]"));
    assertEquals(List.of("x #3"), type(god, "think [jmi()] %@"));
    assertEquals(List.of("#2"), type(player, "think [jmw()]"));
    // recorded after the arguments, so they can't put another caller in its place
    assertEquals(List.of("#2"), type(player, "think jmw([jmi()])"));
  }

  @Test
  void aRefusedFunctionCallDoesNotChangeTheInvoker() throws IOException {
    start("save_invoker yes\n");
    setAttribute("WHO", "%@");
    type(god, "@function jmr=#3/who");
    widget.addFlag(Flag.GOING);
    ExecutionContext ctx =
        ExecutionContext.builder().parser(parser).database(db).player(widget).build();
    parser.parse("jmr()").evaluateExpression(ctx);
    assertEquals("#0", db.invoker().toString());
  }

  @Test
  void withoutThePatchFunctionCallsRecordNoInvoker() throws IOException {
    start("");
    type(god, "@function jmn=#3/double");
    assertEquals(List.of("4"), type(player, "think jmn(2)"));
    assertEquals("#0", db.invoker().toString());
  }
}
