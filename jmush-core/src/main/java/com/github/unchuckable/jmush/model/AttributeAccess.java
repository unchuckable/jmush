package com.github.unchuckable.jmush.model;

import java.util.EnumSet;
import java.util.Set;

/**
 * Reading attributes the way C does: own-value and inherited lookup ({@code db.c}'s {@code
 * atr_get}/{@code atr_pget}) and the read-permission checks ({@code flags.h}'s {@code See_attr}/
 * {@code See_attr_explicit}, {@code functions.c}'s {@code check_read_perms}), with the object
 * predicates they rely on ({@code God}, {@code Wizard}, {@code Royalty}, {@code See_All}, {@code
 * Examinable}).
 *
 * <p>Zone control ({@code check_zone}) passes a CONTROL_OK object's zone ControlLock, which can run
 * softcode -- hence the {@link Perspective} parameters. {@code read_remote_desc} and {@code
 * parent_recursion_limit} come from the database's {@code MushConfig}.
 */
public final class AttributeAccess {

  /**
   * A looked-up attribute: its text ({@code ""} if none was found), its effective owner and its
   * instance flags -- what {@code atr_get}/{@code atr_pget} hand back through their out-parameters.
   */
  public record Resolved(
      String text, DbRef owner, Set<AttributeFlag> flags, AttributeScript script) {
    public Resolved(String text, DbRef owner, Set<AttributeFlag> flags) {
      this(text, owner, flags, null);
    }

    public boolean isEmpty() {
      return text.isEmpty();
    }
  }

  /** {@code check_read_perms}'s outcome; {@link #message()} is the text C writes on refusal. */
  public enum ReadCheck {
    ALLOWED(null),
    PERMISSION_DENIED("#-1 PERMISSION DENIED"),
    TOO_FAR_AWAY("#-1 TOO FAR AWAY TO SEE");

    private final String message;

    ReadCheck(String message) {
      this.message = message;
    }

    /** {@code null} for {@link #ALLOWED}. */
    public String message() {
      return message;
    }
  }

  private AttributeAccess() {
    // static helpers, do not instantiate
  }

  /** {@code atr_get}: {@code thing}'s own value only. */
  public static Resolved get(MushObject thing, AttributeDefinition attribute) {
    AttributeValue value = thing.getAttribute(attribute);
    if (value == null) {
      return empty(thing);
    }
    return resolve(value, thing);
  }

  /**
   * {@code atr_pget}: {@code thing}'s value, else the nearest ancestor's, walking {@code @parent}
   * links up to {@code parent_recursion_limit} levels through good objects. An ancestor's value
   * flagged {@link AttributeFlag#PRIVATE} is skipped; if the attribute's <em>definition</em> is
   * private, the walk stops after {@code thing} itself. A value without an explicit owner gets
   * {@code thing}'s owner -- the object being read, even when the value came from an ancestor.
   */
  public static Resolved getInherited(
      Database db, MushObject thing, AttributeDefinition attribute) {
    AttributeValue value = inheritedValue(db, thing, attribute);
    return value == null ? empty(thing) : resolve(value, thing);
  }

  /**
   * {@link #getInherited}'s text alone, {@code ""} if there's none. It allocates nothing: every
   * typed line asks for the {@code EnterAlias} of everything in the room.
   */
  public static String inheritedText(Database db, MushObject thing, AttributeDefinition attribute) {
    AttributeValue value = inheritedValue(db, thing, attribute);
    return value == null ? "" : value.text();
  }

  /** The stored value {@link #getInherited} finds, never an empty one, or {@code null}. */
  private static AttributeValue inheritedValue(
      Database db, MushObject thing, AttributeDefinition attribute) {
    MushObject current = thing;
    for (int level = 0; Parents.visits(db, current, level); level++) {
      AttributeValue value = current.getAttribute(attribute);
      if (value != null
          && !value.text().isEmpty()
          && (level == 0 || !value.hasFlag(AttributeFlag.PRIVATE))) {
        return value;
      }
      if (attribute.hasFlag(AttributeFlag.PRIVATE)) {
        return null;
      }
      current = db.get(current.getParent());
    }
    return null;
  }

  private static Resolved resolve(AttributeValue value, MushObject thing) {
    DbRef owner = value.owner() != null ? value.owner() : thing.getOwner();
    return new Resolved(value.text(), owner, value.flags(), value.script());
  }

  private static Resolved empty(MushObject thing) {
    return new Resolved("", thing.getOwner(), Set.of());
  }

  /** {@code God(x)}: object #1. */
  public static boolean isGod(MushObject x) {
    return Database.GOD.equals(x.getDbRef());
  }

  /** {@code Wizard(x)}: the WIZARD flag, or an inheriting object owned by a wizard. */
  public static boolean isWizard(Database db, MushObject x) {
    if (x.hasFlag(Flag.WIZARD)) {
      return true;
    }
    MushObject owner = db.get(x.getOwner());
    return owner != null && owner.hasFlag(Flag.WIZARD) && inherits(db, x);
  }

  /** {@code Inherits(x)}: INHERIT on it or its owner, or it owns itself (a player). */
  public static boolean inherits(Database db, MushObject x) {
    if (x.hasFlag(Flag.INHERIT) || x.getDbRef().equals(x.getOwner())) {
      return true;
    }
    MushObject owner = db.get(x.getOwner());
    return owner != null && owner.hasFlag(Flag.INHERIT);
  }

  /** {@code Royalty(x)}: the ROYALTY flag (not inherited from the owner). */
  public static boolean isRoyalty(MushObject x) {
    return x.hasFlag(Flag.ROYALTY);
  }

  /** {@code WizRoy(x)}: Royalty or Wizard. */
  public static boolean isWizRoy(Database db, MushObject x) {
    return isRoyalty(x) || isWizard(db, x);
  }

  /** {@code Builder(c)}: the BUILDER power, or wizard or royalty. */
  public static boolean isBuilder(Database db, MushObject x) {
    return x.hasPower(Power.BUILDER) || isWizRoy(db, x);
  }

  /** {@code Can_Hide(c)}: the HIDE power, or Wizard. */
  public static boolean canHide(Database db, MushObject c) {
    return c.hasPower(Power.HIDE) || isWizard(db, c);
  }

  /** {@code Can_Watch(c)}: the WATCH_LOGINS power, or Wizard. */
  public static boolean canWatch(Database db, MushObject c) {
    return c.hasPower(Power.WATCH_LOGINS) || isWizard(db, c);
  }

  /** {@code See_All(c)}: the SEE_ALL power, or Wizard/Royalty. */
  public static boolean seeAll(Database db, MushObject c) {
    return c.hasPower(Power.SEE_ALL) || isRoyalty(c) || isWizard(db, c);
  }

  /** {@code Examinable(p,x)}: {@code x} is VISUAL, {@code p} sees all, or they share an owner. */
  public static boolean examinable(Perspective pv, MushObject p, MushObject x) {
    Database db = pv.database();
    return x.hasFlag(Flag.VISUAL)
        || seeAll(db, p)
        || p.getOwner().equals(x.getOwner())
        || onControlLock(pv, p, x);
  }

  /** {@code Control_All(c)}: the CONTROL_ALL power, or Wizard. */
  public static boolean controlAll(Database db, MushObject c) {
    return c.hasPower(Power.CONTROL_ALL) || isWizard(db, c);
  }

  /**
   * {@code Controls(p,x)}: {@code x} exists, isn't God unless {@code p} is, and {@code p} controls
   * everything, or shares {@code x}'s owner (and {@code p} inherits or {@code x} doesn't), or
   * controls it through its zone ({@code check_zone}: CONTROL_OK and the zone's ControlLock).
   */
  public static boolean controls(Perspective pv, MushObject p, MushObject x) {
    Database db = pv.database();
    if (!MushObject.isGood(x)) {
      return false;
    }
    if (isGod(x) && !isGod(p)) {
      return false;
    }
    return controlAll(db, p)
        || (p.getOwner().equals(x.getOwner()) && (inherits(db, p) || !inherits(db, x)))
        || onControlLock(pv, p, x);
  }

  /** {@code nearby_or_control}: {@code p} controls {@code x} or is near it. */
  public static boolean nearbyOrControl(Perspective pv, MushObject p, MushObject x) {
    if (!MushObject.isGood(p) || !MushObject.isGood(x)) {
      return false;
    }
    return controls(pv, p, x) || Locations.nearby(p, x);
  }

  /**
   * {@code Dark(x)}: the DARK flag counts only on a wizard or on something not alive ({@code
   * Alive}: a player, or a PUPPET that holds contents).
   */
  public static boolean isDark(Database db, MushObject x) {
    if (!x.hasFlag(Flag.DARK)) {
      return false;
    }
    boolean alive =
        x.getType() == ObjectType.PLAYER || (x.hasFlag(Flag.PUPPET) && x.getType().hasContents());
    return isWizard(db, x) || !alive;
  }

  /** {@code Light(x)}: the LIGHT flag. */
  public static boolean isLight(MushObject x) {
    return x.hasFlag(Flag.LIGHT);
  }

  /** {@code exit_visible}'s {@code VE_*} key bits: what's known about the exit's location. */
  public enum ExitKey {
    /** {@code VE_LOC_XAM}: the player can examine the location whose exits are listed. */
    LOCATION_EXAMINABLE,
    /** {@code VE_LOC_DARK}: that location is dark. */
    LOCATION_DARK,
    /** {@code VE_BASE_DARK}: the object the listing started from (before parents) is dark. */
    BASE_DARK
  }

  /**
   * The {@code exit_visible} key C builds for listing {@code location}'s exits to {@code player}:
   * {@link ExitKey#LOCATION_EXAMINABLE} if it can examine {@code location}, {@link
   * ExitKey#LOCATION_DARK} if that's dark, {@link ExitKey#BASE_DARK} if {@code base} (may be {@code
   * null}: none) is.
   */
  public static Set<ExitKey> exitKey(
      Perspective pv, MushObject player, MushObject location, MushObject base) {
    Database db = pv.database();
    EnumSet<ExitKey> key = EnumSet.noneOf(ExitKey.class);
    if (examinable(pv, player, location)) {
      key.add(ExitKey.LOCATION_EXAMINABLE);
    }
    if (isDark(db, location)) {
      key.add(ExitKey.LOCATION_DARK);
    }
    if (base != null && isDark(db, base)) {
      key.add(ExitKey.BASE_DARK);
    }
    return key;
  }

  /**
   * {@code exit_visible(exit, player, key)}: whether {@code lexits()} and friends show {@code exit}
   * to {@code player}, given what {@code key} says about its location (see {@link #exitKey}).
   */
  public static boolean exitVisible(
      Perspective pv, MushObject exit, MushObject player, Set<ExitKey> key) {
    Database db = pv.database();
    if (key.contains(ExitKey.LOCATION_EXAMINABLE)
        || examinable(pv, player, exit)
        || isLight(exit)) {
      return true;
    }
    if (key.contains(ExitKey.LOCATION_DARK) || key.contains(ExitKey.BASE_DARK)) {
      return false;
    }
    return !isDark(db, exit);
  }

  /**
   * {@code locatable(player, it, cause)}: whether {@code player} may learn where {@code it} is --
   * {@code loc()}, {@code where()}, {@code room()}, {@code rloc()}. Yes if it can examine {@code
   * it} or its location, carries it or shares its location, has FIND_UNFINDABLE, a wizard (or
   * {@code it} itself) caused the lookup, it can examine the room {@code it} is in, or {@code it}
   * isn't UNFINDABLE and neither is that room.
   */
  public static boolean locatable(
      Perspective pv, MushObject player, MushObject it, MushObject cause) {
    Database db = pv.database();
    if (!MushObject.isGood(it)) {
      return false;
    }
    DbRef locIt = Locations.whereIs(it);
    if (examinable(pv, player, it)
        || player.hasPower(Power.FIND_UNFINDABLE)
        || locIt.equals(player.getDbRef())
        || (!locIt.equals(DbRef.NOTHING)
            && (examinableAt(pv, player, locIt) || locIt.equals(Locations.whereIs(player))))
        || (cause != null && isWizard(db, cause))
        || it == cause) {
      return true;
    }
    MushObject room = Locations.whereRoom(db, it);
    boolean findableRoom = !MushObject.isGood(room) || !room.hasFlag(Flag.UNFINDABLE);
    return (room != null && examinable(pv, player, room))
        || player.hasPower(Power.FIND_UNFINDABLE)
        || (!it.hasFlag(Flag.UNFINDABLE) && findableRoom);
  }

  /**
   * {@code MyopicExam(p,x)}: {@link #examinable}, except that a MYOPIC {@code p} only examines
   * VISUAL things.
   */
  public static boolean myopicExam(Perspective pv, MushObject p, MushObject x) {
    return x.hasFlag(Flag.VISUAL)
        || (!p.hasFlag(Flag.MYOPIC)
            && (seeAll(pv.database(), p)
                || p.getOwner().equals(x.getOwner())
                || onControlLock(pv, p, x)));
  }

  /** {@link #examinable} for the object at {@code ref}; false if there's none. */
  private static boolean examinableAt(Perspective pv, MushObject p, DbRef ref) {
    MushObject x = pv.database().get(ref);
    return x != null && examinable(pv, p, x);
  }

  /** {@code Long_Fingers(c)}: the LONG_FINGERS power, or Wizard. */
  public static boolean longFingers(Database db, MushObject c) {
    return c.hasPower(Power.LONG_FINGERS) || isWizard(db, c);
  }

  /** {@code See_Hidden(c)}: the SEE_HIDDEN power, or Wizard/Royalty. */
  public static boolean seeHidden(Database db, MushObject c) {
    return c.hasPower(Power.SEE_HIDDEN) || isWizard(db, c) || isRoyalty(c);
  }

  /** Whether {@code player} may see {@code flag} at all ({@code listperm}). */
  public static boolean flagVisible(Database db, MushObject player, Flag flag) {
    return switch (flag.visibility()) {
      case PUBLIC -> true;
      case WIZARD -> isWizard(db, player);
      case GOD -> isGod(player);
    };
  }

  /**
   * {@code has_flag}: {@code it} has {@code flag} and {@code player} may see it -- except that a
   * DARK player's CONNECTED flag is hidden from those without See_Hidden.
   */
  public static boolean hasVisibleFlag(Database db, MushObject player, MushObject it, Flag flag) {
    if (!it.hasFlag(flag) || !flagVisible(db, player, flag)) {
      return false;
    }
    return !(flag == Flag.CONNECTED
        && it.getType() == ObjectType.PLAYER
        && it.hasFlag(Flag.DARK)
        && !seeHidden(db, player));
  }

  /**
   * {@code decode_flags}: the type letter (none for a thing), then every flag {@code player} may
   * see, in table order. A dark wizard's CONNECTED is hidden from those without See_Hidden, and a
   * marker flag that would start the list is preceded by {@link Flag#MARK_FLAG_SEPARATOR}.
   */
  /**
   * {@code decode_flags} of a flag set and type that no object has ({@code @list default_flags}):
   * the type letter, then the visible flags' letters. {@code type} {@code null} is a flag word
   * without a type -- C's TYPE_ROOM bits, {@code 0}, so an {@code R}.
   */
  public static String flagString(
      Database db, MushObject player, ObjectType type, Set<Flag> flags) {
    StringBuilder out = new StringBuilder();
    char letter = (type == null ? ObjectType.ROOM : type).letter();
    if (letter != ' ') {
      out.append(letter);
    }
    for (Flag flag : Flag.values()) {
      if (!flags.contains(flag) || !flagVisible(db, player, flag)) {
        continue;
      }
      if (out.length() == 0 && flag.isMarker()) {
        out.append(Flag.MARK_FLAG_SEPARATOR);
      }
      out.append(flag.getSymbol());
    }
    return out.toString();
  }

  public static String flagString(Database db, MushObject player, MushObject it) {
    StringBuilder out = new StringBuilder();
    if (it.getType().letter() != ' ') {
      out.append(it.getType().letter());
    }
    for (Flag flag : Flag.values()) {
      if (!it.hasFlag(flag) || !flagVisible(db, player, flag)) {
        continue;
      }
      if (flag == Flag.CONNECTED
          && it.getType() == ObjectType.PLAYER
          && it.hasFlag(Flag.WIZARD)
          && it.hasFlag(Flag.DARK)
          && !seeHidden(db, player)) {
        continue;
      }
      if (out.length() == 0 && flag.isMarker()) {
        out.append(Flag.MARK_FLAG_SEPARATOR);
      }
      out.append(flag.getSymbol());
    }
    return out.toString();
  }

  /**
   * {@code OnControlLock(p,x)}, i.e. {@code check_zone}: {@code x} (not a player) is CONTROL_OK and
   * zoned, and {@code p} passes its zone's ControlLock -- an unset one grants nothing -- or,
   * failing that, control is granted the same way one zone further up, at most {@code
   * zone_recursion_limit} levels. <b>Deliberate divergences:</b> C counts the levels in a global
   * ({@code mudstate.zone_nest_num}) that some failing paths don't reset; here each check counts
   * its own (C resets the global on every check of an unzoned object, which is nearly all of them).
   * And C stops when the count reaches the limit exactly ({@code ==}), so a limit of {@code 0} or
   * less never stops a CONTROL_OK zone cycle (C recurses until its stack overflows); here the walk
   * stops once the count reaches or passes it, so such a limit grants no zone control at all. For
   * positive limits the two agree.
   */
  /**
   * {@code check_zone_for_player(p, thing)}: {@code thing} is a player whose zone is CONTROL_OK,
   * and {@code p} passes that zone's ControlLock (an unset one grants nothing) or controls it
   * through the zone's own zone ({@code check_zone}).
   */
  public static boolean checkZoneForPlayer(Perspective pv, MushObject p, MushObject thing) {
    Database db = pv.database();
    MushObject zone = db.get(thing.getZone());
    if (zone == null || !zone.hasFlag(Flag.CONTROL_OK)) {
      return false;
    }
    if (!db.config().haveZones() || thing.getType() != ObjectType.PLAYER) {
      return false;
    }
    if (zone.getAttribute(BuiltinAttributes.LCONTROL) != null
        && pv.couldDoit(p, zone, BuiltinAttributes.LCONTROL)) {
      return true;
    }
    return onControlLock(pv, p, zone);
  }

  /**
   * Whether {@link #examinable} (and so {@link #seeAttr} and {@link #readAttr}) may evaluate a
   * ControlLock to decide about {@code x}, which can run softcode: where it can't, those checks
   * have no effects and may be skipped.
   */
  public static boolean mayAskControlLock(MushObject x) {
    return x.hasFlag(Flag.CONTROL_OK)
        && x.getType() != ObjectType.PLAYER
        && !x.getZone().equals(DbRef.NOTHING);
  }

  private static boolean onControlLock(Perspective pv, MushObject p, MushObject x) {
    Database db = pv.database();
    MushObject thing = x;
    for (int level = 0; ; level++) {
      if (!db.config().haveZones()
          || thing.getZone().equals(DbRef.NOTHING)
          || thing.getType() == ObjectType.PLAYER
          || level + 1 >= db.config().zoneRecursionLimit()) {
        return false;
      }
      if (!thing.hasFlag(Flag.CONTROL_OK)) {
        return false;
      }
      MushObject zone = db.get(thing.getZone());
      if (zone == null) {
        return false;
      }
      if (zone.getAttribute(BuiltinAttributes.LCONTROL) != null
          && pv.couldDoit(p, zone, BuiltinAttributes.LCONTROL)) {
        return true;
      }
      thing = zone;
    }
  }

  /**
   * {@code See_attr(p,x,a,o,f)}: can {@code p} see {@code attribute} on {@code x}, given the
   * value's owner and instance flags. Internal and lock attributes never; otherwise God, a VISUAL
   * value, the value's owner or anyone who can examine {@code x} (unless DARK/MDARK in definition
   * or instance), a Wizard/Royalty (unless the definition is DARK), or anyone at all if the
   * definition isn't DARK, MDARK or ODARK.
   */
  public static boolean seeAttr(
      Perspective pv,
      MushObject p,
      MushObject x,
      AttributeDefinition attribute,
      DbRef owner,
      Set<AttributeFlag> flags) {
    return !attribute.hasFlag(AttributeFlag.IS_LOCK) && readAttr(pv, p, x, attribute, owner, flags);
  }

  /**
   * {@code Set_attr(p,x,a,f)}: may {@code p} write {@code attribute} on {@code x}, whose value
   * there has the instance {@code flags}? Never internal, lock or constant definitions; God always;
   * otherwise not on God, a LOCKed value or a CONSTANT object, and then either control of {@code x}
   * for a definition and value that aren't WIZARD/GOD, or a wizard for ones that aren't GOD.
   */
  public static boolean setAttr(
      Perspective pv,
      MushObject p,
      MushObject x,
      AttributeDefinition attribute,
      Set<AttributeFlag> flags) {
    if (attribute.hasFlag(AttributeFlag.INTERNAL)
        || attribute.hasFlag(AttributeFlag.IS_LOCK)
        || attribute.hasFlag(AttributeFlag.CONST)) {
      return false;
    }
    if (isGod(p)) {
      return true;
    }
    if (isGod(x) || flags.contains(AttributeFlag.LOCK) || x.hasFlag(Flag.CONSTANT)) {
      return false;
    }
    boolean wizardOnly =
        attribute.hasFlag(AttributeFlag.WIZARD)
            || attribute.hasFlag(AttributeFlag.GOD)
            || flags.contains(AttributeFlag.WIZARD)
            || flags.contains(AttributeFlag.GOD);
    boolean godOnly = attribute.hasFlag(AttributeFlag.GOD) || flags.contains(AttributeFlag.GOD);
    return (!wizardOnly && controls(pv, p, x)) || (!godOnly && isWizard(pv.database(), p));
  }

  /**
   * {@code Read_attr(p,x,a,o,f)}: {@link #seeAttr}, except that lock attributes may be read too
   * ({@code lock()}, {@code elock()} and attribute keys in locks use it).
   */
  public static boolean readAttr(
      Perspective pv,
      MushObject p,
      MushObject x,
      AttributeDefinition attribute,
      DbRef owner,
      Set<AttributeFlag> flags) {
    Database db = pv.database();
    if (attribute.hasFlag(AttributeFlag.INTERNAL)) {
      return false;
    }
    boolean definitionDark =
        attribute.hasFlag(AttributeFlag.DARK) || attribute.hasFlag(AttributeFlag.MDARK);
    boolean instanceDark =
        flags.contains(AttributeFlag.DARK) || flags.contains(AttributeFlag.MDARK);
    return isGod(p)
        || flags.contains(AttributeFlag.VISUAL)
        || ((p.getOwner().equals(owner) || examinable(pv, p, x))
            && !definitionDark
            && !instanceDark)
        || ((isWizard(db, p) || isRoyalty(p)) && !attribute.hasFlag(AttributeFlag.DARK))
        || !(definitionDark || attribute.hasFlag(AttributeFlag.ODARK));
  }

  /**
   * {@code See_attr_explicit(p,x,a,o,f)}: {@code p} has explicit read access -- a VISUAL value, or
   * {@code p} owns the value and the definition isn't DARK/MDARK. Never for internal or lock
   * attributes.
   */
  public static boolean seeAttrExplicit(
      MushObject p, AttributeDefinition attribute, DbRef owner, Set<AttributeFlag> flags) {
    if (attribute.hasFlag(AttributeFlag.INTERNAL) || attribute.hasFlag(AttributeFlag.IS_LOCK)) {
      return false;
    }
    return flags.contains(AttributeFlag.VISUAL)
        || (p.getOwner().equals(owner)
            && !attribute.hasFlag(AttributeFlag.DARK)
            && !attribute.hasFlag(AttributeFlag.MDARK));
  }

  /**
   * {@code check_read_perms}: may {@code player} read {@code attribute} (looked up as {@code
   * resolved}) on {@code thing}? Explicit access always; otherwise it must be visible ({@link
   * #seeAttr}), and then it's readable if {@code player} can examine {@code thing}, is nearby, or
   * sees all -- or from anywhere, except that a remote {@code Desc} is {@link
   * ReadCheck#TOO_FAR_AWAY} ({@code read_rem_desc} off).
   */
  public static ReadCheck checkRead(
      Perspective pv,
      MushObject player,
      MushObject thing,
      AttributeDefinition attribute,
      Resolved resolved) {
    Database db = pv.database();
    if (seeAttrExplicit(player, attribute, resolved.owner(), resolved.flags())) {
      return ReadCheck.ALLOWED;
    }
    boolean seeIt = seeAttr(pv, player, thing, attribute, resolved.owner(), resolved.flags());
    if ((examinable(pv, player, thing) || Locations.nearby(player, thing) || seeAll(db, player))
        && seeIt) {
      return ReadCheck.ALLOWED;
    }
    if (seeIt) {
      return attribute == BuiltinAttributes.DESC && !db.config().readRemoteDesc()
          ? ReadCheck.TOO_FAR_AWAY
          : ReadCheck.ALLOWED;
    }
    return ReadCheck.PERMISSION_DENIED;
  }
}
