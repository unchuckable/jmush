package com.github.unchuckable.jmush.mushcode.functions.builtin;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.ReadCheck;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.WildcardMatcher;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.util.Map;
import java.util.Optional;

/**
 * Attribute-reading functions: {@code get}, {@code xget}, {@code lattr}. All read as the
 * <em>executor</em> ({@code player} in C), with {@code model.AttributeAccess}'s permission checks
 * and {@code model.ObjectMatching}'s object lookup.
 */
public final class AttributeFunctions {

  private static final Value NO_MATCH = Value.of("#-1 NO MATCH");

  private AttributeFunctions() {
    // static provider class, do not instantiate
  }

  /** An {@code obj/attr} reference resolved the way {@code parse_attrib} does. */
  private record Target(MushObject thing, AttributeDefinition attribute) {}

  /**
   * {@code parse_attrib}: splits at the first {@code /}, matches the object ({@code
   * parse_thing_slash}, quietly), and looks the attribute up by name. Empty if there's no {@code /}
   * or the object doesn't match (C's {@code #-1 NO MATCH}); a target with a {@code null} attribute
   * if the name doesn't resolve or the viewer can't see it ({@code See_attr}, on the inherited
   * value) -- C then returns {@code ""}.
   */
  private static Optional<Target> parseAttrib(ExecutionContext ctx, String spec) {
    int slash = spec.indexOf('/');
    if (slash < 0) {
      return Optional.empty();
    }
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject thing = ObjectMatching.match(db, player, spec.substring(0, slash));
    if (thing == null) {
      return Optional.empty();
    }
    AttributeDefinition attribute = db.attributes().byName(spec.substring(slash + 1)).orElse(null);
    if (attribute != null) {
      Resolved resolved = AttributeAccess.getInherited(db, thing, attribute);
      if (!AttributeAccess.seeAttr(
          db, player, thing, attribute, resolved.owner(), resolved.flags())) {
        attribute = null;
      }
    }
    return Optional.of(new Target(thing, attribute));
  }

  /**
   * {@code get(obj/attr)}: the attribute's text, inherited, if the executor may read it. An
   * unmatched object (or no {@code /}) is {@code #-1 NO MATCH}; an unknown or invisible attribute
   * is {@code ""} (C's {@code parse_attrib} drops it before any permission message, so lock
   * attributes -- never visible to {@code See_attr} -- always read as {@code ""}); a visible one
   * that can't be read from here is {@code check_read_perms}' message ({@code #-1 TOO FAR AWAY TO
   * SEE} for a remote {@code Desc}).
   */
  @MushFunction(name = "get")
  public static Value get(ExecutionContext ctx, Value spec) {
    return read(ctx, spec.asString());
  }

  /** {@code xget(obj, attr)}: {@code get(obj/attr)}, but {@code ""} if either part is empty. */
  @MushFunction(name = "xget")
  public static Value xget(ExecutionContext ctx, Value object, Value attribute) {
    if (object.asString().isEmpty() || attribute.asString().isEmpty()) {
      return Value.of("");
    }
    return read(ctx, object.asString() + "/" + attribute.asString());
  }

  private static Value read(ExecutionContext ctx, String spec) {
    Optional<Target> target = parseAttrib(ctx, spec);
    if (target.isEmpty()) {
      return NO_MATCH;
    }
    AttributeDefinition attribute = target.get().attribute();
    if (attribute == null) {
      return Value.of("");
    }
    Database db = ctx.database();
    MushObject thing = target.get().thing();
    Resolved resolved = AttributeAccess.getInherited(db, thing, attribute);
    ReadCheck check = AttributeAccess.checkRead(db, ctx.getExecutor(), thing, attribute, resolved);
    return Value.of(check == ReadCheck.ALLOWED ? resolved.text() : check.message());
  }

  /**
   * {@code lattr(obj[/pattern])}: the names of {@code obj}'s own attributes (not inherited ones)
   * that the executor can see and that match the wildcard {@code pattern} (default {@code *},
   * case-insensitive), space-separated, in the object's attribute order (C's per-object list: first
   * set first). A remote {@code Desc} is left out unless the executor can examine {@code obj}
   * ({@code find_wild_attrs}' locality rule). An unmatched object is {@code #-1 NO MATCH} ({@code
   * lattr_oldstyle} off); no matching attributes is {@code ""}.
   */
  @MushFunction(name = "lattr")
  public static Value lattr(ExecutionContext ctx, Value spec) {
    String text = spec.asString();
    int slash = text.indexOf('/');
    String objectName = slash < 0 ? text : text.substring(0, slash);
    String pattern = slash < 0 ? "*" : text.substring(slash + 1);
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject thing = ObjectMatching.match(db, player, objectName);
    if (thing == null) {
      return NO_MATCH;
    }
    StringBuilder out = new StringBuilder();
    for (Map.Entry<AttributeDefinition, AttributeValue> entry : thing.getAttributes().entrySet()) {
      AttributeDefinition attribute = entry.getKey();
      if (db.attributes().byName(attribute.name()).orElse(null) != attribute) {
        continue; // a deleted definition: atr_num finds nothing
      }
      Resolved resolved = AttributeAccess.get(thing, attribute);
      boolean ok =
          AttributeAccess.seeAttr(db, player, thing, attribute, resolved.owner(), resolved.flags());
      if (ok
          && attribute == BuiltinAttributes.DESC
          && !AttributeAccess.examinable(db, player, thing)) {
        ok = false;
      }
      if (ok && WildcardMatcher.matches(pattern, attribute.name())) {
        if (out.length() > 0) {
          out.append(' ');
        }
        out.append(attribute.name());
      }
    }
    return Value.of(out.toString());
  }
}
