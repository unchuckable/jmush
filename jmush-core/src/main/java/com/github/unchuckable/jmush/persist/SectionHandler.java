package com.github.unchuckable.jmush.persist;

import com.github.unchuckable.jmush.model.Database;
import java.util.List;

/**
 * How a module's state is saved (see {@code ModuleContext.persistent}): tables of typed rows,
 * written whole at every dump. A module declares its {@link Table}s as constants and makes rows
 * with {@link Table#row}; the store decides how they are kept (the SQLite store gives each table
 * its own SQL table, {@code <module>_<table>}).
 */
public interface SectionHandler {

  /**
   * The module's current state on {@code db}: every table it has, each with its rows (an empty
   * table too, so the dump shows it).
   */
  List<TableRows> save(Database db);

  /**
   * Replaces the module's state on {@code db} with what {@code saved} holds ({@link Section#rows});
   * called once, after the module is installed, when the loaded dump has its section. Throws {@link
   * IllegalArgumentException} on rows it can't read.
   */
  void load(Database db, Section saved);
}
