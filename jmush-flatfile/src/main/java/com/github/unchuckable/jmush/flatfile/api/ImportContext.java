package com.github.unchuckable.jmush.flatfile.api;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.persist.ObjectRecord;
import java.util.Map;
import java.util.function.Consumer;

/** What a {@link ModuleFileConverter} reads a module's file against: the flatfile it goes with. */
public final class ImportContext {

  private final Database names;
  private final Map<Integer, ObjectRecord> objects;
  private final Consumer<String> warnings;

  /**
   * @param names the flatfile's attribute names
   * @param objects the flatfile's objects, by dbref number
   * @param warnings where problems the import works around go
   */
  public ImportContext(
      Database names, Map<Integer, ObjectRecord> objects, Consumer<String> warnings) {
    this.names = names;
    this.objects = objects;
    this.warnings = warnings;
  }

  /**
   * The flatfile's attribute names, for a {@link LockReader}: a lock key naming a new one defines
   * it here (C's {@code mkattr}), and the import keeps the definition.
   */
  public Database names() {
    return names;
  }

  /** The flatfile's object {@code number}, {@code null} if it has none. */
  public ObjectRecord object(int number) {
    return objects.get(number);
  }

  /** {@code Good_obj} in the flatfile: the object exists and isn't garbage. */
  public boolean good(int number) {
    ObjectRecord r = objects.get(number);
    return r != null && r.type() != ObjectType.GARBAGE;
  }

  /** Whether the flatfile's object {@code number} is a good player. */
  public boolean isPlayer(int number) {
    ObjectRecord r = objects.get(number);
    return r != null && r.type() == ObjectType.PLAYER;
  }

  /** Reports a problem the import works around. */
  public void warn(String warning) {
    warnings.accept(warning);
  }
}
