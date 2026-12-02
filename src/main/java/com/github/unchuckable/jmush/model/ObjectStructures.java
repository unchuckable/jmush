package com.github.unchuckable.jmush.model;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * An object's structures ({@code structure()}/{@code construct()}/{@code z()}...): C's four hash
 * tables {@code structs_htab}, {@code cdefs_htab}, {@code instance_htab} and {@code instdata_htab},
 * for one object. Part of its {@link TransientState}: runtime-only, never saved.
 *
 * <p>The tables keep C's key strings without the {@code <dbref>.} prefix -- {@code <structure>},
 * {@code <structure>.<component>}, {@code <instance>} and {@code <instance>.<component>} -- and C's
 * {@code hashadd}, which never replaces an existing key ({@link #addStructure}, {@link
 * #addInstance}). So what C does with odd names comes out the same: a repeated component name keeps
 * its first definition and shares one value per instance, and an instance name containing a {@code
 * .} can share data keys with another instance's dotted component names.
 *
 * <p>Name lengths are checked by the functions (C allows 23 characters), which keeps every key well
 * inside C's 63-character sbuf, so the keys are never cut.
 */
public final class ObjectStructures {

  /** A component definition: its type letter ({@code a c d i f s}) and default value. */
  public record Component(char type, String defaultValue) {}

  /** A structure definition ({@code STRUCTDEF}). */
  public static final class Structure {
    private final String name;
    private final List<String> componentNames;
    private final List<Component> components;
    private final char delimiter;
    private final boolean typed;
    private int instances;

    /**
     * {@code components} are positional (as {@code c_array}): a repeated name keeps its own
     * definition here, though only its first is in the component table.
     */
    public Structure(
        String name, List<String> componentNames, List<Component> components, char delimiter) {
      this.name = name;
      this.componentNames = List.copyOf(componentNames);
      this.components = List.copyOf(components);
      this.delimiter = delimiter;
      this.typed = components.stream().anyMatch(c -> c.type() != 'a');
      if (componentNames.size() != components.size()) {
        throw new IllegalArgumentException("one definition per component name");
      }
    }

    public String name() {
      return name;
    }

    public List<String> componentNames() {
      return componentNames;
    }

    public List<Component> components() {
      return components;
    }

    /** The output delimiter {@code unload()} and {@code load()} default to. */
    public char delimiter() {
      return delimiter;
    }

    /** C's {@code need_typecheck}: whether any component has a type other than {@code a}. */
    public boolean typed() {
      return typed;
    }

    /** How many instances of it exist ({@code n_instances}). */
    public int instances() {
      return instances;
    }
  }

  private final Map<String, Structure> structures = new HashMap<>();
  private final Map<String, Component> components = new HashMap<>();
  private final Map<String, Structure> instances = new HashMap<>();
  private final Map<String, String> data = new HashMap<>();
  private int structureCount;
  private int instanceCount;

  /** C's {@code StructCount}, checked against {@code structure_limit}. */
  public int structureCount() {
    return structureCount;
  }

  /** C's {@code InstanceCount}, checked against {@code instance_limit}. */
  public int instanceCount() {
    return instanceCount;
  }

  /** The structure named {@code key} (lowercased), or {@code null}. */
  public Structure structure(String key) {
    return structures.get(key);
  }

  /** The component definition {@code <structure>.<component>}, or {@code null}. */
  public Component component(String key) {
    return components.get(key);
  }

  /** The instance named {@code key}'s structure, or {@code null}. */
  public Structure instance(String key) {
    return instances.get(key);
  }

  /** The value stored under {@code <instance>.<component>}, or {@code null} if there's no entry. */
  public String data(String key) {
    return data.get(key);
  }

  /** Defines {@code structure}, with its components in the component table (first one wins). */
  public void addStructure(Structure structure) {
    structures.put(structure.name(), structure);
    for (int i = 0; i < structure.componentNames().size(); i++) {
      components.putIfAbsent(
          structure.name() + "." + structure.componentNames().get(i),
          structure.components().get(i));
    }
    structureCount++;
  }

  /** {@code unstructure()}'s removal: the structure and its component definitions. */
  public void removeStructure(Structure structure) {
    structures.remove(structure.name());
    for (String component : structure.componentNames()) {
      components.remove(structure.name() + "." + component);
    }
    structureCount--;
  }

  /**
   * Creates instance {@code key} of {@code structure} with one value per component, in order --
   * each added only if its key is new, as C's {@code hashadd}.
   */
  public void addInstance(String key, Structure structure, List<String> values) {
    instances.put(key, structure);
    for (int i = 0; i < structure.componentNames().size(); i++) {
      data.putIfAbsent(key + "." + structure.componentNames().get(i), values.get(i));
    }
    structure.instances++;
    instanceCount++;
  }

  /** Replaces the value of an existing data entry; {@code false} if there's none. */
  public boolean setData(String key, String value) {
    if (!data.containsKey(key)) {
      return false;
    }
    data.put(key, value);
    return true;
  }

  /** {@code destruct()}'s removal: the instance and its data entries. */
  public void removeInstance(String key) {
    Structure structure = instances.remove(key);
    for (String component : structure.componentNames()) {
      data.remove(key + "." + component);
    }
    structure.instances--;
    instanceCount--;
  }

  /** The structure names, in no particular order (C's hash order); an unmodifiable view. */
  public Collection<String> structureNames() {
    return Collections.unmodifiableSet(structures.keySet());
  }

  /** The instance names, in no particular order; an unmodifiable view. */
  public Collection<String> instanceNames() {
    return Collections.unmodifiableSet(instances.keySet());
  }
}
