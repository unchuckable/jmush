package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.clib.WildcardMatcher;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Which of an object's own attributes have names matching a wildcard pattern, remembered for the
 * patterns asked about lately: softcode asks a data object with hundreds of attributes for the same
 * {@code lattr(obj/PREFIX.*)} again and again. Kept on the object ({@link MushObject#nameCache}),
 * which drops it when it gains or loses an attribute; what a name means changing (a rename) shows
 * in {@code AttributeTable.version}. Only names: who may see the attributes is asked every time.
 */
final class MatchingNames {

  /** An object with fewer attributes is walked through each time. */
  static final int MIN_ATTRIBUTES = 32;

  /** The patterns remembered per object; one more starts over. */
  static final int MAX_PATTERNS = 16;

  private final int version;
  private final Map<String, List<AttributeDefinition>> byPattern = new HashMap<>();

  private MatchingNames(int version) {
    this.version = version;
  }

  /** {@code thing}'s attributes with names matching {@code pattern}, in its order. */
  static List<AttributeDefinition> of(Database db, MushObject thing, String pattern) {
    if (thing.getAttributes().size() < MIN_ATTRIBUTES) {
      return find(thing, pattern);
    }
    int version = db.attributes().version();
    MatchingNames names = (MatchingNames) thing.nameCache();
    if (names == null || names.version != version) {
      names = new MatchingNames(version);
      thing.setNameCache(names);
    }
    List<AttributeDefinition> found = names.byPattern.get(pattern);
    if (found == null) {
      found = find(thing, pattern);
      if (names.byPattern.size() >= MAX_PATTERNS) {
        names.byPattern.clear();
      }
      names.byPattern.put(pattern, found);
    }
    return found;
  }

  private static List<AttributeDefinition> find(MushObject thing, String pattern) {
    List<AttributeDefinition> found = new ArrayList<>();
    for (AttributeDefinition attribute : thing.getAttributes().keySet()) {
      if (WildcardMatcher.matches(pattern, attribute.name())) {
        found.add(attribute);
      }
    }
    return found;
  }
}
