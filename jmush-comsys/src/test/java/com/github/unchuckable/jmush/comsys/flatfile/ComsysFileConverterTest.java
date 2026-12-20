package com.github.unchuckable.jmush.comsys.flatfile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.comsys.ComsysModule;
import com.github.unchuckable.jmush.flatfile.FlatfileReader;
import com.github.unchuckable.jmush.flatfile.FlatfileTool;
import com.github.unchuckable.jmush.flatfile.FlatfileWriter;
import com.github.unchuckable.jmush.flatfile.api.ExportContext;
import com.github.unchuckable.jmush.flatfile.api.FlatfileException;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.persist.Persistence;
import com.github.unchuckable.jmush.persist.Row;
import com.github.unchuckable.jmush.persist.Section;
import com.github.unchuckable.jmush.persist.Snapshot;
import com.github.unchuckable.jmush.persist.Snapshots;
import com.github.unchuckable.jmush.persist.SqliteStore;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ComsysFileConverterTest {

  // what TinyMUSH 3.0's dbconvert writes: Zone Link Parent ExtFlags MoreFlags Powers QuotedStr
  // TypedQuotas, version 1
  private static final int UNLOAD = 0x1F2301;

  @TempDir Path dir;

  private final List<String> warnings = new ArrayList<>();

  private static String lines(String... lines) {
    return String.join("\n", lines) + "\n";
  }

  /** One object's record fields after the name, in UNLOAD's layout. */
  private static String object(
      int dbref, String name, String lock, int owner, int pennies, int f1, int f2, int f3) {
    return lines(
        "!" + dbref,
        name,
        "-1", // location
        "-1", // zone
        "-1", // contents
        "-1", // exits
        "-1", // link
        "-1", // next
        lock,
        "", // getboolexp's extra newline
        String.valueOf(owner),
        "-1", // parent
        String.valueOf(pennies),
        String.valueOf(f1),
        String.valueOf(f2),
        String.valueOf(f3),
        "1", // powers
        "1");
  }

  /** Limbo, Wizard (#1), Alice (#2) and Alice's box (#3), as jmush's export writes them. */
  private static String exportedWorld() {
    Database db = new Database();
    Players.makeMinimal(db);
    MushObject alice = Players.create(db, "Alice", "secret", false, m -> {});
    MushObject box = new MushObject().setName("Box").setOwner(alice.getDbRef());
    db.add(box.setDbRef(DbRef.of(db.top())));
    return FlatfileWriter.write(db);
  }

  private static Snapshot read(String world, String comsys, Consumer<String> warnings) {
    return FlatfileReader.read(world, Map.of(new ComsysFileConverter(), comsys), warnings);
  }

  /** Limbo, God, Alice (#2) and a thing (#3), for comsys cases. */
  private static final String WORLD =
      lines("+T" + UNLOAD)
          + object(0, "\"Limbo\"", "", 1, 0, 0, 0, 0)
          + lines("<")
          + object(1, "\"Wizard\"", "", 1, 0, 3, 0, 0)
          + lines("<")
          + object(2, "\"Alice\"", "", 2, 0, 3, 0, 0)
          + lines("<")
          + object(3, "\"Box\"", "", 2, 0, 1, 0, 0)
          + lines("<", "***END OF DUMP***");

  private static String channel(String name, int owner, String description, String... locks) {
    List<String> l = new ArrayList<>(List.of(name, "" + owner, "4032", "5", "6", "7", description));
    for (String lock : locks) {
      l.add(lock);
      l.add("-");
    }
    l.add("<");
    return lines(l.toArray(String[]::new));
  }

  private static String alias(int player, String channel, String alias, String title, int on) {
    return lines("" + player, channel, alias, title, "" + on, "<");
  }

  private static List<List<Object>> rows(Snapshot s, String table) {
    Section comsys = s.sections().get(0);
    assertEquals("comsys", comsys.name());
    List<List<Object>> rows = new ArrayList<>();
    int columns =
        comsys.tables().stream()
            .filter(t -> t.table().name().equals(table))
            .findFirst()
            .orElseThrow()
            .table()
            .columns()
            .size();
    for (Row r : comsys.rows(table)) {
      List<Object> values = new ArrayList<>();
      for (int i = 0; i < columns; i++) {
        values.add(r.get(i));
      }
      rows.add(values);
    }
    return rows;
  }

  /** {@code read_comsys} with {@code sanitize_comsys}, on version 3, as the oracle writes it. */
  @Test
  void readsTheComsysAsCLoadsIt() {
    String comsys =
        lines("+V3")
            + channel("\"Chat\"", 3, "\"About chat\"", "(1|2)", "Sex:m*", "")
            + channel("\"Public\"", 2, "\"\"", "", "", "")
            + channel("\"Chat\"", 1, "\"\"", "", "", "")
            + lines("+V1")
            + alias(2, "\"Chat\"", "\"c\"", "\"Hi\"", 1)
            + alias(2, "\"Chat\"", "\"c2\"", "\"\"", 0)
            + alias(1, "\"Public\"", "\"pub\"", "\"\"", 0)
            + alias(9, "\"Public\"", "\"pub\"", "\"\"", 1)
            + alias(2, "\"Nope\"", "\"n\"", "\"\"", 1)
            + alias(2, "\"Chat\"", "\"c\"", "\"\"", 1)
            + lines("*** END OF DUMP ***");
    Snapshot s = read(WORLD, comsys, warnings::add);
    // a thing can't own a channel: God does
    assertEquals(
        List.of(
            Arrays.asList("Chat", 1L, 4032L, 5L, 6L, 7L, "About chat", "(#1)|(#2)", "Sex:m*", null),
            Arrays.asList("Public", 2L, 4032L, 5L, 6L, 7L, null, null, null, null)),
        rows(s, "channel"));
    // the first alias makes the member; who lists are newest first
    assertEquals(List.of(List.of("Chat", 2L, 1L), List.of("Public", 1L, 0L)), rows(s, "member"));
    // each player's aliases newest first
    assertEquals(
        List.of(
            Arrays.asList(1L, "pub", "Public", null),
            Arrays.asList(2L, "c2", "Chat", null),
            List.of(2L, "c", "Chat", "Hi")),
        rows(s, "alias"));
    assertEquals(4, warnings.size(), warnings.toString());
  }

  @Test
  void readsComsysVersionsTwoAndFourAndRefusesOthers() {
    String v2 =
        lines("+V2", "\"Chat\"", "1", "16", "0", "0", "0", "\"\"", "(1|2)", "", "", "<", "+V1")
            + lines("*** END OF DUMP ***");
    assertEquals(
        List.of(Arrays.asList("Chat", 1L, 16L, 0L, 0L, 0L, null, "(#1)|(#2)", null, null)),
        rows(read(WORLD, v2, warnings::add), "channel"));
    String v4 =
        lines("+V4", "\"Chat\"", "1", "16", "0", "0", "0", "\"d\"", "\"header\"")
            + lines("", "-", "", "-", "2", "-", "<", "+V1", "*** END OF DUMP ***");
    assertEquals(
        List.of(Arrays.asList("Chat", 1L, 16L, 0L, 0L, 0L, "d", null, null, "(#2)")),
        rows(read(WORLD, v4, warnings::add), "channel"));
    assertEquals(List.of(), warnings);
    assertThrows(
        FlatfileException.class,
        () -> read(WORLD, lines("+V1", "+V1", "*** END OF DUMP ***"), w -> {}));
    assertThrows(FlatfileException.class, () -> read(WORLD, lines("Chat"), w -> {}));
    assertThrows(
        FlatfileException.class, () -> read(WORLD, lines("+V3", "\"Chat\"", "1"), w -> {}));
  }

  /** The tool's comsys import, loaded by a server's comsys module. */
  @Test
  void theToolImportsTheComsysForTheModule() throws IOException {
    Path flat = dir.resolve("netmush.flat");
    Files.writeString(flat, WORLD, StandardCharsets.ISO_8859_1);
    Path comsysDb = dir.resolve("comsys.db");
    Files.writeString(
        comsysDb,
        lines("+V3")
            + channel("\"Chat\"", 1, "\"About chat\"", "", "", "")
            + lines("+V1")
            + alias(2, "\"Chat\"", "\"c\"", "\"Hi\"", 1)
            + alias(2, "\"Chat\"", "\"c2\"", "\"\"", 1)
            + lines("*** END OF DUMP ***"),
        StandardCharsets.ISO_8859_1);
    Path dump = dir.resolve("jmush.db");
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    String[] args = {"import", flat.toString(), dump.toString(), "comsys=" + comsysDb};
    assertEquals(0, FlatfileTool.run(args, new PrintStream(out), new PrintStream(err)));
    assertTrue(out.toString().contains("with comsys"), out.toString());

    Database db = new Database();
    Persistence persistence = new Persistence(db, new SqliteStore(dump));
    assertTrue(persistence.load());
    Game game = Game.assemble(db, List.of(new ComsysModule()));
    game.modules().sections().forEach(persistence::attach);
    MushObject alice = db.get(2);
    List<String> told = new ArrayList<>();
    for (CommandState.Notification n :
        game.processor().typed(alice, "comlist").command().notifications()) {
      told.add(n.message().stripTrailing());
    }
    assertEquals(
        List.of(
            "Alias      Channel              Title",
            "c2         Chat",
            "c          Chat                 Hi",
            "You have 2 channel aliases."),
        told);
  }

  /** A comsys.db as 3.0 writes it, for the world {@link #exportedWorld} writes. */
  private static final String COMSYS =
      lines(
          "+V3",
          "\"Chat\"",
          "1",
          "4032",
          "5",
          "6",
          "7",
          "\"About chat\"",
          "(1|2)",
          "-",
          "Sex:m*",
          "-",
          "",
          "-",
          "<",
          "\"Public\"",
          "2",
          "0",
          "0",
          "0",
          "0",
          "\"\"",
          "",
          "-",
          "",
          "-",
          "",
          "-",
          "<",
          "+V1",
          "1",
          "\"Public\"",
          "\"pub\"",
          "\"\"",
          "0",
          "<",
          "2",
          "\"Chat\"",
          "\"c\"",
          "\"Hi\"",
          "1",
          "<",
          "2",
          "\"Chat\"",
          "\"c2\"",
          "\"\"",
          "1",
          "<",
          "*** END OF DUMP ***");

  @Test
  void writesWhatItReadsAsCWritesIt() {
    Snapshot s = read(exportedWorld(), COMSYS, warnings::add);
    assertEquals(List.of(), warnings);
    Database db = new Database();
    Snapshots.restore(db, s.definitions(), s.objects());
    assertEquals(
        COMSYS,
        new ComsysFileConverter().write(s.sections().get(0), new ExportContext(db, warnings::add)));
    assertEquals(List.of(), warnings);
  }

  /** The tool exports what it imported, through the module's converter on the class path. */
  @Test
  void theToolExportsWhatItImported() throws IOException {
    Path flat = dir.resolve("in.flat");
    Path moduleFile = dir.resolve("in.db");
    Files.writeString(flat, exportedWorld(), StandardCharsets.ISO_8859_1);
    Files.writeString(moduleFile, COMSYS, StandardCharsets.ISO_8859_1);
    Path dump = dir.resolve("jmush.db");
    PrintStream quiet = new PrintStream(new ByteArrayOutputStream());
    String[] in = {"import", flat.toString(), dump.toString(), "comsys=" + moduleFile};
    assertEquals(0, FlatfileTool.run(in, quiet, quiet));
    Path outFile = dir.resolve("out/comsys.db");
    String[] export = {
      "export", dump.toString(), dir.resolve("out/netmush.flat").toString(), "comsys=" + outFile
    };
    assertEquals(0, FlatfileTool.run(export, quiet, quiet));
    assertEquals(COMSYS, Files.readString(outFile, StandardCharsets.ISO_8859_1));
  }
}
