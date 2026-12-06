package com.github.unchuckable.jmush.persist;

import com.github.unchuckable.jmush.model.Database;
import java.util.List;

/**
 * How a module's state is saved (see {@code ModuleContext.persistent}): rows of strings, written
 * whole at every dump. The rows' layout is the module's business; storage never looks inside.
 */
public interface SectionHandler {

  /** The module's current state on {@code db}, as rows. */
  List<List<String>> save(Database db);

  /**
   * Replaces the module's state on {@code db} with saved {@code rows}; called once, after the
   * module is installed, when the loaded dump has its section. Throws {@link
   * IllegalArgumentException} on rows it can't read.
   */
  void load(Database db, List<List<String>> rows);
}
