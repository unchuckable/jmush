package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.CommandPatterns;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;

/**
 * {@code process_command}'s search for {@code $}-commands, once a line is no built-in: the player
 * itself ({@code match_own_commands}), the things around it and its location, its inventory;
 * failing those its location's ZONE parent rooms' contents ({@code local_master_rooms}), the
 * location's zone (a zone room's exits, then contents; a zone thing itself), its own ZONE parents'
 * contents and its own zone; failing all, the master room's contents and the master room. An object
 * with STOP that matched ends the search. Each match queues its commands ({@link CommandPatterns}).
 */
final class UserCommands {

  private final ExecutionContext ctx;
  private final MushObject player;
  private final String evaluated;
  private final String raw;
  private final Database db;
  private final MushConfig config;

  /** C's {@code succ}: how many searches matched. */
  private int matched;

  /** C's {@code got_stop}: a STOP object matched. */
  private boolean stop;

  private UserCommands(ExecutionContext ctx, MushObject player, String evaluated, String raw) {
    this.ctx = ctx;
    this.player = player;
    this.evaluated = evaluated;
    this.raw = raw;
    this.db = ctx.database();
    this.config = db.config();
  }

  /**
   * Searches for {@code $}-commands matching {@code evaluated} (the evaluated line; {@code raw},
   * the line as typed, for NOPARSE ones), and tries the zone room's exits with {@code line} on the
   * way; whether anything matched or moved the player.
   */
  static boolean search(
      ExecutionContext ctx, MushObject player, String evaluated, String raw, String line) {
    return new UserCommands(ctx, player, evaluated, raw).run(line);
  }

  private boolean run(String line) {
    if (config.matchOwnCommands()
        && (player.getType() != ObjectType.PLAYER || config.playerMatchOwnCommands())
        && match(player, true)) {
      matched++;
      stop = player.hasFlag(Flag.STOP);
    }
    boolean hasLocation = player.getType().hasLocation();
    MushObject loc = db.get(player.getLocation());
    if (!stop && hasLocation && loc != null) {
      listCheck(loc.getContents(), true);
      if (!stop && match(loc, true)) {
        matched++;
        stop = loc.hasFlag(Flag.STOP);
      }
    }
    if (!stop && player.getType().hasContents()) {
      listCheck(player.getContents(), true);
    }
    if (hasLocation && MushObject.isGood(loc)) {
      if (matched == 0 && config.localMasterRooms()) {
        localMasters(db.get(loc.getParent()));
      }
      MushObject zone = db.get(loc.getZone());
      if (matched == 0 && config.haveZones() && MushObject.isGood(zone)) {
        if (zone.getType() == ObjectType.ROOM) {
          if (!player.getLocation().equals(player.getZone())) {
            if (MoveCommands.typedZoneExit(ctx, line)) {
              return true;
            }
            if (!stop) {
              listCheck(zone.getContents(), true);
            }
          }
        } else if (!stop && match(zone, true)) {
          matched++;
        }
      }
    }
    if (matched == 0 && config.localMasterRooms()) {
      DbRef parent = player.getParent();
      if (!hasLocation
          || !MushObject.isGood(loc)
          || (!parent.equals(player.getLocation()) && !parent.equals(loc.getParent()))) {
        localMasters(db.get(parent));
      }
    }
    MushObject ownZone = db.get(player.getZone());
    if (!stop
        && matched == 0
        && config.haveZones()
        && MushObject.isGood(ownZone)
        && (!hasLocation || !MushObject.isGood(loc) || !loc.getZone().equals(player.getZone()))
        && match(ownZone, true)) {
      matched++;
    }
    MushObject master = db.get(config.masterRoom());
    if (!stop && matched == 0 && MushObject.isGood(master) && master.getType().hasContents()) {
      listCheck(master.getContents(), false);
      if (!stop && match(master, false)) {
        matched++;
      }
    }
    return matched > 0;
  }

  /** The 2.2-style local master rooms: up a ZONE parent chain, each one's contents, no parents. */
  private void localMasters(MushObject parent) {
    for (int count = 0;
        matched == 0
            && !stop
            && MushObject.isGood(parent)
            && parent.hasFlag(Flag.ZONE)
            && count < config.parentRecursionLimit();
        count++) {
      if (parent.getType().hasContents()) {
        listCheck(parent.getContents(), false);
      }
      parent = db.get(parent.getParent());
    }
  }

  /** {@code list_check}: each object of a contents list but the player; a STOP match ends it. */
  private void listCheck(DbRef head, boolean checkParents) {
    boolean any = false;
    DbRef ref = head;
    for (int guard = db.top(); !ref.equals(DbRef.NOTHING) && guard >= 0; guard--) {
      MushObject thing = db.get(ref);
      if (thing == null) {
        break;
      }
      if (thing != player && match(thing, checkParents)) {
        any = true;
        if (thing.hasFlag(Flag.STOP)) {
          stop = true;
          break;
        }
      }
      ref = thing.getNext().equals(ref) ? DbRef.NOTHING : thing.getNext();
    }
    if (any) {
      matched++;
    }
  }

  private boolean match(MushObject thing, boolean checkParents) {
    return CommandPatterns.match(
        ctx, thing, player, CommandPatterns.COMMAND, evaluated, raw, checkParents);
  }
}
