package com.github.unchuckable.jmush.persist;

import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import com.google.common.collect.Interner;
import com.google.common.collect.Interners;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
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
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * A {@link Store} in an SQLite file. A dump never touches the current file: it copies it ({@code
 * VACUUM INTO}, which also compacts) to {@code <file>.new} and applies the changes there -- or
 * writes everything into a new file --, syncs it to disk, keeps the current file as {@code
 * <file>.prev} and renames the new one over it, atomically.
 *
 * <p>Enum values (types, flags, powers, attribute flags) are stored by their Java names; the {@code
 * meta} table's {@code format} says which layout a file has. Each module table is an SQL table of
 * its own, {@code <section>_<table>}, with the module's columns and a {@code _row} key keeping the
 * rows' order; {@code section_table} lists them with their columns ({@code name:TEXT}, {@code
 * name:INTEGER}, a {@code ?} after nullable ones), so sections of modules that aren't loaded can be
 * read and written back.
 */
public final class SqliteStore implements Store {

  /** The layout this class writes, in {@code meta}'s {@code format}. */
  public static final int FORMAT = 2;

  /**
   * Ends an attribute's flags column when its text is an encoded script: not a flag, but kept there
   * so dumps without scripts are unchanged.
   */
  private static final String SCRIPT_MARK = " SCRIPT";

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
    "CREATE TABLE section_table (section TEXT NOT NULL, position INTEGER NOT NULL,"
        + " name TEXT NOT NULL, columns TEXT NOT NULL, PRIMARY KEY (section, position))",
  };

  /** The core's tables; a module's table name can't be one (see {@link Section#RESERVED}). */
  private static final Set<String> CORE_TABLES =
      Set.of("meta", "attribute_definition", "object", "attribute", "section_table");

  /** So many attribute rows are handed to SQLite at a time, rather than a whole dump's at once. */
  private static final int BATCH_ROWS = 10_000;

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
    // the database repeats itself (owners, "1", "0", code shared by many objects), so one instance
    // of each, pooled only while loading
    Interner<DbRef> refs = Interners.newStrongInterner();
    Interner<String> texts = Interners.newStrongInterner();
    Map<Integer, List<AttributeRecord>> attributes = new HashMap<>();
    try (Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT dbref, attribute, owner, flags, text FROM attribute"
                    + " ORDER BY dbref, position")) {
      while (rs.next()) {
        int owner = rs.getInt(3);
        DbRef ownerRef = rs.wasNull() ? null : refs.intern(DbRef.of(owner));
        String flags = rs.getString(4);
        boolean script = flags.endsWith(SCRIPT_MARK);
        if (script) {
          flags = flags.substring(0, flags.length() - SCRIPT_MARK.length());
        }
        attributes
            .computeIfAbsent(rs.getInt(1), k -> new ArrayList<>())
            .add(
                new AttributeRecord(
                    rs.getInt(2),
                    texts.intern(rs.getString(5)),
                    ownerRef,
                    names(AttributeFlag.class, flags),
                    script));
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
                .dbRef(refs.intern(DbRef.of(dbref)))
                .name(rs.getString(2))
                .type(ObjectType.valueOf(rs.getString(3)))
                .owner(refs.intern(DbRef.of(rs.getInt(4))))
                .parent(refs.intern(DbRef.of(rs.getInt(5))))
                .zone(refs.intern(DbRef.of(rs.getInt(6))))
                .location(refs.intern(DbRef.of(rs.getInt(7))))
                .contents(refs.intern(DbRef.of(rs.getInt(8))))
                .exits(refs.intern(DbRef.of(rs.getInt(9))))
                .next(refs.intern(DbRef.of(rs.getInt(10))))
                .link(refs.intern(DbRef.of(rs.getInt(11))))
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
    Map<String, List<Table>> declared = new LinkedHashMap<>();
    try (Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT section, name, columns FROM section_table ORDER BY section, position")) {
      while (rs.next()) {
        declared
            .computeIfAbsent(rs.getString(1), k -> new ArrayList<>())
            .add(new Table(rs.getString(2), parseColumns(rs.getString(3))));
      }
    }
    List<Section> sections = new ArrayList<>();
    for (Map.Entry<String, List<Table>> e : declared.entrySet()) {
      List<TableRows> tables = new ArrayList<>();
      for (Table table : e.getValue()) {
        tables.add(new TableRows(table, readRows(c, e.getKey(), table)));
      }
      sections.add(new Section(e.getKey(), tables));
    }
    return sections;
  }

  private static List<Row> readRows(Connection c, String section, Table table) throws SQLException {
    StringBuilder sql = new StringBuilder("SELECT ");
    for (int i = 0; i < table.columns().size(); i++) {
      sql.append(i == 0 ? "" : ", ").append(quote(table.columns().get(i).name()));
    }
    sql.append(" FROM ").append(quote(sqlName(section, table))).append(" ORDER BY _row");
    List<Row> rows = new ArrayList<>();
    try (Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql.toString())) {
      while (rs.next()) {
        Object[] values = new Object[table.columns().size()];
        for (int i = 0; i < values.length; i++) {
          Column column = table.columns().get(i);
          values[i] =
              column.kind() == Column.Kind.TEXT ? rs.getString(i + 1) : (Object) rs.getLong(i + 1);
          if (rs.wasNull()) {
            values[i] = null;
          }
        }
        rows.add(table.row(values));
      }
    }
    return rows;
  }

  // --- saving ---

  @Override
  public boolean exists() {
    return Files.exists(file);
  }

  @Override
  public void save(Snapshot all) throws IOException {
    replace(
        next -> {},
        c -> {
          try (Statement s = c.createStatement()) {
            for (String statement : SCHEMA) {
              s.execute(statement);
            }
          }
          writeMeta(c);
          writeDefinitions(c, all.definitions());
          writeObjects(c, all.objects());
          writeSections(c, all.sections());
        });
  }

  @Override
  public void update(Changes changes) throws IOException {
    if (!exists()) {
      throw new NoSuchFileException(file.toString()); // opening it would make an empty one
    }
    replace(
        next -> {
          try (Connection c = open(file);
              PreparedStatement s = c.prepareStatement("VACUUM INTO ?")) {
            s.setString(1, next.toString());
            s.execute();
          }
        },
        c -> {
          writeDefinitions(c, changes.definitions());
          deleteDefinitions(c, changes.deletedDefinitions());
          writeObjects(c, changes.objects());
          writeSections(c, changes.sections());
        });
  }

  /** A step of writing a dump. */
  private interface Step<T> {
    void run(T target) throws SQLException;
  }

  /** Makes the new file with {@code prepare}, fills it with {@code write} and switches to it. */
  private void replace(Step<Path> prepare, Step<Connection> write) throws IOException {
    Path next = sibling(".new");
    Files.deleteIfExists(next);
    Files.deleteIfExists(sibling(".new-journal"));
    try {
      prepare.run(next);
      try (Connection c = open(next)) {
        try (Statement s = c.createStatement()) {
          // a scratch file until it's synced and renamed: no journal needed
          s.execute("PRAGMA journal_mode = OFF");
          s.execute("PRAGMA synchronous = OFF");
        }
        c.setAutoCommit(false);
        write.run(c);
        c.commit();
      }
    } catch (SQLException e) {
      Files.deleteIfExists(next);
      throw new IOException("can't write " + next + ": " + e.getMessage(), e);
    } catch (RuntimeException e) {
      Files.deleteIfExists(next);
      throw e;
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
    try (PreparedStatement s =
        c.prepareStatement(
            "INSERT OR REPLACE INTO attribute_definition (id, name, flags) VALUES (?, ?, ?)")) {
      for (DefinitionRecord d : definitions) {
        s.setInt(1, d.id());
        s.setString(2, d.name());
        s.setString(3, join(d.flags()));
        s.addBatch();
      }
      s.executeBatch();
    }
  }

  private static void deleteDefinitions(Connection c, Set<Integer> ids) throws SQLException {
    try (PreparedStatement s =
        c.prepareStatement("DELETE FROM attribute_definition WHERE id = ?")) {
      for (int id : ids) {
        s.setInt(1, id);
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
      int rows = 0;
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
          attribute.setString(5, a.script() ? join(a.flags()) + SCRIPT_MARK : join(a.flags()));
          attribute.setString(6, a.text());
          attribute.addBatch();
        }
        rows += position;
        if (rows >= BATCH_ROWS) {
          object.executeBatch();
          clear.executeBatch();
          attribute.executeBatch();
          rows = 0;
        }
      }
      object.executeBatch();
      clear.executeBatch();
      attribute.executeBatch();
    }
  }

  /** Replaces the tables of each of {@code sections}, and their entries in the list of tables. */
  private static void writeSections(Connection c, List<Section> sections) throws SQLException {
    for (Section section : sections) {
      dropSection(c, section.name());
    }
    try (PreparedStatement listed =
        c.prepareStatement(
            "INSERT INTO section_table (section, position, name, columns) VALUES (?, ?, ?, ?)")) {
      for (Section section : sections) {
        int position = 0;
        for (TableRows t : section.tables()) {
          listed.setString(1, section.name());
          listed.setInt(2, position++);
          listed.setString(3, t.table().name());
          listed.setString(4, formatColumns(t.table()));
          listed.addBatch();
          writeTable(c, section.name(), t);
        }
      }
      listed.executeBatch();
    }
  }

  private static void dropSection(Connection c, String section) throws SQLException {
    List<String> tables = new ArrayList<>();
    try (PreparedStatement s =
        c.prepareStatement("SELECT name FROM section_table WHERE section = ?")) {
      s.setString(1, section);
      try (ResultSet rs = s.executeQuery()) {
        while (rs.next()) {
          tables.add(section + "_" + rs.getString(1));
        }
      }
    }
    try (Statement s = c.createStatement()) {
      for (String table : tables) {
        s.execute("DROP TABLE IF EXISTS " + quote(table));
      }
    }
    try (PreparedStatement s = c.prepareStatement("DELETE FROM section_table WHERE section = ?")) {
      s.setString(1, section);
      s.executeUpdate();
    }
  }

  private static void writeTable(Connection c, String section, TableRows t) throws SQLException {
    Table table = t.table();
    String name = sqlName(section, table);
    StringBuilder create = new StringBuilder("CREATE TABLE ").append(quote(name));
    create.append(" (_row INTEGER PRIMARY KEY");
    StringBuilder insert = new StringBuilder("INSERT INTO ").append(quote(name)).append(" (_row");
    StringBuilder marks = new StringBuilder("?");
    for (Column column : table.columns()) {
      create.append(", ").append(quote(column.name())).append(' ').append(column.kind().name());
      if (!column.nullable()) {
        create.append(" NOT NULL");
      }
      insert.append(", ").append(quote(column.name()));
      marks.append(", ?");
    }
    create.append(')');
    insert.append(") VALUES (").append(marks).append(')');
    try (Statement s = c.createStatement()) {
      s.execute(create.toString());
    }
    try (PreparedStatement s = c.prepareStatement(insert.toString())) {
      int position = 0;
      for (Row row : t.rows()) {
        s.setInt(1, position++);
        for (int i = 0; i < table.columns().size(); i++) {
          Object value = row.get(i);
          switch (value) {
            case null ->
                s.setNull(
                    i + 2,
                    table.columns().get(i).kind() == Column.Kind.TEXT
                        ? Types.VARCHAR
                        : Types.INTEGER);
            case String text -> s.setString(i + 2, text);
            case Long number -> s.setLong(i + 2, number);
            default -> throw new IllegalStateException("unexpected value " + value);
          }
        }
        s.addBatch();
      }
      s.executeBatch();
    }
  }

  /** A module table's SQL name, {@code <section>_<table>}. */
  private static String sqlName(String section, Table table) {
    String name = section + "_" + table.name();
    if (CORE_TABLES.contains(name)) {
      throw new IllegalArgumentException("module table " + name + " would replace a core table");
    }
    return name;
  }

  /** An identifier, quoted (module column names may be SQL keywords). */
  private static String quote(String identifier) {
    return '"' + identifier + '"';
  }

  /** {@code section_table}'s {@code columns}: {@code name:KIND}, {@code ?} after nullable ones. */
  static String formatColumns(Table table) {
    StringBuilder sb = new StringBuilder();
    for (Column column : table.columns()) {
      if (!sb.isEmpty()) {
        sb.append(' ');
      }
      sb.append(column.name()).append(':').append(column.kind().name());
      if (column.nullable()) {
        sb.append('?');
      }
    }
    return sb.toString();
  }

  static List<Column> parseColumns(String text) {
    List<Column> columns = new ArrayList<>();
    for (String spec : text.split(" ")) {
      int colon = spec.indexOf(':');
      if (colon < 0) {
        throw new IllegalArgumentException("bad column " + spec);
      }
      boolean nullable = spec.endsWith("?");
      String kind = spec.substring(colon + 1, spec.length() - (nullable ? 1 : 0));
      Column column = new Column(spec.substring(0, colon), Column.Kind.valueOf(kind), false);
      columns.add(nullable ? column.optional() : column);
    }
    return columns;
  }

  // --- encodings ---

  /** Enum values as space-separated Java names, in declaration order. */
  private static String join(Collection<? extends Enum<?>> values) {
    return values.stream()
        .sorted(Comparator.comparingInt(Enum::ordinal))
        .map(Enum::name)
        .collect(Collectors.joining(" "));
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
}
