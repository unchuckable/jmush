package com.github.unchuckable.jmush.mail.flatfile;

import com.github.unchuckable.jmush.flatfile.api.ExportContext;
import com.github.unchuckable.jmush.flatfile.api.FlatfileOutput;
import com.github.unchuckable.jmush.mail.MailSection;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.persist.Row;
import com.github.unchuckable.jmush.persist.Section;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * {@code mail.c}'s {@code dump_mail} with {@code save_malias}: the mail module's saved section as a
 * version 5 {@code mail.db}. As C: only players' mail is written (mail to anything else is reported
 * and left out, as C's walk over players leaves it), and only the texts written mail refers to.
 * {@code mail_db_top}, which jmush doesn't keep, is one past the highest text number.
 */
final class MailWriter {

  private MailWriter() {}

  /** The {@code mail.db} text for the players of the context's database. */
  static String write(Section mail, ExportContext context) {
    Database db = context.database();
    FlatfileOutput out = new FlatfileOutput().raw("+V5\n");
    int top = 0;
    for (Row m : mail.rows(MailSection.MESSAGE.name())) {
      top = Math.max(top, m.integer("number") + 1);
    }
    out.putref(top);
    List<Row> items = new ArrayList<>(mail.rows(MailSection.MAIL.name()));
    // DO_WHOLE_DB: by recipient, each box in its order
    items.sort((a, b) -> Integer.compare(a.integer("recipient"), b.integer("recipient")));
    Set<Integer> used = new HashSet<>();
    for (Row m : items) {
      int to = m.integer("recipient");
      MushObject recipient = to >= 0 && to < db.top() ? db.get(to) : null;
      if (recipient == null || recipient.getType() != ObjectType.PLAYER) {
        context.warn("mail.db: mail for #" + to + ", which isn't a player, left out");
        continue;
      }
      out.putref(to);
      out.putref(m.integer("sender"));
      out.putref(m.integer("number"));
      out.putstring(m.text("tolist"));
      out.putstring(m.text("time"));
      out.putstring(m.text("subject"));
      out.putref(m.integer("flags"));
      used.add(m.integer("number"));
    }
    out.raw("*** END OF DUMP ***\n");
    for (Row t : mail.rows(MailSection.MESSAGE.name())) {
      if (used.contains(t.integer("number"))) {
        out.putref(t.integer("number"));
        out.putstring(t.text("text"));
      }
    }
    out.raw("+++ END OF DUMP +++\n");
    out.raw("*** Begin MALIAS ***\n");
    List<Row> aliases = mail.rows(MailSection.ALIAS.name());
    Map<Integer, List<Row>> members =
        mail.rows(MailSection.ALIAS_MEMBER.name()).stream()
            .collect(Collectors.groupingBy(m -> m.integer("alias")));
    out.putref(aliases.size());
    for (Row a : aliases) {
      List<Row> list = members.getOrDefault(a.integer("alias"), List.of());
      out.raw(a.integer("owner") + " " + list.size() + "\n");
      out.raw("N:" + a.text("name") + "\n");
      out.raw("D:" + a.text("description") + "\n");
      for (Row m : list) {
        out.putref(m.integer("player"));
      }
    }
    return out.toString();
  }
}
