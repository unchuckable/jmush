package com.github.unchuckable.jmush.mail;

import java.util.ArrayList;
import java.util.List;

/**
 * A mail alias, C's {@code struct malias}: its owner, name (without the {@code *}), description and
 * members, in the order they were added (at most {@link Mail#MALIAS_LEN} - 1).
 */
final class MailAlias {

  int owner;
  String name;
  String description;
  final List<Integer> members = new ArrayList<>();

  MailAlias(int owner, String name, String description) {
    this.owner = owner;
    this.name = name;
    this.description = description;
  }
}
