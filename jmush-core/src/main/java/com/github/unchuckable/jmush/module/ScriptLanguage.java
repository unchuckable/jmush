package com.github.unchuckable.jmush.module;

import java.util.Optional;

/**
 * A language {@code @script} can upload, registered by the module that runs it ({@link
 * ModuleContext#scriptLanguage}).
 */
public interface ScriptLanguage {

  /** The name after {@code =} in {@code @script obj/attr=<name>}: lowercase letters. */
  String name();

  /** Why {@code source} isn't valid, or empty if it is. Must not run any of it. */
  Optional<String> check(String source);
}
