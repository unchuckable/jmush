package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.CLocale;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.util.Optional;

/**
 * Object-inspection functions that need no locations: identity and type ({@code name}, {@code
 * fullname}, {@code num}, {@code type}, {@code hastype}, {@code isdbref}), ownership and parents
 * ({@code owner}, {@code parent}, {@code lparent}, {@code children}), flags and powers ({@code
 * flags}, {@code hasflag}, {@code andflags}, {@code orflags}, {@code haspower}), and attribute and
 * permission tests ({@code hasattr}, {@code hasattrp}, {@code controls}, {@code visible}).
 *
 * <p>Most look objects up the noisy way, C's {@code match_thing}: on failure the executor is
 * notified "I don't see that here." (see {@link #matchThing}) besides the function's own result.
 * {@code public_flags} and {@code read_remote_name} come from the database's config.
 */
public final class ObjectFunctions {

  static final String NOMATCH_MESSAGE = "I don't see that here.";
  static final String AMBIGUOUS_MESSAGE = "I don't know which one you mean!";
  static final String NOPERM_MESSAGE = "Permission denied.";

  private ObjectFunctions() {
    // static provider class, do not instantiate
  }

  /**
   * {@code match_thing}: {@code match_everything(MAT_EXIT_PARENTS)} ({@link ObjectMatching}),
   * notifying the executor {@value #NOMATCH_MESSAGE} when nothing matches and {@value
   * #AMBIGUOUS_MESSAGE} when several do ({@code match_status}). {@code null} for either.
   */
  static MushObject matchThing(ExecutionContext ctx, String name) {
    MushObject player = ctx.getExecutor();
    MushObject quick = ObjectMatching.shortcut(ctx.database(), player, name);
    if (quick != null) {
      return quick;
    }
    ObjectMatching md = ObjectMatching.init(ctx.database(), player, name, null);
    md.matchEverything(ObjectMatching.EXIT_PARENTS);
    MushObject found = md.result();
    if (found == null) {
      ctx.command()
          .notify(player.getDbRef(), md.isAmbiguous() ? AMBIGUOUS_MESSAGE : NOMATCH_MESSAGE);
    }
    return found;
  }

  /**
   * {@code match_controlled}: {@link #matchThing}, and then -- for an object the executor doesn't
   * control -- {@value #NOPERM_MESSAGE} and {@code null}.
   */
  static MushObject matchControlled(ExecutionContext ctx, String name) {
    MushObject found = matchThing(ctx, name);
    if (found != null
        && found.getType().isGood()
        && !AttributeAccess.controls(ctx.database(), ctx.getExecutor(), found)) {
      ctx.command().notify(ctx.getExecutor().getDbRef(), NOPERM_MESSAGE);
      return null;
    }
    return found;
  }

  private static Value ref(MushObject object) {
    return Value.of(object == null ? DbRef.NOTHING.toString() : object.getDbRef().toString());
  }

  private static Value ref(DbRef ref) {
    return Value.of(ref.toString());
  }

  /** {@code num(obj)}: the dbref, or {@code #-1}. */
  @MushFunction(name = "num")
  public static Value num(ExecutionContext ctx, Value name) {
    return ref(matchThing(ctx, name.asString()));
  }

  /**
   * {@code name(obj)}: the object's name -- for an exit only up to its first {@code ;} (the aliases
   * are cut). Not for objects the executor neither controls nor is near, unless they're players or
   * it has Long_Fingers ({@code #-1 TOO FAR AWAY TO SEE}). No match is {@code ""}.
   */
  @MushFunction(name = "name")
  public static Value name(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    if (it == null) {
      return Value.of("");
    }
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    if (!db.config().readRemoteName()
        && !AttributeAccess.nearbyOrControl(db, player, it)
        && it.getType() != ObjectType.PLAYER
        && !AttributeAccess.longFingers(db, player)) {
      return Value.of("#-1 TOO FAR AWAY TO SEE");
    }
    String objectName = it.getName() == null ? "" : it.getName();
    if (it.getType() == ObjectType.EXIT && objectName.indexOf(';') >= 0) {
      objectName = objectName.substring(0, objectName.indexOf(';'));
    }
    return Value.of(objectName);
  }

  /**
   * {@code fullname(obj)}: like {@link #name}, but uncut and without the Long_Fingers exception.
   */
  @MushFunction(name = "fullname")
  public static Value fullname(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    if (it == null) {
      return Value.of("");
    }
    if (!ctx.database().config().readRemoteName()
        && !AttributeAccess.nearbyOrControl(ctx.database(), ctx.getExecutor(), it)
        && it.getType() != ObjectType.PLAYER) {
      return Value.of("#-1 TOO FAR AWAY TO SEE");
    }
    return Value.of(it.getName() == null ? "" : it.getName());
  }

  /** {@code type(obj)}: ROOM, EXIT, PLAYER or THING; {@code #-1 NOT FOUND} without a match. */
  @MushFunction(name = "type")
  public static Value type(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    if (it == null || !it.getType().isGood()) {
      return Value.of("#-1 NOT FOUND");
    }
    return Value.of(
        switch (it.getType()) {
          case ROOM -> "ROOM";
          case EXIT -> "EXIT";
          case PLAYER -> "PLAYER";
          case THING -> "THING";
          default -> "#-1 ILLEGAL TYPE";
        });
  }

  /**
   * {@code hastype(obj, type)}: {@code 1}/{@code 0} by the type's first letter ({@code r}, {@code
   * e}, {@code p}, {@code t}, any case); anything else is {@code #-1 NO SUCH TYPE}.
   */
  @MushFunction(name = "hastype")
  public static Value hastype(ExecutionContext ctx, Value name, Value typeName) {
    MushObject it = matchThing(ctx, name.asString());
    if (it == null) {
      return Value.of("#-1 NO MATCH");
    }
    String t = typeName.asString();
    if (t.isEmpty()) {
      return Value.of("#-1 NO SUCH TYPE");
    }
    ObjectType wanted =
        switch (CLocale.toLower(t.charAt(0))) {
          case 'r' -> ObjectType.ROOM;
          case 'e' -> ObjectType.EXIT;
          case 'p' -> ObjectType.PLAYER;
          case 't' -> ObjectType.THING;
          default -> null;
        };
    if (wanted == null) {
      return Value.of("#-1 NO SUCH TYPE");
    }
    return Value.ofInt(it.getType() == wanted ? 1 : 0);
  }

  /**
   * {@code isdbref(str)}: {@code #} plus all digits, naming an existing (good) object. No match
   * message.
   */
  @MushFunction(name = "isdbref")
  public static Value isdbref(ExecutionContext ctx, Value text) {
    String s = text.asString();
    if (s.length() < 2 || s.charAt(0) != '#') {
      return Value.ofInt(0);
    }
    for (int i = 1; i < s.length(); i++) {
      if (s.charAt(i) < '0' || s.charAt(i) > '9') {
        return Value.ofInt(0);
      }
    }
    try {
      return Value.ofInt(ctx.database().isGood(DbRef.of(Integer.parseInt(s.substring(1)))) ? 1 : 0);
    } catch (NumberFormatException e) {
      return Value.ofInt(0);
    }
  }

  /**
   * {@code owner(obj)} or {@code owner(obj/attr)}: the object's owner, or the attribute's
   * (inherited) owner; {@code #-1} for an invisible attribute or no match.
   */
  @MushFunction(name = "owner")
  public static Value owner(ExecutionContext ctx, Value spec) {
    AttributeFunctions.Target target = AttributeFunctions.parseAttrib(ctx, spec.asString());
    if (target != null) {
      return target.attribute() == null ? ref(DbRef.NOTHING) : ref(target.resolved().owner());
    }
    MushObject it = matchThing(ctx, spec.asString());
    return it == null ? ref(DbRef.NOTHING) : ref(it.getOwner());
  }

  /**
   * {@code parent(obj)}: the {@code @parent}, if the executor can examine {@code obj} (or it's the
   * enactor); otherwise {@code #-1}.
   */
  @MushFunction(name = "parent")
  public static Value parent(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    if (it != null
        && it.getType().isGood()
        && (AttributeAccess.examinable(ctx.database(), ctx.getExecutor(), it)
            || it == ctx.getEnactor())) {
      return ref(it.getParent());
    }
    return ref(DbRef.NOTHING);
  }

  /**
   * {@code lparent(obj)}: {@code obj} followed by its parent chain, as far as the executor can
   * examine and up to 10 entries.
   */
  @MushFunction(name = "lparent")
  public static Value lparent(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject it = matchThing(ctx, name.asString());
    if (it == null || !it.getType().isGood()) {
      return Value.of("#-1 NO MATCH");
    }
    if (!AttributeAccess.examinable(db, player, it)) {
      return Value.of("#-1 PERMISSION DENIED");
    }
    StringBuilder out = new StringBuilder(it.getDbRef().toString());
    MushObject current = it;
    MushObject parent = db.get(it.getParent());
    for (int i = 1;
        parent != null
            && parent.getType().isGood()
            && AttributeAccess.examinable(db, player, current)
            && i < db.config().parentRecursionLimit();
        i++) {
      parent.getDbRef().appendTo(out.append(' '));
      current = parent;
      parent = db.get(current.getParent());
    }
    return Value.of(out.toString());
  }

  /**
   * {@code children(obj)}: every object whose parent is {@code obj}, by ascending dbref, for those
   * who control {@code obj} or see all ({@code #-1 NO PERMISSION TO USE} otherwise). Like C, an
   * unmatched {@code obj} lists the objects with <em>no</em> parent, to someone who sees all.
   */
  @MushFunction(name = "children")
  public static Value children(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject it = matchThing(ctx, name.asString());
    if (!AttributeAccess.controls(db, player, it) && !AttributeAccess.seeAll(db, player)) {
      return Value.of("#-1 NO PERMISSION TO USE");
    }
    DbRef target = it == null ? DbRef.NOTHING : it.getDbRef();
    StringBuilder out = new StringBuilder();
    for (MushObject object : db.objects()) { // ascending dbref
      if (object.getParent().equals(target)) {
        if (out.length() > 0) {
          out.append(' ');
        }
        object.getDbRef().appendTo(out);
      }
    }
    return Value.of(out.toString());
  }

  /** {@code flags(obj)}: see {@link AttributeAccess#flagString}; {@code #-1} without a match. */
  @MushFunction(name = "flags")
  public static Value flags(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    if (it == null || !flagsPublicTo(ctx, it)) {
      return Value.of("#-1");
    }
    return Value.of(AttributeAccess.flagString(ctx.database(), ctx.getExecutor(), it));
  }

  /**
   * {@code mudconf.pub_flags || Examinable(player, it) || it == cause}: may the executor inspect
   * {@code it}'s flags and powers? With {@code public_flags} on (C's default), always.
   */
  private static boolean flagsPublicTo(ExecutionContext ctx, MushObject it) {
    return ctx.database().config().publicFlags()
        || AttributeAccess.examinable(ctx.database(), ctx.getExecutor(), it)
        || it == ctx.getEnactor();
  }

  /**
   * {@code hasflag(obj, flag)} by C flag name or {@code flag_alias} ({@code Database.flagByName};
   * type names aren't flags), or {@code hasflag(obj/attr, flag)} for an attribute's instance flag
   * by name prefix ({@code atr_has_flag}). {@code #-1 NOT FOUND} without a match or for an
   * invisible attribute.
   */
  @MushFunction(name = "hasflag")
  public static Value hasflag(ExecutionContext ctx, Value spec, Value flagName) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    AttributeFunctions.Target target = AttributeFunctions.parseAttrib(ctx, spec.asString());
    if (target != null) {
      AttributeDefinition attribute = target.attribute();
      if (attribute == null) {
        return Value.of("#-1 NOT FOUND");
      }
      MushObject thing = target.thing();
      Resolved resolved = target.resolved();
      boolean has =
          AttributeAccess.seeAttr(db, player, thing, attribute, resolved.owner(), resolved.flags())
              && attributeFlag(flagName.asString())
                  .map(flag -> resolved.flags().contains(flag))
                  .orElse(false);
      return Value.ofInt(has ? 1 : 0);
    }
    MushObject it = matchThing(ctx, spec.asString());
    if (it == null || !it.getType().isGood()) {
      return Value.of("#-1 NOT FOUND");
    }
    if (!flagsPublicTo(ctx, it)) {
      return Value.of("#-1 PERMISSION DENIED");
    }
    Optional<Flag> flag = db.flagByName(flagName.asString());
    return Value.ofInt(
        flag.isPresent() && AttributeAccess.hasVisibleFlag(db, player, it, flag.get()) ? 1 : 0);
  }

  /**
   * {@code atr_has_flag}'s names, matched as prefixes in this order (so {@code h} is {@code
   * hidden}).
   */
  private static final String[] ATTRIBUTE_FLAG_NAMES = {
    "dark",
    "wizard",
    "hidden",
    "html",
    "locked",
    "no_command",
    "no_parse",
    "regexp",
    "god",
    "visual",
    "no_inherit",
    "const"
  };

  private static final AttributeFlag[] ATTRIBUTE_FLAGS = {
    AttributeFlag.DARK, AttributeFlag.WIZARD, AttributeFlag.MDARK, AttributeFlag.HTML,
    AttributeFlag.LOCK, AttributeFlag.NOPROG, AttributeFlag.NOPARSE, AttributeFlag.REGEXP,
    AttributeFlag.GOD, AttributeFlag.VISUAL, AttributeFlag.PRIVATE, AttributeFlag.CONST
  };

  /** {@code string_prefix(name, given)}: {@code given} is a non-empty case-insensitive prefix. */
  private static Optional<AttributeFlag> attributeFlag(String given) {
    if (given.isEmpty()) {
      return Optional.empty();
    }
    for (int i = 0; i < ATTRIBUTE_FLAG_NAMES.length; i++) {
      String candidate = ATTRIBUTE_FLAG_NAMES[i];
      if (candidate.length() >= given.length()
          && CLocale.regionMatchesIgnoreCase(candidate, 0, given, 0, given.length())) {
        return Optional.of(ATTRIBUTE_FLAGS[i]);
      }
    }
    return Optional.empty();
  }

  /** {@code haspower(obj, power)} by exact C power name; {@code #-1 NOT FOUND} without a match. */
  @MushFunction(name = "haspower")
  public static Value haspower(ExecutionContext ctx, Value name, Value powerName) {
    MushObject it = matchThing(ctx, name.asString());
    if (it == null || !it.getType().isGood()) {
      return Value.of("#-1 NOT FOUND");
    }
    if (!flagsPublicTo(ctx, it)) {
      return Value.of("#-1 PERMISSION DENIED");
    }
    Optional<Power> power = Power.forName(powerName.asString());
    return Value.ofInt(power.isPresent() && it.hasPower(power.get()) ? 1 : 0);
  }

  /** {@code orflags(obj, letters)}: see {@link #flagList}. */
  @MushFunction(name = "orflags")
  public static Value orflags(ExecutionContext ctx, Value name, Value letters) {
    return Value.ofInt(flagList(ctx, name.asString(), letters.asString(), false) ? 1 : 0);
  }

  /** {@code andflags(obj, letters)}: see {@link #flagList}. */
  @MushFunction(name = "andflags")
  public static Value andflags(ExecutionContext ctx, Value name, Value letters) {
    return Value.ofInt(flagList(ctx, name.asString(), letters.asString(), true) ? 1 : 0);
  }

  /**
   * {@code handle_flaglists}: tests {@code obj} against flag <em>letters</em> -- type letters
   * included, so a space means THING -- each optionally negated with {@code !}. AND fails at the
   * first miss, OR succeeds at the first hit. A letter that's unknown, or names a flag the executor
   * may not see, notifies "{@code x}: Flag unknown or not valid for specified object type" and then
   * fails the AND / is skipped by the OR. A trailing {@code !} fails both.
   */
  private static boolean flagList(ExecutionContext ctx, String name, String letters, boolean and) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject it = matchThing(ctx, name);
    if (it == null || !flagsPublicTo(ctx, it)) {
      return false;
    }
    for (int i = 0; i < letters.length(); i++) {
      boolean negate = false;
      if (letters.charAt(i) == '!') {
        negate = true;
        i++;
        if (i >= letters.length()) {
          return false;
        }
      }
      char letter = letters.charAt(i);
      ObjectType type = typeForLetter(db, player, letter);
      Flag flag = type == null ? visibleFlagForLetter(db, player, letter) : null;
      if (type == null && flag == null) {
        ctx.command()
            .notify(
                player.getDbRef(),
                letter + ": Flag unknown or not valid for specified object type");
        if (and) {
          return false;
        }
        continue;
      }
      boolean has;
      if (type != null) {
        has = it.getType() == type;
      } else {
        has =
            it.hasFlag(flag)
                && !(flag == Flag.CONNECTED
                    && it.getType() == ObjectType.PLAYER
                    && it.hasFlag(Flag.DARK)
                    && !AttributeAccess.seeHidden(db, player));
      }
      if (and && (negate == has)) {
        return false;
      }
      if (!and && (negate != has)) {
        return true;
      }
    }
    return and;
  }

  /** {@code convert_flags}' type letters: {@code object_types}' letters, God-only ones for God. */
  private static ObjectType typeForLetter(Database db, MushObject player, char letter) {
    for (ObjectType type : ObjectType.values()) {
      if (type.letter() == letter && (type != ObjectType.ZONE || AttributeAccess.isGod(player))) {
        return type;
      }
    }
    return null;
  }

  private static Flag visibleFlagForLetter(Database db, MushObject player, char letter) {
    Optional<Flag> flag = Flag.forSymbol(letter);
    return flag.isPresent() && AttributeAccess.flagVisible(db, player, flag.get())
        ? flag.get()
        : null;
  }

  /** {@code hasattr(obj, attr)}: see {@link #hasAttribute}. */
  @MushFunction(name = "hasattr")
  public static Value hasattr(ExecutionContext ctx, Value name, Value attr) {
    return hasAttribute(ctx, name, attr, false);
  }

  /** {@code hasattrp(obj, attr)}: {@link #hasattr}, counting inherited values. */
  @MushFunction(name = "hasattrp")
  public static Value hasattrp(ExecutionContext ctx, Value name, Value attr) {
    return hasAttribute(ctx, name, attr, true);
  }

  /**
   * {@code 1} if {@code obj} has a visible, non-empty value for the attribute. Without a match,
   * {@code #-1 NO MATCH}; if the executor can't examine {@code obj}, {@code #-1 PERMISSION DENIED}.
   */
  private static Value hasAttribute(ExecutionContext ctx, Value name, Value attr, boolean inherit) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject thing = matchThing(ctx, name.asString());
    if (thing == null) {
      return Value.of("#-1 NO MATCH");
    }
    if (!AttributeAccess.examinable(db, player, thing)) {
      return Value.of("#-1 PERMISSION DENIED");
    }
    Optional<AttributeDefinition> attribute = db.attributes().byName(attr.asString());
    if (attribute.isEmpty()) {
      return Value.ofInt(0);
    }
    Resolved resolved =
        inherit
            ? AttributeAccess.getInherited(db, thing, attribute.get())
            : AttributeAccess.get(thing, attribute.get());
    boolean visible =
        AttributeAccess.seeAttr(
            db, player, thing, attribute.get(), resolved.owner(), resolved.flags());
    return Value.ofInt(visible && !resolved.isEmpty() ? 1 : 0);
  }

  /** {@code controls(a, b)}: {@code 1} if {@code a} controls {@code b}. */
  @MushFunction(name = "controls")
  public static Value controls(ExecutionContext ctx, Value a, Value b) {
    MushObject x = matchThing(ctx, a.asString());
    if (x == null) {
      return Value.of("#-1 ARG1 NOT FOUND");
    }
    MushObject y = matchThing(ctx, b.asString());
    if (y == null) {
      return Value.of("#-1 ARG2 NOT FOUND");
    }
    return Value.ofInt(AttributeAccess.controls(ctx.database(), x, y) ? 1 : 0);
  }

  /**
   * {@code visible(viewer, obj[/attr])}: can {@code viewer} examine {@code obj}, or see the
   * attribute on it ({@code See_attr})? The {@code obj/attr} is looked up as the executor (so an
   * attribute the executor can't see falls back to the examine test).
   */
  @MushFunction(name = "visible")
  public static Value visible(ExecutionContext ctx, Value viewer, Value spec) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, viewer.asString());
    if (it == null) {
      return Value.ofInt(0);
    }
    AttributeFunctions.Target target = AttributeFunctions.parseAttrib(ctx, spec.asString());
    if (target != null) {
      MushObject thing = target.thing();
      AttributeDefinition attribute = target.attribute();
      if (attribute == null) {
        return Value.ofInt(AttributeAccess.examinable(db, it, thing) ? 1 : 0);
      }
      Resolved resolved = target.resolved();
      return Value.ofInt(
          AttributeAccess.seeAttr(db, it, thing, attribute, resolved.owner(), resolved.flags())
              ? 1
              : 0);
    }
    MushObject thing = matchThing(ctx, spec.asString());
    if (thing == null || !thing.getType().isGood()) {
      return Value.ofInt(0);
    }
    return Value.ofInt(AttributeAccess.examinable(db, it, thing) ? 1 : 0);
  }
}
