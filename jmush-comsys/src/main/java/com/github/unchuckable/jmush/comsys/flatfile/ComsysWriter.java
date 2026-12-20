package com.github.unchuckable.jmush.comsys.flatfile;

import com.github.unchuckable.jmush.comsys.ComsysSection;
import com.github.unchuckable.jmush.flatfile.api.ExportContext;
import com.github.unchuckable.jmush.flatfile.api.FlatfileOutput;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.persist.Row;
import com.github.unchuckable.jmush.persist.Section;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code comsys.c}'s {@code save_comsys}: the comsys module's saved section as a version 3 {@code
 * comsys.db}. Where C walks its hash tables, channels come in the section's order and aliases by
 * player, each player's oldest first, so that C's loader (which puts each newer one in front)
 * rebuilds the module's order; who lists are rebuilt from the aliases, as C rebuilds them.
 */
final class ComsysWriter {

  private ComsysWriter() {}

  /** The {@code comsys.db} text; the context's database names the attributes in channel locks. */
  static String write(Section comsys, ExportContext context) {
    Database db = context.database();
    FlatfileOutput out = new FlatfileOutput().raw("+V3\n");
    for (Row c : comsys.rows(ComsysSection.CHANNEL.name())) {
      out.putstring(c.text("name"));
      out.putref(c.integer("owner"));
      out.putref(c.integer("flags"));
      out.putref(c.integer("charge"));
      out.putref(c.integer("charge_collected"));
      out.putref(c.integer("messages_sent"));
      out.putstring(c.text("description"));
      for (String lock : List.of("join_lock", "transmit_lock", "receive_lock")) {
        out.putboolexp(db, c.text(lock)).raw("-\n");
      }
      out.raw("<\n");
    }
    out.raw("+V1\n");
    Map<String, Integer> listening = new HashMap<>();
    for (Row m : comsys.rows(ComsysSection.MEMBER.name())) {
      listening.put(m.integer("player") + "." + m.text("channel"), m.integer("listening"));
    }
    List<Row> aliases = comsys.rows(ComsysSection.ALIAS.name());
    // grouped by player, newest first within each: write each group backwards
    int i = 0;
    while (i < aliases.size()) {
      int player = aliases.get(i).integer("player");
      List<Row> group = new ArrayList<>();
      while (i < aliases.size() && aliases.get(i).integer("player") == player) {
        group.add(0, aliases.get(i++));
      }
      for (Row a : group) {
        out.putref(player);
        out.putstring(a.text("channel"));
        out.putstring(a.text("alias"));
        out.putstring(a.text("title"));
        // is_listening_disconn: 0 for a non-member
        out.putref(listening.getOrDefault(player + "." + a.text("channel"), 0));
        out.raw("<\n");
      }
    }
    out.raw("*** END OF DUMP ***\n");
    return out.toString();
  }
}
