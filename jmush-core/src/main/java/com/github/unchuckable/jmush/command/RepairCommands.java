package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectNames;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.Set;

/**
 * Raw database repair: {@code db.c}'s {@code @fixdb}, which sets an object's fields directly (no
 * list surgery, no checks beyond matching), and {@code object.c}'s {@code @freelist}.
 */
final class RepairCommands {

  static final int FIXDB_OWNER = 1;
  static final int FIXDB_LOC = 2;
  static final int FIXDB_CON = 4;
  static final int FIXDB_EXITS = 8;
  static final int FIXDB_NEXT = 16;
  static final int FIXDB_PENNIES = 32;
  static final int FIXDB_NAME = 64;

  private RepairCommands() {
    // static helpers, do not instantiate
  }

  /**
   * {@code do_fixdb}: {@code @fixdb/<field> <object>=<value>}. Object-valued fields take a matched
   * object -- a failed match tells the player and sets {@code #-1} anyway, as in C -- and {@code
   * /pennies} a number; {@code /rename} renames by the player-name rules (a non-player's
   * unreasonable name only warns). Without a switch nothing happens.
   */
  @MushCommand(
      name = "@fixdb",
      perms = CommandAccess.GOD,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(
            name = "contents",
            minLength = 1,
            perms = CommandAccess.GOD,
            key = FIXDB_CON),
        @CommandSwitch(name = "exits", minLength = 1, perms = CommandAccess.GOD, key = FIXDB_EXITS),
        @CommandSwitch(
            name = "location",
            minLength = 1,
            perms = CommandAccess.GOD,
            key = FIXDB_LOC),
        @CommandSwitch(name = "next", minLength = 1, perms = CommandAccess.GOD, key = FIXDB_NEXT),
        @CommandSwitch(name = "owner", minLength = 1, perms = CommandAccess.GOD, key = FIXDB_OWNER),
        @CommandSwitch(
            name = "pennies",
            minLength = 1,
            perms = CommandAccess.GOD,
            key = FIXDB_PENNIES),
        @CommandSwitch(name = "rename", minLength = 1, perms = CommandAccess.GOD, key = FIXDB_NAME)
      })
  private static void fixdb(
      ExecutionContext ctx, MushObject player, Database db, int key, String what, String value) {
    MushObject thing = noisyMatch(ctx, player, what);
    if (thing == null) {
      return;
    }
    String arg2 = value == null ? "" : value;
    DbRef res = DbRef.NOTHING;
    int pennies = 0;
    switch (key) {
      case FIXDB_OWNER, FIXDB_LOC, FIXDB_CON, FIXDB_EXITS, FIXDB_NEXT -> {
        MushObject found = noisyMatch(ctx, player, arg2);
        res = found == null ? DbRef.NOTHING : found.getDbRef();
      }
      case FIXDB_PENNIES -> pennies = CNumbers.atoi(arg2);
      default -> {
        // the rest need no value looked up
      }
    }
    boolean quiet = player.hasFlag(Flag.QUIET);
    String told =
        switch (key) {
          case FIXDB_OWNER -> {
            thing.setOwner(res);
            yield "Owner set to " + res;
          }
          case FIXDB_LOC -> {
            thing.setLocation(res);
            yield "Location set to " + res;
          }
          case FIXDB_CON -> {
            thing.setContents(res);
            yield "Contents set to " + res;
          }
          case FIXDB_EXITS -> {
            thing.setExits(res);
            yield "Exits set to " + res;
          }
          case FIXDB_NEXT -> {
            thing.setNext(res);
            yield "Next set to " + res;
          }
          case FIXDB_PENNIES -> {
            thing.setPennies(pennies);
            yield "Pennies set to " + pennies;
          }
          case FIXDB_NAME -> rename(ctx, player, db, thing, arg2) ? "Name set to " + arg2 : null;
          default -> null;
        };
    if (told == null) {
      return;
    }
    GameLog.at(db.config(), LogCategory.WIZARD)
        .addKeyValue("player", GameLog.object(player))
        .addKeyValue("object", GameLog.object(thing))
        .addKeyValue("change", told)
        .log("@fixdb");
    if (!quiet) {
      Notify.notify(ctx, player, told);
    }
  }

  /** {@code @fixdb/rename}: false, the player told, if a player's name can't be used. */
  private static boolean rename(
      ExecutionContext ctx, MushObject player, Database db, MushObject thing, String name) {
    if (thing.getType() == ObjectType.PLAYER) {
      if (!ObjectNames.okPlayerName(db.text(), name, db.config().playerNameSpaces())) {
        Notify.notify(ctx, player, "That's not a good name for a player.");
        return false;
      }
      if (ObjectMatching.lookupPlayer(db, null, name, false) != null) {
        Notify.notify(ctx, player, "That name is already in use.");
        return false;
      }
      GameLog.at(db.config(), LogCategory.SECURITY)
          .addKeyValue("player", GameLog.object(player))
          .addKeyValue("renamed", GameLog.object(thing))
          .addKeyValue("name", name)
          .log("player renamed");
      if (player.hasFlag(Flag.SUSPECT)) {
        Notify.rawBroadcast(
            ctx, Flag.WIZARD, "[Suspect] " + thing.getName() + " renamed to " + name);
      }
    } else if (!ObjectNames.okName(db.text(), name)) {
      Notify.notify(ctx, player, "Warning: That is not a reasonable name.");
    }
    thing.setName(name);
    return true;
  }

  /** {@code init_match(..., NOTYPE)}, {@code match_everything(0)}, {@code noisy_match_result}. */
  private static MushObject noisyMatch(ExecutionContext ctx, MushObject player, String what) {
    ObjectMatching md = ObjectMatching.init(ctx, player, what == null ? "" : what, null);
    md.matchEverything(Set.of());
    MushObject found = md.result();
    if (found == null) {
      Notify.notify(
          ctx, player, md.isAmbiguous() ? Matching.AMBIGUOUS_MESSAGE : Matching.NOMATCH_MESSAGE);
    }
    return found;
  }

  /**
   * {@code do_freelist}: moves a clean garbage object, given as {@code #n}, to the head of the
   * freelist, so the next object created gets its dbref. Its predecessor on the freelist (any
   * object linked to it) is relinked past it, which needs that one to be clean too.
   */
  @MushCommand(
      name = "@freelist",
      perms = CommandAccess.WIZARD,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP)
  private static void freelist(ExecutionContext ctx, MushObject player, Database db, String str) {
    String text = str == null ? "" : str;
    if (!text.startsWith("#") || text.length() == 1) {
      Notify.notify(ctx, player, Matching.NOMATCH_MESSAGE);
      return;
    }
    int number = CNumbers.atoi(text.substring(1));
    if (number < 0 || number >= db.top()) {
      Notify.notify(ctx, player, Matching.NOMATCH_MESSAGE);
      return;
    }
    MushObject thing = db.get(number);
    if (!Database.isClean(thing)) {
      Notify.notify(ctx, player, "That object is not clean garbage.");
      return;
    }
    if (db.freelistHead().equals(thing.getDbRef())) {
      Notify.notify(ctx, player, "That object is already at the head of the freelist.");
      return;
    }
    for (int i = 0; i < db.top(); i++) {
      MushObject x = db.get(i);
      if (x != null && x.getLink().equals(thing.getDbRef())) {
        if (Database.isClean(x)) {
          x.setLink(thing.getLink());
          break; // shouldn't have more than one linkage
        }
        Notify.notify(ctx, player, "Unable to relink freelist at this time.");
        return;
      }
    }
    thing.setLink(db.freelistHead());
    db.setFreelistHead(thing.getDbRef());
    Notify.notify(ctx, player, "Object placed at the head of the freelist.");
  }
}
