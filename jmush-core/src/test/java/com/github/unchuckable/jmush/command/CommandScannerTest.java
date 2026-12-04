package com.github.unchuckable.jmush.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** {@link CommandScanner}: entries from {@code @MushCommand} handlers, and the conventions. */
class CommandScannerTest {

  static final class Provider {
    static final List<Switch> SHARED = List.of(Switch.of("loud", 2, 4), Switch.of("soft", 1, 8));
    static int calls;

    private Provider() {}

    @MushCommand(
        name = "@poke",
        perms = CommandAccess.WIZARD,
        key = 1,
        callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
        switches = {
          @CommandSwitch(name = "quiet", minLength = 1, key = 2, multiple = true),
          @CommandSwitch(name = "hard", minLength = 2, key = 16, perms = CommandAccess.GOD)
        })
    @MushCommand(name = "@prod", key = 3, switchTable = "SHARED")
    static void poke(CommandCall call) {
      calls++;
    }

    static void notACommand(CommandCall call) {}
  }

  @Test
  void entriesCarryTheAnnotationsAndShareTheHandler() {
    List<CommandEntry> entries = CommandScanner.scan(Provider.class);
    assertEquals(List.of("@poke", "@prod"), entries.stream().map(CommandEntry::name).toList());
    CommandEntry poke = entries.get(0);
    assertEquals(CommandAccess.WIZARD, poke.perms());
    assertEquals(1, poke.key());
    assertEquals(CallSequence.TWO_ARG | CallSequence.INTERP, poke.callSequence());
    assertEquals(
        List.of(
            new Switch("quiet", 1, 0, 2 | Switch.MULTIPLE),
            new Switch("hard", 2, CommandAccess.GOD, 16)),
        poke.switches());
    CommandEntry prod = entries.get(1);
    assertEquals(CommandAccess.PUBLIC, prod.perms());
    assertEquals(CallSequence.NO_ARGS, prod.callSequence());
    assertEquals(Provider.SHARED, prod.switches());
    assertSame(poke.handler(), prod.handler());
    int before = Provider.calls;
    poke.handler().handle(null);
    assertEquals(before + 1, Provider.calls);
  }

  static final class Bound {
    static final List<Object> seen = new ArrayList<>();

    private Bound() {}

    @MushCommand(name = "two", callSequence = CallSequence.TWO_ARG)
    static void two(String what, int key, MushObject player, String value, ExecutionContext ctx) {
      seen.addAll(List.of(what, key, player, value, ctx));
    }

    @MushCommand(name = "argv", callSequence = CallSequence.TWO_ARG | CallSequence.ARGV)
    static void argv(List<String> args, String what, CommandCall call) {
      seen.addAll(List.of(args, what, call));
    }

    @MushCommand(name = "none")
    static void none() {
      seen.add("none");
    }

    @MushCommand(name = "db")
    static void db(Database db) {
      seen.add(db);
    }
  }

  @Test
  void handlersGetTheParametersTheyDeclare() {
    Map<String, CommandHandler> handlers = new HashMap<>();
    for (CommandEntry entry : CommandScanner.scan(Bound.class)) {
      handlers.put(entry.name(), entry.handler());
    }
    MushObject player = new MushObject().setName("Poker");
    ExecutionContext ctx = ExecutionContext.forCommand(player);
    CommandCall call = new CommandCall(ctx, 7, "first", "second", List.of("a", "b"), "line");

    Bound.seen.clear();
    handlers.get("two").handle(call);
    assertEquals(List.of("first", 7, player, "second", ctx), Bound.seen);

    Bound.seen.clear();
    handlers.get("argv").handle(call);
    assertEquals(List.of(List.of("a", "b"), "first", call), Bound.seen);

    Bound.seen.clear();
    handlers.get("none").handle(call);
    assertEquals(List.of("none"), Bound.seen);

    Bound.seen.clear();
    handlers.get("db").handle(call);
    assertEquals(List.of(ctx.database()), Bound.seen);
  }

  static class NotFinal {
    private NotFinal() {}

    @MushCommand(name = "x")
    static void x(CommandCall call) {}
  }

  static final class PublicConstructor {
    PublicConstructor() {}
  }

  static final class Instance {
    private Instance() {}

    @MushCommand(name = "x")
    void x(ExecutionContext ctx) {}
  }

  static final class WrongShape {
    private WrongShape() {}

    @MushCommand(name = "x")
    static boolean x(CommandCall call) {
      return true;
    }
  }

  static final class Duplicate {
    private Duplicate() {}

    @MushCommand(name = "x")
    static void a(CommandCall call) {}

    @MushCommand(name = "x")
    static void b(CommandCall call) {}
  }

  static final class BothTables {
    static final List<Switch> T = List.of();

    private BothTables() {}

    @MushCommand(
        name = "x",
        switchTable = "T",
        switches = @CommandSwitch(name = "a", minLength = 1, key = 1))
    static void x(CommandCall call) {}
  }

  static final class MissingTable {
    private MissingTable() {}

    @MushCommand(name = "x", switchTable = "NOPE")
    static void x(CommandCall call) {}
  }

  static final class MutableTable {
    static List<Switch> table = List.of();

    private MutableTable() {}

    @MushCommand(name = "x", switchTable = "table")
    static void x(CommandCall call) {}
  }

  static final class UnknownType {
    private UnknownType() {}

    @MushCommand(name = "x")
    static void x(long what) {}
  }

  static final class TwiceTheSameType {
    private TwiceTheSameType() {}

    @MushCommand(name = "x")
    static void x(ExecutionContext a, ExecutionContext b) {}
  }

  static final class TooManyStrings {
    private TooManyStrings() {}

    @MushCommand(name = "x", callSequence = CallSequence.ONE_ARG)
    static void x(String a, String b) {}
  }

  static final class StringForNoArgs {
    private StringForNoArgs() {}

    @MushCommand(name = "x")
    static void x(String a) {}
  }

  static final class SecondStringWithArgv {
    private SecondStringWithArgv() {}

    @MushCommand(name = "x", callSequence = CallSequence.TWO_ARG | CallSequence.ARGV)
    static void x(String a, String b) {}
  }

  static final class ListWithoutArgv {
    private ListWithoutArgv() {}

    @MushCommand(name = "x", callSequence = CallSequence.TWO_ARG)
    static void x(String a, List<String> args) {}
  }

  static final class ListOfSomethingElse {
    private ListOfSomethingElse() {}

    @MushCommand(name = "x", callSequence = CallSequence.TWO_ARG | CallSequence.ARGV)
    static void x(List<Integer> args) {}
  }

  @Test
  void conventionsAreCheckedAtScan() {
    for (Class<?> bad :
        List.of(
            NotFinal.class,
            PublicConstructor.class,
            Instance.class,
            WrongShape.class,
            BothTables.class,
            MissingTable.class,
            MutableTable.class,
            UnknownType.class,
            TwiceTheSameType.class,
            TooManyStrings.class,
            StringForNoArgs.class,
            SecondStringWithArgv.class,
            ListWithoutArgv.class,
            ListOfSomethingElse.class)) {
      assertThrows(IllegalArgumentException.class, () -> CommandScanner.scan(bad), bad.getName());
    }
    IllegalStateException duplicate =
        assertThrows(IllegalStateException.class, () -> CommandScanner.scan(Duplicate.class));
    assertTrue(duplicate.getMessage().contains("'x'"));
  }
}
