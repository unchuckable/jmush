package com.github.unchuckable.jmush.model;

import java.util.Set;

/**
 * Reading attributes the way C does: own-value and inherited lookup ({@code db.c}'s {@code
 * atr_get}/{@code atr_pget}) and the read-permission checks ({@code flags.h}'s {@code See_attr}/
 * {@code See_attr_explicit}, {@code functions.c}'s {@code check_read_perms}), with the object
 * predicates they rely on ({@code God}, {@code Wizard}, {@code Royalty}, {@code See_All}, {@code
 * Examinable}).
 *
 * <p><b>Not modeled yet</b>, stubbed to {@code false} and marked where used: {@code nearby()}
 * (needs locations) and the zone control lock ({@code OnControlLock}/{@code check_zone}, needs
 * zones and locks). {@code mudconf.read_rem_desc} is fixed at C's default, off.
 */
public final class AttributeAccess {

  /** {@code mudconf.parent_nest_lim}'s default: how many levels {@link #getInherited} walks. */
  public static final int PARENT_NEST_LIMIT = 10;

  /**
   * A looked-up attribute: its text ({@code ""} if none was found), its effective owner and its
   * instance flags -- what {@code atr_get}/{@code atr_pget} hand back through their out-parameters.
   */
  public record Resolved(String text, DbRef owner, Set<AttributeFlag> flags) {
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
   * links up to {@link #PARENT_NEST_LIMIT} levels through good objects. An ancestor's value flagged
   * {@link AttributeFlag#PRIVATE} is skipped; if the attribute's <em>definition</em> is private,
   * the walk stops after {@code thing} itself. A value without an explicit owner gets {@code
   * thing}'s owner -- the object being read, even when the value came from an ancestor.
   */
  public static Resolved getInherited(
      Database db, MushObject thing, AttributeDefinition attribute) {
    MushObject current = thing;
    for (int level = 0;
        current != null && current.getType().isGood() && level < PARENT_NEST_LIMIT;
        level++) {
      AttributeValue value = current.getAttribute(attribute);
      if (value != null && !value.text().isEmpty()) {
        if (level == 0 || !value.hasFlag(AttributeFlag.PRIVATE)) {
          return resolve(value, thing);
        }
      }
      if (level == 0
          && db.isGood(current.getParent())
          && attribute.hasFlag(AttributeFlag.PRIVATE)) {
        break;
      }
      current = db.get(current.getParent());
    }
    return empty(thing);
  }

  private static Resolved resolve(AttributeValue value, MushObject thing) {
    DbRef owner = value.owner() != null ? value.owner() : thing.getOwner();
    return new Resolved(value.text(), owner, value.flags());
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

  /** {@code See_All(c)}: the SEE_ALL power, or Wizard/Royalty. */
  public static boolean seeAll(Database db, MushObject c) {
    return c.hasPower(Power.SEE_ALL) || isRoyalty(c) || isWizard(db, c);
  }

  /** {@code Examinable(p,x)}: {@code x} is VISUAL, {@code p} sees all, or they share an owner. */
  public static boolean examinable(Database db, MushObject p, MushObject x) {
    return x.hasFlag(Flag.VISUAL)
        || seeAll(db, p)
        || p.getOwner().equals(x.getOwner())
        || onControlLock(p, x);
  }

  /** Not modeled yet (zones/control locks): never grants access. */
  private static boolean onControlLock(MushObject p, MushObject x) {
    return false;
  }

  /** Not modeled yet (locations): nothing is nearby. */
  private static boolean nearby(MushObject p, MushObject x) {
    return false;
  }

  /**
   * {@code See_attr(p,x,a,o,f)}: can {@code p} see {@code attribute} on {@code x}, given the
   * value's owner and instance flags. Internal and lock attributes never; otherwise God, a VISUAL
   * value, the value's owner or anyone who can examine {@code x} (unless DARK/MDARK in definition
   * or instance), a Wizard/Royalty (unless the definition is DARK), or anyone at all if the
   * definition isn't DARK, MDARK or ODARK.
   */
  public static boolean seeAttr(
      Database db,
      MushObject p,
      MushObject x,
      AttributeDefinition attribute,
      DbRef owner,
      Set<AttributeFlag> flags) {
    if (attribute.hasFlag(AttributeFlag.INTERNAL) || attribute.hasFlag(AttributeFlag.IS_LOCK)) {
      return false;
    }
    boolean definitionDark =
        attribute.hasFlag(AttributeFlag.DARK) || attribute.hasFlag(AttributeFlag.MDARK);
    boolean instanceDark =
        flags.contains(AttributeFlag.DARK) || flags.contains(AttributeFlag.MDARK);
    return isGod(p)
        || flags.contains(AttributeFlag.VISUAL)
        || ((p.getOwner().equals(owner) || examinable(db, p, x))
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
      Database db,
      MushObject player,
      MushObject thing,
      AttributeDefinition attribute,
      Resolved resolved) {
    if (seeAttrExplicit(player, attribute, resolved.owner(), resolved.flags())) {
      return ReadCheck.ALLOWED;
    }
    boolean seeIt = seeAttr(db, player, thing, attribute, resolved.owner(), resolved.flags());
    if ((examinable(db, player, thing) || nearby(player, thing) || seeAll(db, player)) && seeIt) {
      return ReadCheck.ALLOWED;
    }
    if (seeIt) {
      return attribute == BuiltinAttributes.DESC ? ReadCheck.TOO_FAR_AWAY : ReadCheck.ALLOWED;
    }
    return ReadCheck.PERMISSION_DENIED;
  }
}
