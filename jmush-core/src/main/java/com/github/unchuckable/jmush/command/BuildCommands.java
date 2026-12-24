package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.DefaultFlags;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectNames;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Parents;
import com.github.unchuckable.jmush.model.Players;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.model.Quotas;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Verbs;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;

/**
 * {@code create.c}/{@code set.c}'s object commands: {@code @create}, {@code @dig}, {@code @open},
 * {@code @clone}, {@code @name}, {@code @parent}, {@code @link} and {@code @unlink}, with {@code
 * create_obj}'s costs, quotas, default flags and freelist reuse ({@link #createObject}).
 * {@code @destroy} is in {@link DestroyCommands}, {@code @chown} in {@link ChownCommands}, {@code
 * @alias} in {@link PlayerCommands}.
 */
final class BuildCommands {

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

  /** {@code create_obj(player, TYPE_THING, name, cost)}: see {@link #createObject}. */
  static MushObject createThing(ExecutionContext ctx, MushObject player, String name, int cost) {
    return createObject(ctx, player, ObjectType.THING, name, cost);
  }

  /**
   * {@code create_obj} for rooms, things and exits: a new object (from the freelist, else at the
   * top of the database), owned by the creator's owner, which pays {@code dig_cost}, the thing's
   * clamped {@code cost} (its {@code OBJECT_ENDOWMENT} becomes the thing's value) or {@code
   * open_cost}; with C's refusals, told to {@code player}. {@code null} if refused.
   */
  static MushObject createObject(
      ExecutionContext ctx, MushObject player, ObjectType type, String name, int cost) {
    Database db = ctx.database();
    if (db.buildingLimitReached()) {
      Notify.notify(ctx, player, "The database building limit has been reached.");
      return null;
    }
    int price;
    int value = 0;
    boolean okName = ObjectNames.okName(db.text(), name);
    String typeName;
    switch (type) {
      case ROOM -> {
        price = db.config().digCost();
        typeName = "a room";
      }
      case EXIT -> {
        price = db.config().openCost();
        okName = okName && okExitName(name);
        typeName = "an exit";
      }
      case THING -> {
        price = Math.min(Math.max(cost, db.config().createMinCost()), db.config().createMaxCost());
        value = Money.endowment(db, price);
        typeName = "a thing";
      }
      default -> throw new IllegalArgumentException("create_obj for " + type);
    }
    if (!okName) {
      Notify.notify(ctx, player, "That's a silly name for " + typeName + "!");
      return null;
    }
    MushObject owner = db.get(player.getOwner());
    if (!MushObject.isGood(owner)) {
      return null;
    }
    int quota = Quotas.cost(db, type);
    if (!ChownCommands.canPayFees(ctx, player, player, price, quota, type)) {
      return null;
    }
    Money.payFees(db, player, price, quota, type);
    MushObject made =
        new MushObject()
            .setDbRef(db.newObjectRef())
            .setType(type)
            .setName(CLocale.compressSpaces(name))
            .setOwner(owner.getDbRef())
            .setParent(db.defaultParent(type))
            .setZone(db.config().autozone() ? player.getZone() : DbRef.NOTHING)
            .setFlags(db.defaultFlags(DefaultFlags.forType(type)))
            .setPennies(value);
    db.add(made);
    updateNewObjects(player, made);
    return made;
  }

  /** {@code ok_exit_name}: no {@code ;}-separated part of an exit name is empty or all spaces. */
  private static boolean okExitName(String name) {
    int start = 0;
    while (true) {
      int end = name.indexOf(';', start);
      String part = end < 0 ? name.substring(start) : name.substring(start, end);
      if (CLocale.skipSpace(part, 0) >= part.length()) {
        return false;
      }
      if (end < 0) {
        return true;
      }
      start = end + 1;
    }
  }

  /**
   * {@code update_newobjs}: the creator's {@code NewObjs} remembers its latest room, exit, thing
   * and player, in that order, as four numbers.
   */
  static void updateNewObjects(MushObject player, MushObject created) {
    int slot =
        switch (created.getType()) {
          case ROOM -> 0;
          case EXIT -> 1;
          case THING -> 2;
          case PLAYER -> 3;
          default -> throw new IllegalArgumentException("no NewObjs slot for " + created.getType());
        };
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
    list[slot] = created.getDbRef().number();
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
      if (!ObjectNames.okPlayerName(db.text(), name, db.config().playerNameSpaces())
          || !Players.badNameCheck(db, name)) {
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
    if (thing.getType() == ObjectType.PLAYER) {
      GameLog.at(db.config(), LogCategory.SECURITY)
          .addKeyValue("player", GameLog.object(player))
          .addKeyValue("renamed", GameLog.object(thing))
          .addKeyValue("name", name)
          .log("player renamed");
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
    MushObject thing = Matching.noisyMatch(ctx, what, null, ObjectMatching.NO_OPTIONS);
    if (thing == null) {
      return;
    }
    if (!AttributeAccess.controls(ctx, player, thing)) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    MushObject parent = null;
    if (!parentName.isEmpty()) {
      parent = Matching.noisyMatch(ctx, parentName, thing.getType(), ObjectMatching.NO_OPTIONS);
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
      for (MushObject current : Parents.chain(db, parent)) {
        if (current == thing) {
          Notify.notifyQuiet(ctx, player, "You can't have yourself as a parent!");
          return;
        }
      }
    }
    thing.setParent(parent == null ? DbRef.NOTHING : parent.getDbRef());
    if (!thing.hasFlag(Flag.QUIET) && !player.hasFlag(Flag.QUIET)) {
      Notify.notifyQuiet(ctx, player, parent == null ? "Parent cleared." : "Parent set.");
    }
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
  static void link(ExecutionContext ctx, MushObject player, String what, String where) {
    MushObject thing = Matching.noisyMatch(ctx, what, ObjectType.EXIT, ObjectMatching.NO_OPTIONS);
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
    int quota = takeover ? db.config().exitQuota() : 0;
    if (!ChownCommands.canPayFees(ctx, player, player, cost, quota, ObjectType.EXIT)) {
      return;
    }
    Money.payFees(db, player, cost, quota, ObjectType.EXIT);
    if (takeover) {
      MushObject oldOwner = db.get(exit.getOwner());
      if (oldOwner != null) {
        Money.payFees(db, oldOwner, -db.config().openCost(), -quota, ObjectType.EXIT);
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
    MushObject room = Matching.noisyMatch(ctx, where, null, NO_EXITS);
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
    md.matchEverything(ObjectMatching.NO_OPTIONS);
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
  static boolean linkable(ExecutionContext ctx, MushObject player, MushObject x) {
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

  // --- @dig / @open ---

  private static final int OPEN_INVENTORY = 1;
  private static final int DIG_TELEPORT = 1;

  /**
   * {@code open_exit}: a new exit in {@code loc} (which the player controls, or may open anywhere
   * but God's), linked to {@code linkTo} if given, linkable and paid for ({@code link_cost}).
   */
  private static void openExit(
      ExecutionContext ctx, MushObject player, MushObject loc, String direction, String linkTo) {
    Database db = ctx.database();
    if (!MushObject.isGood(loc)) {
      return;
    }
    if (direction == null || direction.isEmpty()) {
      Notify.notifyQuiet(ctx, player, "Open where?");
      return;
    }
    if (!(AttributeAccess.controls(ctx, player, loc)
        || (player.hasPower(Power.OPEN_ANYWHERE) && !AttributeAccess.isGod(loc)))) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    MushObject exit = createObject(ctx, player, ObjectType.EXIT, direction, 0);
    if (exit == null) {
      return;
    }
    Locations.addExit(loc, exit);
    Notify.notifyQuiet(ctx, player, "Opened.");
    if (linkTo == null || linkTo.isEmpty()) {
      return;
    }
    DbRef dest = parseLinkableRoom(ctx, linkTo);
    if (dest.equals(DbRef.NOTHING)) {
      return;
    }
    // Passes_Linklock on HOME reads no object in C; HOME is always linkable.
    MushObject destination = db.get(dest);
    if (destination != null && !passesLinklock(ctx, player, destination)) {
      Notify.notifyQuiet(ctx, player, "You can't link to there.");
      return;
    }
    if (!Money.payFor(db, player, db.config().linkCost())) {
      Notify.notifyQuiet(
          ctx, player, "You don't have enough " + db.config().moneyNamePlural() + " to link.");
    } else {
      exit.setLocation(dest);
      Notify.notifyQuiet(ctx, player, "Linked.");
    }
  }

  /**
   * {@code do_dig}: a new room, with an exit to it from here and one back if named; {@code
   * /teleport} goes there.
   */
  @MushCommand(
      name = "@dig",
      perms = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST | CommandAccess.GBL_BUILD,
      callSequence = CallSequence.TWO_ARG | CallSequence.ARGV | CallSequence.INTERP,
      switches = @CommandSwitch(name = "teleport", minLength = 1, key = DIG_TELEPORT))
  private static void dig(
      ExecutionContext ctx,
      MushObject player,
      Database db,
      int key,
      String name,
      List<String> args) {
    if (name.isEmpty()) {
      Notify.notifyQuiet(ctx, player, "Dig what?");
      return;
    }
    MushObject room = createObject(ctx, player, ObjectType.ROOM, name, 0);
    if (room == null) {
      return;
    }
    Notify.notify(
        ctx, player, name + " created with room number " + room.getDbRef().number() + ".");
    if (args.size() >= 1 && !args.get(0).isEmpty()) {
      openExit(
          ctx,
          player,
          db.get(player.getLocation()),
          args.get(0),
          Integer.toString(room.getDbRef().number()));
    }
    if (args.size() >= 2 && !args.get(1).isEmpty()) {
      openExit(ctx, player, room, args.get(1), Integer.toString(player.getLocation().number()));
    }
    if (key == DIG_TELEPORT) {
      Movement.viaTeleport(ctx, player, room.getDbRef(), ctx.getEnactor(), 0);
    }
  }

  /**
   * {@code do_open}: an exit here (or, {@code /inventory}, on oneself), linked to the first
   * destination, and with a second name an exit back from there.
   */
  @MushCommand(
      name = "@open",
      perms =
          CommandAccess.NO_SLAVE
              | CommandAccess.GBL_BUILD
              | CommandAccess.CONTENTS
              | CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG | CallSequence.ARGV | CallSequence.INTERP,
      switches = {
        @CommandSwitch(name = "inventory", minLength = 1, key = OPEN_INVENTORY),
        @CommandSwitch(name = "location", minLength = 1, key = 0)
      })
  private static void open(
      ExecutionContext ctx,
      MushObject player,
      Database db,
      int key,
      String direction,
      List<String> links) {
    String dest = links.isEmpty() ? null : links.get(0);
    DbRef loc = key == OPEN_INVENTORY ? player.getDbRef() : player.getLocation();
    openExit(ctx, player, db.get(loc), direction, dest);
    if (links.size() >= 2) {
      DbRef back = parseLinkableRoom(ctx, dest);
      if (!back.equals(DbRef.NOTHING)) {
        openExit(ctx, player, db.get(back), links.get(1), Integer.toString(loc.number()));
      }
    }
  }

  // --- @clone ---

  private static final int CLONE_INHERIT = 1;
  private static final int CLONE_PRESERVE = 2;
  private static final int CLONE_INVENTORY = 4;
  private static final int CLONE_SET_COST = 8;
  private static final int CLONE_PARENT = 16;
  private static final int CLONE_NOSTRIP = 32;

  /**
   * {@code do_clone}: a copy of something examinable (not a player), with its attributes (or, with
   * {@code /parent}, the original as parent), its flags less {@code stripped_flags}, re-linked like
   * the original; the clone's {@code Aclone} runs if the owner stays, else it starts HALTED.
   */
  @MushCommand(
      name = "@clone",
      perms =
          CommandAccess.NO_SLAVE
              | CommandAccess.GBL_BUILD
              | CommandAccess.CONTENTS
              | CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP | CallSequence.FUNCTION,
      switches = {
        @CommandSwitch(name = "cost", minLength = 1, key = CLONE_SET_COST, multiple = true),
        @CommandSwitch(name = "inherit", minLength = 3, key = CLONE_INHERIT, multiple = true),
        @CommandSwitch(name = "inventory", minLength = 3, key = CLONE_INVENTORY),
        @CommandSwitch(name = "location", minLength = 1, key = 0),
        @CommandSwitch(
            name = "nostrip",
            minLength = 1,
            key = CLONE_NOSTRIP,
            perms = CommandAccess.WIZARD,
            multiple = true),
        @CommandSwitch(name = "parent", minLength = 2, key = CLONE_PARENT, multiple = true),
        @CommandSwitch(name = "preserve", minLength = 2, key = CLONE_PRESERVE, multiple = true)
      })
  private static void cloneCommand(
      ExecutionContext ctx, MushObject player, Database db, int key, String name, String arg2) {
    MushObject loc =
        (key & CLONE_INVENTORY) != 0 || !player.getType().hasLocation()
            ? player
            : db.get(player.getLocation());
    if (!MushObject.isGood(loc)) {
      return;
    }
    MushObject thing = Matching.noisyMatch(ctx, name, null, ObjectMatching.NO_OPTIONS);
    if (thing == null) {
      return;
    }
    if (!AttributeAccess.examinable(ctx, player, thing)) {
      Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
    if (thing.getType() == ObjectType.PLAYER) {
      Notify.notifyQuiet(ctx, player, "You cannot clone players!");
      return;
    }
    boolean parentOk = thing.hasFlag(Flag.PARENT_OK);
    if (!AttributeAccess.controls(ctx, player, thing) && !parentOk && (key & CLONE_PARENT) != 0) {
      Notify.notifyQuiet(
          ctx, player, "You don't control " + thing.getName() + ", ignoring /parent.");
      key &= ~CLONE_PARENT;
    }
    MushObject newOwner = cloneOwner(ctx, player, thing, (key & CLONE_PRESERVE) != 0);
    if (!MushObject.isGood(newOwner)) {
      return;
    }
    boolean setCost = (key & CLONE_SET_COST) != 0;
    String newName = setCost ? "" : arg2;
    OptionalInt cost = cloneCost(ctx, player, thing, loc, setCost ? arg2 : null);
    if (cost.isEmpty()) {
      return;
    }
    boolean named = newName != null && !newName.isEmpty();
    String cloneName = named && ObjectNames.okName(db.text(), newName) ? newName : thing.getName();
    MushObject clone = createObject(ctx, newOwner, thing.getType(), cloneName, cost.getAsInt());
    if (clone == null) {
      return;
    }
    if ((key & CLONE_PARENT) != 0) {
      clone.setParent(thing.getDbRef());
    } else {
      copyAttributes(ctx, clone, thing);
    }
    clone.setName(cloneName);
    if (clone.getType() == ObjectType.THING) {
      clone.setPennies(Money.endowment(db, cost.getAsInt()));
    }
    clone.setFlags(cloneFlags(db, player, thing, key));
    if (!player.hasFlag(Flag.QUIET)) {
      Notify.notify(
          ctx,
          player,
          thing.getName()
              + " cloned"
              + (named ? " as " + cloneName : "")
              + ", new copy is object "
              + clone.getDbRef()
              + ".");
    }
    placeClone(ctx, player, thing, clone, loc);
    if (newOwner.getDbRef().equals(thing.getOwner())) {
      if ((key & CLONE_PARENT) == 0) {
        clone.setParent(thing.getParent());
      }
      Verbs.didIt(ctx, player, clone).action(BuiltinAttributes.ACLONE).perform();
    } else {
      if ((key & CLONE_PARENT) == 0 && (AttributeAccess.controls(ctx, player, thing) || parentOk)) {
        clone.setParent(thing.getParent());
      }
      clone.addFlag(Flag.HALTED);
    }
  }

  /**
   * Who gets a clone: with {@code preserve} the original's owner, if {@code player} controls it.
   */
  private static MushObject cloneOwner(
      ExecutionContext ctx, MushObject player, MushObject thing, boolean preserve) {
    Database db = ctx.database();
    MushObject own = db.get(player.getOwner());
    MushObject owner = preserve ? db.get(thing.getOwner()) : own;
    if (owner != null
        && !owner.getDbRef().equals(player.getOwner())
        && !AttributeAccess.controls(ctx, player, owner)) {
      Notify.notifyQuiet(
          ctx,
          player,
          "You don't control the owner of " + thing.getName() + ", ignoring /preserve.");
      return own;
    }
    return owner;
  }

  /**
   * What a clone of {@code thing} in {@code loc} costs, {@code asked} (or {@code null}) being
   * {@code /cost}'s argument; empty if it can't be made there.
   */
  private static OptionalInt cloneCost(
      ExecutionContext ctx, MushObject player, MushObject thing, MushObject loc, String asked) {
    MushConfig config = ctx.database().config();
    switch (thing.getType()) {
      case THING -> {
        if (asked != null) {
          int cost = CNumbers.atoi(asked);
          return OptionalInt.of(
              Math.min(Math.max(cost, config.createMinCost()), config.createMaxCost()));
        }
        return OptionalInt.of(
            Money.deposit(ctx.database(), config.cloneCopiesCost() ? thing.getPennies() : 1));
      }
      case ROOM -> {
        return OptionalInt.of(config.digCost());
      }
      case EXIT -> {
        if (!AttributeAccess.controls(ctx, player, loc)) {
          Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
          return OptionalInt.empty();
        }
        return OptionalInt.of(config.digCost());
      }
      default -> {
        return OptionalInt.empty();
      }
    }
  }

  /** The original's flags, less those a clone loses ({@code /nostrip}, {@code /inherit}). */
  private static Set<Flag> cloneFlags(Database db, MushObject player, MushObject thing, int key) {
    Set<Flag> flags = EnumSet.noneOf(Flag.class);
    flags.addAll(thing.getFlags());
    boolean noStrip = (key & CLONE_NOSTRIP) != 0;
    Set<Flag> stripped = ChownCommands.strippedFlags(db, player, noStrip);
    if (!noStrip && (key & CLONE_INHERIT) != 0 && AttributeAccess.inherits(db, player)) {
      stripped.remove(Flag.INHERIT);
    }
    flags.removeAll(stripped);
    return flags;
  }

  /** Puts a clone where it belongs and links it as the original is. */
  private static void placeClone(
      ExecutionContext ctx, MushObject player, MushObject thing, MushObject clone, MushObject loc) {
    switch (thing.getType()) {
      case THING -> {
        clone.setLink(cloneHome(ctx, player, thing));
        Movement.viaGeneric(ctx, clone, loc.getDbRef(), player, 0);
      }
      case ROOM -> {
        clone.setLocation(DbRef.NOTHING);
        if (!thing.getLocation().equals(DbRef.NOTHING)) {
          linkExit(ctx, clone, thing.getLocation());
        }
      }
      case EXIT -> {
        Locations.addExit(loc, clone);
        clone.setLocation(DbRef.NOTHING);
        if (!thing.getLocation().equals(DbRef.NOTHING)) {
          linkExit(ctx, clone, thing.getLocation());
        }
      }
      default -> {}
    }
  }

  /**
   * {@code atr_cpy}: every attribute of {@code source} the clone's owner may write there ({@code
   * Write_attr}), owned by that owner unless the value is LOCKed.
   */
  static void copyAttributes(ExecutionContext ctx, MushObject dest, MushObject source) {
    Database db = ctx.database();
    MushObject owner = db.get(dest.getOwner());
    if (owner == null) {
      return;
    }
    for (Map.Entry<AttributeDefinition, AttributeValue> entry :
        List.copyOf(source.getAttributes().entrySet())) {
      AttributeDefinition attribute = entry.getKey();
      AttributeValue value = entry.getValue();
      DbRef valueOwner =
          !value.hasFlag(AttributeFlag.LOCK)
              ? owner.getDbRef()
              : value.owner() != null ? value.owner() : source.getOwner();
      if (writeAttr(ctx, owner, dest, attribute, value.flags())) {
        dest.setAttribute(
            attribute,
            AttributeValue.builder()
                .text(value.text())
                .script(value.script())
                .flags(value.flags())
                .setterOwner(valueOwner)
                .objectOwner(dest.getOwner())
                .build());
      }
    }
  }

  /**
   * {@code Write_attr}: {@code Set_attr} for {@code atr_cpy}: never INTERNAL or NOCLONE attributes,
   * and CONSTANT isn't checked.
   */
  private static boolean writeAttr(
      ExecutionContext ctx,
      MushObject p,
      MushObject x,
      AttributeDefinition attribute,
      Set<AttributeFlag> flags) {
    if (attribute.hasFlag(AttributeFlag.INTERNAL) || attribute.hasFlag(AttributeFlag.NOCLONE)) {
      return false;
    }
    if (AttributeAccess.isGod(p)) {
      return true;
    }
    if (AttributeAccess.isGod(x) || flags.contains(AttributeFlag.LOCK)) {
      return false;
    }
    boolean wizardOnly =
        attribute.hasFlag(AttributeFlag.WIZARD)
            || attribute.hasFlag(AttributeFlag.GOD)
            || flags.contains(AttributeFlag.WIZARD)
            || flags.contains(AttributeFlag.GOD);
    return (AttributeAccess.controls(ctx, p, x) && !wizardOnly)
        || (AttributeAccess.isWizard(ctx.database(), p) && !attribute.hasFlag(AttributeFlag.GOD));
  }

  /** {@code clone_home}: the original's home if the cloner's owner may set it, else a new home. */
  private static DbRef cloneHome(ExecutionContext ctx, MushObject player, MushObject thing) {
    Database db = ctx.database();
    MushObject home = db.get(thing.getLink());
    if (canSetHome(ctx, db.get(player.getOwner()), player, home)) {
      return home.getDbRef();
    }
    return newHome(ctx, player);
  }
}
