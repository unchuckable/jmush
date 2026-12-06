package com.github.unchuckable.jmush.mail;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.persist.Column;
import com.github.unchuckable.jmush.persist.Row;
import com.github.unchuckable.jmush.persist.Section;
import com.github.unchuckable.jmush.persist.SectionHandler;
import com.github.unchuckable.jmush.persist.Table;
import com.github.unchuckable.jmush.persist.TableRows;
import java.util.ArrayList;
import java.util.List;

/**
 * The mailer's saved state (C's {@code mail.db}, here the module's section of the dump): the
 * message texts still referenced, by number; every mailbox's messages, by recipient and in mailbox
 * order; the mail aliases in order and their members.
 */
public final class MailSection implements SectionHandler {

  /** The module's section name. */
  public static final String NAME = "mail";

  public static final Table MESSAGE =
      Table.of("message", Column.integer("number"), Column.text("text"));

  public static final Table MAIL =
      Table.of(
          "mail",
          Column.integer("recipient"),
          Column.integer("sender"),
          Column.integer("number"),
          Column.text("tolist"),
          Column.text("time"),
          Column.text("subject"),
          Column.integer("flags"));

  public static final Table ALIAS =
      Table.of(
          "alias",
          Column.integer("alias"),
          Column.integer("owner"),
          Column.text("name"),
          Column.text("description"));

  public static final Table ALIAS_MEMBER =
      Table.of("alias_member", Column.integer("alias"), Column.integer("player"));

  MailSection() {}

  @Override
  public List<TableRows> save(Database db) {
    Mail mail = Mail.of(db);
    List<Row> messages = new ArrayList<>();
    for (int number : mail.referencedNumbers()) {
      messages.add(MESSAGE.row(number, mail.storedText(number)));
    }
    List<Row> items = new ArrayList<>();
    for (MailItem mp : mail.all()) {
      items.add(MAIL.row(mp.to, mp.from, mp.number, mp.tolist, mp.time, mp.subject, mp.read));
    }
    List<Row> aliases = new ArrayList<>();
    List<Row> members = new ArrayList<>();
    for (int i = 0; i < mail.aliases.size(); i++) {
      MailAlias m = mail.aliases.get(i);
      aliases.add(ALIAS.row(i, m.owner, m.name, m.description));
      for (int member : m.members) {
        members.add(ALIAS_MEMBER.row(i, member));
      }
    }
    return List.of(
        new TableRows(MESSAGE, messages),
        new TableRows(MAIL, items),
        new TableRows(ALIAS, aliases),
        new TableRows(ALIAS_MEMBER, members));
  }

  @Override
  public void load(Database db, Section saved) {
    Mail mail = Mail.of(db);
    mail.clear();
    for (Row row : saved.rows(MESSAGE.name())) {
      mail.putMessage(row.integer("number"), row.text("text"));
    }
    for (Row row : saved.rows(MAIL.name())) {
      int number = row.integer("number");
      mail.addCount(number);
      mail.deliver(
          new MailItem(
              row.integer("recipient"),
              row.integer("sender"),
              number,
              row.text("tolist"),
              row.text("time"),
              row.text("subject"),
              row.integer("flags")));
    }
    for (Row row : saved.rows(ALIAS.name())) {
      mail.aliases.add(
          new MailAlias(row.integer("owner"), row.text("name"), row.text("description")));
    }
    for (Row row : saved.rows(ALIAS_MEMBER.name())) {
      int alias = row.integer("alias");
      if (alias < 0 || alias >= mail.aliases.size()) {
        throw new IllegalArgumentException("no saved mail alias " + alias);
      }
      mail.aliases.get(alias).members.add(row.integer("player"));
    }
    // malias_read: as many slots as aliases
    mail.aliasSlots = mail.aliases.size();
  }
}
