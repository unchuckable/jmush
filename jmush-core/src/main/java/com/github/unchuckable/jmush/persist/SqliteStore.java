package com.github.unchuckable.jmush.persist;

import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A {@link Store} in an SQLite file. A save never touches the current file: it copies it ({@code
 * VACUUM INTO}, which also compacts) to {@code <file>.new}, applies the changes there -- or, for a
 * fresh dump, writes everything into a new file --, syncs it to disk, keeps the current file as
 * {@code <file>.prev} and renames the new one over it, atomically.
 *
 * <p>Enum values (types, flags, powers, attribute flags) are stored by their Java names; the {@code
 * meta} table's {@code format} says which layout a file has.
 */
public final class SqliteStore implements Store {

  /** The layout this class writes, in {@code meta}'s {@code format}. */
  public static final int FORMAT = 1;

  private static final String APPLICATION = "jmush";

  private static final String[] SCHEMA = {
    "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
    "CREATE TABLE attribute_definition (id INTEGER PRIMARY KEY, name TEXT NOT NULL,"
        + " flags TEXT NOT NULL)",
    "CREATE TABLE object (dbref INTEGER PRIMARY KEY, name TEXT NOT NULL, type TEXT NOT NULL,"
        + " owner INTEGER NOT NULL, parent INTEGER NOT NULL, zone INTEGER NOT NULL,"
        + " location INTEGER NOT NULL, contents INTEGER NOT NULL, exits INTEGER NOT NULL,"
        + " next INTEGER NOT NULL, link INTEGER NOT NULL, pennies INTEGER NOT NULL,"
        + " flags TEXT NOT NULL, powers TEXT NOT NULL)",
    "CREATE TABLE attribute (dbref INTEGER NOT NULL, position INTEGER NOT NULL,"
        + " attribute INTEGER NOT NULL, owner INTEGER, flags TEXT NOT NULL, text TEXT NOT NULL,"
        + " PRIMARY KEY (dbref, position))",
    "CREATE TABLE section_row (section TEXT NOT NULL, position INTEGER NOT NULL,"
        + " data TEXT NOT NULL, PRIMARY KEY (section, position))",
  };

  private final Path file;

  public SqliteStore(Path file) {
    this.file = file.toAbsolutePath();
  }

  /** The dump file. */
  public Path file() {
    return file;
  }

  private Path sibling(String suffix) {
    return file.resolveSibling(file.getFileName() + suffix);
  }

  private static Connection open(Path path) throws SQLException {
    return DriverManager.getConnection("jdbc:sqlite:" + path);
  }

  // --- loading ---

  @Override
  public Optional<Snapshot> load() throws IOException {
    if (!Files.exists(file)) {
      return Optional.empty();
    }
    try (Connection c = open(file)) {
      Map<String, String> meta = new HashMap<>();
      try (Statement s = c.createStatement();
          ResultSet rs = s.executeQuery("SELECT key, value FROM meta")) {
        while (rs.next()) {
          meta.put(rs.getString(1), rs.getString(2));
        }
      }
      if (!APPLICATION.equals(meta.get("application"))) {
        throw new IOException(file + " is not a jmush dump");
      }
      if (!String.valueOf(FORMAT).equals(meta.get("format"))) {
        throw new IOException(file + " has dump format " + meta.get("format") + ", not " + FORMAT);
      }
      return Optional.of(new Snapshot(readDefinitions(c), readObjects(c), readSections(c)));
    } catch (SQLException | IllegalArgumentException e) {
      throw new IOException("can't read " + file + ": " + e.getMessage(), e);
    }
  }

  private static List<DefinitionRecord> readDefinitions(Connection c) throws SQLException {
    List<DefinitionRecord> definitions = new ArrayList<>();
    try (Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery("SELECT id, name, flags FROM attribute_definition ORDER BY id")) {
      while (rs.next()) {
        definitions.add(
            new DefinitionRecord(
                rs.getInt(1), rs.getString(2), names(AttributeFlag.class, rs.getString(3))));
      }
    }
    return definitions;
  }

  private static List<ObjectRecord> readObjects(Connection c) throws SQLException {
    Map<Integer, List<AttributeRecord>> attributes = new HashMap<>();
    try (Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT dbref, attribute, owner, flags, text FROM attribute"
                    + " ORDER BY dbref, position")) {
      while (rs.next()) {
        int owner = rs.getInt(3);
        DbRef ownerRef = rs.wasNull() ? null : DbRef.of(owner);
        attributes
            .computeIfAbsent(rs.getInt(1), k -> new ArrayList<>())
            .add(
                new AttributeRecord(
                    rs.getInt(2),
                    rs.getString(5),
                    ownerRef,
                    names(AttributeFlag.class, rs.getString(4))));
      }
    }
    List<ObjectRecord> objects = new ArrayList<>();
    try (Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT dbref, name, type, owner, parent, zone, location, contents, exits, next,"
                    + " link, pennies, flags, powers FROM object ORDER BY dbref")) {
      while (rs.next()) {
        int dbref = rs.getInt(1);
        objects.add(
            ObjectRecord.builder()
                .dbRef(DbRef.of(dbref))
                .name(rs.getString(2))
                .type(ObjectType.valueOf(rs.getString(3)))
                .owner(DbRef.of(rs.getInt(4)))
                .parent(DbRef.of(rs.getInt(5)))
                .zone(DbRef.of(rs.getInt(6)))
                .location(DbRef.of(rs.getInt(7)))
                .contents(DbRef.of(rs.getInt(8)))
                .exits(DbRef.of(rs.getInt(9)))
                .next(DbRef.of(rs.getInt(10)))
                .link(DbRef.of(rs.getInt(11)))
                .pennies(rs.getInt(12))
                .flags(names(Flag.class, rs.getString(13)))
                .powers(names(Power.class, rs.getString(14)))
                .attributes(attributes.getOrDefault(dbref, List.of()))
                .build());
      }
    }
    return objects;
  }

  private static List<Section> readSections(Connection c) throws SQLException {
    Map<String, List<List<String>>> rows = new java.util.LinkedHashMap<>();
    try (Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery("SELECT section, data FROM section_row ORDER BY section, position")) {
      while (rs.next()) {
        rows.computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
            .add(decodeRow(rs.getString(2)));
      }
    }
    List<Section> sections = new ArrayList<>();
    for (Map.Entry<String, List<List<String>>> e : rows.entrySet()) {
      sections.add(new Section(e.getKey(), e.getValue()));
    }
    return sections;
  }

  // --- saving ---

  @Override
  public void save(Changes changes) throws IOException {
    Path next = sibling(".new");
    Files.deleteIfExists(next);
    Files.deleteIfExists(sibling(".new-journal"));
    try {
      boolean full = changes.fresh() || !Files.exists(file);
      if (!full) {
        try (Connection c = open(file);
            PreparedStatement s = c.prepareStatement("VACUUM INTO ?")) {
          s.setString(1, next.toString());
          s.execute();
        }
      }
      try (Connection c = open(next)) {
        try (Statement s = c.createStatement()) {
          // a scratch file until it's synced and renamed: no journal needed
          s.execute("PRAGMA journal_mode = OFF");
          s.execute("PRAGMA synchronous = OFF");
        }
        c.setAutoCommit(false);
        if (full) {
          Snapshot all = changes.full().get();
          try (Statement s = c.createStatement()) {
            for (String statement : SCHEMA) {
              s.execute(statement);
            }
          }
          writeMeta(c);
          writeDefinitions(c, all.definitions());
          writeObjects(c, all.objects());
          writeSections(c, all.sections());
        } else {
          writeDefinitions(c, changes.definitions());
          writeObjects(c, changes.objects());
          writeSections(c, changes.sections());
        }
        c.commit();
      }
    } catch (SQLException e) {
      Files.deleteIfExists(next);
      throw new IOException("can't write " + next + ": " + e.getMessage(), e);
    }
    try (FileChannel channel = FileChannel.open(next, StandardOpenOption.WRITE)) {
      channel.force(true);
    }
    switchTo(next);
  }

  /** Keeps the current dump as {@code .prev} and renames {@code next} over it, atomically. */
  private void switchTo(Path next) throws IOException {
    if (Files.exists(file)) {
      Path previous = sibling(".prev");
      Files.deleteIfExists(previous);
      try {
        Files.createLink(previous, file);
      } catch (UnsupportedOperationException | FileSystemException e) {
        Files.copy(file, previous);
      }
    }
    try {
      Files.move(next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } catch (AtomicMoveNotSupportedException e) {
      Files.move(next, file, StandardCopyOption.REPLACE_EXISTING);
    }
    // the rename itself, durably (where directories can be synced)
    try (FileChannel dir = FileChannel.open(file.getParent(), StandardOpenOption.READ)) {
      dir.force(true);
    } catch (IOException e) {
      // not supported on this platform
    }
  }

  private static void writeMeta(Connection c) throws SQLException {
    try (PreparedStatement s = c.prepareStatement("INSERT INTO meta (key, value) VALUES (?, ?)")) {
      for (String[] kv :
          new String[][] {{"application", APPLICATION}, {"format", String.valueOf(FORMAT)}}) {
        s.setString(1, kv[0]);
        s.setString(2, kv[1]);
        s.addBatch();
      }
      s.executeBatch();
    }
  }

  private static void writeDefinitions(Connection c, List<DefinitionRecord> definitions)
      throws SQLException {
    try (Statement s = c.createStatement()) {
      s.execute("DELETE FROM attribute_definition");
    }
    try (PreparedStatement s =
        c.prepareStatement("INSERT INTO attribute_definition (id, name, flags) VALUES (?, ?, ?)")) {
      for (DefinitionRecord d : definitions) {
        s.setInt(1, d.id());
        s.setString(2, d.name());
        s.setString(3, join(d.flags()));
        s.addBatch();
      }
      s.executeBatch();
    }
  }

  private static void writeObjects(Connection c, List<ObjectRecord> objects) throws SQLException {
    try (PreparedStatement object =
            c.prepareStatement(
                "INSERT OR REPLACE INTO object (dbref, name, type, owner, parent, zone, location,"
                    + " contents, exits, next, link, pennies, flags, powers)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)");
        PreparedStatement clear = c.prepareStatement("DELETE FROM attribute WHERE dbref = ?");
        PreparedStatement attribute =
            c.prepareStatement(
                "INSERT INTO attribute (dbref, position, attribute, owner, flags, text)"
                    + " VALUES (?, ?, ?, ?, ?, ?)")) {
      for (ObjectRecord r : objects) {
        int dbref = r.dbRef().number();
        object.setInt(1, dbref);
        object.setString(2, r.name());
        object.setString(3, r.type().name());
        object.setInt(4, r.owner().number());
        object.setInt(5, r.parent().number());
        object.setInt(6, r.zone().number());
        object.setInt(7, r.location().number());
        object.setInt(8, r.contents().number());
        object.setInt(9, r.exits().number());
        object.setInt(10, r.next().number());
        object.setInt(11, r.link().number());
        object.setInt(12, r.pennies());
        object.setString(13, join(r.flags()));
        object.setString(14, join(r.powers()));
        object.addBatch();
        clear.setInt(1, dbref);
        clear.addBatch();
        int position = 0;
        for (AttributeRecord a : r.attributes()) {
          attribute.setInt(1, dbref);
          attribute.setInt(2, position++);
          attribute.setInt(3, a.attribute());
          if (a.owner() == null) {
            attribute.setNull(4, Types.INTEGER);
          } else {
            attribute.setInt(4, a.owner().number());
          }
          attribute.setString(5, join(a.flags()));
          attribute.setString(6, a.text());
          attribute.addBatch();
        }
      }
      object.executeBatch();
      clear.executeBatch();
      attribute.executeBatch();
    }
  }

  private static void writeSections(Connection c, List<Section> sections) throws SQLException {
    try (Statement s = c.createStatement()) {
      s.execute("DELETE FROM section_row");
    }
    try (PreparedStatement s =
        c.prepareStatement("INSERT INTO section_row (section, position, data) VALUES (?, ?, ?)")) {
      for (Section section : sections) {
        int position = 0;
        for (List<String> row : section.rows()) {
          s.setString(1, section.name());
          s.setInt(2, position++);
          s.setString(3, encodeRow(row));
          s.addBatch();
        }
      }
      s.executeBatch();
    }
  }

  // --- encodings ---

  /** Enum values as space-separated Java names, in declaration order. */
  private static String join(Collection<? extends Enum<?>> values) {
    StringBuilder sb = new StringBuilder();
    List<Enum<?>> sorted = new ArrayList<>(values);
    sorted.sort((a, b) -> Integer.compare(a.ordinal(), b.ordinal()));
    for (Enum<?> value : sorted) {
      if (!sb.isEmpty()) {
        sb.append(' ');
      }
      sb.append(value.name());
    }
    return sb.toString();
  }

  private static <E extends Enum<E>> Set<E> names(Class<E> type, String text) {
    EnumSet<E> set = EnumSet.noneOf(type);
    for (String name : text.split(" ")) {
      if (!name.isEmpty()) {
        set.add(Enum.valueOf(type, name));
      }
    }
    return set;
  }

  /** A row as {@code <length>:<field>} for each field. */
  static String encodeRow(List<String> row) {
    StringBuilder sb = new StringBuilder();
    for (String field : row) {
      sb.append(field.length()).append(':').append(field);
    }
    return sb.toString();
  }

  static List<String> decodeRow(String data) {
    List<String> row = new ArrayList<>();
    int i = 0;
    while (i < data.length()) {
      int colon = data.indexOf(':', i);
      if (colon < 0) {
        throw new IllegalArgumentException("bad section row: " + data);
      }
      int length = Integer.parseInt(data, i, colon, 10);
      int end = colon + 1 + length;
      if (length < 0 || end > data.length()) {
        throw new IllegalArgumentException("bad section row: " + data);
      }
      row.add(data.substring(colon + 1, end));
      i = end;
    }
    return row;
  }
}
