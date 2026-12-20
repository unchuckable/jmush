package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Verbs;
import java.util.Set;

/**
 * The movement and looking commands: {@code goto} ({@code do_move}, also {@code home}), {@code
 * enter} and {@code leave} ({@code do_enter}/{@code do_leave}), {@code look} ({@code do_look}) and
 * {@code @teleport} ({@code do_teleport}), plus {@code process_command}'s own {@code home},
 * exit-name and enter/leave-alias steps.
 */
final class MoveCommands {

  private static final int MOVE_QUIET = 1;
  private static final int LOOK_LOOK = 1;
  private static final int LOOK_OUTSIDE = 8;
  private static final int TELEPORT_DEFAULT = 1;
  private static final int TELEPORT_QUIET = 2;

  /** C's {@code NOPERM} status dbref. */
  private static final DbRef NOPERM = new DbRef(-4);

  private static final Set<ObjectMatching.Option> NONE = Set.of();

  private MoveCommands() {
    // static helpers, do not instantiate
  }

  // --- process_command's own steps ---

  /**
   * {@code process_command}'s {@code home} check: true if {@code line} is {@code home} (any case),
   * which then ran.
   */
  static boolean typedHome(ExecutionContext ctx, String line) {
    if (!NameMatching.stringCompare(ctx.database().text(), line, "home")) {
      return false;
    }
    MushObject player = ctx.getExecutor();
    if (isFixed(ctx.database(), player) && !AttributeAccess.isWizRoy(ctx.database(), player)) {
      Notify.notify(ctx, player, ctx.database().config().fixedHomeMessage());
      return true;
    }
    move(ctx, player, ctx.database(), 0, "home");
    return true;
  }

  /**
   * {@code process_command}'s exit step (for those allowed {@code goto}): an exit of the location
   * or its parents named {@code line}, else one of the master room's. True if one was taken.
   */
  static boolean typedExit(ExecutionContext ctx, String line, CommandEntry gotoEntry) {
    MushObject player = ctx.getExecutor();
    Database db = ctx.database();
    if (gotoEntry == null || !CommandAccess.check(db, player, gotoEntry.perms())) {
      return false;
    }
    ObjectMatching md = ObjectMatching.initCheckKeys(ctx, player, line, ObjectType.EXIT);
    md.matchExitWithParents();
    MushObject exit = md.lastResult();
    if (exit != null) {
      takeExit(ctx, line, exit, false);
      return true;
    }
    md = ObjectMatching.initCheckKeys(ctx, player, line, ObjectType.EXIT);
    md.matchMasterExit();
    exit = md.lastResult();
    if (exit != null) {
      takeExit(ctx, line, exit, true);
      return true;
    }
    return false;
  }

  /**
   * Moves through a matched exit, between {@code goto}'s hooks; or, with {@code exit_calls_move},
   * runs whatever command {@code goto} is now as if {@code goto <line>} had been typed (so an exit
   * {@code goto} itself doesn't find needs {@code move_match_more}).
   */
  private static void takeExit(ExecutionContext ctx, String line, MushObject exit, boolean divest) {
    Database db = ctx.database();
    if (db.config().exitCallsMove()) {
      CommandProcessor processor = db.extension(CommandProcessor.class);
      CommandEntry entry = processor.table().lookup("goto");
      if (entry != null) {
        processor.processCmdent(ctx, entry, null, false, line, entry.name() + " " + line);
      }
      return;
    }
    CommandHooks hooks = CommandHooks.ofBuiltin(db, "goto");
    CommandHooks.run(ctx, hooks, true);
    Movement.moveExit(ctx, ctx.getExecutor(), exit, divest, Movement.NOGO_MESSAGE, 0);
    CommandHooks.run(ctx, hooks, false);
  }

  /**
   * {@code process_command}'s zone step (after the {@code $}-commands): with zones on, if the
   * location's zone is a room and the player isn't in its own zone, that room's exits.
   */
  static boolean typedZoneExit(ExecutionContext ctx, String line) {
    MushObject player = ctx.getExecutor();
    Database db = ctx.database();
    if (!player.getType().hasLocation() || !db.config().haveZones()) {
      return false;
    }
    MushObject loc = db.get(player.getLocation());
    if (!MushObject.isGood(loc) || loc.getZone().equals(DbRef.NOTHING)) {
      return false;
    }
    MushObject zone = db.get(loc.getZone());
    if (zone == null
        || zone.getType() != ObjectType.ROOM
        || player.getLocation().equals(player.getZone())) {
      return false;
    }
    ObjectMatching md = ObjectMatching.initCheckKeys(ctx, player, line, ObjectType.EXIT);
    md.matchZoneExit();
    MushObject exit = md.lastResult();
    if (exit == null) {
      return false;
    }
    takeExit(ctx, line, exit, true);
    return true;
  }

  // --- goto ---

  /** {@code do_move}: {@code home}, or through the exit named {@code direction}. */
  @MushCommand(
      name = "goto",
      perms = CommandAccess.LOCATION,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP,
      switches = @CommandSwitch(name = "quiet", minLength = 1, key = MOVE_QUIET))
  static void move(
      ExecutionContext ctx, MushObject player, Database db, int key, String direction) {
    if (NameMatching.stringCompare(db.text(), direction, "home")) {
      if (isFixed(db, player) && !AttributeAccess.isWizRoy(db, player)) {
        Notify.notify(ctx, player, db.config().fixedHomeMessage());
        return;
      }
      MushObject loc = db.get(player.getLocation());
      if (!player.getLocation().equals(DbRef.NOTHING)
          && loc != null
          && !AttributeAccess.isDark(db, player)
          && !AttributeAccess.isDark(db, loc)) {
        Notify.notifyExcept(ctx, loc, player, player, player.getName() + " goes home.");
      }
      for (int i = 0; i < 3; i++) {
        Notify.notify(ctx, player, "There's no place like home...");
      }
      Movement.viaGeneric(ctx, player, DbRef.HOME, null, 0);
      Movement.divest(ctx, player);
      Movement.stickyDropto(ctx, loc, player);
      return;
    }
    MushObject exit;
    boolean ambiguous = false;
    if (db.config().moveMatchMore()) {
      ObjectMatching md = ObjectMatching.initCheckKeys(ctx, player, direction, ObjectType.EXIT);
      md.matchExitWithParents();
      exit = md.lastResult();
      if (exit == null) {
        md = ObjectMatching.initCheckKeys(ctx, player, direction, ObjectType.EXIT);
        md.matchMasterExit();
        exit = md.lastResult();
      }
      if (exit == null) {
        md = ObjectMatching.initCheckKeys(ctx, player, direction, ObjectType.EXIT);
        md.matchZoneExit();
        exit = md.lastResult();
      }
    } else {
      ObjectMatching md = ObjectMatching.initCheckKeys(ctx, player, direction, ObjectType.EXIT);
      md.matchExit();
      exit = md.result();
      ambiguous = md.isAmbiguous();
    }
    if (exit == null) {
      Notify.notify(
          ctx, player, ambiguous ? "I don't know which way you mean!" : Movement.NOGO_MESSAGE);
      return;
    }
    int quiet =
        (key & MOVE_QUIET) != 0 && AttributeAccess.controls(ctx, player, exit)
            ? Movement.HUSH_EXIT
            : 0;
    Movement.moveExit(ctx, player, exit, false, Movement.NOGO_MESSAGE, quiet);
  }

  // --- enter, leave ---

  /** {@code do_enter}: into a neighbor (or, with long fingers, anything by dbref). */
  @MushCommand(
      name = "enter",
      perms = CommandAccess.LOCATION,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP,
      switches = @CommandSwitch(name = "quiet", minLength = 1, key = MOVE_QUIET))
  static void enter(ExecutionContext ctx, MushObject player, Database db, int key, String what) {
    ObjectMatching md = ObjectMatching.init(ctx, player, what, ObjectType.THING);
    md.matchNeighbor();
    if (AttributeAccess.longFingers(db, player)) {
      md.matchAbsolute();
    }
    MushObject thing = md.result();
    if (thing == null) {
      Notify.notify(
          ctx, player, md.isAmbiguous() ? Matching.AMBIGUOUS_MESSAGE : Matching.NOMATCH_MESSAGE);
      return;
    }
    if (thing.getType() == ObjectType.PLAYER || thing.getType() == ObjectType.THING) {
      boolean quiet = (key & MOVE_QUIET) != 0 && AttributeAccess.controls(ctx, player, thing);
      enterInternal(ctx, player, thing, quiet);
    } else {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
    }
  }

  /**
   * {@code do_enter_internal}: {@code thing} must be ENTER_OK or controlled, and its EnterLock
   * passed; else its {@code Efail} messages.
   */
  static void enterInternal(
      ExecutionContext ctx, MushObject player, MushObject thing, boolean quiet) {
    Database db = ctx.database();
    if (!isEnterOk(thing) && !AttributeAccess.controls(ctx, player, thing)) {
      Verbs.perform(
          ctx,
          player,
          thing,
          BuiltinAttributes.EFAIL,
          Matching.NOPERM_MESSAGE,
          quiet ? null : BuiltinAttributes.OEFAIL,
          null,
          quiet ? null : BuiltinAttributes.AEFAIL);
    } else if (player == thing) {
      Notify.notify(ctx, player, "You can't enter yourself!");
    } else if (Locks.couldDoit(ctx, player, thing, BuiltinAttributes.LENTER)) {
      MushObject loc = db.get(player.getLocation());
      Movement.viaGeneric(ctx, player, thing.getDbRef(), null, quiet ? Movement.HUSH_ENTER : 0);
      Movement.divest(ctx, player);
      Movement.stickyDropto(ctx, loc, player);
    } else {
      Verbs.perform(
          ctx,
          player,
          thing,
          BuiltinAttributes.EFAIL,
          "You can't enter that.",
          quiet ? null : BuiltinAttributes.OEFAIL,
          null,
          quiet ? null : BuiltinAttributes.AEFAIL);
    }
  }

  /** {@code do_leave}: out of the thing or player one is in, past its LeaveLock. */
  @MushCommand(
      name = "leave",
      perms = CommandAccess.LOCATION,
      callSequence = CallSequence.NO_ARGS | CallSequence.INTERP,
      switches = @CommandSwitch(name = "quiet", minLength = 1, key = MOVE_QUIET))
  static void leave(ExecutionContext ctx, MushObject player, Database db, int key) {
    MushObject loc = db.get(player.getLocation());
    if (!MushObject.isGood(loc) || loc.getType() == ObjectType.ROOM || loc.hasFlag(Flag.GOING)) {
      Notify.notify(ctx, player, "You can't leave.");
      return;
    }
    boolean quiet = (key & MOVE_QUIET) != 0 && AttributeAccess.controls(ctx, player, loc);
    if (Locks.couldDoit(ctx, player, loc, BuiltinAttributes.LLEAVE)) {
      Movement.viaGeneric(ctx, player, loc.getLocation(), null, quiet ? Movement.HUSH_LEAVE : 0);
    } else {
      Verbs.perform(
          ctx,
          player,
          loc,
          BuiltinAttributes.LFAIL,
          "You can't leave.",
          quiet ? null : BuiltinAttributes.OLFAIL,
          null,
          quiet ? null : BuiltinAttributes.ALFAIL);
    }
  }

  /**
   * {@code process_command}'s enter/leave aliases, tried with the evaluated line after the table:
   * the location's {@code LeaveAlias} runs {@code leave}, a neighbor's {@code EnterAlias} enters it
   * -- each only for those allowed the command. True if one matched (and ran).
   */
  static boolean typedAlias(
      ExecutionContext ctx, String line, CommandEntry enterEntry, CommandEntry leaveEntry) {
    MushObject player = ctx.getExecutor();
    Database db = ctx.database();
    MushObject loc = db.get(player.getLocation());
    if (!player.getType().hasLocation() || !MushObject.isGood(loc)) {
      return false;
    }
    if (leaveEntry != null && CommandAccess.check(db, player, leaveEntry.perms())) {
      String aliases = AttributeAccess.getInherited(db, loc, BuiltinAttributes.LALIAS).text();
      if (!aliases.isEmpty() && NameMatching.matchesExitFromList(db.text(), line, aliases)) {
        CommandHooks hooks = CommandHooks.ofBuiltin(db, "leave");
        CommandHooks.run(ctx, hooks, true);
        leave(ctx, player, db, 0);
        CommandHooks.run(ctx, hooks, false);
        return true;
      }
    }
    if (enterEntry != null && CommandAccess.check(db, player, enterEntry.perms())) {
      for (MushObject thing : Locations.contents(db, loc)) {
        String aliases = AttributeAccess.getInherited(db, thing, BuiltinAttributes.EALIAS).text();
        if (!aliases.isEmpty() && NameMatching.matchesExitFromList(db.text(), line, aliases)) {
          CommandHooks hooks = CommandHooks.ofBuiltin(db, "enter");
          CommandHooks.run(ctx, hooks, true);
          enterInternal(ctx, player, thing, false);
          CommandHooks.run(ctx, hooks, false);
          return true;
        }
      }
    }
    return false;
  }

  /** {@code Fixed(player) || Fixed(Owner(player))}. */
  private static boolean isFixed(Database db, MushObject player) {
    MushObject owner = db.get(player.getOwner());
    return player.hasFlag(Flag.FIXED) || (owner != null && owner.hasFlag(Flag.FIXED));
  }

  // --- look ---

  /** {@code do_look}. */
  @MushCommand(
      name = "look",
      perms = CommandAccess.LOCATION,
      key = LOOK_LOOK,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP,
      switches = @CommandSwitch(name = "outside", minLength = 1, key = LOOK_OUTSIDE))
  private static void look(
      ExecutionContext ctx, MushObject player, Database db, int key, String name) {
    int lookKey = Looking.SHOW_ATTRIBUTES | Looking.SHOW_EXITS;
    if (!db.config().lookObeyTerse()) {
      lookKey |= Looking.OBEY_TERSE;
    }
    DbRef locRef = player.getLocation();
    if (name.isEmpty()) {
      lookHere(ctx, player, locRef, key, lookKey);
      return;
    }
    boolean outside = (key & LOOK_OUTSIDE) != 0;
    MushObject looker = outside ? db.get(locRef) : player;
    if (looker == null) {
      looker = player; // C would match from NOTHING: only absolute and player forms
    }
    ObjectMatching md = ObjectMatching.init(ctx, looker, name, null);
    md.matchExitWithParents();
    md.matchNeighbor();
    md.matchPossession();
    if (AttributeAccess.longFingers(db, player)) {
      md.matchAbsolute();
      md.matchPlayer();
    }
    md.matchHere();
    md.matchMe();
    md.matchMasterExit();
    DbRef found = status(md);
    if (!isGood(db, found)) {
      found = matchStatus(ctx, player, matchPossessed(ctx, player, looker, name, found, false));
    }
    if (found.equals(locRef)) {
      lookHere(ctx, player, found, key, lookKey);
      return;
    }
    MushObject thing = db.get(found);
    if (!MushObject.isGood(thing)) {
      return;
    }
    boolean obeyTerse = !db.config().lookObeyTerse();
    switch (thing.getType()) {
      case ROOM -> Looking.lookIn(ctx, player, found, lookKey);
      case THING, PLAYER -> {
        Looking.lookSimple(ctx, player, thing, obeyTerse);
        if (!thing.hasFlag(Flag.OPAQUE)
            && (!player.hasFlag(Flag.TERSE) || db.config().terseShowsContents())) {
          Looking.lookContents(ctx, player, thing, "Carrying:", Looking.ContentsStyle.NESTED);
        }
      }
      case EXIT -> {
        Looking.lookSimple(ctx, player, thing, obeyTerse);
        if (thing.hasFlag(Flag.TRANSPARENT) && isGood(db, thing.getLocation())) {
          Looking.lookIn(ctx, player, thing.getLocation(), lookKey & ~Looking.SHOW_ATTRIBUTES);
        }
      }
      default -> Looking.lookSimple(ctx, player, thing, obeyTerse);
    }
  }

  /** {@code look_here}: the location (with {@code /outside}, the one around it). */
  private static void lookHere(
      ExecutionContext ctx, MushObject player, DbRef ref, int key, int lookKey) {
    MushObject thing = ctx.database().get(ref);
    if (!MushObject.isGood(thing)) {
      return;
    }
    DbRef target = ref;
    if ((key & LOOK_OUTSIDE) != 0) {
      if (thing.getType() == ObjectType.ROOM || thing.hasFlag(Flag.OPAQUE)) {
        Notify.notifyQuiet(ctx, player, "You can't look outside.");
        return;
      }
      target = thing.getLocation();
    }
    Looking.lookIn(ctx, player, target, lookKey);
  }

  private static boolean isGood(Database db, DbRef ref) {
    return MushObject.isGood(db.get(ref));
  }

  /** {@code match_result()} as a dbref: the match, AMBIGUOUS or NOTHING. */
  static DbRef status(ObjectMatching md) {
    MushObject found = md.result();
    if (found != null) {
      return found.getDbRef();
    }
    return md.isAmbiguous() ? DbRef.AMBIGUOUS : DbRef.NOTHING;
  }

  /** {@code match_status}: the failure message for a status dbref (then NOTHING). */
  static DbRef matchStatus(ExecutionContext ctx, MushObject player, DbRef match) {
    String message;
    if (match.equals(DbRef.NOTHING)) {
      message = Matching.NOMATCH_MESSAGE;
    } else if (match.equals(DbRef.AMBIGUOUS)) {
      message = Matching.AMBIGUOUS_MESSAGE;
    } else if (match.equals(NOPERM)) {
      message = Matching.NOPERM_MESSAGE;
    } else {
      return match;
    }
    Notify.notify(ctx, player, message);
    return DbRef.NOTHING;
  }

  /** {@code promote_dflt}: NOPERM beats AMBIGUOUS beats NOTHING. */
  private static DbRef promote(DbRef old, DbRef next) {
    if (next.equals(NOPERM)) {
      return NOPERM;
    }
    if (next.equals(DbRef.AMBIGUOUS)) {
      return old.equals(NOPERM) ? old : next;
    }
    if (old.equals(NOPERM) || old.equals(DbRef.AMBIGUOUS)) {
      return old;
    }
    return DbRef.NOTHING;
  }

  /**
   * {@code match_possessed}: {@code box's coin} (or {@code box coin} -- C takes any {@code '} that
   * is followed by {@code s } or a space) as {@code coin} inside {@code box}, recursively; {@code
   * box} found among the neighbors and possessions (only possessions when looking inside
   * something). Dark or opaque containers need control, and with {@code checkEnter} ENTER_OK.
   */
  static DbRef matchPossessed(
      ExecutionContext ctx,
      MushObject player,
      MushObject thing,
      String target,
      DbRef dflt,
      boolean checkEnter) {
    Database db = ctx.database();
    if (isGood(db, dflt)) {
      return dflt;
    }
    int pos = 0;
    int length = target.length();
    while (pos < length) {
      int place = pos;
      int quote = target.indexOf('\'', place);
      if (quote < 0) {
        return dflt;
      }
      if (place == quote) {
        pos = quote + 1;
        continue;
      }
      pos = quote + 1;
      if (pos >= length) {
        return dflt;
      }
      char c = target.charAt(pos);
      if (c != 's' && c != 'S' && c != ' ') {
        continue;
      }
      if (c != ' ') {
        pos++;
        if (pos >= length) {
          return dflt;
        }
        if (target.charAt(pos) != ' ') {
          continue;
        }
      }
      ObjectMatching md = ObjectMatching.init(ctx, thing, target.substring(0, quote), null);
      if (player == thing) {
        md.matchNeighbor();
      }
      md.matchPossession();
      DbRef result1 = status(md);
      MushObject container = db.get(result1);
      if (!MushObject.isGood(container)) {
        dflt = promote(dflt, result1);
        continue;
      }
      boolean control = AttributeAccess.controls(ctx, player, container);
      if ((AttributeAccess.isDark(db, container) || container.hasFlag(Flag.OPAQUE)) && !control) {
        dflt = promote(dflt, DbRef.NOTHING);
        continue;
      }
      if (checkEnter && !isEnterOk(container) && !control) {
        dflt = promote(dflt, NOPERM);
        continue;
      }
      String rest = target.substring(pos);
      ObjectMatching inner = ObjectMatching.init(ctx, container, rest, null);
      inner.matchPossession();
      DbRef result = matchPossessed(ctx, player, container, rest, status(inner), checkEnter);
      if (isGood(db, result)) {
        return result;
      }
      dflt = promote(dflt, result);
    }
    return dflt;
  }

  /** {@code Enter_ok}: ENTER_OK on something with a location and contents. */
  static boolean isEnterOk(MushObject x) {
    return x.hasFlag(Flag.ENTER_OK) && x.getType().hasLocation() && x.getType().hasContents();
  }

  // --- @teleport ---

  /** {@code do_teleport}. */
  @MushCommand(
      name = "@teleport",
      perms = CommandAccess.NO_GUEST,
      key = TELEPORT_DEFAULT,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP | CallSequence.FUNCTION,
      switches = {
        @CommandSwitch(name = "loud", minLength = 1, key = TELEPORT_DEFAULT),
        @CommandSwitch(name = "quiet", minLength = 1, key = TELEPORT_QUIET)
      })
  static void teleport(
      ExecutionContext ctx, MushObject player, Database db, int key, String first, String second) {
    if (isFixed(db, player) && !telAnywhere(db, player)) {
      Notify.notify(ctx, player, db.config().fixedTelMessage());
      return;
    }
    MushObject victim;
    String to;
    if (second.isEmpty()) {
      victim = player;
      to = first;
    } else {
      ObjectMatching md = ObjectMatching.init(ctx, player, first, null);
      md.matchEverything(Set.of(ObjectMatching.Option.NO_EXITS));
      victim = md.result();
      if (victim == null) {
        Notify.notify(
            ctx, player, md.isAmbiguous() ? Matching.AMBIGUOUS_MESSAGE : Matching.NOMATCH_MESSAGE);
        return;
      }
      to = second;
    }
    if (!victim.getType().hasLocation()) {
      Notify.notifyQuiet(ctx, player, "You can't teleport that.");
      return;
    }
    MushObject victimLoc = db.get(victim.getLocation());
    if (!AttributeAccess.controls(ctx, player, victim)
        && (victimLoc == null || !AttributeAccess.controls(ctx, player, victimLoc))
        && !telAnything(db, player)) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    if (NameMatching.stringCompare(db.text(), to, "home")) {
      Movement.viaTeleport(ctx, victim, DbRef.HOME, ctx.getEnactor(), 0);
      return;
    }
    ObjectMatching md = ObjectMatching.init(ctx, player, to, null);
    md.matchEverything(NONE);
    MushObject destination = md.result();
    if (destination == null) {
      Notify.notifyQuiet(
          ctx, player, md.isAmbiguous() ? "I don't know which destination you mean!" : "No match.");
      return;
    }
    if (victim == destination || destination.hasFlag(Flag.GOING)) {
      Notify.notifyQuiet(ctx, player, "Bad destination.");
      return;
    }
    if (db.config().fascistTeleport()) {
      MushObject room = Locations.whereRoom(db, victim);
      if (!MushObject.isGood(room)
          || room.getType() != ObjectType.ROOM
          || !(AttributeAccess.controls(ctx, player, room)
              || isJumpOk(room)
              || telAnywhere(db, player))) {
        Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
        return;
      }
    }
    if (destination.getType().hasContents()) {
      if (!(AttributeAccess.controls(ctx, player, destination)
          || (isJumpOk(destination)
              && Locks.couldDoit(ctx, victim, destination, BuiltinAttributes.LTPORT))
          || telAnywhere(db, player))) {
        if (player != victim) {
          Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
        }
        Verbs.perform(
            ctx,
            victim,
            destination,
            BuiltinAttributes.TFAIL,
            "You can't teleport there!",
            BuiltinAttributes.OTFAIL,
            null,
            BuiltinAttributes.ATFAIL);
        return;
      }
      int hush = (key & TELEPORT_QUIET) != 0 ? Movement.HUSH_ENTER | Movement.HUSH_LEAVE : 0;
      if (Movement.viaTeleport(ctx, victim, destination.getDbRef(), ctx.getEnactor(), hush)
          && player != victim
          && !player.hasFlag(Flag.QUIET)) {
        Notify.notifyQuiet(ctx, player, "Teleported.");
      }
    } else if (destination.getType() == ObjectType.EXIT) {
      if (destination.getExits().equals(victim.getLocation())) {
        Movement.moveExit(ctx, victim, destination, false, Movement.NOGO_MESSAGE, 0);
      } else {
        Notify.notifyQuiet(ctx, player, "I can't find that exit.");
      }
    }
  }

  /** {@code Jump_ok}: JUMP_OK on something with contents. */
  private static boolean isJumpOk(MushObject x) {
    return x.hasFlag(Flag.JUMP_OK) && x.getType().hasContents();
  }

  /** {@code Tel_Anywhere}: the tel_anywhere power, or {@link #telAnything}. */
  private static boolean telAnywhere(Database db, MushObject x) {
    return x.hasPower(Power.TEL_ANYWHERE) || telAnything(db, x);
  }

  /** {@code Tel_Anything}: the tel_anything power, or wizard/royalty. */
  private static boolean telAnything(Database db, MushObject x) {
    return x.hasPower(Power.TEL_ANYTHING) || AttributeAccess.isWizRoy(db, x);
  }
}
