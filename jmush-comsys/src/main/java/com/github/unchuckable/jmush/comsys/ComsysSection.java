package com.github.unchuckable.jmush.comsys;

import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Perspective;
import com.github.unchuckable.jmush.persist.Column;
import com.github.unchuckable.jmush.persist.Row;
import com.github.unchuckable.jmush.persist.Section;
import com.github.unchuckable.jmush.persist.SectionHandler;
import com.github.unchuckable.jmush.persist.Table;
import com.github.unchuckable.jmush.persist.TableRows;
import java.util.ArrayList;
import java.util.List;

/**
 * The comsys's saved state (C's {@code comsys.db}, here the module's section of the dump): the
 * channels (locks in stored form), their members in {@code who} order, and each player's aliases in
 * list order. A missing description, lock or title (which C tells from an empty one) is {@code
 * null}.
 */
public final class ComsysSection implements SectionHandler {

  /** The module's section name. */
  public static final String NAME = "comsys";

  public static final Table CHANNEL =
      Table.of(
          "channel",
          Column.text("name"),
          Column.integer("owner"),
          Column.integer("flags"),
          Column.integer("charge"),
          Column.integer("charge_collected"),
          Column.integer("messages_sent"),
          Column.text("description").optional(),
          Column.text("join_lock").optional(),
          Column.text("transmit_lock").optional(),
          Column.text("receive_lock").optional());

  public static final Table MEMBER =
      Table.of(
          "member", Column.text("channel"), Column.integer("player"), Column.integer("listening"));

  public static final Table ALIAS =
      Table.of(
          "alias",
          Column.integer("player"),
          Column.text("alias"),
          Column.text("channel"),
          Column.text("title").optional());

  ComsysSection() {}

  @Override
  public List<TableRows> save(Database db) {
    Comsys comsys = Comsys.of(db);
    List<Row> channels = new ArrayList<>();
    List<Row> members = new ArrayList<>();
    for (Channel chp : comsys.channelsInOrder()) {
      channels.add(
          CHANNEL.row(
              chp.name,
              chp.owner.number(),
              chp.flags,
              chp.charge,
              chp.chargeCollected,
              chp.messagesSent,
              chp.description,
              lock(db, chp.joinLock),
              lock(db, chp.transmitLock),
              lock(db, chp.receiveLock)));
      for (Channel.Member m : chp.who) {
        members.add(MEMBER.row(chp.name, m.player.number(), m.listening ? 1 : 0));
      }
    }
    List<Row> aliases = new ArrayList<>();
    List<DbRef> players = new ArrayList<>(comsys.aliasPlayers());
    players.sort((a, b) -> Integer.compare(a.number(), b.number()));
    for (DbRef player : players) {
      for (ChannelAlias cap : comsys.aliasList(player)) {
        aliases.add(ALIAS.row(player.number(), cap.alias, cap.channel.name, cap.title));
      }
    }
    return List.of(
        new TableRows(CHANNEL, channels),
        new TableRows(MEMBER, members),
        new TableRows(ALIAS, aliases));
  }

  @Override
  public void load(Database db, Section saved) {
    Comsys comsys = Comsys.of(db);
    comsys.clear();
    Perspective pv = Perspective.withoutLocks(db);
    for (Row row : saved.rows(CHANNEL.name())) {
      Channel chp = comsys.create(row.text("name"), DbRef.of(row.integer("owner")));
      chp.flags = row.integer("flags");
      chp.charge = row.integer("charge");
      chp.chargeCollected = row.integer("charge_collected");
      chp.messagesSent = row.integer("messages_sent");
      chp.description = row.text("description");
      chp.joinLock = parseLock(pv, db, row.text("join_lock"));
      chp.transmitLock = parseLock(pv, db, row.text("transmit_lock"));
      chp.receiveLock = parseLock(pv, db, row.text("receive_lock"));
    }
    for (Row row : saved.rows(MEMBER.name())) {
      channel(comsys, row.text("channel"))
          .who
          .add(new Channel.Member(DbRef.of(row.integer("player")), row.integer("listening") != 0));
    }
    for (Row row : saved.rows(ALIAS.name())) {
      comsys.restoreAlias(
          new ChannelAlias(
              DbRef.of(row.integer("player")),
              row.text("alias"),
              row.text("title"),
              channel(comsys, row.text("channel"))));
    }
    for (Channel chp : comsys.channelsInOrder()) {
      Comsys.updateConnected(db, chp);
    }
  }

  private static String lock(Database db, Boolexp b) {
    return b == null ? null : Boolexp.unparseStored(db, b);
  }

  private static Boolexp parseLock(Perspective pv, Database db, String text) {
    return text == null ? null : Boolexp.parse(pv, db.get(Database.GOD), text, true, m -> {});
  }

  private static Channel channel(Comsys comsys, String name) {
    Channel chp = comsys.channel(name);
    if (chp == null) {
      throw new IllegalArgumentException("no saved comsys channel " + name);
    }
    return chp;
  }
}
