package com.github.unchuckable.jmush.flatfile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.Game;
import com.github.unchuckable.jmush.comsys.ComsysModule;
import com.github.unchuckable.jmush.mail.MailModule;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.CommandState;
import com.github.unchuckable.jmush.persist.AttributeRecord;
import com.github.unchuckable.jmush.persist.ObjectRecord;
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
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FlatfileReaderTest {

  @TempDir Path dir;

  // what TinyMUSH 3.0's dbconvert writes: Zone Link Parent ExtFlags MoreFlags Powers QuotedStr
  // TypedQuotas, version 1
  private static final int UNLOAD =
      1
          | FlatfileReader.V_ZONE
          | FlatfileReader.V_LINK
          | FlatfileReader.V_PARENT
          | FlatfileReader.V_XFLAGS
          | FlatfileReader.V_POWERS
          | FlatfileReader.V_3FLAGS
          | FlatfileReader.V_QUOTED
          | 0x00100000;

  private final List<String> warnings = new ArrayList<>();

  private Snapshot read(String text) {
    return FlatfileReader.read(text, warnings::add);
  }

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

  private static AttributeRecord value(ObjectRecord r, int attribute) {
    return r.attributes().stream().filter(a -> a.attribute() == attribute).findFirst().orElse(null);
  }

  @Test
  void readsObjectsAttributesLocksAndEncodedValues() {
    Snapshot s =
        read(
            lines(
                    "+T" + UNLOAD,
                    "+S2",
                    "+N258",
                    "-R1",
                    "+A256",
                    "\"1:MYATTR\"",
                    "+A257",
                    "\"PLAIN\"")
                + object(
                    0, "\"Say \\\"hi\\\" \\\\ there\"", "((1&(!(=2)))|MYATTR:a*)", 1, 5, 0, 0, 0)
                + lines(
                    ">256",
                    "\"\0011:4:secret\"",
                    ">257",
                    "\"\001-1:0:plain\"",
                    ">6",
                    "\"\001x\"",
                    ">999",
                    "\"nobody's\"",
                    ">253",
                    "\"internal\"",
                    "<")
                + object(1, "\"Wizard\"", "", 1, 1000, 0x13, 0x40000000 | 0x2, 0x80000000)
                + lines("<", "***END OF DUMP***"));
    assertEquals(List.of(256, 257), s.definitions().stream().map(d -> d.id()).toList());
    assertEquals(Set.of(AttributeFlag.ODARK), s.definitions().get(0).flags());
    // no flags given: C's vattr_flags
    assertEquals(Set.of(AttributeFlag.ODARK), s.definitions().get(1).flags());

    ObjectRecord limbo = s.objects().get(0);
    assertEquals("Say \"hi\" \\ there", limbo.name());
    assertEquals(ObjectType.ROOM, limbo.type());
    assertEquals(5, limbo.pennies());
    AttributeRecord lock = limbo.attributes().get(0);
    assertEquals(BuiltinAttributes.LOCK.id(), lock.attribute());
    assertEquals("(#1)&!=(#2)|MYATTR:a*", lock.text());
    AttributeRecord secret = value(limbo, 256);
    assertEquals("secret", secret.text());
    assertEquals(DbRef.of(1), secret.owner());
    assertEquals(Set.of(AttributeFlag.WIZARD), secret.flags());
    AttributeRecord plain = value(limbo, 257);
    assertEquals("plain", plain.text());
    assertNull(plain.owner());
    // a malformed prefix: atr_decode returns the value as it is
    assertEquals("\001x", value(limbo, BuiltinAttributes.DESC.id()).text());
    assertNull(value(limbo, 999));
    assertNull(value(limbo, 253));

    ObjectRecord wizard = s.objects().get(1);
    assertEquals(ObjectType.PLAYER, wizard.type());
    assertEquals(Set.of(Flag.WIZARD, Flag.ABODE, Flag.MARKER9), wizard.flags());
    assertEquals(Set.of(Power.QUOTA, Power.BUILDER), wizard.powers());
    assertEquals(List.of(), wizard.attributes());
    assertEquals(List.of("#0: value of undefined attribute 999 left out"), warnings);
  }

  @Test
  void attributeHeldNamesMoneyAndKeysAndUnquotedStrings() {
    int flags =
        1
            | FlatfileReader.V_ATRNAME
            | FlatfileReader.V_ATRKEY
            | FlatfileReader.V_ATRMONEY
            | FlatfileReader.V_XFLAGS;
    Snapshot s =
        read(
            lines(
                "+T" + flags,
                "!0",
                "-1", // location
                "-1", // contents
                "-1", // exits
                "-1", // next
                "1", // owner
                "1", // flags: a thing
                "0",
                ">43",
                "Box \"with\" quotes",
                ">25",
                "42",
                ">42",
                "(#1)",
                "<",
                "***END OF DUMP***"));
    ObjectRecord box = s.objects().get(0);
    assertEquals("Box \"with\" quotes", box.name());
    assertEquals(ObjectType.THING, box.type());
    assertEquals(42, box.pennies());
    assertEquals(
        List.of(BuiltinAttributes.LOCK.id()),
        box.attributes().stream().map(a -> a.attribute()).toList());
    assertEquals("(#1)", box.attributes().get(0).text());
    assertEquals(DbRef.NOTHING, box.zone());
    assertEquals(DbRef.NOTHING, box.parent());
    assertEquals(List.of(), warnings);
  }

  @Test
  void quotasWithoutTypedQuotasAreSpreadOverTheTypes() {
    int flags = 1 | FlatfileReader.V_ATRNAME | FlatfileReader.V_ATRKEY | FlatfileReader.V_ATRMONEY;
    Snapshot s =
        read(
            lines(
                "+T" + flags,
                "!0",
                "-1", // location
                "-1", // contents
                "-1", // exits
                "-1", // next
                "0", // owner
                "3", // flags: a player
                ">5",
                "Old",
                ">49",
                "7",
                "<",
                "***END OF DUMP***"));
    ObjectRecord old = s.objects().get(0);
    assertEquals("7 7 7 7 7", value(old, BuiltinAttributes.QUOTA.id()).text());
    assertEquals("0 0 0 0 0", value(old, BuiltinAttributes.RQUOTA.id()).text());
    assertEquals(List.of(), warnings);
  }

  @Test
  void otherFormatsAndDamageAreRefused() {
    assertThrows(
        FlatfileException.class,
        () -> read(lines("+T" + (1 | FlatfileReader.V_GDBM), "***END OF DUMP***")));
    assertThrows(FlatfileException.class, () -> read(lines("+V2", "***END OF DUMP***")));
    assertThrows(FlatfileException.class, () -> read(lines("+X1", "***END OF DUMP***")));
    assertThrows(FlatfileException.class, () -> read(lines("+T" + UNLOAD)));
    assertThrows(FlatfileException.class, () -> read(lines("+T" + UNLOAD, "*** END ***")));
    assertThrows(
        FlatfileException.class,
        () -> read(lines("+T" + UNLOAD) + object(0, "\"X\"", "(1&", 1, 0, 0, 0, 0)));
  }

  /**
   * The oracle's own database, flattened by its dbconvert (a jmush server loading this import gave
   * the same name, type, flags, owner, location, parent, zone, money, home, contents, exits, lock
   * and attributes -- values and flags -- for every object as the oracle did).
   */
  @Test
  void theOraclesDatabaseImportsWithoutWarningsAndLoads() throws IOException {
    String text;
    try (InputStream in = getClass().getResourceAsStream("oracle.flat")) {
      text = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
    }
    Snapshot s = read(text);
    assertEquals(List.of(), warnings);
    Database db = new Database();
    Snapshots.restore(db, s.definitions(), s.objects());
    MushObject wizard = db.get(1);
    assertEquals("Wizard", wizard.getName());
    assertTrue(wizard.hasFlag(Flag.WIZARD));
    assertTrue(!wizard.hasFlag(Flag.CONNECTED));
    assertEquals("Limbo", db.get(0).getName());
    assertTrue(
        s.objects().stream()
            .flatMap(r -> r.attributes().stream())
            .anyMatch(a -> a.attribute() == BuiltinAttributes.LOCK.id()));
  }

  @Test
  void theToolWritesADumpAndNeverOverwritesOne() throws IOException {
    Path flat = dir.resolve("netmush.flat");
    Files.writeString(
        flat,
        lines("+T" + UNLOAD)
            + object(0, "\"Limbo\"", "", 1, 0, 0, 0, 0)
            + lines("<", "***END OF DUMP***"),
        StandardCharsets.ISO_8859_1);
    Path dump = dir.resolve("data/jmush.db");
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    String[] args = {"import", flat.toString(), dump.toString()};
    assertEquals(0, FlatfileTool.run(args, new PrintStream(out), new PrintStream(err)));
    assertTrue(out.toString().startsWith("imported 1 objects"), out.toString());
    assertTrue(Files.exists(dump));
    assertEquals(1, FlatfileTool.run(args, new PrintStream(out), new PrintStream(err)));
    assertTrue(err.toString().contains("not overwriting"), err.toString());
    assertEquals(
        2, FlatfileTool.run(new String[] {"export"}, new PrintStream(out), new PrintStream(err)));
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
    Snapshot s = FlatfileReader.read(WORLD, comsys, warnings::add);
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
        rows(FlatfileReader.read(WORLD, v2, warnings::add), "channel"));
    String v4 =
        lines("+V4", "\"Chat\"", "1", "16", "0", "0", "0", "\"d\"", "\"header\"")
            + lines("", "-", "", "-", "2", "-", "<", "+V1", "*** END OF DUMP ***");
    assertEquals(
        List.of(Arrays.asList("Chat", 1L, 16L, 0L, 0L, 0L, "d", null, null, "(#2)")),
        rows(FlatfileReader.read(WORLD, v4, warnings::add), "channel"));
    assertEquals(List.of(), warnings);
    assertThrows(
        FlatfileException.class,
        () -> FlatfileReader.read(WORLD, lines("+V1", "+V1", "*** END OF DUMP ***"), w -> {}));
    assertThrows(FlatfileException.class, () -> FlatfileReader.read(WORLD, lines("Chat"), w -> {}));
    assertThrows(
        FlatfileException.class,
        () -> FlatfileReader.read(WORLD, lines("+V3", "\"Chat\"", "1"), w -> {}));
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
    String[] args = {"import", flat.toString(), dump.toString(), comsysDb.toString()};
    assertEquals(0, FlatfileTool.run(args, new PrintStream(out), new PrintStream(err)));
    assertTrue(out.toString().contains("with the comsys"), out.toString());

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
    Snapshot s = FlatfileReader.read(WORLD, null, MAIL_V5, warnings::add);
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
    Snapshot s = FlatfileReader.read(WORLD, null, v3, warnings::add);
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
        mailRows(FlatfileReader.read(WORLD, null, v1, warnings::add), "mail"));
    assertEquals(List.of(), warnings);
    assertThrows(
        FlatfileException.class, () -> FlatfileReader.read(WORLD, null, lines("+V9"), w -> {}));
    assertThrows(
        FlatfileException.class,
        () -> FlatfileReader.read(WORLD, null, lines("+V5", "1", "2", "1"), w -> {}));
  }

  /** The oracle's own mail.db, as it wrote it. */
  @Test
  void readsTheOraclesMail() throws IOException {
    String mail;
    try (InputStream in = getClass().getResourceAsStream("oracle-mail.db")) {
      mail = new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
    }
    Snapshot s = FlatfileReader.read(WORLD, null, mail, warnings::add);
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
    String[] args = {"import", flat.toString(), dump.toString(), "-", mailDb.toString()};
    assertEquals(0, FlatfileTool.run(args, new PrintStream(out), new PrintStream(err)));
    assertTrue(out.toString().contains("with the mail"), out.toString());
    assertTrue(!out.toString().contains("with the comsys"), out.toString());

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
}
