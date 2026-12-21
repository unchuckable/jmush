package com.github.unchuckable.jmush.flatfile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.PatchAttributes;
import com.github.unchuckable.jmush.model.Players;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FlatfileWriterTest {

  private static String resource(String name) throws IOException {
    try (InputStream in = FlatfileWriterTest.class.getResourceAsStream(name)) {
      return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
    }
  }

  private static Database load(String flatfile) {
    List<String> warnings = new ArrayList<>();
    Snapshot s = FlatfileReader.read(flatfile, warnings::add);
    assertEquals(List.of(), warnings);
    Database db = new Database();
    Snapshots.restore(db, s.definitions(), s.objects());
    return db;
  }

  /**
   * The oracle's own database comes back out as its dbconvert wrote it, but for the two header
   * numbers jmush doesn't keep.
   */
  @Test
  void theOraclesDatabaseRoundTrips() throws IOException {
    String original = resource("oracle.flat");
    String written = FlatfileWriter.write(load(original));
    assertEquals(withoutUnkept(original), withoutUnkept(written));
  }

  private static String lines(String... lines) {
    return String.join("\n", lines) + "\n";
  }

  /** Limbo, Wizard (#1), Alice (#2) and Alice's box (#3), as the writer writes them. */
  private static String world() {
    Database db = new Database();
    Players.makeMinimal(db);
    MushObject alice = Players.create(db, "Alice", "secret", false, m -> {});
    MushObject box = new MushObject().setName("Box").setOwner(alice.getDbRef());
    db.add(box.setDbRef(DbRef.of(db.top())));
    return FlatfileWriter.write(db);
  }

  /** Locks of every kind, and values with owners and flags, come out as C writes them. */
  @Test
  void locksAndEncodedValues() {
    String text =
        world()
            .replace("+N256\n", "+N258\n")
            .replace("-R0\n", "-R0\n+A256\n\"0:FOO\"\n+A257\n\"1:BAR\"\n");
    // Box (#3): a lock with every operator, an attr/value key, and two encoded values
    String box = text.substring(text.indexOf("!3\n"));
    String lock = "((=1)|((+2)&((@3)|(($2)|((!1)&(FOO:x*|BAR/1\n))))))";
    String newBox =
        box.replace("\n\n2\n", "\n" + lock + "\n2\n")
            .replace("<\n***", ">256\n\"\u00012:1:hidden\"\n>257\n\"\u00011:0:given\"\n<\n***");
    String flat = text.replace(box, newBox);
    List<String> warnings = new ArrayList<>();
    Snapshot s = FlatfileReader.read(flat, warnings::add);
    assertEquals(List.of(), warnings);
    Database db = new Database();
    Snapshots.restore(db, s.definitions(), s.objects());
    assertEquals(flat, FlatfileWriter.write(db));
  }

  /** Production's patch attributes go out under its numbers for them, and come back. */
  @Test
  void productionPatchAttributesRoundTrip() {
    String text = world();
    String box = text.substring(text.indexOf("!3\n"));
    String newBox =
        box.replace(
            "<\n***", ">231\n\"[comsys(%0)]\"\n>232\n\"[before]\"\n>233\n\"[after]\"\n<\n***");
    String flat = text.replace(box, newBox);
    Database db = load(flat);
    MushObject hooks = db.get(DbRef.of(3));
    assertEquals("[before]", hooks.getAttribute(PatchAttributes.MOVEBEFOREHOOK).text());
    assertEquals(flat, FlatfileWriter.write(db));
  }

  private static final String NOTES = "first note\nsecond note\n";

  /**
   * The tool imports and exports module files through the converters it finds (here the test class
   * path's {@link NotesFileConverter}), and never overwrites a file.
   */
  @Test
  void theToolExportsWhatItImported(@TempDir Path dir) throws IOException {
    Path flat = dir.resolve("in.flat");
    Path notes = dir.resolve("in.notes");
    // once: players get their Last from the clock, which may tick between two worlds
    String world = world();
    Files.writeString(flat, world, StandardCharsets.ISO_8859_1);
    Files.writeString(notes, NOTES, StandardCharsets.ISO_8859_1);
    Path dump = dir.resolve("jmush.db");
    PrintStream quiet = new PrintStream(new ByteArrayOutputStream());
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    String[] in = {"import", flat.toString(), dump.toString(), "notes=" + notes};
    assertEquals(0, FlatfileTool.run(in, new PrintStream(out), quiet));
    assertTrue(out.toString().contains(", with notes"), out.toString());
    Path outFlat = dir.resolve("out/netmush.flat");
    Path outNotes = dir.resolve("out/notes");
    String[] export = {"export", dump.toString(), outFlat.toString(), "notes=" + outNotes};
    out.reset();
    assertEquals(0, FlatfileTool.run(export, new PrintStream(out), quiet));
    assertTrue(out.toString().startsWith("exported 4 objects"), out.toString());
    assertEquals(world, Files.readString(outFlat, StandardCharsets.ISO_8859_1));
    assertEquals(NOTES, Files.readString(outNotes, StandardCharsets.ISO_8859_1));
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    assertEquals(1, FlatfileTool.run(export, quiet, new PrintStream(err)));
    assertTrue(err.toString().contains("not overwriting"), err.toString());
    // only the flatfile: the section not asked for is mentioned
    Path onlyFlat = dir.resolve("only.flat");
    String[] plain = {"export", dump.toString(), onlyFlat.toString()};
    err.reset();
    assertEquals(0, FlatfileTool.run(plain, quiet, new PrintStream(err)));
    assertTrue(Files.exists(onlyFlat));
    assertTrue(
        err.toString()
            .contains("the dump's notes section isn't exported (notes=<file> exports it)"),
        err.toString());
  }

  @Test
  void theToolRefusesModulesWithoutConvertersAndListsTheOnesItHas(@TempDir Path dir)
      throws IOException {
    Path flat = dir.resolve("in.flat");
    Files.writeString(flat, world(), StandardCharsets.ISO_8859_1);
    PrintStream quiet = new PrintStream(new ByteArrayOutputStream());
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    String[] unknown = {
      "-m",
      dir.resolve("no such directory").toString(),
      "import",
      flat.toString(),
      dir.resolve("jmush.db").toString(),
      "bboard=" + flat
    };
    assertEquals(1, FlatfileTool.run(unknown, quiet, new PrintStream(err)));
    assertTrue(
        err.toString().contains("no converter for module bboard (found: notes"), err.toString());
    assertTrue(!Files.exists(dir.resolve("jmush.db")));
    err.reset();
    String[] malformed = {"import", flat.toString(), dir.resolve("jmush.db").toString(), "notes"};
    assertEquals(2, FlatfileTool.run(malformed, quiet, new PrintStream(err)));
    assertTrue(err.toString().contains("  notes: test notes, one line each"), err.toString());
    // a section the dump doesn't have
    String[] in = {"import", flat.toString(), dir.resolve("jmush.db").toString()};
    assertEquals(0, FlatfileTool.run(in, quiet, quiet));
    err.reset();
    String[] export = {
      "export",
      dir.resolve("jmush.db").toString(),
      dir.resolve("out.flat").toString(),
      "notes=" + dir.resolve("out.notes")
    };
    assertEquals(1, FlatfileTool.run(export, quiet, new PrintStream(err)));
    assertTrue(err.toString().contains("the dump has no notes section"), err.toString());
    assertTrue(!Files.exists(dir.resolve("out.flat")));
  }

  private static String withoutUnkept(String flatfile) {
    return flatfile.replaceFirst("\\n\\+N\\d+\\n", "\n+N\n").replaceFirst("\\n-R\\d+\\n", "\n-R\n");
  }
}
