package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.Matching.matchThing;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.NOTHING;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Connections;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectNames;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.ListValue;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.MushErrors;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.expressions.ContextExpressions;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.ResultKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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

  private ObjectFunctions() {
    // static provider class, do not instantiate
  }

  /** {@code num(obj)}: the dbref, or {@code #-1}. */
  @MushFunction(name = "num", returns = ResultKind.DBREF)
  public static Value num(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    return it == null ? NOTHING : Value.ofDbRef(it.getDbRef());
  }

  /** {@code money(obj)}: its pennies, for an object the executor may examine; else {@code #-1}. */
  @MushFunction(name = "money", returns = ResultKind.NUMBER)
  public static Value money(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    if (it == null || !AttributeAccess.examinable(ctx, ctx.getExecutor(), it)) {
      return Value.of("#-1");
    }
    return Value.ofInt(it.getPennies());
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
        && !AttributeAccess.nearbyOrControl(ctx, player, it)
        && it.getType() != ObjectType.PLAYER
        && !AttributeAccess.longFingers(db, player)) {
      return Value.of("#-1 TOO FAR AWAY TO SEE");
    }
    String objectName = it.getName();
    return Value.of(
        it.getType() == ObjectType.EXIT ? ObjectNames.firstName(objectName) : objectName);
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
        && !AttributeAccess.nearbyOrControl(ctx, ctx.getExecutor(), it)
        && it.getType() != ObjectType.PLAYER) {
      return Value.of("#-1 TOO FAR AWAY TO SEE");
    }
    return Value.of(it.getName());
  }

  /** {@code type(obj)}: ROOM, EXIT, PLAYER or THING; {@code #-1 NOT FOUND} without a match. */
  @MushFunction(name = "type")
  public static Value type(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    if (!MushObject.isGood(it)) {
      return Value.of(MushErrors.NOT_FOUND);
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
  @MushFunction(name = "hastype", returns = ResultKind.BOOLEAN)
  public static Value hastype(ExecutionContext ctx, Value name, Value typeName) {
    MushObject it = matchThing(ctx, name.asString());
    if (it == null) {
      return Value.of(MushErrors.NO_MATCH);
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
  @MushFunction(name = "isdbref", returns = ResultKind.BOOLEAN)
  public static Value isdbref(ExecutionContext ctx, Value text) {
    return Value.ofInt(isGoodDbref(ctx.database(), text.asString()) ? 1 : 0);
  }

  /**
   * {@code #} plus a non-empty {@code parse_dbref} naming a good object ({@code isdbref()}, the
   * structures' {@code d} type). C's {@code atoi} wraps, so {@code #4294967297} is {@code #1}.
   */
  static boolean isGoodDbref(Database db, String s) {
    if (s.length() < 2 || s.charAt(0) != '#') {
      return false;
    }
    int number = CNumbers.parseDbref(s, 1, s.length());
    return number >= 0 && MushObject.isGood(db.get(number));
  }

  /**
   * {@code owner(obj)} or {@code owner(obj/attr)}: the object's owner, or the attribute's
   * (inherited) owner; {@code #-1} for an invisible attribute or no match.
   */
  @MushFunction(name = "owner", returns = ResultKind.DBREF)
  public static Value owner(ExecutionContext ctx, Value spec) {
    Matching.Target target = Matching.parseAttrib(ctx, spec.asString());
    if (target != null) {
      return target.attribute() == null ? NOTHING : Value.ofDbRef(target.resolved().owner());
    }
    MushObject it = matchThing(ctx, spec.asString());
    return it == null ? NOTHING : Value.ofDbRef(it.getOwner());
  }

  /**
   * {@code parent(obj)}: the {@code @parent}, if the executor can examine {@code obj} (or it's the
   * enactor); otherwise {@code #-1}.
   */
  @MushFunction(name = "parent", returns = ResultKind.DBREF)
  public static Value parent(ExecutionContext ctx, Value name) {
    MushObject it = matchThing(ctx, name.asString());
    if (MushObject.isGood(it)
        && (AttributeAccess.examinable(ctx, ctx.getExecutor(), it) || it == ctx.getEnactor())) {
      return Value.ofDbRef(it.getParent());
    }
    return NOTHING;
  }

  /**
   * {@code lparent(obj)}: {@code obj} followed by its parent chain, as far as the executor can
   * examine and up to 10 entries.
   */
  @MushFunction(name = "lparent", returns = ResultKind.LIST)
  public static Value lparent(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject it = matchThing(ctx, name.asString());
    if (!MushObject.isGood(it)) {
      return Value.of(MushErrors.NO_MATCH);
    }
    if (!AttributeAccess.examinable(ctx, player, it)) {
      return ctx.command().refuse(Value.of(MushErrors.PERMISSION_DENIED));
    }
    String self = it.getDbRef().toString();
    StringBuilder out = new StringBuilder(self);
    List<String> found = new ArrayList<>();
    found.add(self);
    MushObject current = it;
    MushObject parent = db.get(it.getParent());
    // not Parents: C asks for the permission, which can run a lock's code, before the limit
    for (int i = 1;
        MushObject.isGood(parent)
            && AttributeAccess.examinable(ctx, player, current)
            && i < db.config().parentRecursionLimit();
        i++) {
      Lbuf.appendSafeStr(out, " " + parent.getDbRef()); // C: safe_str(" #%d")
      found.add(parent.getDbRef().toString());
      current = parent;
      parent = db.get(current.getParent());
    }
    return ListValue.of(out.toString(), found);
  }

  /**
   * {@code children(obj)}: every object whose parent is {@code obj}, by ascending dbref, for those
   * who control {@code obj} or see all ({@code #-1 NO PERMISSION TO USE} otherwise). Like C, an
   * unmatched {@code obj} lists the objects with <em>no</em> parent, to someone who sees all.
   */
  @MushFunction(name = "children", returns = ResultKind.LIST)
  public static Value children(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject it = matchThing(ctx, name.asString());
    if (!AttributeAccess.controls(ctx, player, it) && !AttributeAccess.seeAll(db, player)) {
      return Value.of("#-1 NO PERMISSION TO USE");
    }
    DbRef target = it == null ? DbRef.NOTHING : it.getDbRef();
    List<DbRef> found = new ArrayList<>();
    for (int i = 0; i < db.top(); i++) { // ascending dbref
      MushObject object = db.get(i);
      if (object == null) {
        continue;
      }
      if (object.getParent().equals(target)) {
        found.add(object.getDbRef());
      }
    }
    return ListValue.ofDbRefs(found);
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
        || AttributeAccess.examinable(ctx, ctx.getExecutor(), it)
        || it == ctx.getEnactor();
  }

  /**
   * {@code hasflag(obj, flag)} by C flag name or {@code flag_alias} ({@code Database.flagByName};
   * type names aren't flags), or {@code hasflag(obj/attr, flag)} for an attribute's instance flag
   * by name prefix ({@code atr_has_flag}). {@code #-1 NOT FOUND} without a match or for an
   * invisible attribute.
   */
  @MushFunction(name = "hasflag", returns = ResultKind.BOOLEAN)
  public static Value hasflag(ExecutionContext ctx, Value spec, Value flagName) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    Matching.Target target = Matching.parseAttrib(ctx, spec.asString());
    if (target != null) {
      AttributeDefinition attribute = target.attribute();
      if (attribute == null) {
        return Value.of(MushErrors.NOT_FOUND);
      }
      MushObject thing = target.thing();
      Resolved resolved = target.resolved();
      boolean has =
          AttributeAccess.seeAttr(ctx, player, thing, attribute, resolved.owner(), resolved.flags())
              && attributeFlag(flagName.asString())
                  .map(flag -> resolved.flags().contains(flag))
                  .orElse(false);
      return Value.ofInt(has ? 1 : 0);
    }
    MushObject it = matchThing(ctx, spec.asString());
    if (!MushObject.isGood(it)) {
      return Value.of(MushErrors.NOT_FOUND);
    }
    if (!flagsPublicTo(ctx, it)) {
      return ctx.command().refuse(Value.of(MushErrors.PERMISSION_DENIED));
    }
    Optional<Flag> flag = db.flagByName(flagName.asString());
    return Value.ofInt(
        flag.isPresent() && AttributeAccess.hasVisibleFlag(db, player, it, flag.get()) ? 1 : 0);
  }

  /** An attribute flag's name for {@code hasflag(obj/attr, ...)}. */
  private record NamedAttributeFlag(String name, AttributeFlag flag) {}

  /**
   * {@code atr_has_flag}'s names, matched as prefixes in this order: the first name the given text
   * is a prefix of wins ({@code h} is {@code hidden}, not {@code html}).
   */
  private static final List<NamedAttributeFlag> ATTRIBUTE_FLAG_NAMES =
      List.of(
          new NamedAttributeFlag("dark", AttributeFlag.DARK),
          new NamedAttributeFlag("wizard", AttributeFlag.WIZARD),
          new NamedAttributeFlag("hidden", AttributeFlag.MDARK),
          new NamedAttributeFlag("html", AttributeFlag.HTML),
          new NamedAttributeFlag("locked", AttributeFlag.LOCK),
          new NamedAttributeFlag("no_command", AttributeFlag.NOPROG),
          new NamedAttributeFlag("no_parse", AttributeFlag.NOPARSE),
          new NamedAttributeFlag("regexp", AttributeFlag.REGEXP),
          new NamedAttributeFlag("god", AttributeFlag.GOD),
          new NamedAttributeFlag("visual", AttributeFlag.VISUAL),
          new NamedAttributeFlag("no_inherit", AttributeFlag.PRIVATE),
          new NamedAttributeFlag("const", AttributeFlag.CONST));

  /** {@code string_prefix(name, given)}: {@code given} is a non-empty case-insensitive prefix. */
  private static Optional<AttributeFlag> attributeFlag(String given) {
    if (given.isEmpty()) {
      return Optional.empty();
    }
    for (NamedAttributeFlag candidate : ATTRIBUTE_FLAG_NAMES) {
      String name = candidate.name();
      if (name.length() >= given.length()
          && CLocale.regionMatchesIgnoreCase(name, 0, given, 0, given.length())) {
        return Optional.of(candidate.flag());
      }
    }
    return Optional.empty();
  }

  /** {@code haspower(obj, power)} by exact C power name; {@code #-1 NOT FOUND} without a match. */
  @MushFunction(name = "haspower", returns = ResultKind.BOOLEAN)
  public static Value haspower(ExecutionContext ctx, Value name, Value powerName) {
    MushObject it = matchThing(ctx, name.asString());
    if (!MushObject.isGood(it)) {
      return Value.of(MushErrors.NOT_FOUND);
    }
    if (!flagsPublicTo(ctx, it)) {
      return ctx.command().refuse(Value.of(MushErrors.PERMISSION_DENIED));
    }
    Optional<Power> power = Power.forName(powerName.asString());
    return Value.ofInt(power.isPresent() && it.hasPower(power.get()) ? 1 : 0);
  }

  /** {@code orflags(obj, letters)}: see {@link #flagList}. */
  @MushFunction(name = "orflags", returns = ResultKind.BOOLEAN)
  public static Value orflags(ExecutionContext ctx, Value name, Value letters) {
    return Value.ofInt(flagList(ctx, name.asString(), letters.asString(), false) ? 1 : 0);
  }

  /** {@code andflags(obj, letters)}: see {@link #flagList}. */
  @MushFunction(name = "andflags", returns = ResultKind.BOOLEAN)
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
      ObjectType type = typeForLetter(player, letter);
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
      boolean has =
          type != null
              ? it.getType() == type
              : AttributeAccess.hasVisibleFlag(db, player, it, flag); // flag is visible, see above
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
  private static ObjectType typeForLetter(MushObject player, char letter) {
    for (ObjectType type : ObjectType.values()) {
      if (type.letter() == letter && (type != ObjectType.ZONE || AttributeAccess.isGod(player))) {
        return type;
      }
    }
    return null;
  }

  private static Flag visibleFlagForLetter(Database db, MushObject player, char letter) {
    return Flag.forSymbol(letter)
        .filter(f -> AttributeAccess.flagVisible(db, player, f))
        .orElse(null);
  }

  /** {@code hasattr(obj, attr)}: see {@link #hasAttribute}. */
  @MushFunction(name = "hasattr", returns = ResultKind.BOOLEAN)
  public static Value hasattr(ExecutionContext ctx, Value name, Value attr) {
    return hasAttribute(ctx, name, attr, false);
  }

  /** {@code hasattrp(obj, attr)}: {@link #hasattr}, counting inherited values. */
  @MushFunction(name = "hasattrp", returns = ResultKind.BOOLEAN)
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
      return Value.of(MushErrors.NO_MATCH);
    }
    if (!AttributeAccess.examinable(ctx, player, thing)) {
      return ctx.command().refuse(Value.of(MushErrors.PERMISSION_DENIED));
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
            ctx, player, thing, attribute.get(), resolved.owner(), resolved.flags());
    return Value.ofInt(visible && !resolved.isEmpty() ? 1 : 0);
  }

  /**
   * {@code process_sex}: {@code what}'s pronoun -- for a player, or for something the executor
   * controls or is near; {@code #-1 NO MATCH} otherwise.
   */
  private static Value pronoun(ExecutionContext ctx, Value what, ContextExpressions kind) {
    MushObject it = matchThing(ctx, what.asString());
    if (!MushObject.isGood(it)
        || (it.getType() != ObjectType.PLAYER
            && !AttributeAccess.nearbyOrControl(ctx, ctx.getExecutor(), it))) {
      return Value.of(MushErrors.NO_MATCH);
    }
    return ContextExpressions.pronoun(ctx.database(), it, kind);
  }

  /** {@code subj(obj)}: the subjective pronoun ({@code %s}) by {@code obj}'s {@code Sex}. */
  @MushFunction(name = "subj")
  public static Value subj(ExecutionContext ctx, Value what) {
    return pronoun(ctx, what, ContextExpressions.SUBJECTIVE);
  }

  /** {@code obj(obj)}: the objective pronoun ({@code %o}). */
  @MushFunction(name = "obj")
  public static Value obj(ExecutionContext ctx, Value what) {
    return pronoun(ctx, what, ContextExpressions.OBJECTIVE);
  }

  /** {@code poss(obj)}: the possessive pronoun ({@code %p}). */
  @MushFunction(name = "poss")
  public static Value poss(ExecutionContext ctx, Value what) {
    return pronoun(ctx, what, ContextExpressions.POSSESSIVE);
  }

  /** {@code aposs(obj)}: the absolute possessive pronoun ({@code %a}). */
  @MushFunction(name = "aposs")
  public static Value aposs(ExecutionContext ctx, Value what) {
    return pronoun(ctx, what, ContextExpressions.ABSOLUTE_POSSESSIVE);
  }

  /**
   * {@code findable(obj, victim)}: {@code 1} if {@code obj} may learn where {@code victim} is
   * ({@code locatable}, with {@code obj} as the cause too). Both are matched (noisily) first; then
   * {@code #-1 ARG1 NOT FOUND} or {@code #-1 ARG2 NOT FOUND}.
   */
  @MushFunction(name = "findable", returns = ResultKind.BOOLEAN)
  public static Value findable(ExecutionContext ctx, Value object, Value victim) {
    MushObject obj = matchThing(ctx, object.asString());
    MushObject it = matchThing(ctx, victim.asString());
    if (obj == null) {
      return Value.of("#-1 ARG1 NOT FOUND");
    }
    if (it == null) {
      return Value.of("#-1 ARG2 NOT FOUND");
    }
    return Value.ofInt(AttributeAccess.locatable(ctx, obj, it, obj) ? 1 : 0);
  }

  /**
   * {@code sees(viewer, thing)}: {@code 1} if {@code viewer} would see {@code thing} in a room
   * listing ({@code can_see}): not itself or an exit, not a disconnected non-puppet player under
   * {@code dark_sleepers}; in a lit location anything not DARK, in a dark one only LIGHT things --
   * and, with {@code see_owned_dark}, whatever {@code viewer} examines (myopically). Whether the
   * location counts as lit is judged from the executor's view.
   */
  @MushFunction(name = "sees", returns = ResultKind.BOOLEAN)
  public static Value sees(ExecutionContext ctx, Value viewerName, Value thingName) {
    Database db = ctx.database();
    MushObject it = matchThing(ctx, viewerName.asString());
    if (it == null) {
      return Value.ofInt(0);
    }
    MushObject thing = matchThing(ctx, thingName.asString());
    if (!MushObject.isGood(thing)) {
      return Value.ofInt(0);
    }
    MushObject location = db.get(thing.getLocation());
    boolean seeOwnDark = db.config().seeOwnedDark();
    boolean canSeeLocation =
        location == null
            || !AttributeAccess.isDark(db, location)
            || (seeOwnDark && AttributeAccess.examinable(ctx, ctx.getExecutor(), location));
    if (db.config().darkSleepers()
        && thing.getType() == ObjectType.PLAYER
        && !thing.hasFlag(Flag.CONNECTED)
        && !thing.hasFlag(Flag.PUPPET)) {
      return Value.ofInt(0);
    }
    if (it == thing || thing.getType() == ObjectType.EXIT) {
      return Value.ofInt(0);
    }
    // can_see: MyopicExam (which may run zone ControlLocks) only when the rest doesn't decide
    boolean dark = AttributeAccess.isDark(db, thing);
    boolean visible = canSeeLocation ? !dark : AttributeAccess.isLight(thing) && !dark;
    boolean sees = visible || (seeOwnDark && AttributeAccess.myopicExam(ctx, it, thing));
    return Value.ofInt(sees ? 1 : 0);
  }

  /**
   * {@code valid(category, value)}: {@code 1} if {@code value} is acceptable as a {@code category}
   * -- only {@code name} (an object name, {@code ok_name}) is known; {@code #-1} for others, {@code
   * 0} if either is empty.
   */
  @MushFunction(name = "valid", returns = ResultKind.BOOLEAN)
  public static Value valid(ExecutionContext ctx, List<Value> args) {
    if (args.size() < 2 || args.get(0).asString().isEmpty() || args.get(1).asString().isEmpty()) {
      return Value.ofInt(0);
    }
    if (!CLocale.equalsIgnoreCase(args.get(0).asString(), "name")) {
      return Value.of("#-1");
    }
    return Value.ofInt(okName(ctx, args.get(1).asString()) ? 1 : 0);
  }

  /** {@code ok_name} (see {@link ObjectNames#okName}). */
  static boolean okName(ExecutionContext ctx, String name) {
    return ObjectNames.okName(ctx.database().text(), name);
  }

  /**
   * {@code grep(obj, attrpattern, text)}: the names of {@code obj}'s own attributes matching {@code
   * attrpattern} (wildcards, as the executor may see them) whose text contains {@code text}
   * (case-sensitive; {@link #grepi} ignores case). Needs examine permission ({@code #-1 PERMISSION
   * DENIED}); {@code #-1 NO MATCH} for no object, {@code #-1 NO SUCH ATTRIBUTE} or {@code #-1
   * INVALID GREP PATTERN} for an empty pattern or text.
   */
  @MushFunction(name = "grep", returns = ResultKind.LIST)
  public static Value grep(ExecutionContext ctx, Value object, Value pattern, Value text) {
    return grepUtil(ctx, object, pattern, text, false);
  }

  /** {@code grepi(obj, attrpattern, text)}: {@link #grep}, ignoring (ASCII) case. */
  @MushFunction(name = "grepi", returns = ResultKind.LIST)
  public static Value grepi(ExecutionContext ctx, Value object, Value pattern, Value text) {
    return grepUtil(ctx, object, pattern, text, true);
  }

  private static Value grepUtil(
      ExecutionContext ctx, Value object, Value pattern, Value text, boolean insensitive) {
    MushObject it = matchThing(ctx, object.asString());
    if (it == null) {
      return Value.of(MushErrors.NO_MATCH);
    }
    if (!AttributeAccess.examinable(ctx, ctx.getExecutor(), it)) {
      return ctx.command().refuse(Value.of(MushErrors.PERMISSION_DENIED));
    }
    if (pattern.asString().isEmpty()) {
      return Value.of("#-1 NO SUCH ATTRIBUTE");
    }
    String wanted = text.asString();
    if (wanted.isEmpty()) {
      return Value.of("#-1 INVALID GREP PATTERN");
    }
    List<String> names = new ArrayList<>();
    for (AttributeDefinition attribute : Matching.wildAttributes(ctx, it, pattern.asString())) {
      String value = AttributeAccess.get(it, attribute).text();
      boolean found = insensitive ? containsIgnoreCase(value, wanted) : value.contains(wanted);
      if (found) {
        names.add(attribute.name());
      }
    }
    return ListValue.ofNames(names);
  }

  private static boolean containsIgnoreCase(String haystack, String needle) {
    for (int i = 0; i + needle.length() <= haystack.length(); i++) {
      if (CLocale.regionMatchesIgnoreCase(haystack, i, needle, 0, needle.length())) {
        return true;
      }
    }
    return false;
  }

  /** {@code controls(a, b)}: {@code 1} if {@code a} controls {@code b}. */
  @MushFunction(name = "controls", returns = ResultKind.BOOLEAN)
  public static Value controls(ExecutionContext ctx, Value a, Value b) {
    MushObject x = matchThing(ctx, a.asString());
    if (x == null) {
      return Value.of("#-1 ARG1 NOT FOUND");
    }
    MushObject y = matchThing(ctx, b.asString());
    if (y == null) {
      return Value.of("#-1 ARG2 NOT FOUND");
    }
    return Value.ofInt(AttributeAccess.controls(ctx, x, y) ? 1 : 0);
  }

  /**
   * {@code visible(viewer, obj[/attr])}: can {@code viewer} examine {@code obj}, or see the
   * attribute on it ({@code See_attr})? The {@code obj/attr} is looked up as the executor (so an
   * attribute the executor can't see falls back to the examine test).
   */
  @MushFunction(name = "visible", returns = ResultKind.BOOLEAN)
  public static Value visible(ExecutionContext ctx, Value viewer, Value spec) {
    MushObject it = matchThing(ctx, viewer.asString());
    if (it == null) {
      return Value.ofInt(0);
    }
    Matching.Target target = Matching.parseAttrib(ctx, spec.asString());
    if (target != null) {
      MushObject thing = target.thing();
      AttributeDefinition attribute = target.attribute();
      if (attribute == null) {
        return Value.ofInt(AttributeAccess.examinable(ctx, it, thing) ? 1 : 0);
      }
      Resolved resolved = target.resolved();
      return Value.ofInt(
          AttributeAccess.seeAttr(ctx, it, thing, attribute, resolved.owner(), resolved.flags())
              ? 1
              : 0);
    }
    MushObject thing = matchThing(ctx, spec.asString());
    if (!MushObject.isGood(thing)) {
      return Value.ofInt(0);
    }
    return Value.ofInt(AttributeAccess.examinable(ctx, it, thing) ? 1 : 0);
  }

  /**
   * {@code pfind(name)}: a {@code #n} goes through the noisy {@code match_thing} (any object);
   * anything else is {@code lookup_player} -- {@code me}, an exact player name, or a unique
   * connected-player prefix -- else {@code #-1 NO MATCH}.
   */
  @MushFunction(name = "pfind", returns = ResultKind.DBREF)
  public static Value pfind(ExecutionContext ctx, Value name) {
    String text = name.asString();
    if (text.startsWith("#")) {
      MushObject thing = matchThing(ctx, text);
      return thing == null ? NOTHING : Value.ofDbRef(thing.getDbRef());
    }
    MushObject player = ObjectMatching.lookupPlayer(ctx.database(), ctx.getExecutor(), text);
    return player == null ? Value.of(MushErrors.NO_MATCH) : Value.ofDbRef(player.getDbRef());
  }

  /**
   * {@code pmatch(name)}: the player of that exact name or alias (a leading {@code *} ignored), or
   * the one connected player whose name starts with it; {@code #n} only if it's a player. {@code
   * #-1} for none, {@code #-2} for several; {@code me} isn't special.
   */
  @MushFunction(name = "pmatch", returns = ResultKind.DBREF)
  public static Value pmatch(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    String text = name.asString();
    if (text.length() > 1 && text.charAt(0) == '#') {
      int number = CNumbers.parseDbref(text, 1, text.length());
      MushObject thing = number < 0 ? null : db.get(number);
      return MushObject.isGood(thing) && thing.getType() == ObjectType.PLAYER
          ? Value.ofDbRef(thing.getDbRef())
          : NOTHING;
    }
    if (text.startsWith("*")) {
      text = text.substring(1);
    }
    MushObject player = db.playerByName(text);
    if (player != null) {
      return MushObject.isGood(player) ? Value.ofDbRef(player.getDbRef()) : NOTHING;
    }
    ObjectMatching.ConnectedMatch connected =
        ObjectMatching.findConnected(db, ctx.getExecutor(), text);
    if (connected.ambiguous()) {
      return Value.of("#-2");
    }
    return connected.player() == null ? NOTHING : Value.ofDbRef(connected.player().getDbRef());
  }

  /** {@code sizeof(OBJ)} in the oracle's (64-bit, GDBM) build. */
  private static final int OBJECT_SIZE = 88;

  /**
   * {@code mem_usage}: what C counts for {@code thing} -- the struct, the name, and each stored
   * attribute's name and text. C stores the name and the money as attributes too, and a value with
   * a recorded owner or flags with {@code atr_encode}'s prefix.
   */
  private static int memoryUsage(Database db, MushObject thing) {
    int name = thing.getName().length();
    int size = OBJECT_SIZE + name + 1;
    size += BuiltinAttributes.NAME.name().length() + name;
    size += BuiltinAttributes.MONEY.name().length() + Integer.toString(thing.getPennies()).length();
    for (Map.Entry<AttributeDefinition, AttributeValue> e : thing.getAttributes().entrySet()) {
      AttributeValue value = e.getValue();
      size += value.text().length();
      if (value.owner() != null || !value.flags().isEmpty()) {
        DbRef owner = value.owner() != null ? value.owner() : thing.getOwner();
        int flags = 0;
        for (AttributeFlag flag : value.flags()) {
          flags |= flag.bit();
        }
        size += 3; // the marker and two colons
        size += Integer.toString(owner.number()).length() + Integer.toString(flags).length();
      }
      if (db.attributes().isDefined(e.getKey())) {
        size += e.getKey().name().length();
      }
    }
    return size;
  }

  /**
   * {@code objmem(obj)}: the bytes C would count for an object ({@link #memoryUsage}); {@code
   * objmem(obj/pattern)}: the length of the matching attributes' texts the executor may read.
   */
  @MushFunction(name = "objmem", returns = ResultKind.NUMBER)
  public static Value objmem(ExecutionContext ctx, Value what) {
    String text = what.asString();
    if (text.indexOf('/') >= 0) {
      Matching.WildTarget target = Matching.parseAttribWild(ctx, text, false, false, true);
      int size = 0;
      if (target != null && AttributeAccess.examinable(ctx, ctx.getExecutor(), target.thing())) {
        for (AttributeDefinition attribute : target.attributes()) {
          Resolved value = AttributeAccess.get(target.thing(), attribute);
          if (AttributeAccess.readAttr(
              ctx, ctx.getExecutor(), target.thing(), attribute, value.owner(), value.flags())) {
            size += value.text().length();
          }
        }
      }
      return Value.ofInt(size);
    }
    MushObject thing = matchThing(ctx, text);
    if (thing == null || !AttributeAccess.examinable(ctx, ctx.getExecutor(), thing)) {
      return ctx.command().refuse(Value.of(MushErrors.PERMISSION_DENIED));
    }
    return Value.ofInt(memoryUsage(ctx.database(), thing));
  }

  /** {@code playmem(player)}: {@link #objmem} of everything the object owns. */
  @MushFunction(name = "playmem", returns = ResultKind.NUMBER)
  public static Value playmem(ExecutionContext ctx, Value who) {
    Database db = ctx.database();
    MushObject owner = matchThing(ctx, who.asString());
    if (owner == null || !AttributeAccess.examinable(ctx, ctx.getExecutor(), owner)) {
      return ctx.command().refuse(Value.of(MushErrors.PERMISSION_DENIED));
    }
    int total = 0;
    for (int i = 0; i < db.top(); i++) {
      MushObject object = db.get(i);
      if (object != null && object.getOwner().equals(owner.getDbRef())) {
        total += memoryUsage(db, object);
      }
    }
    return Value.ofInt(total);
  }

  /**
   * {@code programmer(player)}: who has {@code player} in a {@code @program} -- {@code #-1} unless
   * {@code player} ({@code lookup_player}) is connected, examinable and in one.
   */
  @MushFunction(name = "programmer", returns = ResultKind.DBREF)
  public static Value programmer(ExecutionContext ctx, Value name) {
    Database db = ctx.database();
    MushObject target = ObjectMatching.lookupPlayer(db, ctx.getExecutor(), name.asString());
    if (!MushObject.isGood(target)
        || !target.hasFlag(Flag.CONNECTED)
        || !AttributeAccess.examinable(ctx, ctx.getExecutor(), target)) {
      return NOTHING;
    }
    Connections.Program program = db.connections().program(target);
    return program == null ? NOTHING : Value.ofDbRef(program.programmer());
  }

  /**
   * {@code lastcreate(obj, type)}: the last room, exit, thing or player ({@code type}'s first
   * letter, any case) {@code obj} created, from its {@code NewObjs} attribute -- {@code #-1} unless
   * the executor controls {@code obj} and it has one. Any other type notifies the executor "Invalid
   * object type." A {@code NewObjs} with fewer than four numbers gives {@code #-1} for the missing
   * ones (C reads uninitialized memory there; the server always writes four).
   */
  @MushFunction(name = "lastcreate", returns = ResultKind.DBREF)
  public static Value lastcreate(ExecutionContext ctx, Value object, Value type) {
    MushObject player = ctx.getExecutor();
    MushObject thing = matchThing(ctx, object.asString());
    if (!MushObject.isGood(thing) || !AttributeAccess.controls(ctx, player, thing)) {
      return NOTHING;
    }
    String t = type.asString();
    int index =
        t.isEmpty()
            ? -1
            : switch (t.charAt(0)) {
              case 'R', 'r' -> 0;
              case 'E', 'e' -> 1;
              case 'T', 't' -> 2;
              case 'P', 'p' -> 3;
              default -> -1;
            };
    if (index < 0) {
      ctx.command().notify(player.getDbRef(), "Invalid object type.");
      return NOTHING;
    }
    String list = AttributeAccess.get(thing, BuiltinAttributes.NEWOBJS).text();
    if (list.isEmpty()) {
      return NOTHING;
    }
    List<String> numbers = BuiltinSupport.splitList(list, ' ');
    return index < numbers.size() ? Value.ofDbRef(CNumbers.atoi(numbers.get(index))) : NOTHING;
  }
}
