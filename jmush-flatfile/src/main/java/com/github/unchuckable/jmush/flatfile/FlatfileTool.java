package com.github.unchuckable.jmush.flatfile;

import com.github.unchuckable.jmush.flatfile.api.ExportContext;
import com.github.unchuckable.jmush.flatfile.api.FlatfileException;
import com.github.unchuckable.jmush.flatfile.api.ModuleFileConverter;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.module.ModuleLoader;
import com.github.unchuckable.jmush.persist.Persistence;
import com.github.unchuckable.jmush.persist.Section;
import com.github.unchuckable.jmush.persist.SectionHandler;
import com.github.unchuckable.jmush.persist.Snapshot;
import com.github.unchuckable.jmush.persist.Snapshots;
import com.github.unchuckable.jmush.persist.SqliteStore;
import com.github.unchuckable.jmush.persist.TableRows;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceConfigurationError;

/**
 * The {@code jmush-flatfile} command. {@code import <flatfile> <jmush.db> [<module>=<file> ...]}
 * turns a TinyMUSH 3.0 flatfile (C's {@code db_unload}/{@code dbconvert <gdbm> x} output, read as
 * ISO-8859-1) and modules' C files ({@code comsys=comsys.db}, {@code mail=mail.db}, ...) into a new
 * jmush dump, which a server then loads as its {@code snapshot_database}. {@code export <jmush.db>
 * <flatfile> [<module>=<file> ...]} goes the other way ({@link FlatfileWriter}), for C's {@code
 * dbconvert ... i} to load. Modules' files go through their {@link ModuleFileConverter}s, found on
 * the class path and in the module directories {@code -m <directory>} options name, as the server
 * finds modules. It never overwrites a file.
 */
public final class FlatfileTool {

  private FlatfileTool() {}

  public static void main(String[] args) {
    System.exit(run(args, System.out, System.err));
  }

  /** The tool's arguments: module directories, the command and its paths, the module files. */
  private record Arguments(
      List<Path> moduleDirectories, String command, Path from, Path to, Map<String, Path> files) {}

  /** Runs one command line; the exit status (1 on failure, 2 for a usage error). */
  public static int run(String[] args, PrintStream out, PrintStream err) {
    Arguments a = parse(args);
    Map<String, ModuleFileConverter> converters;
    try {
      converters = converters(moduleDirectories(args), err);
    } catch (UncheckedIOException | ServiceConfigurationError e) {
      err.println("jmush-flatfile: " + e.getMessage());
      return 1;
    }
    if (a == null) {
      usage(err, converters);
      return 2;
    }
    for (String module : a.files().keySet()) {
      if (!converters.containsKey(module)) {
        err.println(
            "jmush-flatfile: no converter for module "
                + module
                + " (found: "
                + (converters.isEmpty() ? "none" : String.join(", ", converters.keySet()))
                + "; -m <directory> looks for module jars)");
        return 1;
      }
    }
    try {
      return a.command().equals("import")
          ? importFlatfile(a, converters, out, err)
          : exportDump(a, converters, out, err);
    } catch (IOException | FlatfileException | IllegalArgumentException e) {
      err.println("jmush-flatfile: " + e.getMessage());
      return 1;
    }
  }

  /** The leading {@code -m <directory>} options' directories. */
  private static List<Path> moduleDirectories(String[] args) {
    List<Path> directories = new ArrayList<>();
    for (int i = 0; i + 1 < args.length && args[i].equals("-m"); i += 2) {
      directories.add(Path.of(args[i + 1]));
    }
    return directories;
  }

  /** The arguments, {@code null} if they aren't a command. */
  private static Arguments parse(String[] args) {
    List<Path> directories = moduleDirectories(args);
    int i = 2 * directories.size();
    if (args.length - i < 3 || !(args[i].equals("import") || args[i].equals("export"))) {
      return null;
    }
    Map<String, Path> files = new LinkedHashMap<>();
    for (int j = i + 3; j < args.length; j++) {
      int eq = args[j].indexOf('=');
      if (eq <= 0 || eq == args[j].length() - 1) {
        return null;
      }
      if (files.put(args[j].substring(0, eq), Path.of(args[j].substring(eq + 1))) != null) {
        return null;
      }
    }
    return new Arguments(directories, args[i], Path.of(args[i + 1]), Path.of(args[i + 2]), files);
  }

  /** Every converter found, by module name; the first of a name wins, the others are reported. */
  private static Map<String, ModuleFileConverter> converters(
      List<Path> directories, PrintStream err) {
    Map<String, ModuleFileConverter> found = new LinkedHashMap<>();
    for (ModuleLoader.Found<ModuleFileConverter> f :
        ModuleLoader.scan(ModuleFileConverter.class, directories)) {
      ModuleFileConverter converter = f.provider().get();
      if (found.putIfAbsent(converter.name(), converter) != null) {
        err.println(
            "warning: another converter for module "
                + converter.name()
                + " in "
                + f.origin()
                + " (ignored)");
      }
    }
    return found;
  }

  private static void usage(PrintStream err, Map<String, ModuleFileConverter> converters) {
    err.println(
        "usage: jmush-flatfile [-m <module directory>]... import <TinyMUSH 3.0 flatfile>"
            + " <new jmush dump> [<module>=<its file>]...");
    err.println(
        "       jmush-flatfile [-m <module directory>]... export <jmush dump>"
            + " <new TinyMUSH 3.0 flatfile> [<module>=<its new file>]...");
    if (converters.isEmpty()) {
      err.println("no module files: no converters on the class path or in the module directories");
    } else {
      err.println("module files:");
      converters.values().forEach(c -> err.println("  " + c.name() + ": " + c.description()));
    }
  }

  private static int importFlatfile(
      Arguments a, Map<String, ModuleFileConverter> converters, PrintStream out, PrintStream err)
      throws IOException {
    Path dump = a.to();
    if (Files.exists(dump)) {
      err.println("jmush-flatfile: " + dump + " exists; not overwriting it");
      return 1;
    }
    Map<ModuleFileConverter, String> moduleFiles = new LinkedHashMap<>();
    for (Map.Entry<String, Path> e : a.files().entrySet()) {
      moduleFiles.put(
          converters.get(e.getKey()), Files.readString(e.getValue(), StandardCharsets.ISO_8859_1));
    }
    List<String> warnings = new ArrayList<>();
    Snapshot snapshot =
        FlatfileReader.read(
            Files.readString(a.from(), StandardCharsets.ISO_8859_1), moduleFiles, warnings::add);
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
    Persistence persistence = new Persistence(db, new SqliteStore(dump));
    for (Section section : snapshot.sections()) {
      // kept as read, for the module to load when the server starts
      persistence.attach(
          section.name(),
          new SectionHandler() {
            @Override
            public List<TableRows> save(Database database) {
              return section.tables();
            }

            @Override
            public void load(Database database, Section saved) {}
          });
    }
    if (!persistence.dump()) {
      return 1;
    }
    out.println(
        "imported "
            + snapshot.objects().size()
            + " objects and "
            + snapshot.definitions().size()
            + " attribute names into "
            + dump
            + (a.files().isEmpty() ? "" : ", with " + String.join(", ", a.files().keySet()))
            + (warnings.isEmpty() ? "" : " (" + warnings.size() + " warnings)"));
    return 0;
  }

  private static int exportDump(
      Arguments a, Map<String, ModuleFileConverter> converters, PrintStream out, PrintStream err)
      throws IOException {
    Path dump = a.from();
    List<Path> targets = new ArrayList<>(List.of(a.to()));
    targets.addAll(a.files().values());
    for (Path target : targets) {
      if (Files.exists(target)) {
        err.println("jmush-flatfile: " + target + " exists; not overwriting it");
        return 1;
      }
    }
    if (!Files.exists(dump)) {
      err.println("jmush-flatfile: no dump " + dump);
      return 1;
    }
    Snapshot snapshot =
        new SqliteStore(dump)
            .load()
            .orElseThrow(() -> new IllegalArgumentException(dump + " holds no dump"));
    Map<String, Section> sections = new LinkedHashMap<>();
    snapshot.sections().forEach(s -> sections.put(s.name(), s));
    for (String module : a.files().keySet()) {
      if (!sections.containsKey(module)) {
        err.println("jmush-flatfile: the dump has no " + module + " section");
        return 1;
      }
    }
    Database db = new Database();
    Snapshots.restore(db, snapshot.definitions(), snapshot.objects());
    List<String> warnings = new ArrayList<>();
    ExportContext context = new ExportContext(db, warnings::add);
    // everything converted before anything is written
    Map<Path, String> texts = new LinkedHashMap<>();
    texts.put(a.to(), FlatfileWriter.write(db));
    for (Map.Entry<String, Path> e : a.files().entrySet()) {
      texts.put(e.getValue(), converters.get(e.getKey()).write(sections.get(e.getKey()), context));
    }
    for (Map.Entry<Path, String> e : texts.entrySet()) {
      writeNew(e.getKey(), e.getValue());
    }
    for (String warning : warnings) {
      err.println("warning: " + warning);
    }
    for (String section : sections.keySet()) {
      if (!a.files().containsKey(section)) {
        err.println(
            "note: the dump's "
                + section
                + " section isn't exported"
                + (converters.containsKey(section)
                    ? " (" + section + "=<file> exports it)"
                    : " (no converter for it found)"));
      }
    }
    StringBuilder modules = new StringBuilder();
    a.files()
        .forEach((module, file) -> modules.append(", ").append(module).append(" to ").append(file));
    out.println(
        "exported "
            + snapshot.objects().size()
            + " objects to "
            + a.to()
            + modules
            + (warnings.isEmpty() ? "" : " (" + warnings.size() + " warnings)"));
    return 0;
  }

  /** A new file (never an existing one), as ISO-8859-1. */
  private static void writeNew(Path file, String text) throws IOException {
    Path parent = file.toAbsolutePath().getParent();
    if (parent != null) {
      Files.createDirectories(parent);
    }
    Files.writeString(file, text, StandardCharsets.ISO_8859_1, StandardOpenOption.CREATE_NEW);
  }
}
