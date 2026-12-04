package com.github.unchuckable.jmush.command;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** One entry of a {@link MushCommand}'s switch table: a {@link Switch}. */
@Retention(RetentionPolicy.RUNTIME)
@Target({})
public @interface CommandSwitch {

  /** The switch name, lowercase. */
  String name();

  /** How many characters must be typed ({@code minmatch}). */
  int minLength();

  /** The bits it ORs into the handler's key (possibly {@link Switch#NOEVAL}). */
  int key();

  /** {@link CommandAccess} bits the switch adds. */
  int perms() default CommandAccess.PUBLIC;

  /** Whether it may be combined with other switches ({@link Switch#MULTIPLE}). */
  boolean multiple() default false;
}
