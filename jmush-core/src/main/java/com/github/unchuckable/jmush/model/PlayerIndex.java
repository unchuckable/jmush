package com.github.unchuckable.jmush.model;

import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/**
 * C's {@code player_htab}: a {@link Database}'s players by name and by {@code @alias} (ignoring
 * case), and which of them are connected. Kept up to date by {@link #changed}.
 */
final class PlayerIndex {

  private final Database db;
  private final TextRules text;

  /** Players by lowercased name; of several with one name, the one with the lowest dbref. */
  private final Map<String, MushObject> names = new HashMap<>();

  /** The name each indexed player is filed under. */
  private final Map<MushObject, String> keys = new IdentityHashMap<>();

  private final Map<String, MushObject> aliases = new HashMap<>();
  private final Map<MushObject, String> aliasKeys = new IdentityHashMap<>();
  private final Set<MushObject> connected = Collections.newSetFromMap(new IdentityHashMap<>());

  PlayerIndex(Database db, TextRules text) {
    this.db = db;
    this.text = text;
  }

  /** The player named {@code name}, else the one with that alias, else {@code null}. */
  MushObject byName(String name) {
    return byKey(text.toLower(name));
  }

  private MushObject byKey(String key) {
    MushObject named = names.get(key);
    return named != null ? named : aliases.get(key);
  }

  /** See {@link Database#addPlayerAlias}. */
  boolean addAlias(MushObject player, String alias) {
    String key = text.toLower(alias);
    MushObject holder = byKey(key);
    if (holder != null && MushObject.isGood(holder) && holder.getType() == ObjectType.PLAYER) {
      return holder == player;
    }
    dropAlias(player);
    aliases.put(key, player);
    aliasKeys.put(player, key);
    return true;
  }

  /** See {@link Database#removePlayerAlias}. */
  void removeAlias(MushObject player, String alias) {
    String key = text.toLower(alias);
    if (aliases.get(key) == player) {
      aliases.remove(key);
      aliasKeys.remove(player);
    }
  }

  private void dropAlias(MushObject player) {
    String old = aliasKeys.remove(player);
    if (old != null && aliases.get(old) == player) {
      aliases.remove(old);
    }
  }

  /** The connected players, in no particular order; an unmodifiable view. */
  Set<MushObject> connected() {
    return Collections.unmodifiableSet(connected);
  }

  /**
   * Re-files {@code object} after a change to its name, type or flags, or to whether it's in the
   * database. Cheap when nothing the index depends on changed. An object that stops being an
   * indexed player loses its alias too ({@code destroy_player}'s {@code delete_player_name}).
   */
  void changed(MushObject object) {
    boolean member = object.getDbRef().number() >= 0 && db.get(object.getDbRef()) == object;
    boolean player = member && object.getType() == ObjectType.PLAYER;
    String newKey = player ? text.toLower(object.getName()) : null;
    String oldKey = keys.get(object);
    if (oldKey != null && !oldKey.equals(newKey)) {
      keys.remove(object);
      if (names.get(oldKey) == object) {
        names.remove(oldKey);
        // another player of the same name takes it over (only possible outside C's rules)
        for (Map.Entry<MushObject, String> other : keys.entrySet()) {
          if (other.getValue().equals(oldKey)) {
            claimName(oldKey, other.getKey());
          }
        }
      }
    }
    if (newKey != null && !newKey.equals(oldKey)) {
      keys.put(object, newKey);
      claimName(newKey, object);
    }
    if (!player) {
      dropAlias(object);
    }
    if (player && object.hasFlag(Flag.CONNECTED)) {
      connected.add(object);
    } else {
      connected.remove(object);
    }
  }

  private void claimName(String key, MushObject player) {
    MushObject holder = names.get(key);
    if (holder == null || holder.getDbRef().number() > player.getDbRef().number()) {
      names.put(key, player);
    }
  }
}
