package com.github.unchuckable.jmush.flatfile.api;

import com.github.unchuckable.jmush.persist.Section;

/**
 * A module's converter between its TinyMUSH 3.0 file (the comsys' {@code comsys.db}, the mailer's
 * {@code mail.db}, ...) and its jmush dump section, for the {@code jmush-flatfile} tool. A module
 * ships it in its own jar, declared in {@code
 * META-INF/services/com.github.unchuckable.jmush.flatfile.api.ModuleFileConverter}; the tool finds
 * it on the class path and in the module directories it is given, as the server finds modules
 * ({@code ModuleLoader.scan}). A module compiles against {@code jmush-flatfile} with {@code
 * provided} scope: the server never loads the converter, so it needs none of this at run time.
 * Implementations need a public no-argument constructor.
 */
public interface ModuleFileConverter {

  /**
   * The module's name: its dump section's (what its {@code SectionHandler} saves), and the key of
   * the tool's {@code <name>=<file>} arguments.
   */
  String name();

  /** What file it converts, for the tool's usage text, e.g. {@code "TinyMUSH 3.0 comsys.db"}. */
  String description();

  /**
   * The module's section from its C file's text (read as ISO-8859-1 characters).
   *
   * @throws FlatfileException if it isn't a file C would read, or is damaged
   */
  Section read(String text, ImportContext context);

  /** The C file's text (written as ISO-8859-1) for the module's section. */
  String write(Section section, ExportContext context);
}
