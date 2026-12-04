package com.github.unchuckable.jmush.module;

import com.github.unchuckable.jmush.config.MushConfig;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Finds modules and picks the ones a config enables. Modules come from the class path (for tests
 * and development) and from the jars in the game's module directory ({@code module_directory}),
 * each jar in a class loader of its own whose parent is jmush's: a module sees jmush and its own
 * jar, not other modules. Jars are scanned in file-name order, so which of two same-named modules
 * wins is deterministic (the class path's first, then the first jar's); the losers are reported.
 * Class loaders stay open for the server's lifetime.
 */
public final class ModuleLoader {

  private ModuleLoader() {}

  /**
   * The modules {@code config}'s {@code module} lines name, in their order, freshly made for one
   * game; names nothing provides are reported on the config ({@code MODULE_PROBLEM}).
   */
  public static List<MushModule> enabled(MushConfig config, Path gameDirectory) {
    Map<String, Supplier<MushModule>> available = discover(config, gameDirectory);
    List<MushModule> enabled = new ArrayList<>();
    for (String name : config.modules()) {
      Supplier<MushModule> module = available.get(name);
      if (module == null) {
        problem(
            config,
            name,
            name
                + ": no such module (not on the class path nor in "
                + config.moduleDirectory()
                + ")");
      } else {
        enabled.add(module.get());
      }
    }
    return enabled;
  }

  /** Every module found, by name. */
  static Map<String, Supplier<MushModule>> discover(MushConfig config, Path gameDirectory) {
    Map<String, Supplier<MushModule>> found = new LinkedHashMap<>();
    ClassLoader jmush = MushModule.class.getClassLoader();
    for (ServiceLoader.Provider<MushModule> provider :
        ServiceLoader.load(MushModule.class, jmush).stream().toList()) {
      add(config, found, provider, "the class path");
    }
    Path directory = gameDirectory.resolve(config.moduleDirectory());
    if (!Files.isDirectory(directory)) {
      return found;
    }
    List<Path> jars;
    try (Stream<Path> files = Files.list(directory)) {
      jars = files.filter(p -> p.getFileName().toString().endsWith(".jar")).sorted().toList();
    } catch (IOException e) {
      throw new UncheckedIOException("can't list module directory " + directory, e);
    }
    for (Path jar : jars) {
      URLClassLoader loader =
          new URLClassLoader(jar.getFileName().toString(), new URL[] {url(jar)}, jmush);
      for (ServiceLoader.Provider<MushModule> provider :
          ServiceLoader.load(MushModule.class, loader).stream().toList()) {
        if (provider.type().getClassLoader() == loader) { // not the parent's again
          add(config, found, provider, jar.toString());
        }
      }
    }
    return found;
  }

  private static void add(
      MushConfig config,
      Map<String, Supplier<MushModule>> found,
      ServiceLoader.Provider<MushModule> provider,
      String origin) {
    String name = provider.get().name();
    if (found.putIfAbsent(name, provider) != null) {
      problem(config, name, name + ": another module of this name in " + origin + " (ignored)");
    }
  }

  private static URL url(Path jar) {
    try {
      return jar.toUri().toURL();
    } catch (MalformedURLException e) {
      throw new IllegalArgumentException(jar.toString(), e);
    }
  }

  private static void problem(MushConfig config, String name, String detail) {
    config.report(
        MushConfig.Diagnostic.builder()
            .kind(MushConfig.Diagnostic.Kind.MODULE_PROBLEM)
            .directive("module")
            .detail(detail)
            .source(config.moduleSource(name).orElse(null))
            .build());
  }
}
