package com.github.unchuckable.jmush.mail.flatfile;

import com.github.unchuckable.jmush.flatfile.api.ExportContext;
import com.github.unchuckable.jmush.flatfile.api.ImportContext;
import com.github.unchuckable.jmush.flatfile.api.ModuleFileConverter;
import com.github.unchuckable.jmush.mail.MailSection;
import com.github.unchuckable.jmush.persist.Section;

/**
 * The mail module's file for the {@code jmush-flatfile} tool: C's {@code mail.db} to and from the
 * module's section ({@link MailReader}, {@link MailWriter}). Only the tool loads this package; the
 * server never does.
 */
public final class MailFileConverter implements ModuleFileConverter {

  @Override
  public String name() {
    return MailSection.NAME;
  }

  @Override
  public String description() {
    return "TinyMUSH 3.0 mail.db (versions 1 to 5 and PennMUSH's +1 read, 5 written)";
  }

  @Override
  public Section read(String text, ImportContext context) {
    return MailReader.read(text, context);
  }

  @Override
  public String write(Section section, ExportContext context) {
    return MailWriter.write(section, context);
  }
}
