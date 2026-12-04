package com.github.unchuckable.jmush.comsys;

import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.DbRef;
import java.util.ArrayList;
import java.util.List;

/** C's {@code CHANNEL}. */
final class Channel {

  static final int PUBLIC = 0x10;
  static final int LOUD = 0x20;
  static final int P_JOIN = 0x40;
  static final int P_TRANS = 0x80;
  static final int P_RECV = 0x100;
  static final int O_JOIN = 0x200;
  static final int O_TRANS = 0x400;
  static final int O_RECV = 0x800;

  /** A member: C's {@code CHANWHO}. */
  static final class Member {
    final DbRef player;
    boolean listening;

    Member(DbRef player, boolean listening) {
      this.player = player;
      this.listening = listening;
    }
  }

  final String name;
  DbRef owner;
  int flags = P_JOIN | P_TRANS | P_RECV | O_JOIN | O_TRANS | O_RECV;

  /** {@code who}: every member, newest first. */
  final List<Member> who = new ArrayList<>();

  /**
   * {@code connect_who}: the members that can hear -- objects and connected players -- as of the
   * last {@code update_comwho} (joins, leaves, connects and disconnects), in {@link #who} order.
   */
  Member[] connected = new Member[0];

  int charge;
  int chargeCollected;
  int messagesSent;
  String description;
  Boolexp joinLock;
  Boolexp transmitLock;
  Boolexp receiveLock;

  Channel(String name, DbRef owner) {
    this.name = name;
    this.owner = owner;
  }

  Member member(DbRef player) {
    for (Member m : who) {
      if (m.player.equals(player)) {
        return m;
      }
    }
    return null;
  }
}
