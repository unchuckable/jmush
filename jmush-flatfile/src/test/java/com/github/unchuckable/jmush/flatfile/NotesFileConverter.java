package com.github.unchuckable.jmush.flatfile;

import com.github.unchuckable.jmush.flatfile.api.ExportContext;
import com.github.unchuckable.jmush.flatfile.api.ImportContext;
import com.github.unchuckable.jmush.flatfile.api.ModuleFileConverter;
import com.github.unchuckable.jmush.persist.Column;
import com.github.unchuckable.jmush.persist.Row;
import com.github.unchuckable.jmush.persist.Section;
import com.github.unchuckable.jmush.persist.Table;
import com.github.unchuckable.jmush.persist.TableRows;
import java.util.ArrayList;
import java.util.List;

/** A test module's file: one line per row. Declared in the test class path's services. */
public final class NotesFileConverter implements ModuleFileConverter {

  private static final Table LINE = Table.of("line", Column.text("text"));

  @Override
  public String name() {
    return "notes";
  }

  @Override
  public String description() {
    return "test notes, one line each";
  }

  @Override
  public Section read(String text, ImportContext context) {
    List<Row> rows = new ArrayList<>();
    for (String line : text.split("\n")) {
      rows.add(LINE.row(line));
    }
    return new Section(name(), List.of(new TableRows(LINE, rows)));
  }

  @Override
  public String write(Section section, ExportContext context) {
    StringBuilder out = new StringBuilder();
    for (Row r : section.rows(LINE.name())) {
      out.append(r.text("text")).append('\n');
    }
    return out.toString();
  }
}
