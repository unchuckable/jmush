package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.clib.WildcardMatcher;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Parents;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Matching as functions and commands do it from an evaluation: {@code match_thing}/{@code
 * match_controlled} with their messages to the executor, {@code parse_attrib}'s {@code obj/attr}
 * and {@code find_wild_attrs}' attribute wildcards.
 */
public final class Matching {

  private Matching() {
    // static helpers, do not instantiate
  }

  public static final String NOMATCH_MESSAGE = "I don't see that here.";
  public static final String AMBIGUOUS_MESSAGE = "I don't know which one you mean!";
  public static final String NOPERM_MESSAGE = "Permission denied.";

  /**
   * {@code match_thing}: {@code match_everything(MAT_EXIT_PARENTS)} ({@link ObjectMatching}),
   * notifying the executor {@value #NOMATCH_MESSAGE} when nothing matches and {@value
   * #AMBIGUOUS_MESSAGE} when several do ({@code match_status}). {@code null} for either.
   */
  public static MushObject matchThing(ExecutionContext ctx, String name) {
    MushObject player = ctx.getExecutor();
    MushObject quick = ObjectMatching.shortcut(ctx.database(), player, name);
    if (quick != null) {
      return quick;
    }
    ObjectMatching md = ObjectMatching.init(ctx, player, name, null);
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
  /**
   * {@code match_status} after {@code noisy_match_result}: {@code md}'s result, or {@code null}
   * after telling its player C's "I don't see that here." or "I don't know which one you mean!".
   */
  public static MushObject noisyResult(ExecutionContext ctx, ObjectMatching md) {
    MushObject found = md.result();
    if (found == null) {
      Notify.notify(ctx, md.player(), md.isAmbiguous() ? AMBIGUOUS_MESSAGE : NOMATCH_MESSAGE);
    }
    return found;
  }

  /**
   * {@code init_match(player, name, type); match_everything(options); noisy_match_result()} for the
   * executor; {@code type} may be {@code null} (NOTYPE).
   */
  public static MushObject noisyMatch(
      ExecutionContext ctx, String name, ObjectType type, Set<ObjectMatching.Option> options) {
    ObjectMatching md = ObjectMatching.init(ctx, ctx.getExecutor(), name, type);
    md.matchEverything(options);
    return noisyResult(ctx, md);
  }

  public static MushObject matchControlled(ExecutionContext ctx, String name) {
    MushObject found = matchThing(ctx, name);
    if (MushObject.isGood(found) && !AttributeAccess.controls(ctx, ctx.getExecutor(), found)) {
      ctx.command().notify(ctx.getExecutor().getDbRef(), NOPERM_MESSAGE);
      return null;
    }
    return found;
  }

  /**
   * An {@code obj/attr} reference resolved the way {@code parse_attrib} does: the object, and the
   * attribute with its inherited value -- both {@code null} if the name doesn't resolve or the
   * viewer can't see it ({@code See_attr}), which C then reads as {@code ""}.
   */
  public record Target(MushObject thing, AttributeDefinition attribute, Resolved resolved) {}

  /**
   * {@code parse_attrib}: splits at the first {@code /}, matches the object ({@code
   * parse_thing_slash}, quietly), and looks the attribute up by name. {@code null} if there's no
   * {@code /} or the object doesn't match (C's {@code #-1 NO MATCH}).
   *
   * <p>On every {@code u()}/{@code get()}, so it creates no throwaway objects beyond the result:
   * the usual {@code #n}/{@code me} object part is matched in place, without a substring.
   */
  public static Target parseAttrib(ExecutionContext ctx, String spec) {
    int slash = spec.indexOf('/');
    if (slash < 0) {
      return null;
    }
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject thing = ObjectMatching.shortcut(db, player, spec, 0, slash);
    if (thing == null) {
      thing = ObjectMatching.match(ctx, player, spec.substring(0, slash));
      if (thing == null) {
        return null;
      }
    }
    AttributeDefinition attribute = db.attributes().lookup(spec.substring(slash + 1));
    if (attribute == null) {
      return new Target(thing, null, null);
    }
    return attribOf(ctx, thing, attribute);
  }

  /**
   * {@link #parseAttrib} for an object and attribute already found: the inherited value, both
   * {@code null} if the executor can't see it.
   */
  public static Target attribOf(
      ExecutionContext ctx, MushObject thing, AttributeDefinition attribute) {
    Resolved resolved = AttributeAccess.getInherited(ctx.database(), thing, attribute);
    if (!AttributeAccess.seeAttr(
        ctx, ctx.getExecutor(), thing, attribute, resolved.owner(), resolved.flags())) {
      return new Target(thing, null, null);
    }
    return new Target(thing, attribute, resolved);
  }

  /**
   * {@code find_wild_attrs} (no parents, no locks): {@code thing}'s own attributes, in its order,
   * that the executor may see ({@code See_attr}) and whose names match {@code pattern} (wildcards,
   * case-insensitive). A remote {@code Desc} only if the executor can examine {@code thing} or is
   * near it ({@code read_remote_desc} off). Shared by {@code lattr()} and {@code grep()}.
   */
  public static List<AttributeDefinition> wildAttributes(
      ExecutionContext ctx, MushObject thing, String pattern) {
    List<AttributeDefinition> found = new ArrayList<>();
    findWildAttributes(ctx, thing, pattern, false, null, false, found);
    return found;
  }

  /** What {@link #parseAttribWild} found: the object and the matching attributes. */
  public record WildTarget(MushObject thing, List<AttributeDefinition> attributes) {}

  /**
   * {@code parse_attrib_wild}: {@code obj/pattern}, the object matched quietly ({@code
   * parse_thing_slash}); without a {@code /} only with {@code defaultStar} (the whole text names
   * the object, every attribute matches). With {@code parents}, the parent chain's attributes too,
   * each name once, a parent's PRIVATE ones left out; {@code locks} reads lock attributes as well
   * ({@code Read_attr} instead of {@code See_attr}). {@code null} if no object matches.
   */
  public static WildTarget parseAttribWild(
      ExecutionContext ctx, String spec, boolean parents, boolean locks, boolean defaultStar) {
    MushObject player = ctx.getExecutor();
    int slash = spec.indexOf('/');
    String pattern;
    MushObject thing;
    if (slash >= 0) {
      thing = ObjectMatching.match(ctx, player, spec.substring(0, slash));
      pattern = spec.substring(slash + 1);
    } else if (defaultStar) {
      thing = ObjectMatching.match(ctx, player, spec);
      pattern = "*";
    } else {
      return null;
    }
    if (!MushObject.isGood(thing)) {
      return null;
    }
    List<AttributeDefinition> found = new ArrayList<>();
    if (parents) {
      Set<AttributeDefinition> seen = Collections.newSetFromMap(new IdentityHashMap<>());
      Database db = ctx.database();
      boolean exclude = false;
      for (MushObject level : Parents.chain(db, thing)) {
        findWildAttributes(ctx, level, pattern, exclude, seen, locks, found);
        exclude = true;
      }
    } else {
      findWildAttributes(ctx, thing, pattern, false, null, locks, found);
    }
    return new WildTarget(thing, found);
  }

  private static void findWildAttributes(
      ExecutionContext ctx,
      MushObject thing,
      String pattern,
      boolean exclude,
      Set<AttributeDefinition> seen,
      boolean locks,
      List<AttributeDefinition> found) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    // C looks at the name last, but it's the cheapest check and usually the one that fails; only
    // where checking the access runs a lock can the order be seen
    boolean nameFirst = !AttributeAccess.mayAskControlLock(thing);
    Iterable<AttributeDefinition> attributes =
        nameFirst ? MatchingNames.of(db, thing, pattern) : thing.getAttributes().keySet();
    for (AttributeDefinition attribute : attributes) {
      if (!db.attributes().isCurrent(attribute)) {
        continue; // a deleted definition: atr_num finds nothing
      }
      if (exclude && (attribute.hasFlag(AttributeFlag.PRIVATE) || seen.contains(attribute))) {
        continue;
      }
      Resolved resolved = AttributeAccess.get(thing, attribute);
      if (exclude && resolved.flags().contains(AttributeFlag.PRIVATE)) {
        continue;
      }
      boolean ok =
          locks
              ? AttributeAccess.readAttr(
                  ctx, player, thing, attribute, resolved.owner(), resolved.flags())
              : AttributeAccess.seeAttr(
                  ctx, player, thing, attribute, resolved.owner(), resolved.flags());
      if (ok
          && attribute == BuiltinAttributes.DESC
          && !db.config().readRemoteDesc()
          && !AttributeAccess.examinable(ctx, player, thing)
          && !Locations.nearby(player, thing)) {
        ok = false;
      }
      if (ok && (nameFirst || WildcardMatcher.matches(pattern, attribute.name()))) {
        found.add(attribute);
        if (seen != null) {
          seen.add(attribute);
        }
      }
    }
  }
}
