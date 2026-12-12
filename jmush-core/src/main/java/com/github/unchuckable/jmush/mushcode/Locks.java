package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.clib.WildcardMatcher;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.Boolexp;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.NameMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import java.util.List;

/**
 * Evaluating locks ({@code boolexp.c}'s {@code eval_boolexp}, {@code could_doit}) -- here rather
 * than in {@code model}, since an {@code attr/value} key runs softcode. Keys themselves are {@link
 * Boolexp}.
 */
public final class Locks {

  private Locks() {
    // static helpers, do not instantiate
  }

  /** A lock-type name, the shortest abbreviation C accepts, and the lock attribute it means. */
  public record LockName(String name, int minLength, AttributeDefinition attribute) {}

  // command.c's lock_sw table, in its order: the first name an abbreviation matches wins
  private static final List<LockName> LOCK_NAMES =
      List.of(
          new LockName("chownlock", 2, BuiltinAttributes.LCHOWN),
          new LockName("controllock", 2, BuiltinAttributes.LCONTROL),
          new LockName("defaultlock", 1, BuiltinAttributes.LOCK),
          new LockName("droplock", 1, BuiltinAttributes.LDROP),
          new LockName("enterlock", 1, BuiltinAttributes.LENTER),
          new LockName("givelock", 1, BuiltinAttributes.LGIVE),
          new LockName("leavelock", 2, BuiltinAttributes.LLEAVE),
          new LockName("linklock", 2, BuiltinAttributes.LLINK),
          new LockName("pagelock", 3, BuiltinAttributes.LPAGE),
          new LockName("parentlock", 3, BuiltinAttributes.LPARENT),
          new LockName("receivelock", 1, BuiltinAttributes.LRECEIVE),
          new LockName("teloutlock", 2, BuiltinAttributes.LTELOUT),
          new LockName("tportlock", 2, BuiltinAttributes.LTPORT),
          new LockName("uselock", 1, BuiltinAttributes.LUSE),
          new LockName("userlock", 4, BuiltinAttributes.LUSER),
          new LockName("speechlock", 1, BuiltinAttributes.LSPEECH));

  /** {@code lock_sw}: the lock-type names, in C's order (also {@code @lock}'s switches). */
  public static List<LockName> lockNames() {
    return LOCK_NAMES;
  }

  /**
   * {@code search_nametab(player, lock_sw, name)}: the lock attribute a lock-type name means
   * ({@code defaultlock}, {@code enterlock}, ...; any abbreviation down to C's minimum), or {@code
   * null}.
   */
  public static AttributeDefinition lockType(String name) {
    for (LockName lock : LOCK_NAMES) {
      if (minmatch(name, lock.name(), lock.minLength())) {
        return lock.attribute();
      }
    }
    return null;
  }

  /** {@code minmatch}: {@code str} is a prefix of {@code target}, at least {@code min} long. */
  private static boolean minmatch(String str, String target, int min) {
    if (str.length() > target.length()
        || !CLocale.regionMatchesIgnoreCase(str, 0, target, 0, str.length())) {
      return false;
    }
    return str.length() == target.length() || str.length() >= min;
  }

  /** The stored text of {@code thing}'s lock {@code lock} ({@code atr_get}: not inherited). */
  public static String lockText(MushObject thing, AttributeDefinition lock) {
    return AttributeAccess.get(thing, lock).text();
  }

  /**
   * {@code could_doit(player, thing, lock)}: does {@code player} pass {@code thing}'s lock? Never
   * for a non-player against a KEY object, always with PASS_LOCKS; otherwise the key decides, and
   * an unset or unparsable one passes.
   */
  public static boolean couldDoit(
      ExecutionContext ctx, MushObject player, MushObject thing, AttributeDefinition lock) {
    if (player.getType() != ObjectType.PLAYER && thing.hasFlag(Flag.KEY)) {
      return false;
    }
    if (player.hasPower(Power.PASS_LOCKS)) {
      return true;
    }
    return evalStored(ctx, player, thing, thing, lockText(thing, lock));
  }

  /** {@code eval_boolexp_atr}: a stored key's verdict; unset or unparsable passes. */
  public static boolean evalStored(
      ExecutionContext ctx, MushObject player, MushObject thing, MushObject from, String key) {
    Boolexp b = Boolexp.parse(ctx, player, key, true, message -> {});
    return eval(ctx, player, thing, from, b);
  }

  /**
   * {@code eval_boolexp(player, thing, from, b)}: whether {@code player} passes key {@code b} on
   * {@code thing}; {@code from} is the object whose attributes {@code attr/value} keys read first
   * and whose view {@code attr:pattern} keys check visibility from. {@code null} passes.
   */
  public static boolean eval(
      ExecutionContext ctx, MushObject player, MushObject thing, MushObject from, Boolexp b) {
    try {
      return eval(ctx, player, thing, from, b, 0);
    } catch (TooDeep e) {
      return false;
    }
  }

  /**
   * A key nested past {@link Boolexp#MAX_TREE_DEPTH}: the whole key fails, even under a {@code !}.
   */
  private static final class TooDeep extends RuntimeException {
    private static final long serialVersionUID = 1L;

    TooDeep() {
      super(null, null, false, false);
    }
  }

  /**
   * {@link #eval(ExecutionContext, MushObject, MushObject, MushObject, Boolexp)} at nesting {@code
   * depth}: chains of one operator are walked in loops, and a key nested past {@link
   * Boolexp#MAX_TREE_DEPTH} fails as a whole (see {@link Boolexp}'s javadoc; parsing never builds
   * one that deep).
   */
  private static boolean eval(
      ExecutionContext ctx,
      MushObject player,
      MushObject thing,
      MushObject from,
      Boolexp b,
      int depth) {
    if (depth > Boolexp.MAX_TREE_DEPTH) {
      throw new TooDeep();
    }
    int inner = depth + 1;
    Database db = ctx.database();
    return switch (b) {
      case null -> true;
      case Boolexp.And and -> {
        Boolexp rest = and;
        while (rest instanceof Boolexp.And link) {
          if (!eval(ctx, player, thing, from, link.left(), inner)) {
            yield false;
          }
          rest = link.right();
        }
        yield eval(ctx, player, thing, from, rest, inner);
      }
      case Boolexp.Or or -> {
        Boolexp rest = or;
        while (rest instanceof Boolexp.Or link) {
          if (eval(ctx, player, thing, from, link.left(), inner)) {
            yield true;
          }
          rest = link.right();
        }
        yield eval(ctx, player, thing, from, rest, inner);
      }
      case Boolexp.Not not -> {
        boolean negate = false;
        Boolexp rest = not;
        while (rest instanceof Boolexp.Not link) {
          negate = !negate;
          rest = link.operand();
        }
        yield negate != eval(ctx, player, thing, from, rest, inner);
      }
      case Boolexp.Indirect indirect -> evalIndirect(ctx, player, from, indirect);
      case Boolexp.Const c -> isOrCarries(db, player, c.object());
      case Boolexp.Attr attr -> {
        if (attr.attribute() == null) {
          yield false;
        }
        if (attr.evaluate()) {
          yield evalAttribute(ctx, player, thing, from, attr);
        }
        if (checkAttr(ctx, player, from, attr.attribute(), attr.key())) {
          yield true;
        }
        yield anyCarried(ctx, player, from, attr);
      }
      case Boolexp.Is is ->
          is.operand() instanceof Boolexp.Const c
              ? c.object().equals(player.getDbRef())
              : is.operand() instanceof Boolexp.Attr a
                  && a.attribute() != null
                  && checkAttr(ctx, player, from, a.attribute(), a.key());
      case Boolexp.Carry carry ->
          carry.operand() instanceof Boolexp.Const c
              ? carries(db, player, c.object())
              : carry.operand() instanceof Boolexp.Attr a
                  && a.attribute() != null
                  && anyCarried(ctx, player, from, a);
      case Boolexp.Owner owner -> {
        MushObject object = db.get(owner.object().object());
        yield object != null && object.getOwner().equals(player.getOwner());
      }
    };
  }

  /**
   * {@code @obj}: {@code obj}'s default lock, counting nesting across the whole command (C's {@code
   * lock_nest_lev}); past {@code lock_recursion_limit} the player is told "Sorry, broken lock!" and
   * fails.
   */
  private static boolean evalIndirect(
      ExecutionContext ctx, MushObject player, MushObject from, Boolexp.Indirect indirect) {
    CommandState state = ctx.command();
    try {
      if (state.enterLock() >= ctx.database().config().lockRecursionLimit()) {
        state.notify(player.getDbRef(), "Sorry, broken lock!");
        return false;
      }
      DbRef ref = indirect.object().object();
      MushObject target = ctx.database().get(ref);
      if (ref.number() < 0) {
        state.notify(player.getDbRef(), "Sorry, broken lock!");
        return false;
      }
      String key = target == null ? "" : lockText(target, BuiltinAttributes.LOCK);
      return evalStored(ctx, player, target, from, key);
    } finally {
      state.exitLock();
    }
  }

  /** {@code b->thing == player || member(b->thing, Contents(player))}. */
  private static boolean isOrCarries(Database db, MushObject player, DbRef object) {
    return object.equals(player.getDbRef()) || carries(db, player, object);
  }

  /** {@code member(object, Contents(player))}. */
  private static boolean carries(Database db, MushObject player, DbRef object) {
    for (MushObject content : Locations.contents(db, player)) {
      if (content.getDbRef().equals(object)) {
        return true;
      }
    }
    return false;
  }

  /** {@code attr:pattern} checked on each of {@code player}'s contents. */
  private static boolean anyCarried(
      ExecutionContext ctx, MushObject player, MushObject from, Boolexp.Attr attr) {
    Database db = ctx.database();
    for (MushObject content : Locations.contents(db, player)) {
      if (checkAttr(ctx, content, from, attr.attribute(), attr.key())) {
        return true;
      }
    }
    return false;
  }

  /**
   * {@code check_attr(player, lockobj, attr, key)}: {@code player}'s (inherited) value of {@code
   * attribute} matches {@code key} ({@code wild_match}), provided {@code lockobj} may see it -- an
   * enter lock and the name are always visible.
   */
  private static boolean checkAttr(
      ExecutionContext ctx,
      MushObject player,
      MushObject lockobj,
      AttributeDefinition attribute,
      String key) {
    String text;
    boolean visible;
    if (attribute == BuiltinAttributes.NAME) {
      text = player.getName();
      visible = true;
    } else {
      Resolved resolved = AttributeAccess.getInherited(ctx.database(), player, attribute);
      text = resolved.text();
      visible =
          attribute == BuiltinAttributes.LENTER
              || AttributeAccess.seeAttr(
                  ctx, lockobj, player, attribute, resolved.owner(), resolved.flags());
    }
    return visible && wildMatch(key, text);
  }

  /**
   * {@code attr/value}: {@code from}'s (inherited) value of the attribute -- {@code thing}'s if
   * {@code from} has none -- evaluated as that object with {@code player} as the enactor, without
   * function checks, must equal {@code value} ({@code string_compare}). Only if readable there
   * ({@code Read_attr}), always for the name and enter lock. The registers are left as they were.
   */
  private static boolean evalAttribute(
      ExecutionContext ctx,
      MushObject player,
      MushObject thing,
      MushObject from,
      Boolexp.Attr attr) {
    Database db = ctx.database();
    AttributeDefinition attribute = attr.attribute();
    MushObject source = from;
    Resolved resolved = AttributeAccess.getInherited(db, from, attribute);
    String text = attribute == BuiltinAttributes.NAME ? from.getName() : resolved.text();
    if (text.isEmpty() && thing != null) {
      source = thing;
      resolved = AttributeAccess.getInherited(db, thing, attribute);
      text = attribute == BuiltinAttributes.NAME ? thing.getName() : resolved.text();
    }
    boolean readable =
        attribute == BuiltinAttributes.NAME
            || attribute == BuiltinAttributes.LENTER
            || AttributeAccess.readAttr(
                ctx, source, source, attribute, resolved.owner(), resolved.flags());
    if (!readable) {
      return false;
    }
    CommandState state = ctx.command();
    CommandState.RegisterSnapshot saved = state.saveRegisters();
    String result;
    try {
      result =
          ctx.parser()
              .evaluate(ctx.withFrame(source, player, List.of()), text, EvalFlags.FIGNORE)
              .asString();
    } finally {
      state.restoreRegisters(saved);
    }
    return NameMatching.stringCompare(db.text(), result, attr.key());
  }

  /**
   * {@code wild_match(pattern, text)}: {@code >value}/{@code <value} compare (numerically if {@code
   * value} starts with a digit or {@code -}, else as strings), anything else is a wildcard match
   * ({@link WildcardMatcher}).
   */
  public static boolean wildMatch(String pattern, String text) {
    if (!pattern.isEmpty() && (pattern.charAt(0) == '>' || pattern.charAt(0) == '<')) {
      boolean greater = pattern.charAt(0) == '>';
      String value = pattern.substring(1);
      int cmp;
      if (!value.isEmpty() && (CLocale.isDigit(value.charAt(0)) || value.charAt(0) == '-')) {
        cmp = Integer.compare(CNumbers.atoi(value), CNumbers.atoi(text));
      } else {
        cmp = value.compareTo(text);
      }
      return greater ? cmp < 0 : cmp > 0;
    }
    return WildcardMatcher.matches(pattern, text);
  }
}
