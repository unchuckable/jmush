package com.github.unchuckable.jmush.flatfile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.flatfile.api.FlatfileException;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.PatchAttributes;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.persist.AttributeRecord;
import com.github.unchuckable.jmush.persist.ObjectRecord;
import com.github.unchuckable.jmush.persist.Snapshot;
import com.github.unchuckable.jmush.persist.Snapshots;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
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

  /**
   * Production's patch attributes, numbered 231-233 in its flatfiles, are kept under jmush's ids;
   * jmush's ids themselves are no C numbers.
   */
  @Test
  void productionPatchAttributesAreReadByProductionsNumbers() {
    Snapshot s =
        read(
            lines("+T" + UNLOAD, "+S1", "+N1", "-R1")
                + object(0, "\"Hooks\"", "", 1, 0, 0, 0, 0)
                + lines(
                    ">231",
                    "\"\0011:0:[comsys(%0)]\"",
                    ">232",
                    "\"[before(%0)]\"",
                    ">233",
                    "\"[after(%0)]\"",
                    ">" + PatchAttributes.COMSYSHOOK.id(),
                    "\"not a C number\"",
                    "<",
                    "***END OF DUMP***"));
    ObjectRecord hooks = s.objects().get(0);
    assertEquals("[comsys(%0)]", value(hooks, PatchAttributes.COMSYSHOOK.id()).text());
    assertEquals(DbRef.of(1), value(hooks, PatchAttributes.COMSYSHOOK.id()).owner());
    assertEquals("[before(%0)]", value(hooks, PatchAttributes.MOVEBEFOREHOOK.id()).text());
    assertEquals("[after(%0)]", value(hooks, PatchAttributes.MOVEAFTERHOOK.id()).text());
    assertEquals(
        List.of(
            "#0: value of undefined attribute " + PatchAttributes.COMSYSHOOK.id() + " left out"),
        warnings);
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
}
