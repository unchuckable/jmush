package com.github.unchuckable.jmush.comsys;

import com.github.unchuckable.jmush.model.DbRef;

/** C's {@code COMALIAS}: one player's alias for a channel, with an optional title. */
final class ChannelAlias {
  final DbRef player;
  final String alias;
  String title;
  final Channel channel;

  ChannelAlias(DbRef player, String alias, String title, Channel channel) {
    this.player = player;
    this.alias = alias;
    this.title = title;
    this.channel = channel;
  }

  /** {@code calias_htab}'s key, {@code "%d.%s"}. */
  static String key(DbRef player, String alias) {
    return player.number() + "." + alias;
  }
}
