package com.github.unchuckable.jmush.bench;

import com.github.unchuckable.jmush.command.BuiltinCommands;
import com.github.unchuckable.jmush.command.CommandProcessor;
import com.github.unchuckable.jmush.command.CommandTable;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushcodeParser;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinFunctions;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Typing a line that is no built-in, in a room of {@value #OBJECTS} COMMANDS objects with {@value
 * #PATTERNS} {@code $}-commands each (half with a literal start, half starting with a wildcard),
 * none of which match: the whole {@code $}-command search runs and ends in {@code Huh?}. This is
 * what every mistyped or softcoded command costs, so its time and allocation ({@code -prof gc})
 * decide whether the per-object pattern index ({@code CommandPatterns}) is enough or a global
 * index is needed.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
public class CommandBenchmark {

  static final int OBJECTS = 50;
  static final int PATTERNS = 100;

  private CommandProcessor processor;
  private MushObject player;

  @Setup
  public void setup() {
    Database db = new Database();
    MushObject room =
        new MushObject()
            .setDbRef(DbRef.of(0))
            .setName("Room")
            .setType(ObjectType.ROOM)
            .setOwner(DbRef.of(1));
    MushObject god =
        new MushObject()
            .setDbRef(DbRef.of(1))
            .setName("God")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(1));
    player =
        new MushObject()
            .setDbRef(DbRef.of(2))
            .setName("Player")
            .setType(ObjectType.PLAYER)
            .setOwner(DbRef.of(2));
    db.add(room);
    db.add(god);
    db.add(player);
    Locations.move(db, player, room.getDbRef());
    for (int i = 0; i < OBJECTS; i++) {
      MushObject thing =
          new MushObject()
              .setDbRef(DbRef.of(3 + i))
              .setName("Obj" + i)
              .setOwner(DbRef.of(1))
              .addFlag(Flag.COMMANDS);
      db.add(thing);
      Locations.move(db, thing, room.getDbRef());
      for (int j = 0; j < PATTERNS; j++) {
        String pattern = j % 2 == 0 ? "cmd" + i + "_" + j + " *" : "*verb" + i + "_" + j + "*";
        String text = "$" + pattern + ":@pemit %#=matched %0";
        db.attributes()
            .getOrCreate("C" + i + "_" + j)
            .ifPresent(a -> thing.setAttribute(a, AttributeValue.of(text)));
      }
    }
    MushcodeParser parser = new MushcodeParser(FunctionRegistry.build(BuiltinFunctions.providers()));
    processor = new CommandProcessor(CommandTable.of(BuiltinCommands.all()), parser, db);
  }

  @Benchmark
  public ExecutionContext typedNoMatch() {
    return processor.typed(player, "frobnicate the widget");
  }
}
