package com.github.unchuckable.jmush.mushcode.functions.builtin;

import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeChar;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.appendSafeStr;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.isInteger;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.isNumber;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.parseFillChar;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.sepArg;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.splitTokens;
import static com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinSupport.trimSpaceSep;

import com.github.unchuckable.jmush.model.CLocale;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectStructures;
import com.github.unchuckable.jmush.model.ObjectStructures.Component;
import com.github.unchuckable.jmush.model.ObjectStructures.Structure;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.MushValueException;
import com.github.unchuckable.jmush.mushcode.Value;
import com.github.unchuckable.jmush.mushcode.functions.MushFunction;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Structures ({@code funceval.c}): {@code structure}/{@code unstructure} define typed records,
 * {@code construct}/{@code load} make named instances of them, {@code z}/{@code modify} read and
 * write a component, {@code unload} lists an instance, {@code destruct} removes one, and {@code
 * lstructures}/{@code linstances} list them. Everything belongs to the executor and lives in its
 * {@link ObjectStructures}.
 *
 * <p>Failures notify the executor and return {@code 0}; successes return {@code 1}. Component types
 * are {@code a}ny, {@code c}har (one character), {@code d}bref (a good object), {@code i}nteger,
 * {@code f}loat and {@code s}tring (no whitespace), by their first letter. Defaults are not
 * type-checked; values given to {@code construct}/{@code load}/{@code modify} are -- though {@code
 * modify} only checks (and only lowercases the component name) when the structure has a typed
 * component at all, as in C.
 *
 * <p>One deliberate divergence: {@code structure()} with an empty default list leaves C's default
 * array uninitialized, so its instances start with whatever stale stack memory held (the oracle
 * shows fragments of earlier keys); here they start empty.
 */
public final class StructureFunctions {

  private StructureFunctions() {
    // static provider class, do not instantiate
  }

  // (SBUF_SIZE / 2) - 9: the longest structure, component and instance name C accepts
  private static final int NAME_LIMIT = 23;

  private static final Value ZERO = Value.of("0");
  private static final Value ONE = Value.of("1");

  private static Value fail(ExecutionContext ctx, String message) {
    ctx.command().notify(ctx.getExecutor().getDbRef(), message);
    return ZERO;
  }

  private static ObjectStructures tables(ExecutionContext ctx) {
    return ctx.getExecutor().getTransientState().structures();
  }

  /** {@code list2arr}: {@code trim_space_sep}, then {@code split_token}s (at least one). */
  private static List<String> list2arr(String list, char sep) {
    return splitTokens(trimSpaceSep(list, sep), sep);
  }

  /**
   * {@code structure(name, components, types, defaults[, sep[, osep]])}: defines a structure;
   * {@code sep} splits the defaults, {@code osep} (default {@code sep}) is its output delimiter.
   */
  @MushFunction(name = "structure", minArgs = 4, maxArgs = 6)
  public static Value structure(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 4);
    char osep = args.size() < 6 ? sep : specialSeparator(args.get(5));
    if (osep == '\0') {
      return fail(ctx, "You cannot use a null output delimiter.");
    }
    if (osep == '\r') {
      return fail(ctx, "You cannot use that output delimiter.");
    }
    ObjectStructures tables = tables(ctx);
    if (tables.structureCount() > ctx.database().config().structureLimit()) {
      return fail(ctx, "Too many structures.");
    }
    String name = args.get(0).asString();
    if (name.length() > NAME_LIMIT) {
      return fail(ctx, "Structure name is too long.");
    }
    if (name.indexOf('.') >= 0) {
      return fail(ctx, "Structure names cannot contain periods.");
    }
    String key = CLocale.toLower(name);
    if (tables.structure(key) != null) {
      return fail(ctx, "Structure is already defined.");
    }
    List<String> names = list2arr(args.get(1).asString(), ' ');
    for (String component : names) {
      if (component.length() > NAME_LIMIT) {
        return fail(ctx, "Component name is too long.");
      }
    }
    List<String> types = list2arr(args.get(2).asString(), ' ');
    for (String type : types) {
      if (type.isEmpty() || "acdifs".indexOf(CLocale.toLower(type.charAt(0))) < 0) {
        return fail(ctx, "Invalid data type specified.");
      }
    }
    String defaultText = args.get(3).asString();
    List<String> defaults = defaultText.isEmpty() ? List.of() : list2arr(defaultText, sep);
    if (names.size() != types.size() || (!defaults.isEmpty() && names.size() != defaults.size())) {
      return fail(ctx, "List sizes must be identical.");
    }
    List<String> lowered = new ArrayList<>(names.size());
    List<Component> components = new ArrayList<>(names.size());
    for (int i = 0; i < names.size(); i++) {
      lowered.add(CLocale.toLower(names.get(i)));
      components.add(
          new Component(
              CLocale.toLower(types.get(i).charAt(0)), defaults.isEmpty() ? "" : defaults.get(i)));
    }
    tables.addStructure(new Structure(key, lowered, components, osep));
    return ONE;
  }

  /**
   * {@code delim_check} with {@code allow_special}: {@code @@} is the null delimiter, a CR/LF pair
   * ({@code %r}) a carriage return, otherwise one character (empty: a space).
   */
  private static char specialSeparator(Value value) {
    String s = value.asString();
    if (s.equals("@@")) {
      return '\0';
    }
    if (s.equals("\r\n")) {
      return '\r';
    }
    return parseFillChar(value, ' ');
  }

  /** {@code istype_*}: whether {@code value} fits component type {@code type}. */
  private static boolean typeFits(ExecutionContext ctx, char type, String value) {
    return switch (type) {
      case 'c' -> value.length() == 1;
      case 'd' -> isGoodDbref(ctx, value);
      case 'i' -> isInteger(value);
      case 'f' -> isNumber(value);
      case 's' -> value.chars().noneMatch(c -> CLocale.isSpace((char) c));
      default -> true;
    };
  }

  private static boolean isGoodDbref(ExecutionContext ctx, String value) {
    if (value.length() < 2 || value.charAt(0) != '#') {
      return false;
    }
    for (int i = 1; i < value.length(); i++) {
      if (!CLocale.isDigit(value.charAt(i))) {
        return false;
      }
    }
    MushObject it = ctx.database().get(Value.of(value.substring(1)).atoi());
    return it != null && it.getType().isGood();
  }

  /**
   * The checks {@code construct()} and {@code load()} share, in C's order: the instance limit, the
   * name's length, that it's new, and the structure. Returns the error to give, or {@code null}.
   */
  private static Value checkNewInstance(
      ExecutionContext ctx, ObjectStructures tables, String name, String key, Structure structure) {
    if (tables.instanceCount() > ctx.database().config().instanceLimit()) {
      return fail(ctx, "Too many instances.");
    }
    if (name.length() > NAME_LIMIT) {
      return fail(ctx, "Instance name is too long.");
    }
    if (tables.instance(key) != null) {
      return fail(ctx, "That instance has already been defined.");
    }
    if (structure == null) {
      return fail(ctx, "No such structure.");
    }
    return null;
  }

  /**
   * {@code construct(instance, structure[, components, values[, sep]])}: a new instance with the
   * structure's defaults, then the listed components set to the values (type-checked).
   */
  @MushFunction(name = "construct", minArgs = 2, maxArgs = 5)
  public static Value construct(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 4);
    if (args.size() == 3) {
      throw new MushValueException("#-1 FUNCTION (CONSTRUCT) EXPECTS 2 OR 4 OR 5 ARGUMENTS");
    }
    ObjectStructures tables = tables(ctx);
    String name = args.get(0).asString();
    String key = CLocale.toLower(name);
    String structureKey = CLocale.toLower(args.get(1).asString());
    Structure structure = tables.structure(structureKey);
    Value error = checkNewInstance(ctx, tables, name, key, structure);
    if (error != null) {
      return error;
    }
    String componentText = args.size() > 2 ? args.get(2).asString() : "";
    String valueText = args.size() > 3 ? args.get(3).asString() : "";
    List<String> names = List.of();
    List<String> values = List.of();
    if (!componentText.isEmpty() && !valueText.isEmpty()) {
      names = list2arr(componentText, ' ');
      values = list2arr(valueText, sep);
      if (names.size() != values.size()) {
        return fail(ctx, "List sizes must be identical.");
      }
      List<String> lowered = new ArrayList<>(names.size());
      for (int i = 0; i < names.size(); i++) {
        String component = CLocale.toLower(names.get(i));
        lowered.add(component);
        Component definition = tables.component(structureKey + "." + component);
        if (definition == null) {
          return fail(ctx, "Invalid component name.");
        }
        if (!typeFits(ctx, definition.type(), values.get(i))) {
          return fail(ctx, "Default value is of invalid type.");
        }
      }
      names = lowered;
    } else if (!componentText.isEmpty() || !valueText.isEmpty()) {
      return fail(ctx, "List sizes must be identical.");
    }
    List<String> defaults = new ArrayList<>(structure.components().size());
    for (Component component : structure.components()) {
      defaults.add(component.defaultValue());
    }
    tables.addInstance(key, structure, defaults);
    for (int i = 0; i < names.size(); i++) {
      tables.setData(key + "." + names.get(i), values.get(i));
    }
    return ONE;
  }

  /**
   * {@code load(instance, structure, values[, sep])}: a new instance from a delimited list, one
   * value per component (type-checked); {@code sep} defaults to the structure's delimiter.
   */
  @MushFunction(name = "load", minArgs = 3, maxArgs = 4)
  public static Value load(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 3);
    ObjectStructures tables = tables(ctx);
    String name = args.get(0).asString();
    String key = CLocale.toLower(name);
    Structure structure = tables.structure(CLocale.toLower(args.get(1).asString()));
    Value error = checkNewInstance(ctx, tables, name, key, structure);
    if (error != null) {
      return error;
    }
    if (args.size() != 4) {
      sep = structure.delimiter();
    }
    List<String> values = list2arr(args.get(2).asString(), sep);
    if (values.size() != structure.components().size()) {
      return fail(ctx, "Incorrect number of components.");
    }
    for (int i = 0; i < values.size(); i++) {
      if (!typeFits(ctx, structure.components().get(i).type(), values.get(i))) {
        return fail(ctx, "Value is of invalid type.");
      }
    }
    tables.addInstance(key, structure, values);
    return ONE;
  }

  /** {@code z(instance, component)}: the component's value, empty if there's none. */
  @MushFunction(name = "z")
  public static Value z(ExecutionContext ctx, Value instance, Value component) {
    ObjectStructures tables = ctx.getExecutor().getTransientState().findStructures();
    if (tables == null) {
      return Value.of("");
    }
    String text =
        tables.data(
            CLocale.toLower(instance.asString()) + "." + CLocale.toLower(component.asString()));
    return text == null ? Value.of("") : Value.of(text);
  }

  /** {@code modify(instance, component, value)}: sets one component (type-checked). */
  @MushFunction(name = "modify")
  public static Value modify(
      ExecutionContext ctx, Value instance, Value component, Value newValue) {
    ObjectStructures tables = tables(ctx);
    String key = CLocale.toLower(instance.asString());
    Structure structure = tables.instance(key);
    if (structure == null) {
      return fail(ctx, "No such instance.");
    }
    String name = component.asString();
    String value = newValue.asString();
    if (structure.typed()) {
      name = CLocale.toLower(name);
      Component definition = tables.component(structure.name() + "." + name);
      if (definition == null) {
        return fail(ctx, "No such component.");
      }
      if (!typeFits(ctx, definition.type(), value)) {
        return fail(ctx, "Value is of invalid type.");
      }
    }
    if (!tables.setData(key + "." + name, value)) {
      return fail(ctx, "No such data.");
    }
    return ONE;
  }

  /**
   * {@code unload(instance[, sep])}: the instance's values in component order, joined by {@code
   * sep} (default the structure's delimiter); nothing for an unknown instance.
   */
  @MushFunction(name = "unload", minArgs = 1, maxArgs = 2)
  public static Value unload(ExecutionContext ctx, List<Value> args) {
    char sep = sepArg(args, 1);
    ObjectStructures tables = ctx.getExecutor().getTransientState().findStructures();
    String key = CLocale.toLower(args.get(0).asString());
    Structure structure = tables == null ? null : tables.instance(key);
    if (structure == null) {
      return Value.of("");
    }
    if (args.size() != 2) {
      sep = structure.delimiter();
    }
    StringBuilder out = new StringBuilder();
    List<String> names = structure.componentNames();
    for (int i = 0; i < names.size(); i++) {
      if (i != 0) {
        appendSafeChar(out, sep);
      }
      String text = tables.data(key + "." + names.get(i));
      if (text != null) {
        appendSafeStr(out, text);
      }
    }
    return Value.of(out.toString());
  }

  /** {@code destruct(instance)}: removes an instance and its values. */
  @MushFunction(name = "destruct")
  public static Value destruct(ExecutionContext ctx, Value instance) {
    ObjectStructures tables = tables(ctx);
    String key = CLocale.toLower(instance.asString());
    if (tables.instance(key) == null) {
      return fail(ctx, "No such instance.");
    }
    tables.removeInstance(key);
    return ONE;
  }

  /** {@code unstructure(name)}: removes a structure that has no instances. */
  @MushFunction(name = "unstructure")
  public static Value unstructure(ExecutionContext ctx, Value name) {
    ObjectStructures tables = tables(ctx);
    Structure structure = tables.structure(CLocale.toLower(name.asString()));
    if (structure == null) {
      return fail(ctx, "No such structure.");
    }
    if (structure.instances() > 0) {
      return fail(ctx, "This structure is in use.");
    }
    tables.removeStructure(structure);
    return ONE;
  }

  /** {@code lstructures()}: the executor's structure names, in no particular order. */
  @MushFunction(name = "lstructures")
  public static Value lstructures(ExecutionContext ctx) {
    ObjectStructures tables = ctx.getExecutor().getTransientState().findStructures();
    return tables == null ? Value.of("") : list(tables.structureNames());
  }

  /** {@code linstances()}: the executor's instance names, in no particular order. */
  @MushFunction(name = "linstances")
  public static Value linstances(ExecutionContext ctx) {
    ObjectStructures tables = ctx.getExecutor().getTransientState().findStructures();
    return tables == null ? Value.of("") : list(tables.instanceNames());
  }

  private static Value list(Collection<String> names) {
    StringBuilder out = new StringBuilder();
    boolean first = true;
    for (String name : names) {
      if (!first) {
        appendSafeChar(out, ' ');
      }
      first = false;
      appendSafeStr(out, name);
    }
    return Value.of(out.toString());
  }
}
