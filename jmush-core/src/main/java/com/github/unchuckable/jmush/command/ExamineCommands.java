package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeTable;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectNames;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Parents;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.Ansi;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Hearing;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Matching.WildTarget;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.builtin.StringFunctions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * {@code look.c}'s inspection commands: {@code examine} ({@code do_examine}, with {@code
 * debug_examine}, {@code exam_wildattrs} and {@code look_atrs}), {@code @decompile} ({@code
 * do_decomp}) and {@code @sweep} ({@code do_sweep}); plus {@code flags.c}'s {@code
 * flag_description}/{@code decompile_flags} and {@code powers.c}'s {@code power_description}/{@code
 * decompile_powers}.
 */
final class ExamineCommands {

  private static final int EXAM_BRIEF = 1;
  private static final int EXAM_LONG = 2;
  private static final int EXAM_DEBUG = 4;
  private static final int EXAM_PARENT = 8;
  private static final int EXAM_PRETTY = 16;
  private static final int EXAM_PAIRS = 32;
  private static final int EXAM_OWNER = 64;

  private static final int DECOMP_PRETTY = 1;

  /** {@code /db} ({@code DECOMPILE_DB}; the switch exists only with the patch on). */
  static final int DECOMP_DB = 2;

  /** The {@code /db} switch {@code DECOMPILE_DB} adds ({@link PatchCommands}). */
  static final Switch DB_SWITCH = Switch.of("db", 1, DECOMP_DB);

  /** The flags {@code gen_flags} marks {@code CA_NO_DECOMP}. */
  private static final Set<Flag> NO_DECOMPILE =
      EnumSet.of(
          Flag.GOING,
          Flag.CONNECTED,
          Flag.HAS_DAILY,
          Flag.HAS_STARTUP,
          Flag.HAS_FORWARDLIST,
          Flag.HAS_LISTEN,
          Flag.PLAYER_MAILS);

  private ExamineCommands() {
    // static helpers, do not instantiate
  }

  /**
   * {@code do_examine}: an {@code obj/attr} pattern's attributes, or an object -- in full for what
   * one may examine (and an unlinked exit), else its description, contents and owner.
   */
  @MushCommand(
      name = "examine",
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(name = "brief", minLength = 1, key = EXAM_BRIEF),
        @CommandSwitch(
            name = "debug",
            minLength = 1,
            key = EXAM_DEBUG,
            perms = CommandAccess.WIZARD),
        @CommandSwitch(name = "full", minLength = 1, key = EXAM_LONG),
        @CommandSwitch(name = "owner", minLength = 1, key = EXAM_OWNER),
        @CommandSwitch(name = "pairs", minLength = 3, key = EXAM_PAIRS),
        @CommandSwitch(name = "parent", minLength = 1, key = EXAM_PARENT, multiple = true),
        @CommandSwitch(name = "pretty", minLength = 2, key = EXAM_PRETTY)
      })
  static void examine(ExecutionContext ctx, MushObject player, Database db, int key, String name) {
    if (!Hearing.isHearer(ctx, player)) {
      return;
    }
    boolean parents = (key & EXAM_PARENT) != 0;
    AttributeView.Mode mode =
        (key & EXAM_PAIRS) != 0
            ? AttributeView.Mode.PAIRS
            : (key & EXAM_PRETTY) != 0 ? AttributeView.Mode.PRETTY : AttributeView.Mode.PLAIN;
    MushObject thing;
    if (name.isEmpty()) {
      thing = db.get(player.getLocation());
      if (thing == null) {
        return;
      }
    } else {
      WildTarget wild = Matching.parseAttribWild(ctx, name, parents, true, false);
      if (wild != null) {
        examineAttributes(ctx, player, wild, parents, mode);
        return;
      }
      ObjectMatching md = ObjectMatching.init(ctx, player, name, null);
      md.matchEverything(ObjectMatching.EXIT_PARENTS);
      thing = Matching.noisyResult(ctx, md);
      if (thing == null) {
        return;
      }
    }
    if ((key & EXAM_DEBUG) != 0) {
      if (!AttributeAccess.examinable(ctx, player, thing)) {
        Notify.notifyQuiet(ctx, player, Matching.NOPERM_MESSAGE);
      } else {
        debugExamine(ctx, player, thing);
      }
      return;
    }
    boolean control =
        AttributeAccess.examinable(ctx, player, thing)
            || (thing.getType() == ObjectType.EXIT
                && (thing.getLocation().equals(DbRef.NOTHING)
                    || AttributeAccess.controls(ctx, player, thing)));
    if (control && (key & EXAM_OWNER) == 0) {
      Notify.notify(ctx, player, unparse(ctx, player, thing.getDbRef()));
      if (db.config().examineFlags()) {
        Notify.notify(ctx, player, flagDescription(db, player, thing));
      }
    } else if ((key & EXAM_OWNER) != 0) {
      // C's other case, EXAM_DEFAULT without examine_public_attrs, tests a zero bit
      ownedBy(ctx, player, thing);
      return;
    }
    if (control || db.config().readRemoteDesc() || Locations.nearby(player, thing)) {
      showDescription(ctx, player, thing, mode);
    } else {
      Notify.notify(ctx, player, "<Too far away to get a good look>");
    }
    if (control) {
      showOwnership(ctx, player, thing);
    }
    if ((key & (EXAM_OWNER | EXAM_BRIEF)) == 0) {
      lookAttributes(ctx, player, thing, parents, mode);
    }
    if (control) {
      showLinks(ctx, player, thing);
    } else if (!thing.hasFlag(Flag.OPAQUE) && Locations.nearby(player, thing)) {
      if (thing.getType().hasContents()) {
        Looking.lookContents(ctx, player, thing, "Contents:", Looking.ContentsStyle.REMOTE);
      }
      if (thing.getType() != ObjectType.EXIT) {
        Looking.lookExits(ctx, player, thing, "Obvious exits:");
      }
    }
    if (!control) {
      ownedBy(ctx, player, thing);
    }
  }

  /** The {@code Desc}: as an attribute to those who may examine it or own it, else as seen. */
  private static void showDescription(
      ExecutionContext ctx, MushObject player, MushObject thing, AttributeView.Mode mode) {
    Resolved desc = AttributeAccess.get(thing, BuiltinAttributes.DESC);
    if (!desc.isEmpty()) {
      if (AttributeAccess.examinable(ctx, player, thing)
          || desc.owner().equals(player.getOwner())) {
        AttributeView.view(
            ctx,
            player,
            thing,
            BuiltinAttributes.DESC,
            desc.text(),
            desc.owner(),
            desc.flags(),
            true,
            mode);
      } else {
        Looking.showDesc(ctx, player, thing, 0);
      }
    }
  }

  /** Owner, key and money, zone, parent and powers. */
  private static void showOwnership(ExecutionContext ctx, MushObject player, MushObject thing) {
    Database db = ctx.database();
    String coins = db.config().moneyNamePlural();
    if (!coins.isEmpty()) {
      coins = CLocale.toUpper(coins.substring(0, 1)) + coins.substring(1);
    }
    MushObject owner = db.get(thing.getOwner());
    Notify.notify(
        ctx,
        player,
        "Owner: "
            + (owner == null ? "" : owner.getName())
            + "  Key: "
            + lockText(ctx, player, thing)
            + " "
            + coins
            + ": "
            + thing.getPennies());
    if (db.config().haveZones()) {
      Notify.notify(ctx, player, "Zone: " + unparse(ctx, player, thing.getZone()));
    }
    if (!thing.getParent().equals(DbRef.NOTHING)) {
      Notify.notify(ctx, player, "Parent: " + unparse(ctx, player, thing.getParent()));
    }
    Notify.notify(ctx, player, powerDescription(thing));
  }

  private static String unparse(ExecutionContext ctx, MushObject player, DbRef ref) {
    return Looking.unparseObject(ctx, player, ref, false);
  }

  /** {@code unparse_boolexp} of {@code thing}'s own default lock. */
  private static String lockText(ExecutionContext ctx, MushObject player, MushObject thing) {
    return AttributeView.lockText(
        ctx, player, AttributeAccess.get(thing, BuiltinAttributes.LOCK).text());
  }

  private static void ownedBy(ExecutionContext ctx, MushObject player, MushObject thing) {
    Database db = ctx.database();
    MushObject owner = db.get(thing.getOwner());
    String ownerName = owner == null ? "" : owner.getName();
    Notify.notify(
        ctx,
        player,
        db.config().readRemoteName()
            ? thing.getName() + " is owned by " + ownerName
            : "Owned by " + ownerName);
  }

  /** The end of {@code do_examine} for one in control: contents, exits, home, links. */
  private static void showLinks(ExecutionContext ctx, MushObject player, MushObject thing) {
    Database db = ctx.database();
    List<MushObject> contents = Locations.contents(db, thing);
    if (!contents.isEmpty()) {
      Notify.notify(ctx, player, "Contents:");
      for (MushObject content : contents) {
        Notify.notify(ctx, player, unparse(ctx, player, content.getDbRef()));
      }
    }
    switch (thing.getType()) {
      case ROOM -> {
        listExits(ctx, player, thing);
        if (!thing.getLocation().equals(DbRef.NOTHING)) {
          Notify.notify(
              ctx, player, "Dropped objects go to: " + unparse(ctx, player, thing.getLocation()));
        }
      }
      case THING, PLAYER -> {
        listExits(ctx, player, thing);
        Notify.notify(ctx, player, "Home: " + unparse(ctx, player, thing.getLink()));
        MushObject loc = db.get(thing.getLocation());
        if (!thing.getLocation().equals(DbRef.NOTHING)
            && (AttributeAccess.examinable(ctx, player, loc)
                || AttributeAccess.examinable(ctx, player, thing)
                || BuildCommands.linkable(ctx, player, loc))) {
          Notify.notify(ctx, player, "Location: " + unparse(ctx, player, thing.getLocation()));
        }
      }
      case EXIT -> {
        Notify.notify(ctx, player, "Source: " + unparse(ctx, player, thing.getExits()));
        Notify.notify(
            ctx,
            player,
            thing.getLocation().equals(DbRef.NOTHING)
                ? "Destination: *UNLINKED*"
                : "Destination: " + unparse(ctx, player, thing.getLocation()));
      }
      default -> {}
    }
  }

  private static void listExits(ExecutionContext ctx, MushObject player, MushObject thing) {
    List<MushObject> exits = Locations.exits(ctx.database(), thing);
    if (exits.isEmpty()) {
      Notify.notify(ctx, player, "No exits.");
      return;
    }
    Notify.notify(ctx, player, "Exits:");
    for (MushObject exit : exits) {
      Notify.notify(ctx, player, unparse(ctx, player, exit.getDbRef()));
    }
  }

  /**
   * {@code look_atrs}: every attribute but {@code Desc} and {@code Lock} the player may read; with
   * {@code parents}, the parents' too, each name once, without their PRIVATE ones and locks.
   */
  private static void lookAttributes(
      ExecutionContext ctx,
      MushObject player,
      MushObject thing,
      boolean parents,
      AttributeView.Mode mode) {
    if (!parents) {
      lookAttributes(ctx, player, thing, thing, false, null, mode);
      return;
    }
    Database db = ctx.database();
    Set<AttributeDefinition> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    boolean exclude = false;
    for (MushObject level : Parents.chain(db, thing)) {
      lookAttributes(ctx, player, level, thing, exclude, seen, mode);
      exclude = true;
    }
  }

  /** {@code look_atrs1}: one level of {@link #lookAttributes}, read as {@code examined}. */
  private static void lookAttributes(
      ExecutionContext ctx,
      MushObject player,
      MushObject level,
      MushObject examined,
      boolean exclude,
      Set<AttributeDefinition> seen,
      AttributeView.Mode mode) {
    Database db = ctx.database();
    for (AttributeDefinition attribute : List.copyOf(level.getAttributes().keySet())) {
      if (attribute == BuiltinAttributes.DESC || attribute == BuiltinAttributes.LOCK) {
        continue;
      }
      if (!db.attributes().isCurrent(attribute)) {
        continue; // a deleted definition: atr_num finds nothing
      }
      if (exclude
          && (attribute.hasFlag(AttributeFlag.PRIVATE)
              || attribute.hasFlag(AttributeFlag.IS_LOCK)
              || seen.contains(attribute))) {
        continue;
      }
      Resolved value = AttributeAccess.get(level, attribute);
      if (AttributeAccess.readAttr(ctx, player, examined, attribute, value.owner(), value.flags())
          && !(exclude && value.flags().contains(AttributeFlag.PRIVATE))) {
        if (seen != null) {
          seen.add(attribute);
        }
        if (value.script() != null) {
          AttributeView.viewScript(ctx, player, level, attribute, value);
        } else {
          AttributeView.view(
              ctx,
              player,
              level,
              attribute,
              value.text(),
              value.owner(),
              value.flags(),
              false,
              mode);
        }
      }
    }
  }

  /** {@code exam_wildattrs}: the attributes an {@code obj/attr} pattern found. */
  private static void examineAttributes(
      ExecutionContext ctx,
      MushObject player,
      WildTarget wild,
      boolean parents,
      AttributeView.Mode mode) {
    Database db = ctx.database();
    MushObject thing = wild.thing();
    boolean any = false;
    for (AttributeDefinition attribute : wild.attributes()) {
      Resolved value =
          parents && !attribute.hasFlag(AttributeFlag.PRIVATE)
              ? AttributeAccess.getInherited(db, thing, attribute)
              : AttributeAccess.get(thing, attribute);
      boolean readable =
          AttributeAccess.readAttr(ctx, player, thing, attribute, value.owner(), value.flags());
      if (!readable) {
        continue;
      }
      any = true;
      boolean own = value.owner().equals(player.getOwner());
      boolean desc = attribute == BuiltinAttributes.DESC;
      boolean show;
      if (AttributeAccess.examinable(ctx, player, thing) || own) {
        show = true;
      } else if (desc && (db.config().readRemoteDesc() || Locations.nearby(player, thing))) {
        Looking.showDesc(ctx, player, thing, 0);
        continue;
      } else {
        // a player's other attributes show from afar, anything else's only nearby
        show = thing.getType() == ObjectType.PLAYER ? !desc : Locations.nearby(player, thing);
      }
      if (show && value.script() != null) {
        AttributeView.viewScript(ctx, player, thing, attribute, value);
      } else if (show) {
        AttributeView.view(
            ctx, player, thing, attribute, value.text(), value.owner(), value.flags(), false, mode);
      } else {
        Notify.notify(ctx, player, "<Too far away to get a good look>");
      }
    }
    if (!any) {
      Notify.notifyQuiet(ctx, player, "No matching attributes found.");
    }
  }

  /** {@code debug_examine}: the raw fields, then every readable attribute. */
  private static void debugExamine(ExecutionContext ctx, MushObject player, MushObject thing) {
    Database db = ctx.database();
    Notify.notify(ctx, player, "Number  = " + thing.getDbRef().number());
    Notify.notify(ctx, player, "Name    = " + thing.getName());
    Notify.notify(ctx, player, "Location= " + thing.getLocation().number());
    Notify.notify(ctx, player, "Contents= " + thing.getContents().number());
    Notify.notify(ctx, player, "Exits   = " + thing.getExits().number());
    Notify.notify(ctx, player, "Link    = " + thing.getLink().number());
    Notify.notify(ctx, player, "Next    = " + thing.getNext().number());
    Notify.notify(ctx, player, "Owner   = " + thing.getOwner().number());
    Notify.notify(ctx, player, "Pennies = " + thing.getPennies());
    Notify.notify(ctx, player, "Zone    = " + thing.getZone().number());
    Notify.notify(ctx, player, "Flags   = " + flagDescription(db, player, thing));
    Notify.notify(ctx, player, "Powers  = " + powerDescription(thing));
    Notify.notify(ctx, player, "Lock    = " + lockText(ctx, player, thing));
    List<AttributeDefinition> readable = new ArrayList<>();
    StringBuilder list = new StringBuilder("Attr list: ");
    for (AttributeDefinition attribute : List.copyOf(thing.getAttributes().keySet())) {
      if (!db.attributes().isCurrent(attribute)) {
        continue;
      }
      Resolved value = AttributeAccess.get(thing, attribute);
      if (AttributeAccess.readAttr(ctx, player, thing, attribute, value.owner(), value.flags())) {
        list.append(attribute.name()).append(' ');
        readable.add(attribute);
      }
    }
    Notify.notify(ctx, player, Lbuf.cap(list.toString()));
    for (AttributeDefinition attribute : readable) {
      Resolved value = AttributeAccess.get(thing, attribute);
      if (value.script() != null) {
        AttributeView.viewScript(ctx, player, thing, attribute, value);
        continue;
      }
      AttributeView.view(
          ctx,
          player,
          thing,
          attribute,
          value.text(),
          value.owner(),
          value.flags(),
          false,
          AttributeView.Mode.PLAIN);
    }
  }

  /**
   * {@code flag_description}: {@code Type: <TYPE> Flags:} and the flag names the player may see (a
   * dark wizard's CONNECTED only to wizards).
   */
  static String flagDescription(Database db, MushObject player, MushObject target) {
    ObjectType type = target.getType();
    StringBuilder out = new StringBuilder("Type: ");
    out.append(type == ObjectType.ZONE ? "TYPE5" : type.name()).append(" Flags:");
    if (type == ObjectType.ZONE) {
      return out.toString();
    }
    for (Flag flag : Flag.values()) {
      if (!target.hasFlag(flag) || !AttributeAccess.flagVisible(db, player, flag)) {
        continue;
      }
      if (type == ObjectType.PLAYER
          && flag == Flag.CONNECTED
          && target.hasFlag(Flag.WIZARD)
          && target.hasFlag(Flag.DARK)
          && !AttributeAccess.isWizard(db, player)) {
        continue;
      }
      out.append(' ').append(db.nameOf(flag));
    }
    return out.toString();
  }

  /** {@code power_description}: {@code Powers:} and every power's name (all are public). */
  static String powerDescription(MushObject target) {
    StringBuilder out = new StringBuilder("Powers:");
    for (Power power : Power.values()) {
      if (target.hasPower(power)) {
        out.append(' ').append(CLocale.toLower(power.name()));
      }
    }
    return out.toString();
  }

  // --- @decompile ---

  /**
   * {@code do_decomp}: the commands that would rebuild an examinable object (or, for an {@code
   * obj/attr} pattern, just those attributes), the object called {@code qual} if given.
   */
  @MushCommand(
      name = "@decompile",
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches = @CommandSwitch(name = "pretty", minLength = 1, key = DECOMP_PRETTY))
  static void decompile(
      ExecutionContext ctx, MushObject player, Database db, int key, String name, String qual) {
    WildTarget wild = Matching.parseAttribWild(ctx, name, false, true, false);
    MushObject thing;
    if (wild != null) {
      thing = wild.thing();
    } else {
      ObjectMatching md = ObjectMatching.init(ctx, player, name, ObjectType.THING);
      md.matchEverything(ObjectMatching.EXIT_PARENTS);
      thing = Matching.noisyResult(ctx, md);
      if (thing == null) {
        return;
      }
    }
    if (!AttributeAccess.examinable(ctx, player, thing)) {
      Notify.notifyQuiet(ctx, player, "You can only decompile things you can examine.");
      return;
    }
    String lockKey = AttributeAccess.get(thing, BuiltinAttributes.LOCK).text();
    Boolexp lock = Boolexp.parse(ctx, player, lockKey, true, message -> {});
    String thingName;
    if ((key & DECOMP_DB) != 0) {
      // DECOMPILE_DB (production-verified): the dbref, no creating command, a given name ignored
      thingName = thing.getDbRef().toString();
    } else if (!qual.isEmpty()) {
      thingName = qual;
    } else {
      switch (thing.getType()) {
        case THING -> {
          thingName = thing.getName();
          Notify.notify(
              ctx,
              player,
              "@create " + translate(ctx, thingName) + "=" + Money.deposit(db, thing.getPennies()));
        }
        case ROOM -> {
          thingName = "here";
          Notify.notify(ctx, player, "@dig/teleport " + translate(ctx, thing.getName()));
        }
        case EXIT -> {
          Notify.notify(ctx, player, "@open " + translate(ctx, thing.getName()));
          thingName = ObjectNames.firstName(thing.getName());
        }
        case PLAYER -> thingName = "me";
        default -> thingName = lockKey; // C's name buffer still holds the lock text
      }
    }
    thingName = Ansi.strip(thingName);
    if (wild == null && lock != null) {
      Notify.notify(ctx, player, "@lock " + thingName + "=" + Boolexp.unparseDecompile(db, lock));
    }
    List<AttributeDefinition> attributes =
        wild != null ? wild.attributes() : List.copyOf(thing.getAttributes().keySet());
    for (AttributeDefinition attribute : attributes) {
      if (attribute == BuiltinAttributes.LOCK || !db.attributes().isCurrent(attribute)) {
        continue;
      }
      boolean isLock = attribute.hasFlag(AttributeFlag.IS_LOCK);
      if (attribute.hasFlag(AttributeFlag.NOCMD) && !isLock) {
        continue;
      }
      Resolved value = AttributeAccess.get(thing, attribute);
      if (!AttributeAccess.readAttr(ctx, player, thing, attribute, value.owner(), value.flags())) {
        continue;
      }
      if (isLock) {
        Boolexp attrLock = Boolexp.parse(ctx, player, value.text(), true, message -> {});
        Notify.notify(
            ctx,
            player,
            "@lock/"
                + attribute.name()
                + " "
                + thingName
                + "="
                + Boolexp.unparseDecompile(db, attrLock));
        continue;
      }
      if (value.script() != null) {
        String head =
            "@script " + thingName + "/" + attribute.name() + "=" + value.script().language();
        AttributeView.sourceLines(ctx, player, head, value.script().source(), true);
      } else {
        String head =
            (attribute.id() < AttributeTable.FIRST_USER_ID ? "@" : "&")
                + attribute.name()
                + " "
                + thingName
                + "=";
        Notify.notify(
            ctx,
            player,
            (key & DECOMP_PRETTY) != 0
                ? AttributeView.prettyPrint(head, value.text())
                : Lbuf.cap(head + value.text()));
      }
      for (Switch entry : SetCommands.ATTRIBUTE_FLAG_NAMES) {
        if (value.flags().contains(AttributeFlag.values()[entry.key()])
            && CommandAccess.check(db, player, entry.perms())) {
          Notify.notify(
              ctx, player, "@set " + thingName + "/" + attribute.name() + " = " + entry.name());
        }
      }
      if (value.flags().contains(AttributeFlag.LOCK)) {
        Notify.notify(ctx, player, "@lock " + thingName + "/" + attribute.name());
      }
    }
    if (wild != null) {
      return;
    }
    for (Flag flag : Flag.values()) {
      if (thing.hasFlag(flag)
          && !NO_DECOMPILE.contains(flag)
          && AttributeAccess.flagVisible(db, player, flag)) {
        Notify.notify(ctx, player, "@set " + thingName + "=" + db.nameOf(flag));
      }
    }
    for (Power power : Power.values()) {
      if (thing.hasPower(power)) {
        Notify.notify(ctx, player, "@power " + thingName + "=" + CLocale.toLower(power.name()));
      }
    }
    if (!thing.getParent().equals(DbRef.NOTHING)) {
      Notify.notify(ctx, player, "@parent " + thingName + "=" + thing.getParent());
    }
    if (!thing.getZone().equals(DbRef.NOTHING)) {
      Notify.notify(ctx, player, "@chzone " + thingName + "=" + thing.getZone());
    }
  }

  /** {@code translate_string(s, 1)}: {@code %}-substitutions for what wouldn't type back in. */
  private static String translate(ExecutionContext ctx, String s) {
    return StringFunctions.translate(ctx, Value.of(s), Value.of("1")).asString();
  }

  // --- @sweep ---

  private static final int SWEEP_ME = 1;
  private static final int SWEEP_HERE = 2;
  private static final int SWEEP_COMMANDS = 4;
  private static final int SWEEP_LISTEN = 8;
  private static final int SWEEP_PLAYER = 16;
  private static final int SWEEP_CONNECT = 32;
  private static final int SWEEP_EXITS = 64;

  /**
   * {@code do_sweep}: what around oneself (or a controlled object) can hear or react -- the
   * location and what's in it, its exits, one's inventory and carried exits ({@code /here}, {@code
   * /exits}, {@code /inventory}; all without a switch), for commands, listening, players and
   * puppets, and connected ones ({@code /commands}, {@code /listeners}, {@code /players}, {@code
   * /connected}; all without a switch).
   */
  @MushCommand(
      name = "@sweep",
      perms = CommandAccess.PUBLIC,
      callSequence = CallSequence.ONE_ARG,
      switches = {
        @CommandSwitch(name = "commands", minLength = 3, key = SWEEP_COMMANDS, multiple = true),
        @CommandSwitch(name = "connected", minLength = 3, key = SWEEP_CONNECT, multiple = true),
        @CommandSwitch(name = "exits", minLength = 1, key = SWEEP_EXITS, multiple = true),
        @CommandSwitch(name = "here", minLength = 1, key = SWEEP_HERE, multiple = true),
        @CommandSwitch(name = "inventory", minLength = 1, key = SWEEP_ME, multiple = true),
        @CommandSwitch(name = "listeners", minLength = 1, key = SWEEP_LISTEN, multiple = true),
        @CommandSwitch(name = "players", minLength = 1, key = SWEEP_PLAYER, multiple = true)
      })
  static void sweep(ExecutionContext ctx, MushObject player, Database db, int key, String where) {
    int whereKey = key & (SWEEP_ME | SWEEP_HERE | SWEEP_EXITS);
    int whatKey = key & (SWEEP_COMMANDS | SWEEP_LISTEN | SWEEP_PLAYER | SWEEP_CONNECT);
    MushObject sweepLoc = player;
    if (!where.isEmpty()) {
      sweepLoc = Matching.matchControlled(ctx, where);
      if (!MushObject.isGood(sweepLoc)) {
        return;
      }
    }
    if (whereKey == 0) {
      whereKey = -1;
    }
    if (whatKey == 0) {
      whatKey = -1;
    }
    if ((whereKey & SWEEP_HERE) != 0) {
      Notify.notify(ctx, player, "Sweeping location...");
      if (sweepLoc.getType().hasLocation()) {
        MushObject here = db.get(sweepLoc.getLocation());
        if (here == null
            || (AttributeAccess.isDark(db, here)
                && !db.config().sweepDark()
                && !AttributeAccess.examinable(ctx, player, here))) {
          Notify.notifyQuiet(ctx, player, "Sorry, it is dark here and you can't search for bugs");
          sweepCheck(ctx, player, sweepLoc, whatKey, false);
        } else {
          sweepCheck(ctx, player, here, whatKey, true);
          for (MushObject thing : Locations.contents(db, here)) {
            sweepCheck(ctx, player, thing, whatKey, false);
          }
        }
      } else {
        sweepCheck(ctx, player, sweepLoc, whatKey, false);
      }
    }
    if ((whereKey & SWEEP_EXITS) != 0 && sweepLoc.getType().hasLocation()) {
      Notify.notify(ctx, player, "Sweeping exits...");
      MushObject loc = db.get(sweepLoc.getLocation());
      if (loc != null) {
        for (MushObject exit : Locations.exits(db, loc)) {
          sweepCheck(ctx, player, exit, whatKey, false);
        }
      }
    }
    if ((whereKey & SWEEP_ME) != 0 && sweepLoc.getType().hasContents()) {
      Notify.notify(ctx, player, "Sweeping inventory...");
      for (MushObject thing : Locations.contents(db, sweepLoc)) {
        sweepCheck(ctx, player, thing, whatKey, false);
      }
    }
    if ((whereKey & SWEEP_EXITS) != 0 && sweepLoc.getType().hasExits()) {
      Notify.notify(ctx, player, "Sweeping carried exits...");
      for (MushObject exit : Locations.exits(db, sweepLoc)) {
        sweepCheck(ctx, player, exit, whatKey, false);
      }
    }
    Notify.notify(ctx, player, "Sweep complete.");
  }

  /** {@code sweep_check}: one line for {@code what}, if it's any of the kinds asked for. */
  private static void sweepCheck(
      ExecutionContext ctx, MushObject player, MushObject what, int key, boolean isLoc) {
    Database db = ctx.database();
    boolean isExit = what.getType() == ObjectType.EXIT;
    boolean audible = (key & SWEEP_LISTEN) != 0 && (isExit || isLoc) && what.hasFlag(Flag.AUDIBLE);
    boolean canHear = false;
    if ((key & SWEEP_LISTEN) != 0) {
      canHear = what.hasFlag(Flag.HAS_LISTEN) || what.hasFlag(Flag.BOUNCE) || monitorListens(what);
    }
    boolean canCommand = false;
    boolean isParent = false;
    if ((key & SWEEP_COMMANDS) != 0 && !isExit) {
      for (MushObject level : Parents.chain(db, what)) {
        if (hasCommands(level)) {
          canCommand = true;
          if (level != what) {
            isParent = true;
            break;
          }
        }
      }
    }
    MushObject owner = db.get(what.getOwner());
    boolean ownerConnected = owner != null && owner.hasFlag(Flag.CONNECTED);
    boolean connected =
        (key & SWEEP_CONNECT) != 0
            && (what.hasFlag(Flag.CONNECTED)
                || (what.hasFlag(Flag.PUPPET) && ownerConnected)
                || (db.config().playerListen()
                    && what.getType() == ObjectType.PLAYER
                    && canHear
                    && ownerConnected));
    boolean isPlayer = false;
    boolean isPuppet = false;
    if ((key & SWEEP_PLAYER) != 0 || connected) {
      isPlayer = what.getType() == ObjectType.PLAYER;
      isPuppet = what.hasFlag(Flag.PUPPET);
    }
    if (!(canHear || canCommand || isPlayer || isPuppet || connected || audible || isParent)) {
      return;
    }
    StringBuilder kinds = new StringBuilder();
    if (canCommand) {
      kinds.append("commands ");
    }
    if (canHear) {
      kinds.append("messages ");
    }
    if (audible) {
      kinds.append("audible ");
    }
    if (isPlayer) {
      kinds.append("player ");
    }
    if (isPuppet) {
      kinds.append("puppet(").append(owner == null ? "" : owner.getName()).append(") ");
    }
    if (connected) {
      kinds.append("connected ");
    }
    if (isParent) {
      kinds.append("parent ");
    }
    kinds.setLength(kinds.length() - 1);
    String name = what.getName();
    if (isExit) {
      // the first of its names, and always a reset after it
      name = ObjectNames.firstName(name) + Ansi.NORMAL;
    }
    Notify.notify(ctx, player, "  " + name + " is listening. [" + kinds + "]");
  }

  /**
   * A MONITOR object with a {@code ^}-pattern among its own attributes (C looks for a {@code :}
   * after it, but tests the pointer rather than the character, so any {@code ^} value counts).
   */
  private static boolean monitorListens(MushObject what) {
    return what.hasFlag(Flag.MONITOR) && hasOwnPattern(what, '^');
  }

  /** {@code Commer}: a {@code $}-command among the object's own attributes. */
  private static boolean hasCommands(MushObject thing) {
    return hasOwnPattern(thing, '$');
  }

  /** Whether one of {@code thing}'s own values, not NOPROG, starts with {@code token}. */
  private static boolean hasOwnPattern(MushObject thing, char token) {
    for (var entry : thing.getAttributes().entrySet()) {
      if (!entry.getKey().hasFlag(AttributeFlag.NOPROG)
          && !entry.getValue().hasFlag(AttributeFlag.NOPROG)
          && !entry.getValue().text().isEmpty()
          && entry.getValue().text().charAt(0) == token) {
        return true;
      }
    }
    return false;
  }
}
