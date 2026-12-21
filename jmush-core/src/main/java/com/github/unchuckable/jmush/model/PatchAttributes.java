package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.ProductionPatch;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The built-in attributes production's local patches add ({@link ProductionPatch}): production's
 * {@code @list attributes} shows {@code COMSYSHOOK MOVEBEFOREHOOK MOVEAFTERHOOK} right after {@code
 * VZ}, each {@code private} ({@link AttributeFlag#ODARK}), and {@code @decompile} writes them as
 * {@code @}-commands. A database has one of them (by name, with its {@code @}-command) only with
 * its patch switched on; off, the name is an ordinary user attribute, as on vanilla.
 *
 * <p>Their ids are jmush's own persistence keys; production's attribute numbers for them, 231-233
 * ({@link #cNumber}), are what the flatfile tool reads and writes (found in production's database:
 * 231 on its {@code comsys_bug} object, 232 and 233 on its {@code movehook} object, each value
 * calling the matching function). Every {@link AttributeTable} knows them by id, so a dump made
 * with a patch on still loads with it off (the values are then out of reach by name).
 */
public final class PatchAttributes {

  /** {@code COMSYS_BUG}: what the {@code comsys_bug} object evaluates for each channel message. */
  public static final AttributeDefinition COMSYSHOOK =
      new AttributeDefinition(222, "COMSYSHOOK", Set.of(AttributeFlag.ODARK));

  /** {@code MOVEHOOK}: what the {@code movehook_before} object evaluates before each move. */
  public static final AttributeDefinition MOVEBEFOREHOOK =
      new AttributeDefinition(223, "MOVEBEFOREHOOK", Set.of(AttributeFlag.ODARK));

  /** {@code MOVEHOOK}: what the {@code movehook_after} object evaluates after each move. */
  public static final AttributeDefinition MOVEAFTERHOOK =
      new AttributeDefinition(224, "MOVEAFTERHOOK", Set.of(AttributeFlag.ODARK));

  /** All of them, in production's {@code @list attributes} order. */
  public static final List<AttributeDefinition> ALL =
      List.of(COMSYSHOOK, MOVEBEFOREHOOK, MOVEAFTERHOOK);

  /** Production's attribute numbers for {@link #ALL}, in its order. */
  private static final int FIRST_C_NUMBER = 231;

  private PatchAttributes() {
    // static holder class, do not instantiate
  }

  /** Whether {@code definition} is one of them. */
  public static boolean isPatchAttribute(AttributeDefinition definition) {
    return ALL.contains(definition);
  }

  /** The patch adding {@code definition}. */
  public static ProductionPatch patchOf(AttributeDefinition definition) {
    return definition == COMSYSHOOK ? ProductionPatch.COMSYS_BUG : ProductionPatch.MOVEHOOK;
  }

  /** Production's attribute number for {@code definition}, one of them, in its flatfiles. */
  public static int cNumber(AttributeDefinition definition) {
    int index = ALL.indexOf(definition);
    if (index < 0) {
      throw new IllegalArgumentException(definition.name() + " is no patch attribute");
    }
    return FIRST_C_NUMBER + index;
  }

  /** The one of them production's flatfiles number {@code number}, if any. */
  public static Optional<AttributeDefinition> forCNumber(int number) {
    int index = number - FIRST_C_NUMBER;
    return index >= 0 && index < ALL.size() ? Optional.of(ALL.get(index)) : Optional.empty();
  }

  /** Those whose patch {@code config} switches on, in {@link #ALL}'s order. */
  public static List<AttributeDefinition> enabled(MushConfig config) {
    return ALL.stream().filter(d -> config.patchEnabled(patchOf(d))).toList();
  }
}
