package com.github.unchuckable.jmush.comsys.flatfile;

import com.github.unchuckable.jmush.comsys.ComsysSection;
import com.github.unchuckable.jmush.flatfile.api.ExportContext;
import com.github.unchuckable.jmush.flatfile.api.ImportContext;
import com.github.unchuckable.jmush.flatfile.api.ModuleFileConverter;
import com.github.unchuckable.jmush.persist.Section;

/**
 * The comsys module's file for the {@code jmush-flatfile} tool: C's {@code comsys.db} to and from
 * the module's section ({@link ComsysReader}, {@link ComsysWriter}). Only the tool loads this
 * package; the server never does.
 */
public final class ComsysFileConverter implements ModuleFileConverter {

  @Override
  public String name() {
    return ComsysSection.NAME;
  }

  @Override
  public String description() {
    return "TinyMUSH 3.0 comsys.db (versions 2 to 4 read, 3 written)";
  }

  @Override
  public Section read(String text, ImportContext context) {
    return ComsysReader.read(text, context);
  }

  @Override
  public String write(Section section, ExportContext context) {
    return ComsysWriter.write(section, context);
  }
}
