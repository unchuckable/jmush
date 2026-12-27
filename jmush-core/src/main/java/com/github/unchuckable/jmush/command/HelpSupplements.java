package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.module.Modules;
import com.github.unchuckable.jmush.module.MushModule;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Help (jmush-only) for what jmush has beyond TinyMUSH 3.0, added to the game's {@code help} and
 * {@code wizhelp} files ({@link HelpFile}: the game's own topics win): the core's, that of each
 * production patch that is on, and that of each installed module ({@link MushModule#help}). Two
 * topics are made up from what this game runs: {@code modules} and {@code patches}.
 *
 * <p>The texts are resources in the format of the help files: {@code help/<command>.txt}, and
 * {@code help/patch/<directive>.<command>.txt} for a patch.
 */
public final class HelpSupplements {

  /** None: the help files as they are. */
  public static final HelpSupplements NONE = new HelpSupplements(null, List.of());

  private static final int COLUMNS = 3;

  private final Modules modules;
  private final List<ProductionPatch> patches;

  private HelpSupplements(Modules modules, List<ProductionPatch> patches) {
    this.modules = modules;
    this.patches = patches;
  }

  /** The help of a game with {@code config}'s patches and {@code modules}. */
  public static HelpSupplements of(MushConfig config, Modules modules) {
    List<ProductionPatch> patches = new ArrayList<>();
    for (ProductionPatch patch : ProductionPatch.values()) {
      if (config.patchEnabled(patch)) {
        patches.add(patch);
      }
    }
    return new HelpSupplements(modules, patches);
  }

  /**
   * The texts to add to {@code own}, the game's file for {@code command}: an earlier one's topic
   * wins over a later one's.
   */
  List<String> texts(String command, HelpFile own) {
    if (modules == null || !(command.equals("help") || command.equals("wizhelp"))) {
      return List.of();
    }
    Map<String, String> ofPatches = new LinkedHashMap<>();
    for (ProductionPatch patch : patches) {
      put(ofPatches, patch.directive(), patchHelp(patch, command));
    }
    Map<String, String> ofModules = new LinkedHashMap<>();
    for (MushModule module : modules.installed()) {
      put(ofModules, module.name(), module.help(command));
    }
    List<String> texts = new ArrayList<>();
    String core = resource("help/" + command + ".txt");
    if (core != null) {
      texts.add(core);
    }
    texts.add(modulesTopic(command, own, ofModules));
    texts.add(patchesTopic(command, ofPatches.values()));
    texts.addAll(ofPatches.values());
    texts.addAll(ofModules.values());
    return texts;
  }

  private static void put(Map<String, String> texts, String name, String text) {
    if (text != null) {
      texts.put(name, text);
    }
  }

  /** {@code patch}'s text for {@code command}, or {@code null}. */
  static String patchHelp(ProductionPatch patch, String command) {
    return resource("help/patch/" + patch.directive() + "." + command + ".txt");
  }

  static String resource(String name) {
    try (InputStream in = HelpSupplements.class.getResourceAsStream(name)) {
      return in == null ? null : new String(in.readAllBytes(), StandardCharsets.ISO_8859_1);
    } catch (IOException e) {
      throw new UncheckedIOException("can't read " + name, e);
    }
  }

  /** The installed modules, each with the topic to start at. */
  private String modulesTopic(String command, HelpFile own, Map<String, String> texts) {
    StringBuilder topic = new StringBuilder("& modules\n");
    if (modules.installed().isEmpty()) {
      return topic.append("  This game runs no modules.\n \n").toString();
    }
    topic.append("  Modules are optional parts of the server. This game runs:\n \n");
    for (MushModule module : modules.installed()) {
      String start = startingTopic(module.name(), own, texts.get(module.name()));
      topic.append(
          start == null
              ? "    " + module.name() + "\n"
              : String.format("    %-14s see '%s %s'\n", module.name(), command, start));
    }
    return topic.append(" \n").toString();
  }

  /** The first topic of a module's own help, else the game's topic for its name, or null. */
  private static String startingTopic(String module, HelpFile own, String text) {
    String first = text == null ? null : HelpFile.of(text).firstTopic();
    if (first != null) {
      return first;
    }
    for (String name : List.of(module, "@" + module)) {
      if (own.topics().contains(name)) {
        return name;
      }
    }
    return null;
  }

  /** The topics of the patches that are on. */
  private static String patchesTopic(String command, Collection<String> texts) {
    List<String> topics = new ArrayList<>();
    for (String text : texts) {
      topics.addAll(HelpFile.of(text).topics());
    }
    StringBuilder result = new StringBuilder("& patches\n");
    if (topics.isEmpty()) {
      return result
          .append("  This game has none of the local additions to TinyMUSH 3.0 switched on that\n")
          .append("  '" + command + "' describes.\n \n")
          .toString();
    }
    topics.sort(null);
    result.append(
        "  This game has these additions to TinyMUSH 3.0 switched on. Each has a topic\n");
    result.append("  of its own in '" + command + "':\n \n");
    for (int i = 0; i < topics.size(); i += COLUMNS) {
      StringBuilder line = new StringBuilder("   ");
      for (String name : topics.subList(i, Math.min(i + COLUMNS, topics.size()))) {
        line.append(' ').append(String.format("%-22s", name));
      }
      result.append(line.toString().stripTrailing()).append('\n');
    }
    return result.append(" \n").toString();
  }
}
