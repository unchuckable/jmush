package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.Matching.matchThing;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.NOTHING;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeAccess.Resolved;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.ListValue;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import com.github.unchuckable.jmush.mushcode.functions.ResultKind;
import java.util.ArrayList;
import java.util.List;

/**
 * Zones: {@code zone}, {@code inzone}, {@code zwho} and {@code zfun} ({@code funceval.c}). Control
 * through zones (CONTROL_OK objects and their zone's ControlLock) is {@link AttributeAccess}'s
 * {@code controls}/{@code examinable}. With {@code have_zones} off, {@code zone()} is empty, {@code
 * inzone()}/{@code zwho()} refuse ({@code #-1 NO PERMISSION TO USE}) and {@code zfun()} is {@code
 * #-1 ZONES DISABLED}.
 */
public final class ZoneFunctions {

  private ZoneFunctions() {
    // static provider class, do not instantiate
  }

  /**
   * {@code zone(obj)}: the object's zone, for those who can examine it; {@code #-1} otherwise or
   * without a match. Nothing at all with zones disabled.
   */
  @MushFunction(name = "zone", returns = ResultKind.DBREF)
  public static Value zone(ExecutionContext ctx, Value name) {
    if (!ctx.database().config().haveZones()) {
      return Value.of("");
    }
    MushObject it = matchThing(ctx, name.asString());
    if (it == null || !AttributeAccess.examinable(ctx, ctx.getExecutor(), it)) {
      return NOTHING;
    }
    return Value.ofDbRef(it.getZone());
  }

  /** {@code inzone(zone)}: the rooms zoned to {@code zone} -- see {@link #scanZone}. */
  @MushFunction(name = "inzone", returns = ResultKind.LIST)
  public static Value inzone(ExecutionContext ctx, Value zone) {
    return scanZone(ctx, zone.asString(), ObjectType.ROOM);
  }

  /** {@code zwho(zone)}: the players zoned to {@code zone} -- see {@link #scanZone}. */
  @MushFunction(name = "zwho", returns = ResultKind.LIST)
  public static Value zwho(ExecutionContext ctx, Value zone) {
    return scanZone(ctx, zone.asString(), ObjectType.PLAYER);
  }

  /**
   * {@code scan_zone}: every object of {@code type} zoned to {@code zone}, by ascending dbref, for
   * those who control {@code zone} or are Wizard/Royalty ({@code #-1 NO PERMISSION TO USE}
   * otherwise, and with zones disabled). Like C, an unmatched {@code zone} lists the objects with
   * <em>no</em> zone, to a Wizard or Royalty.
   */
  private static Value scanZone(ExecutionContext ctx, String name, ObjectType type) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    MushObject it = matchThing(ctx, name);
    if (!db.config().haveZones()
        || (!AttributeAccess.controls(ctx, player, it)
            && !AttributeAccess.isWizard(db, player)
            && !AttributeAccess.isRoyalty(player))) {
      return Value.of("#-1 NO PERMISSION TO USE");
    }
    DbRef target = it == null ? DbRef.NOTHING : it.getDbRef();
    List<DbRef> found = new ArrayList<>();
    for (int i = 0; i < db.top(); i++) { // ascending dbref
      MushObject object = db.get(i);
      if (object == null) {
        continue;
      }
      if (object.getType() == type && object.getZone().equals(target)) {
        found.add(object.getDbRef());
      }
    }
    return ListValue.ofDbRefs(found);
  }

  /**
   * {@code zfun(attr, args...)}: {@code u()} on the executor's zone -- the zone's (inherited)
   * attribute, evaluated as the zone with the executor as enactor and {@code args} as {@code %0}
   * onwards. C's errors: {@code #-1 ZONES DISABLED}, {@code #-1 INVALID ZONE} (the executor has
   * none), {@code #-1 NO SUCH USER FUNCTION}, {@code #-1 NO PERMISSION TO GET ATTRIBUTE} (the
   * executor can't see it). No attribute name is {@code ""}.
   */
  @MushFunction(name = "zfun", minArgs = 0, maxArgs = Integer.MAX_VALUE)
  public static Value zfun(ExecutionContext ctx, List<Value> args) {
    Database db = ctx.database();
    MushObject player = ctx.getExecutor();
    if (!db.config().haveZones()) {
      return Value.of("#-1 ZONES DISABLED");
    }
    if (player.getZone().equals(DbRef.NOTHING)) {
      return Value.of("#-1 INVALID ZONE");
    }
    if (args.isEmpty() || args.get(0).asString().isEmpty()) {
      return Value.of("");
    }
    AttributeDefinition attribute = db.attributes().lookup(args.get(0).asString());
    if (attribute == null) {
      return Value.of("#-1 NO SUCH USER FUNCTION");
    }
    MushObject zone = db.get(player.getZone());
    if (zone == null) {
      return Value.of("");
    }
    Resolved resolved = AttributeAccess.getInherited(db, zone, attribute);
    if (!AttributeAccess.seeAttr(
        ctx, player, zone, attribute, resolved.owner(), resolved.flags())) {
      return Value.of("#-1 NO PERMISSION TO GET ATTRIBUTE");
    }
    return ctx.parser()
        .evaluate(
            ctx.withFrame(zone, player, args.subList(1, args.size())),
            resolved.text(),
            EvalFlags.DEFAULT);
  }
}
