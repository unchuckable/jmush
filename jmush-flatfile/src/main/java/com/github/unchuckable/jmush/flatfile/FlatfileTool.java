package com.github.unchuckable.jmush.flatfile;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.persist.Persistence;
import com.github.unchuckable.jmush.persist.Snapshot;
import com.github.unchuckable.jmush.persist.Snapshots;
import com.github.unchuckable.jmush.persist.SqliteStore;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The {@code jmush-flatfile} command: {@code import <flatfile> <jmush.db>} turns a TinyMUSH 3.0
 * flatfile (C's {@code db_unload}/{@code dbconvert <gdbm> x} output, read as ISO-8859-1) into a new
 * jmush dump, which a server then loads as its {@code snapshot_database}. It never overwrites an
 * existing dump.
 */
public final class FlatfileTool {

  private FlatfileTool() {}

  public static void main(String[] args) {
    System.exit(run(args, System.out, System.err));
  }

  /** Runs one command; the exit status. */
  static int run(String[] args, PrintStream out, PrintStream err) {
    if (args.length == 3 && args[0].equals("import")) {
      try {
        return importFlatfile(Path.of(args[1]), Path.of(args[2]), out, err);
      } catch (IOException | FlatfileException | IllegalArgumentException e) {
        err.println("jmush-flatfile: " + e.getMessage());
        return 1;
      }
    }
    err.println("usage: jmush-flatfile import <TinyMUSH 3.0 flatfile> <new jmush dump>");
    return 2;
  }

  private static int importFlatfile(Path flatfile, Path dump, PrintStream out, PrintStream err)
      throws IOException {
    if (Files.exists(dump)) {
      err.println("jmush-flatfile: " + dump + " exists; not overwriting it");
      return 1;
    }
    List<String> warnings = new ArrayList<>();
    Snapshot snapshot =
        FlatfileReader.read(Files.readString(flatfile, StandardCharsets.ISO_8859_1), warnings::add);
    for (String warning : warnings) {
      err.println("warning: " + warning);
    }
    // through the model, so the dump is one the server can load
    Database db = new Database();
    Snapshots.restore(db, snapshot.definitions(), snapshot.objects());
    Path parent = dump.toAbsolutePath().getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    if (!new Persistence(db, new SqliteStore(dump)).dump()) {
      return 1;
    }
    out.println(
        "imported "
            + snapshot.objects().size()
            + " objects and "
            + snapshot.definitions().size()
            + " attribute names into "
            + dump
            + (warnings.isEmpty() ? "" : " (" + warnings.size() + " warnings)"));
    return 0;
  }
}
