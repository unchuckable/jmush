package com.github.unchuckable.jmush.flatfile.api;

import com.github.unchuckable.jmush.model.Database;
import java.util.function.Consumer;

/** What a {@link ModuleFileConverter} writes a module's file against: the exported database. */
public final class ExportContext {

  private final Database database;
  private final Consumer<String> warnings;

  /**
   * @param database the database being exported, restored from the dump
   * @param warnings where what the C file can't hold is reported
   */
  public ExportContext(Database database, Consumer<String> warnings) {
    this.database = database;
    this.warnings = warnings;
  }

  /** The database being exported (its objects, and the attribute names lock keys use). */
  public Database database() {
    return database;
  }

  /** Reports something the export leaves out or changes. */
  public void warn(String warning) {
    warnings.accept(warning);
  }
}
