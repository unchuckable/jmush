package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectNames;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.EnumSet;
import java.util.Set;

/**
 * {@code create.c}/{@code set.c}'s object commands: {@code @create}, {@code @name}, {@code
 * @parent}, {@code @link} and {@code @unlink}. Not yet: {@code @dig}, {@code @open}, {@code
 * @clone}, {@code @destroy}, {@code @chown}, {@code @alias}; quotas, the {@code *_flags}/{@code
 * *_parent} directives, and the free list (objects are always made at the top of the database).
 */
final class BuildCommands {

  private static final Set<ObjectMatching.Option> NONE = Set.of();
  private static final Set<ObjectMatching.Option> NO_EXITS =
      EnumSet.of(ObjectMatching.Option.NO_EXITS);
  private static final Set<ObjectMatching.Option> LINKABLE =
      EnumSet.of(
          ObjectMatching.Option.NO_EXITS,
          ObjectMatching.Option.NUMERIC,
          ObjectMatching.Option.HOME);

  private BuildCommands() {
    // static helpers, do not instantiate
  }

  // --- @create ---

  /** {@code do_create}: {@code @create name[=cost]}, the new thing in the creator's hands. */
  @MushCommand(
      name = "@create",
      perms =
          CommandAccess.NO_SLAVE
              | CommandAccess.GBL_BUILD
              | CommandAccess.NO_GUEST
              | CommandAccess.CONTENTS,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP)
  private static void create(
      ExecutionContext ctx, MushObject player, String name, String costText) {
    int cost = CNumbers.atoi(costText);
    if (name.isEmpty() || Ansi.strip(name).isEmpty()) {
      Notify.notifyQuiet(ctx, player, "Create what?");
      return;
    }
    if (cost < 0) {
      Notify.notifyQuiet(ctx, player, "You can't create an object for less than nothing!");
      return;
    }
    MushObject thing = createThing(ctx, player, name, cost);
    if (thing == null) {
      return;
    }
    Movement.viaGeneric(ctx, thing, player.getDbRef(), null, 0);
    thing.setLink(newHome(ctx, player));
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notify(ctx, player, thing.getName() + " created as object " + thing.getDbRef());
    }
  }

  /**
   * {@code create_obj(player, TYPE_THING, name, cost)}: a new thing at the top of the database,
   * owned by the creator's owner, worth {@code OBJECT_ENDOWMENT} of the (clamped) cost the owner
   * pays; with C's refusals. {@code null} if refused.
   */
  static MushObject createThing(ExecutionContext ctx, MushObject player, String name, int cost) {
    Database db = ctx.database();
    if (db.buildingLimitReached()) {
      Notify.notify(ctx, player, "The database building limit has been reached.");
      return null;
    }
    int price = Math.min(Math.max(cost, db.config().createMinCost()), db.config().createMaxCost());
    if (!ObjectNames.okName(db.text(), name)) {
      Notify.notify(ctx, player, "That's a silly name for a thing!");
      return null;
    }
    MushObject owner = db.get(player.getOwner());
    if (!MushObject.isGood(owner)) {
      return null;
    }
    if (!Money.canPay(db, player, price)) {
      Notify.notify(
          ctx, player, "Sorry, you don't have enough " + db.config().moneyNamePlural() + ".");
      return null;
    }
    Money.payFor(db, player, price);
    MushObject thing =
        new MushObject()
            .setDbRef(db.newObjectRef())
            .setType(ObjectType.THING)
            .setName(CLocale.compressSpaces(name))
            .setOwner(owner.getDbRef())
            .setZone(db.config().autozone() ? player.getZone() : DbRef.NOTHING)
            .setPennies(Money.endowment(db, price));
    db.add(thing);
    updateNewObjects(player, thing.getDbRef(), 2);
    return thing;
  }

  /**
   * {@code update_newobjs}: the creator's {@code NewObjs} remembers its latest room, exit, thing
   * and player ({@code slot} 0-3) as four numbers.
   */
  private static void updateNewObjects(MushObject player, DbRef created, int slot) {
    int[] list = {-1, -1, -1, -1};
    AttributeValue old = player.getAttribute(BuiltinAttributes.NEWOBJS);
    if (old != null && !old.text().isEmpty()) {
      // strtok_r on spaces: empty tokens are skipped
      int i = 0;
      for (String token : old.text().split(" ")) {
        if (!token.isEmpty() && i < 4) {
          list[i++] = CNumbers.atoi(token);
        }
      }
    }
    list[slot] = created.number();
    player.setAttribute(
        BuiltinAttributes.NEWOBJS,
        AttributeValue.of(list[0] + " " + list[1] + " " + list[2] + " " + list[3]));
  }

  /**
   * {@code new_home}: where the creator is, if its owner may set homes there; else the owner's
   * home, on the same terms; else {@link #defaultHome}.
   */
  static DbRef newHome(ExecutionContext ctx, MushObject player) {
    Database db = ctx.database();
    MushObject owner = db.get(player.getOwner());
    MushObject location = db.get(player.getLocation());
    if (canSetHome(ctx, owner, player, location)) {
      return location.getDbRef();
    }
    MushObject ownerHome = owner == null ? null : db.get(Locations.home(owner));
    if (canSetHome(ctx, owner, player, ownerHome)) {
      return ownerHome.getDbRef();
    }
    return defaultHome(db);
  }

  /** {@code default_home()}: {@code default_home}, else the starting home. */
  static DbRef defaultHome(Database db) {
    int home = db.config().defaultHome();
    return home != DbRef.NOTHING.number() ? DbRef.of(home) : Players.startHome(db);
  }

  /**
   * {@code can_set_home}: {@code home} is a player, room or thing that isn't going, other than
   * {@code thing}, and {@code player} controls it or it's ABODE.
   */
  private static boolean canSetHome(
      ExecutionContext ctx, MushObject player, MushObject thing, MushObject home) {
    if (!MushObject.isGood(player) || !MushObject.isGood(home) || thing == home) {
      return false;
    }
    return switch (home.getType()) {
      case PLAYER, ROOM, THING ->
          !home.hasFlag(Flag.GOING)
              && (AttributeAccess.controls(ctx, player, home) || home.hasFlag(Flag.ABODE));
      default -> false;
    };
  }

  // --- @name ---

  /** {@code do_name}: renames an object the executor controls (players by player-name rules). */
  @MushCommand(
      name = "@name",
      perms = CommandAccess.NO_SLAVE | CommandAccess.GBL_BUILD | CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP | CallSequence.FUNCTION)
  private static void name(
      ExecutionContext ctx, MushObject player, Database db, String what, String newName) {
    MushObject thing = Matching.matchControlled(ctx, what);
    if (thing == null) {
      return;
    }
    if (newName.isEmpty() || Ansi.strip(newName).isEmpty()) {
      Notify.notifyQuiet(ctx, player, "Give it what new name?");
      return;
    }
    String name = newName;
    if (thing.getType() == ObjectType.PLAYER) {
      name = CLocale.compressSpaces(newName); // trim_spaces
      if (!ObjectNames.okPlayerName(db.text(), name, db.config().playerNameSpaces())) {
        Notify.notifyQuiet(ctx, player, "You can't use that name.");
        return;
      }
      if (!NameMatching.stringCompare(db.text(), name, thing.getName())
          && ObjectMatching.lookupPlayer(db, null, name, false) != null) {
        Notify.notifyQuiet(ctx, player, "That name is already in use.");
        return;
      }
    } else if (!ObjectNames.okName(db.text(), newName)) {
      Notify.notifyQuiet(ctx, player, "That is not a reasonable name.");
      return;
    }
    thing.setName(name);
    if (!player.hasFlag(Flag.QUIET) && !thing.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, "Name set.");
    }
  }

  // --- @parent ---

  /** {@code do_parent}: {@code @parent obj=parent}, or {@code obj=} to clear it. */
  @MushCommand(
      name = "@parent",
      perms = CommandAccess.NO_SLAVE | CommandAccess.GBL_BUILD | CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG | CallSequence.FUNCTION)
  private static void parent(
      ExecutionContext ctx, MushObject player, Database db, String what, String parentName) {
    MushObject thing = noisyMatch(ctx, what, null, NONE);
    if (thing == null) {
      return;
    }
    if (!AttributeAccess.controls(ctx, player, thing)) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    MushObject parent = null;
    if (!parentName.isEmpty()) {
      parent = noisyMatch(ctx, parentName, thing.getType(), NONE);
      if (parent == null) {
        return;
      }
      boolean parentable =
          AttributeAccess.controls(ctx, player, parent)
              || (parent.hasFlag(Flag.PARENT_OK)
                  && Locks.couldDoit(ctx, player, parent, BuiltinAttributes.LPARENT));
      if (!parentable) {
        Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
        return;
      }
      // ITER_PARENTS
      MushObject current = parent;
      for (int level = 0;
          MushObject.isGood(current) && level < db.config().parentRecursionLimit();
          level++) {
        if (current == thing) {
          Notify.notifyQuiet(ctx, player, "You can't have yourself as a parent!");
          return;
        }
        current = db.get(current.getParent());
      }
    }
    thing.setParent(parent == null ? DbRef.NOTHING : parent.getDbRef());
    if (!thing.hasFlag(Flag.QUIET) && !player.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, parent == null ? "Parent cleared." : "Parent set.");
    }
  }

  /**
   * {@code init_match(player, name, type); match_everything(key); noisy_match_result()}: the
   * object, or {@code null} after "I don't see that here."/"I don't know which one you mean!".
   */
  private static MushObject noisyMatch(
      ExecutionContext ctx, String name, ObjectType type, Set<ObjectMatching.Option> key) {
    MushObject player = ctx.getExecutor();
    ObjectMatching md = ObjectMatching.init(ctx, player, name, type);
    md.matchEverything(key);
    MushObject found = md.result();
    if (found == null) {
      Notify.notifyQuiet(
          ctx, player, md.isAmbiguous() ? Matching.AMBIGUOUS_MESSAGE : Matching.NOMATCH_MESSAGE);
    }
    return found;
  }

  // --- @link / @unlink ---

  /**
   * {@code do_link}: an exit's destination, a player's or thing's home, a room's dropto; without a
   * destination, {@code @unlink}.
   */
  @MushCommand(
      name = "@link",
      perms = CommandAccess.NO_SLAVE | CommandAccess.GBL_BUILD | CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP | CallSequence.FUNCTION)
  private static void link(ExecutionContext ctx, MushObject player, String what, String where) {
    MushObject thing = noisyMatch(ctx, what, ObjectType.EXIT, NONE);
    if (thing == null) {
      return;
    }
    if (where.isEmpty()) {
      unlink(ctx, player, what);
      return;
    }
    switch (thing.getType()) {
      case EXIT -> {
        DbRef room =
            CLocale.equalsIgnoreCase(where, "variable")
                ? DbRef.AMBIGUOUS
                : parseLinkableRoom(ctx, where);
        if (!room.equals(DbRef.NOTHING)) {
          linkExit(ctx, thing, room);
        }
      }
      case PLAYER, THING -> linkHome(ctx, thing, where);
      case ROOM -> linkDropto(ctx, thing, where);
      default -> Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
    }
  }

  /**
   * {@code parse_linkable_room}: {@code home}, or an object with contents the executor may link to
   * ({@code #n} and bare numbers count); {@link DbRef#NOTHING} after a message otherwise.
   */
  private static DbRef parseLinkableRoom(ExecutionContext ctx, String name) {
    MushObject player = ctx.getExecutor();
    ObjectMatching md = ObjectMatching.init(ctx, player, name, null);
    md.matchEverything(LINKABLE);
    if (md.matchedHome()) {
      return DbRef.HOME;
    }
    MushObject room = md.result();
    if (!MushObject.isGood(room)) {
      Notify.notifyQuiet(ctx, player, "That's not a valid object.");
      return DbRef.NOTHING;
    }
    if (!linkable(ctx, player, room)) {
      Notify.notifyQuiet(ctx, player, "You can't link to that.");
      return DbRef.NOTHING;
    }
    return room.getDbRef();
  }

  /** {@code link_exit}: sets the destination, paying (and taking the exit over if another's). */
  private static void linkExit(ExecutionContext ctx, MushObject exit, DbRef dest) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject destination = db.get(dest);
    boolean allowed =
        dest.equals(DbRef.HOME)
            || (dest.equals(DbRef.AMBIGUOUS) && linkVariable(db, player))
            || (destination != null
                && linkable(ctx, player, destination)
                && passesLinklock(ctx, player, destination));
    if (!allowed
        || (!exit.getLocation().equals(DbRef.NOTHING)
            && !AttributeAccess.controls(ctx, player, exit))) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    boolean takeover = !exit.getOwner().equals(player.getOwner());
    int cost = db.config().linkCost() + (takeover ? db.config().openCost() : 0);
    if (!Money.canPay(db, player, cost)) {
      Notify.notify(
          ctx, player, "Sorry, you don't have enough " + db.config().moneyNamePlural() + ".");
      return;
    }
    Money.payFor(db, player, cost);
    if (takeover) {
      MushObject oldOwner = db.get(exit.getOwner());
      if (oldOwner != null) {
        Money.payFor(db, oldOwner, -db.config().openCost());
      }
      exit.setOwner(player.getOwner());
      exit.removeFlag(Flag.INHERIT);
      exit.removeFlag(Flag.WIZARD);
      exit.addFlag(Flag.HALTED);
    }
    exit.setLocation(dest);
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, "Linked.");
    }
  }

  /** {@code do_link} on a player or thing: its home. */
  private static void linkHome(ExecutionContext ctx, MushObject thing, String where) {
    MushObject player = ctx.getExecutor();
    if (!AttributeAccess.controls(ctx, player, thing)) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    MushObject room = noisyMatch(ctx, where, null, NO_EXITS);
    if (!MushObject.isGood(room)) {
      return;
    }
    if (!room.getType().hasContents()) {
      Notify.notifyQuiet(ctx, player, "Can't link to an exit.");
      return;
    }
    if (!canSetHome(ctx, player, thing, room) || !passesLinklock(ctx, player, room)) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    thing.setLink(room.getDbRef());
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, "Home set.");
    }
  }

  /** {@code do_link} on a room: its dropto. */
  private static void linkDropto(ExecutionContext ctx, MushObject thing, String where) {
    MushObject player = ctx.getExecutor();
    if (!AttributeAccess.controls(ctx, player, thing)) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    DbRef ref = parseLinkableRoom(ctx, where);
    MushObject room = ctx.database().get(ref);
    if (!ref.equals(DbRef.HOME)) {
      if (!MushObject.isGood(room)) {
        return;
      }
      if (room.getType() != ObjectType.ROOM) {
        Notify.notifyQuiet(ctx, player, "That is not a room!");
        return;
      }
      if (!linkable(ctx, player, room) || !passesLinklock(ctx, player, room)) {
        Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
        return;
      }
    }
    thing.setLocation(ref);
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, "Dropto set.");
    }
  }

  /** {@code do_unlink}: an exit loses its destination, a room its dropto. */
  @MushCommand(
      name = "@unlink",
      perms = CommandAccess.NO_SLAVE | CommandAccess.GBL_BUILD,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP | CallSequence.FUNCTION)
  private static void unlink(ExecutionContext ctx, MushObject player, String name) {
    ObjectMatching md = ObjectMatching.init(ctx, player, name, ObjectType.EXIT);
    md.matchEverything(NONE);
    MushObject exit = md.result();
    if (exit == null) {
      Notify.notifyQuiet(
          ctx, player, md.isAmbiguous() ? Matching.AMBIGUOUS_MESSAGE : "Unlink what?");
      return;
    }
    if (!AttributeAccess.controls(ctx, player, exit)) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    String message =
        switch (exit.getType()) {
          case EXIT -> "Unlinked.";
          case ROOM -> "Dropto removed.";
          default -> null;
        };
    if (message == null) {
      Notify.notifyQuiet(ctx, player, "You can't unlink that!");
      return;
    }
    exit.setLocation(DbRef.NOTHING);
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, message);
    }
  }

  /**
   * {@code Linkable}: a good object with contents that {@code player} controls, that is LINK_OK, or
   * that isn't God when {@code player} may link anywhere.
   */
  private static boolean linkable(ExecutionContext ctx, MushObject player, MushObject x) {
    return MushObject.isGood(x)
        && x.getType().hasContents()
        && (AttributeAccess.controls(ctx, player, x)
            || x.hasFlag(Flag.LINK_OK)
            || (linkToAny(ctx.database(), player) && !AttributeAccess.isGod(x)));
  }

  /** {@code Passes_Linklock}: may link anywhere (unless wizards obey them), or passes LinkLock. */
  private static boolean passesLinklock(ExecutionContext ctx, MushObject player, MushObject x) {
    return (linkToAny(ctx.database(), player) && !ctx.database().config().wizardObeysLinklock())
        || Locks.couldDoit(ctx, player, x, BuiltinAttributes.LLINK);
  }

  private static boolean linkToAny(Database db, MushObject player) {
    return player.hasPower(Power.LINK_TO_ANYTHING) || AttributeAccess.isWizard(db, player);
  }

  private static boolean linkVariable(Database db, MushObject player) {
    return player.hasPower(Power.LINK_VARIABLE) || AttributeAccess.isWizard(db, player);
  }
}
