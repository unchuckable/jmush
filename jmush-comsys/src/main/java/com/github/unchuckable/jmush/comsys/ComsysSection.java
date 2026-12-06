package com.github.unchuckable.jmush.comsys;

import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Perspective;
import com.github.unchuckable.jmush.persist.SectionHandler;
import java.util.ArrayList;
import java.util.List;

/**
 * The comsys's saved state (C's {@code comsys.db}, here a section of the dump): one row per channel
 * ({@code channel}, name, owner, flags, charge, charge collected, messages sent, description, join,
 * transmit and receive locks in stored form), per member ({@code member}, channel, player,
 * listening) in {@code who} order, and per alias ({@code alias}, player, alias, channel, title) in
 * each player's list order. Absent values (no description, no lock, no title -- which C tells from
 * an empty one) are written as {@code -}, present ones with a {@code +} in front.
 */
final class ComsysSection implements SectionHandler {

  @Override
  public List<List<String>> save(Database db) {
    Comsys comsys = Comsys.of(db);
    List<List<String>> rows = new ArrayList<>();
    List<Channel> channels = comsys.channelsInOrder();
    for (Channel chp : channels) {
      rows.add(
          List.of(
              "channel",
              chp.name,
              String.valueOf(chp.owner.number()),
              String.valueOf(chp.flags),
              String.valueOf(chp.charge),
              String.valueOf(chp.chargeCollected),
              String.valueOf(chp.messagesSent),
              optional(chp.description),
              optional(lock(db, chp.joinLock)),
              optional(lock(db, chp.transmitLock)),
              optional(lock(db, chp.receiveLock))));
    }
    for (Channel chp : channels) {
      for (Channel.Member m : chp.who) {
        rows.add(
            List.of(
                "member", chp.name, String.valueOf(m.player.number()), m.listening ? "1" : "0"));
      }
    }
    List<DbRef> players = new ArrayList<>(comsys.aliasPlayers());
    players.sort((a, b) -> Integer.compare(a.number(), b.number()));
    for (DbRef player : players) {
      for (ChannelAlias cap : comsys.aliasList(player)) {
        rows.add(
            List.of(
                "alias",
                String.valueOf(player.number()),
                cap.alias,
                cap.channel.name,
                optional(cap.title)));
      }
    }
    return rows;
  }

  @Override
  public void load(Database db, List<List<String>> rows) {
    Comsys comsys = Comsys.of(db);
    comsys.clear();
    Perspective pv = Perspective.withoutLocks(db);
    for (List<String> row : rows) {
      switch (row.get(0)) {
        case "channel" -> {
          need(row, 11);
          Channel chp = comsys.create(row.get(1), DbRef.of(number(row.get(2))));
          chp.flags = number(row.get(3));
          chp.charge = number(row.get(4));
          chp.chargeCollected = number(row.get(5));
          chp.messagesSent = number(row.get(6));
          chp.description = value(row.get(7));
          chp.joinLock = parseLock(pv, db, value(row.get(8)));
          chp.transmitLock = parseLock(pv, db, value(row.get(9)));
          chp.receiveLock = parseLock(pv, db, value(row.get(10)));
        }
        case "member" -> {
          need(row, 4);
          channel(comsys, row.get(1))
              .who
              .add(new Channel.Member(DbRef.of(number(row.get(2))), row.get(3).equals("1")));
        }
        case "alias" -> {
          need(row, 5);
          comsys.restoreAlias(
              new ChannelAlias(
                  DbRef.of(number(row.get(1))),
                  row.get(2),
                  value(row.get(4)),
                  channel(comsys, row.get(3))));
        }
        default -> throw new IllegalArgumentException("unknown comsys row " + row);
      }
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

  private static String optional(String value) {
    return value == null ? "-" : "+" + value;
  }

  private static String value(String field) {
    return field.equals("-") ? null : field.substring(1);
  }

  private static int number(String field) {
    return Integer.parseInt(field);
  }

  private static void need(List<String> row, int fields) {
    if (row.size() != fields) {
      throw new IllegalArgumentException("bad comsys row " + row);
    }
  }
}
