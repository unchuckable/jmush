package com.github.unchuckable.jmush.mail.flatfile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.flatfile.FlatfileReader;
import com.github.unchuckable.jmush.flatfile.FlatfileTool;
import com.github.unchuckable.jmush.flatfile.FlatfileWriter;
import com.github.unchuckable.jmush.flatfile.api.ExportContext;
import com.github.unchuckable.jmush.flatfile.api.FlatfileException;
import com.github.unchuckable.jmush.mail.MailModule;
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
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MailFileConverterTest {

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

  private static Snapshot read(String world, String mail, Consumer<String> warnings) {
    return FlatfileReader.read(world, Map.of(new MailFileConverter(), mail), warnings);
  }

  /** Limbo, God, Alice (#2) and a thing (#3). */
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

  private static List<List<Object>> mailRows(Snapshot s, String table) {
    Section mail =
        s.sections().stream().filter(x -> x.name().equals("mail")).findFirst().orElseThrow();
    List<List<Object>> rows = new ArrayList<>();
    for (Row r : mail.rows(table)) {
      List<Object> values = new ArrayList<>();
      int columns =
          mail.tables().stream()
              .filter(t -> t.table().name().equals(table))
              .findFirst()
              .orElseThrow()
              .table()
              .columns()
              .size();
      for (int i = 0; i < columns; i++) {
        values.add(r.get(i));
      }
      rows.add(values);
    }
    return rows;
  }

  /** A version 5 mail.db as 3.0 writes it: two copies of one text, a mail alias. */
  private static final String MAIL_V5 =
      lines(
          "+V5",
          "7",
          "2",
          "1",
          "4",
          "\"2 1\"",
          "\"Fri Dec  4 15:29:03 2026\"",
          "\"Hello\"",
          "1",
          "1",
          "1",
          "4",
          "\"2 1\"",
          "\"Fri Dec  4 15:29:03 2026\"",
          "\"Hello\"",
          "0",
          "3",
          "2",
          "6",
          "\"3\"",
          "\"Fri Dec  4 15:30:00 2026\"",
          "\"To a box\"",
          "0",
          "*** END OF DUMP ***",
          "4",
          "\"Same text \"",
          "6",
          "\"Box text \"",
          "5",
          "\"Nobody's \"",
          "+++ END OF DUMP +++",
          "*** Begin MALIAS ***",
          "1",
          "2 2",
          "N:pals",
          "N:My pals",
          "1",
          "2");

  @Test
  void readsTheMailAsCLoadsIt() {
    Snapshot s = read(WORLD, MAIL_V5, warnings::add);
    // by recipient, each box in file order
    assertEquals(
        List.of(
            List.of(1L, 1L, 4L, "2 1", "Fri Dec  4 15:29:03 2026", "Hello", 0L),
            List.of(2L, 1L, 4L, "2 1", "Fri Dec  4 15:29:03 2026", "Hello", 1L),
            List.of(3L, 2L, 6L, "3", "Fri Dec  4 15:30:00 2026", "To a box", 0L)),
        mailRows(s, "mail"));
    // texts no message refers to aren't kept
    assertEquals(
        List.of(List.of(4L, "Same text "), List.of(6L, "Box text ")), mailRows(s, "message"));
    assertEquals(List.of(List.of(0L, 2L, "pals", "My pals")), mailRows(s, "alias"));
    assertEquals(List.of(List.of(0L, 1L), List.of(0L, 2L)), mailRows(s, "alias_member"));
    assertEquals(List.of("mail.db: mail for #3, which isn't a player, kept"), warnings);
  }

  @Test
  void readsOldMailVersionsWithTheirTextsInline() {
    String v3 =
        lines("+V3", "2", "1", "2 1", "Thu Dec  3 10:00:00 2026", "first", "Sub", "1")
            + lines("1", "2", "1", "Thu Dec  3 10:01:00 2026", "second", "Other", "0")
            + lines("*** END OF DUMP ***", "*** Begin MALIAS ***", "0");
    Snapshot s = read(WORLD, v3, warnings::add);
    assertEquals(
        List.of(
            List.of(1L, 2L, 1L, "1", "Thu Dec  3 10:01:00 2026", "Other", 0L),
            List.of(2L, 1L, 0L, "2 1", "Thu Dec  3 10:00:00 2026", "Sub", 1L)),
        mailRows(s, "mail"));
    assertEquals(List.of(List.of(0L, "first"), List.of(1L, "second")), mailRows(s, "message"));
    // V1: no recipient list, no subject
    String v1 =
        lines("+V1", "2", "1", "Thu Dec  3 10:00:00 2026", "text", "0", "*** END OF DUMP ***");
    assertEquals(
        List.of(List.of(2L, 1L, 0L, "2", "Thu Dec  3 10:00:00 2026", "No subject", 0L)),
        mailRows(read(WORLD, v1, warnings::add), "mail"));
    assertEquals(List.of(), warnings);
    assertThrows(FlatfileException.class, () -> read(WORLD, lines("+V9"), w -> {}));
    assertThrows(FlatfileException.class, () -> read(WORLD, lines("+V5", "1", "2", "1"), w -> {}));
  }

  /** The oracle's own mail.db, as it wrote it. */
  @Test
  void readsTheOraclesMail() throws IOException {
    String mail;
    try (InputStream in = getClass().getResourceAsStream("oracle-mail.db")) {
      mail = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
    }
    Snapshot s = read(WORLD, mail, warnings::add);
    assertEquals(
        List.of(List.of(1L, 15L, 1L, "1", "Fri Dec  4 15:29:03 2026", "Test", 1L)),
        mailRows(s, "mail"));
    assertEquals(List.of(List.of(1L, "Something is working here! ")), mailRows(s, "message"));
  }

  /** The tool's mail import, loaded by a server's mail module. */
  @Test
  void theToolImportsTheMailForTheModule() throws IOException {
    Path flat = dir.resolve("netmush.flat");
    Files.writeString(flat, WORLD, StandardCharsets.ISO_8859_1);
    Path mailDb = dir.resolve("mail.db");
    Files.writeString(mailDb, MAIL_V5, StandardCharsets.ISO_8859_1);
    Path dump = dir.resolve("jmush.db");
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    String[] args = {"import", flat.toString(), dump.toString(), "mail=" + mailDb};
    assertEquals(0, FlatfileTool.run(args, new PrintStream(out), new PrintStream(err)));
    assertTrue(out.toString().contains("with mail"), out.toString());
    assertTrue(!out.toString().contains("comsys"), out.toString());

    Database db = new Database();
    Persistence persistence = new Persistence(db, new SqliteStore(dump));
    assertTrue(persistence.load());
    Game game = Game.assemble(db, List.of(new MailModule()));
    game.modules().sections().forEach(persistence::attach);
    List<String> told = new ArrayList<>();
    for (CommandState.Notification n :
        game.processor().typed(db.get(2), "@mail 1").command().notifications()) {
      told.add(n.message().stripTrailing());
    }
    assertTrue(String.join("\n", told).contains("\nSame text"), told.toString());
    told.clear();
    for (CommandState.Notification n :
        game.processor().typed(db.get(2), "@malias").command().notifications()) {
      told.add(n.message().stripTrailing());
    }
    assertEquals("pals         My pals                             Alice", told.get(1));
  }

  /** A mail.db as 3.0 writes it, for the world {@link #exportedWorld} writes. */
  private static final String MAIL =
      lines(
          "+V5",
          "7",
          "1",
          "2",
          "4",
          "\"1\"",
          "\"Fri Dec  4 15:29:03 2026\"",
          "\"Hello\"",
          "1",
          "2",
          "1",
          "4",
          "\"2 1\"",
          "\"Fri Dec  4 15:29:03 2026\"",
          "\"Hello\"",
          "0",
          "2",
          "1",
          "6",
          "\"2\"",
          "\"Fri Dec  4 15:30:00 2026\"",
          "\"A \\\"box\\\"\"",
          "0",
          "*** END OF DUMP ***",
          "4",
          "\"Same text \"",
          "6",
          "\"Box text \"",
          "+++ END OF DUMP +++",
          "*** Begin MALIAS ***",
          "1",
          "2 2",
          "N:pals",
          "D:My pals",
          "1",
          "2");

  @Test
  void writesWhatItReadsAsCWritesIt() {
    Snapshot s = read(exportedWorld(), MAIL, warnings::add);
    assertEquals(List.of(), warnings);
    Database db = new Database();
    Snapshots.restore(db, s.definitions(), s.objects());
    assertEquals(
        MAIL,
        new MailFileConverter().write(s.sections().get(0), new ExportContext(db, warnings::add)));
    assertEquals(List.of(), warnings);
  }

  @Test
  void mailToAThingIsLeftOut() {
    String world = exportedWorld();
    String mail =
        lines(
            "+V5",
            "6",
            "3",
            "2",
            "5",
            "\"3\"",
            "\"Fri Dec  4 15:30:00 2026\"",
            "\"To a box\"",
            "0",
            "*** END OF DUMP ***",
            "5",
            "\"Box text \"",
            "+++ END OF DUMP +++",
            "*** Begin MALIAS ***",
            "0");
    Snapshot s = read(world, mail, warnings::add);
    Database db = new Database();
    Snapshots.restore(db, s.definitions(), s.objects());
    warnings.clear();
    assertEquals(
        lines(
            "+V5", "6", "*** END OF DUMP ***", "+++ END OF DUMP +++", "*** Begin MALIAS ***", "0"),
        new MailFileConverter().write(s.sections().get(0), new ExportContext(db, warnings::add)));
    assertEquals(List.of("mail.db: mail for #3, which isn't a player, left out"), warnings);
  }

  /** The tool exports what it imported, through the module's converter on the class path. */
  @Test
  void theToolExportsWhatItImported() throws IOException {
    Path flat = dir.resolve("in.flat");
    Path moduleFile = dir.resolve("in.db");
    Files.writeString(flat, exportedWorld(), StandardCharsets.ISO_8859_1);
    Files.writeString(moduleFile, MAIL, StandardCharsets.ISO_8859_1);
    Path dump = dir.resolve("jmush.db");
    PrintStream quiet = new PrintStream(new ByteArrayOutputStream());
    String[] in = {"import", flat.toString(), dump.toString(), "mail=" + moduleFile};
    assertEquals(0, FlatfileTool.run(in, quiet, quiet));
    Path outFile = dir.resolve("out/mail.db");
    String[] export = {
      "export", dump.toString(), dir.resolve("out/netmush.flat").toString(), "mail=" + outFile
    };
    assertEquals(0, FlatfileTool.run(export, quiet, quiet));
    assertEquals(MAIL, Files.readString(outFile, StandardCharsets.ISO_8859_1));
  }
}
