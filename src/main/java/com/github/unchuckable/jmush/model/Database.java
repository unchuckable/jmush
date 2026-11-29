package com.github.unchuckable.jmush.model;

import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.config.MushConfig.Diagnostic;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The object graph plus its {@link AttributeTable} and the server {@link MushConfig} -- C's {@code
 * db[]}, attribute tables and {@code mudconf}. An in-memory first slice of Phase 2's persistence
 * interface: objects by dbref, nothing more yet.
 *
 * <p>On construction the config's {@code attr_alias} entries are added to the attribute table and
 * its {@code flag_alias} entries checked; aliases C would reject (unknown target, or a name that's
 * already taken) are reported to the config's diagnostics and ignored.
 */
public final class Database {

  /** {@code GOD}: object #1, which no permission check restricts. */
  public static final DbRef GOD = DbRef.of(1);

  private final Map<DbRef, MushObject> objects = new HashMap<>();
  private final AttributeTable attributes = new AttributeTable();
  private final MushConfig config;
  private final Map<String, Flag> flagAliases = new HashMap<>();

  /** A database running with C's default configuration. */
  public Database() {
    this(MushConfig.defaults());
  }

  public Database(MushConfig config) {
    this.config = config;
    for (Map.Entry<String, String> alias : config.attributeAliases().entrySet()) {
      if (!attributes.addAlias(alias.getKey(), alias.getValue())) {
        config.report(
            Diagnostic.builder()
                .kind(Diagnostic.Kind.ALIAS_PROBLEM)
                .directive("attr_alias")
                .detail(
                    alias.getKey()
                        + " -> "
                        + alias.getValue()
                        + ": unknown built-in attribute, or name taken")
                .source(config.sourceOf("attr_alias " + alias.getKey()).orElse(null))
                .build());
      }
    }
    for (Map.Entry<String, String> alias : config.flagAliases().entrySet()) {
      Optional<Flag> target = Flag.forName(alias.getValue());
      if (target.isEmpty() || Flag.forName(alias.getKey()).isPresent()) {
        config.report(
            Diagnostic.builder()
                .kind(Diagnostic.Kind.ALIAS_PROBLEM)
                .directive("flag_alias")
                .detail(
                    alias.getKey() + " -> " + alias.getValue() + ": unknown flag, or name taken")
                .source(config.sourceOf("flag_alias " + alias.getKey()).orElse(null))
                .build());
      } else {
        flagAliases.put(alias.getKey(), target.get());
      }
    }
  }

  public MushConfig config() {
    return config;
  }

  /** {@code find_flag}: a flag by exact C name or {@code flag_alias}, case-insensitive. */
  public Optional<Flag> flagByName(String name) {
    Optional<Flag> flag = Flag.forName(name);
    return flag.isPresent()
        ? flag
        : Optional.ofNullable(flagAliases.get(name.toLowerCase(java.util.Locale.ROOT)));
  }

  /** Adds (or replaces) {@code object} under its dbref. */
  public Database add(MushObject object) {
    objects.put(object.getDbRef(), object);
    return this;
  }

  /** The object with {@code ref}, or {@code null}. */
  public MushObject get(DbRef ref) {
    return objects.get(ref);
  }

  /** How many objects there are. */
  public int size() {
    return objects.size();
  }

  /** All objects, in no particular order. */
  public Collection<MushObject> objects() {
    return Collections.unmodifiableCollection(objects.values());
  }

  /** C's {@code Good_obj}: an existing object whose type isn't garbage. */
  public boolean isGood(DbRef ref) {
    MushObject object = objects.get(ref);
    return object != null && object.getType().isGood();
  }

  public AttributeTable attributes() {
    return attributes;
  }
}
