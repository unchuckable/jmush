package com.github.unchuckable.jmush.command;

import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a {@code static void} method of a command provider class (a {@code final} class with only
 * private constructors, like {@code @MushFunction}'s) as the handler of a command -- C's {@code
 * CMDENT}. The handler declares the parts of the call it needs as parameters ({@code
 * ExecutionContext}, the player as {@code MushObject}, its {@code Database}, the key as {@code
 * int}, the arguments as {@code String}s or {@code List<String>}, or the whole {@link
 * CommandCall}); {@link CommandScanner} lists the rules and binds them. Repeatable, since one C
 * handler often serves several commands with different keys ({@code do_say} for {@code say}, {@code
 * pose}, {@code @emit} and the lead-ins).
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
@Repeatable(MushCommand.List.class)
public @interface MushCommand {

  /** The name as typed, lowercase (e.g. {@code @ccreate}, or a lead-in such as {@code :}). */
  String name();

  /** {@link CommandAccess} bits. */
  int perms() default CommandAccess.PUBLIC;

  /** The key the handler gets ({@code extra}); switches' bits are added to it. */
  int key() default 0;

  /** {@link CallSequence} bits. */
  int callSequence() default CallSequence.NO_ARGS;

  /** The switch table, in order: {@code minmatch} takes the first switch that matches. */
  CommandSwitch[] switches() default {};

  /**
   * Instead of {@link #switches}: the name of a {@code static final List<Switch>} field of the same
   * class holding the table -- for a table computed at class initialization or shared by several
   * commands.
   */
  String switchTable() default "";

  /** The container of repeated {@link MushCommand}s. */
  @Retention(RetentionPolicy.RUNTIME)
  @Target(ElementType.METHOD)
  @interface List {
    MushCommand[] value();
  }
}
