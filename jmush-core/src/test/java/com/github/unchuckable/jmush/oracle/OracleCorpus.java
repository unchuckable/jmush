package com.github.unchuckable.jmush.oracle;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Loads/saves a corpus of mushcode snippets and their recorded oracle output from a JSON file under
 * {@code src/test/resources/oracle/corpus/}. Read by {@link CompatibilityOracleTest} (from the
 * classpath, no oracle connection required) and written by {@link OracleFixtureRecorder} (from the
 * filesystem, after querying a live oracle).
 */
final class OracleCorpus {

  private static final Gson GSON =
      new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

  public static class Case {
    public String input;
    public String expected;

    /** The world player evaluating this case ({@code think}ing it); {@code null} means God (#1). */
    public String as;

    /**
     * A command case instead of an {@link #input}: command lines {@link #as} types, one after
     * another, in a world built for this case alone. Recorded as a transcript of what each world
     * player and God received ({@link OracleWorld#transcript}).
     */
    public List<String> commands;

    /** For a command case: an expression God {@code think}s afterwards, to show the state. */
    public String check;

    /** How the case shows in test names and messages. */
    public String describe() {
      return commands == null ? input : String.join(" ; ", commands);
    }
  }

  /** One corpus file: notes, an optional world, and the cases. */
  public static class CorpusFile {
    public String notes;

    /** Objects to set up before the cases, on both the oracle and jmush; may be {@code null}. */
    public World world;

    public List<Case> cases;
  }

  /**
   * A declarative test world (see {@link OracleWorld}): players and things by symbolic key, in
   * declaration order. Cases refer to them as {@code <<key>>}; {@code god} is #1.
   */
  public static class World {
    public Map<String, ObjectSpec> players;
    public Map<String, ObjectSpec> things;

    /** Rooms, made with {@code @dig} (after the players, before the things). */
    public Map<String, ObjectSpec> rooms;

    /**
     * Exits, made with {@code @open} in their {@code source} once everything else is placed and
     * homed; each is first in its source's exits list when made, so later ones come first.
     */
    public Map<String, ObjectSpec> exits;

    /**
     * Commands each world player types on the oracle when the world is set up and torn down, their
     * output ignored: they reset state a world player keeps outside the object database (e.g. a
     * module's {@code clearcom}). jmush builds every world fresh, so it runs nothing for them.
     */
    public List<String> playerReset;

    /** As {@link #playerReset}, typed by God before the players' (e.g. {@code @cdestroy}). */
    public List<String> godReset;

    /**
     * Commands typed once the world is built, on both sides, before each case, in order (what they
     * queue runs too); what anyone receives from them is discarded. For state the world can't
     * declare, such as a module's (channels to join).
     */
    public List<SetupCommand> setup;
  }

  /** One {@link World#setup} command. */
  public static class SetupCommand {
    /** Who types it: a world player's key, default God. */
    public String as;

    /** The command line, {@code <<key>>} placeholders allowed. */
    public String command;
  }

  public static class ObjectSpec {
    /** Key of the owning player, default {@code god}; ignored for players, who own themselves. */
    public String owner;

    /** Object flag names ({@code Flag} constants, e.g. {@code VISUAL}). */
    public List<String> flags;

    /** Key of the {@code @parent}. */
    public String parent;

    /**
     * A player's pennies, set on every reset ({@code give} by God); default {@link
     * OracleWorld#PLAYER_MONEY}. Only for players.
     */
    public Integer money;

    /**
     * Key of where a player or thing is ({@code @tel}); default: players in Limbo (#0), things in
     * God's inventory, where {@code create()} puts them.
     */
    public String location;

    /** Key of a player's or thing's home, or a room's dropto ({@code @link}); default Limbo. */
    public String home;

    /**
     * The object's name, default {@code JmushFixture_<key>}; not for players (whose oracle accounts
     * persist under fixed names). An exit's may list {@code ;} aliases; no commas (C's {@code
     * create()} argument).
     */
    public String name;

    /** Key of the room or thing an exit leads out of; required for exits, only for them. */
    public String source;

    /** Key of an exit's destination ({@code @link}); default unlinked. Only for exits. */
    public String destination;

    /**
     * Locks by C's lock-type name ({@code defaultlock}, {@code enterlock}, ...) to a key as typed
     * into {@code @lock} ({@code <<key>>} placeholders allowed), set by the object's owner last,
     * after every attribute: a key can only name user attributes that already exist.
     */
    public Map<String, String> locks;

    /**
     * Key of the zone object ({@code @chzone}, by God, right after ownership -- before any world
     * flag, which {@code @chzone} would otherwise strip).
     */
    public String zone;

    /** Applied in order; an empty text clears. */
    public List<AttributeSpec> attributes;
  }

  public static class AttributeSpec {
    public String name;

    /** The value; {@code <<key>>} placeholders in it become the world objects' dbrefs. */
    public String text;

    /** Instance flag names ({@code AttributeFlag} constants, e.g. {@code VISUAL}). */
    public List<String> flags;

    /** Key of the player who sets it, default the object's owner. */
    public String setBy;
  }

  private OracleCorpus() {}

  static CorpusFile loadFromClasspath(String resourceName) throws IOException {
    // a bare file name is core's corpus; a path from the classpath root names another directory
    String path = resourceName.startsWith("/") ? resourceName : "/oracle/corpus/" + resourceName;
    URL url = OracleCorpus.class.getResource(path);
    if (url == null) {
      throw new IOException("Corpus resource not found: " + resourceName);
    }
    try (InputStream in = url.openStream();
        Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
      return GSON.fromJson(reader, CorpusFile.class);
    }
  }

  static CorpusFile loadFromFile(Path path) throws IOException {
    try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
      return GSON.fromJson(reader, CorpusFile.class);
    }
  }

  /**
   * A classpath resource ({@code /oracle/...}) as a {@link Path}, whether the test classes are a
   * directory or a jar (whose file system is opened once and left open).
   */
  static Path classpathResource(String name) throws IOException {
    URL url = OracleCorpus.class.getResource(name);
    if (url == null) {
      throw new IOException("resource not found on the classpath: " + name);
    }
    try {
      URI uri = url.toURI();
      if (uri.getScheme().equals("jar")) {
        try {
          FileSystems.newFileSystem(uri, Map.of());
        } catch (FileSystemAlreadyExistsException e) {
          // opened by an earlier call
        }
      }
      return Path.of(uri);
    } catch (URISyntaxException e) {
      throw new IOException(e);
    }
  }

  static void save(Path path, CorpusFile corpus) throws IOException {
    try (Writer writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
      GSON.toJson(corpus, writer);
      writer.write("\n");
    }
  }
}
