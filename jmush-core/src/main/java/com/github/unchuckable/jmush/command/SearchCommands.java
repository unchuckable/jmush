package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.ControlFlag;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Search;
import com.github.unchuckable.jmush.mushcode.StringUtils;
import java.util.BitSet;
import java.util.List;

/**
 * {@code walkdb.c}'s and {@code look.c}'s database walks: {@code @search}, {@code @find}, {@code
 * @stats} and {@code @entrances}, each costing {@code search_cost}; and the mark bits: {@code
 * @mark}, {@code @mark_all} and {@code @apply_marked}.
 */
final class SearchCommands {

  private static final int SRCH_SEARCH = 1;
  private static final int SRCH_MARK = 2;
  private static final int MARK_SET = 0;
  private static final int MARK_CLEAR = 1;

  private static final int STAT_PLAYER = 0;
  private static final int STAT_ALL = 1;
  private static final int STAT_ME = 2;

  private SearchCommands() {
    // static helpers, do not instantiate
  }

  /**
   * {@code do_search}: the matches by type -- rooms, exits, objects, garbage, players -- and a
   * count.
   */
  @MushCommand(
      name = "@search",
      key = SRCH_SEARCH,
      callSequence = CallSequence.ONE_ARG | CallSequence.NOINTERP)
  @MushCommand(
      name = "@mark",
      perms = CommandAccess.WIZARD,
      key = SRCH_MARK,
      callSequence = CallSequence.ONE_ARG | CallSequence.NOINTERP,
      switches = {
        @CommandSwitch(name = "set", minLength = 1, key = MARK_SET),
        @CommandSwitch(name = "clear", minLength = 1, key = MARK_CLEAR)
      })
  private static void search(
      ExecutionContext ctx, MushObject player, Database db, int key, String arg) {
    if (key != SRCH_SEARCH && db.isEnabled(ControlFlag.CLEANING)) {
      markDisabled(ctx, player);
      return;
    }
    Search search = Search.setup(ctx, arg);
    if (search == null) {
      return;
    }
    List<MushObject> found = search.perform(ctx);
    if (key != SRCH_SEARCH) {
      // search_mark: only the bare @mark has SRCH_MARK; /set and /clear pass C's MARK_SET and
      // MARK_CLEAR, which search_mark takes for unmarking
      boolean mark = key == SRCH_MARK;
      BitSet marks = db.marks();
      int changed = 0;
      for (MushObject x : found) {
        int n = x.getDbRef().number();
        if (marks.get(n) != mark) {
          marks.set(n, mark);
          changed++;
        }
      }
      Notify.notify(ctx, player, changed + " objects " + (mark ? "" : "un") + "marked");
      return;
    }
    ObjectType only = search.type();
    boolean any = search.impossibleType();
    int rooms = 0;
    int exits = 0;
    int things = 0;
    int garbage = 0;
    int players = 0;
    boolean destitute = true;
    if (only == null && !any || only == ObjectType.ROOM) {
      for (MushObject x : found) {
        if (x.getType() != ObjectType.ROOM) {
          continue;
        }
        if (rooms++ == 0) {
          destitute = false;
          Notify.notify(ctx, player, "\nROOMS:");
        }
        Notify.notify(ctx, player, unparse(ctx, player, x.getDbRef()));
      }
    }
    if (only == null && !any || only == ObjectType.EXIT) {
      for (MushObject x : found) {
        if (x.getType() != ObjectType.EXIT) {
          continue;
        }
        if (exits++ == 0) {
          destitute = false;
          Notify.notify(ctx, player, "\nEXITS:");
        }
        Notify.notify(
            ctx,
            player,
            Lbuf.cap(
                unparse(ctx, player, x.getDbRef())
                    + " [from "
                    + nowhere(ctx, player, x.getExits())
                    + " to "
                    + nowhere(ctx, player, x.getLocation())
                    + "]"));
      }
    }
    if (only == null && !any || only == ObjectType.THING) {
      for (MushObject x : found) {
        if (x.getType() != ObjectType.THING) {
          continue;
        }
        if (things++ == 0) {
          destitute = false;
          Notify.notify(ctx, player, "\nOBJECTS:");
        }
        Notify.notify(ctx, player, withOwner(ctx, player, x));
      }
    }
    if (only == null && !any || only == ObjectType.GARBAGE) {
      for (MushObject x : found) {
        if (x.getType() != ObjectType.GARBAGE) {
          continue;
        }
        if (garbage++ == 0) {
          destitute = false;
          Notify.notify(ctx, player, "\nGARBAGE:");
        }
        Notify.notify(ctx, player, withOwner(ctx, player, x));
      }
    }
    if (only == null && !any || only == ObjectType.PLAYER) {
      for (MushObject x : found) {
        if (x.getType() != ObjectType.PLAYER) {
          continue;
        }
        if (players++ == 0) {
          destitute = false;
          Notify.notify(ctx, player, "\nPLAYERS:");
        }
        String line = unparse(ctx, player, x.getDbRef());
        if (search.wizard()) {
          line += " [location: " + unparse(ctx, player, x.getLocation()) + "]";
        }
        Notify.notify(ctx, player, Lbuf.cap(line));
      }
    }
    if (destitute) {
      Notify.notify(ctx, player, "Nothing found.");
    } else {
      Notify.notify(
          ctx,
          player,
          "\nFound:  Rooms..."
              + rooms
              + "  Exits..."
              + exits
              + "  Objects..."
              + things
              + "  Players..."
              + players
              + "  Garbage..."
              + garbage);
    }
  }

  /** {@code er_mark_disabled}: the mark commands refused while {@code @dbck} runs on its own. */
  private static void markDisabled(ExecutionContext ctx, MushObject player) {
    Notify.notify(ctx, player, "The mark commands are not allowed while DB cleaning is enabled.");
    Notify.notify(
        ctx, player, "Use the '@disable cleaning' command to disable automatic cleaning.");
    Notify.notify(ctx, player, "Remember to '@unmark_all' before re-enabling automatic cleaning.");
  }

  /** {@code do_markall}: marks (or with {@code /clear} unmarks) every object. */
  @MushCommand(
      name = "@mark_all",
      perms = CommandAccess.WIZARD,
      key = MARK_SET,
      callSequence = CallSequence.NO_ARGS,
      switches = {
        @CommandSwitch(name = "set", minLength = 1, key = MARK_SET),
        @CommandSwitch(name = "clear", minLength = 1, key = MARK_CLEAR)
      })
  private static void markAll(ExecutionContext ctx, MushObject player, Database db, int key) {
    if (db.isEnabled(ControlFlag.CLEANING)) {
      markDisabled(ctx, player);
      return;
    }
    db.markAll(key == MARK_SET);
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notify(ctx, player, "Done.");
    }
  }

  /**
   * {@code do_apply_marked}: queues the command once per marked object, by dbref, with {@code ##}
   * its dbref and {@code #@} the player's dbref number: C passes {@code bind_and_queue} no
   * position, and on the oracle that's what turns up there.
   */
  @MushCommand(
      name = "@apply_marked",
      perms = CommandAccess.WIZARD | CommandAccess.GBL_INTERP,
      callSequence =
          CallSequence.ONE_ARG
              | CallSequence.CMDARG
              | CallSequence.NOINTERP
              | CallSequence.STRIP_AROUND)
  private static void applyMarked(
      ExecutionContext ctx, MushObject player, Database db, String command) {
    if (db.isEnabled(ControlFlag.CLEANING)) {
      markDisabled(ctx, player);
      return;
    }
    BitSet marks = db.marks();
    MushObject cause = ctx.getEnactor();
    // C calls bind_and_queue without its position argument; what the oracle reads there is the
    // player's dbref number (#1 for God, #6 for another wizard), every time
    String position = Integer.toString(player.getDbRef().number());
    for (int i = 0; i < db.top(); i++) {
      if (marks.get(i)) {
        String bound = StringUtils.replaceString("##", "#" + i, command);
        ControlCommands.queue(ctx, player, cause, StringUtils.replaceString("#@", position, bound));
      }
    }
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notify(ctx, player, "Done.");
    }
  }

  private static String unparse(ExecutionContext ctx, MushObject player, DbRef ref) {
    return Looking.unparseObject(ctx, player, ref, false);
  }

  private static String nowhere(ExecutionContext ctx, MushObject player, DbRef ref) {
    return ref.equals(DbRef.NOTHING) ? "NOWHERE" : unparse(ctx, player, ref);
  }

  private static String withOwner(ExecutionContext ctx, MushObject player, MushObject x) {
    return Lbuf.cap(
        unparse(ctx, player, x.getDbRef())
            + " [owner: "
            + unparse(ctx, player, x.getOwner())
            + "]");
  }

  /**
   * {@code do_find}: what one controls, exits aside, whose name has a word starting with the text.
   */
  @MushCommand(name = "@find", callSequence = CallSequence.ONE_ARG | CallSequence.INTERP)
  private static void find(ExecutionContext ctx, MushObject player, Database db, String arg) {
    if (!Money.payFor(db, player, db.config().searchCost())) {
      Notify.notifyQuiet(
          ctx, player, "You don't have enough " + db.config().moneyNamePlural() + ".");
      return;
    }
    Search.Range range = Search.parseRange(db, arg);
    String name = range.text() == null ? "" : range.text();
    for (int i = range.low(); i <= range.high(); i++) {
      MushObject x = db.get(i);
      if (x != null
          && x.getType() != ObjectType.EXIT
          && AttributeAccess.controls(ctx, player, x)
          && (name.isEmpty() || NameMatching.stringMatch(db.text(), x.getName(), name))) {
        Notify.notify(ctx, player, unparse(ctx, player, x.getDbRef()));
      }
    }
    Notify.notify(ctx, player, "***End of List***");
  }

  /**
   * {@code do_stats}: the database's size and next free dbref, or (with {@code /all}, {@code /me}
   * or a player's name) its objects by type.
   */
  @MushCommand(
      name = "@stats",
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(name = "all", minLength = 1, key = STAT_ALL),
        @CommandSwitch(name = "me", minLength = 1, key = STAT_ME),
        @CommandSwitch(name = "player", minLength = 1, key = STAT_PLAYER)
      })
  private static void stats(
      ExecutionContext ctx, MushObject player, Database db, int key, String name) {
    MushObject owner;
    switch (key) {
      case STAT_ALL -> owner = null;
      case STAT_ME -> owner = db.get(player.getOwner());
      case STAT_PLAYER -> {
        if (name.isEmpty()) {
          DbRef free = db.freelistHead();
          Notify.notify(
              ctx,
              player,
              "The universe contains "
                  + db.top()
                  + " objects (next free is #"
                  + (free.equals(DbRef.NOTHING) ? db.top() : free.number())
                  + ").");
          return;
        }
        owner = ObjectMatching.lookupPlayer(db, player, name);
        if (owner == null) {
          Notify.notify(ctx, player, "Not found.");
          return;
        }
      }
      default -> {
        Notify.notify(ctx, player, "Illegal combination of switches.");
        return;
      }
    }
    Search.Stats s = Search.stats(ctx, owner);
    if (s == null) {
      return;
    }
    Notify.notify(
        ctx,
        player,
        s.total()
            + " objects = "
            + s.rooms()
            + " rooms, "
            + s.exits()
            + " exits, "
            + s.things()
            + " things, "
            + s.players()
            + " players. ("
            + s.unknown()
            + " unknown, "
            + s.going()
            + " going, "
            + s.garbage()
            + " garbage)");
  }

  /**
   * {@code do_entrances}: what leads to something (here by default) -- exits to it, rooms dropping
   * to it, things and players homed there, its children and the objects forwarding to it -- among
   * the objects one may examine (all, for something one may examine).
   */
  @MushCommand(
      name = "@entrances",
      perms = CommandAccess.NO_GUEST,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP)
  private static void entrances(ExecutionContext ctx, MushObject player, Database db, String arg) {
    Search.Range range = Search.parseRange(db, arg);
    String name = range.text();
    MushObject thing;
    if (name == null || name.isEmpty()) {
      thing = player.getType().hasLocation() ? db.get(player.getLocation()) : player;
      if (!MushObject.isGood(thing)) {
        return;
      }
    } else {
      thing = Matching.matchThing(ctx, name);
      if (!MushObject.isGood(thing)) {
        return;
      }
    }
    if (!Money.payFor(db, player, db.config().searchCost())) {
      Notify.notify(ctx, player, "You don't have enough " + db.config().moneyNamePlural() + ".");
      return;
    }
    DbRef target = thing.getDbRef();
    boolean controlThing = AttributeAccess.examinable(ctx, player, thing);
    int count = 0;
    for (int i = range.low(); i <= range.high(); i++) {
      MushObject x = db.get(i);
      if (x == null || !(controlThing || AttributeAccess.examinable(ctx, player, x))) {
        continue;
      }
      switch (x.getType()) {
        case EXIT -> {
          if (target.equals(x.getLocation())) {
            Notify.notify(
                ctx, player, unparse(ctx, player, x.getExits()) + " (" + x.getName() + ")");
            count++;
          }
        }
        case ROOM -> {
          if (target.equals(x.getLocation())) {
            Notify.notify(ctx, player, unparse(ctx, player, x.getDbRef()) + " [dropto]");
            count++;
          }
        }
        case THING, PLAYER -> {
          if (target.equals(x.getLink())) {
            Notify.notify(ctx, player, unparse(ctx, player, x.getDbRef()) + " [home]");
            count++;
          }
        }
        default -> {}
      }
      if (target.equals(x.getParent())) {
        Notify.notify(ctx, player, unparse(ctx, player, x.getDbRef()) + " [parent]");
        count++;
      }
      if (x.hasFlag(Flag.HAS_FORWARDLIST)) {
        String list = AttributeAccess.get(x, BuiltinAttributes.FORWARDLIST).text();
        for (MushObject forward : Notify.forwardList(db, list)) {
          if (forward == thing) {
            Notify.notify(ctx, player, unparse(ctx, player, x.getDbRef()) + " [forward]");
            count++;
          }
        }
      }
    }
    Notify.notify(ctx, player, count + " entrance" + (count == 1 ? "" : "s") + " found.");
  }
}
