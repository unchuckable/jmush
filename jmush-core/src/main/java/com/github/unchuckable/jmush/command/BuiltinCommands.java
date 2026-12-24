package com.github.unchuckable.jmush.command;

import java.util.ArrayList;
import java.util.List;

/** The ported built-in commands, for {@link CommandTable#of}. */
public final class BuiltinCommands {

  private BuiltinCommands() {
    // static helpers, do not instantiate
  }

  /**
   * The function providers that live with the commands (the side-effect functions, which call
   * command bodies), for the function registry next to the built-in functions.
   */
  public static List<Class<?>> functionProviders() {
    return List.of(SideEffectFunctions.class);
  }

  /**
   * Every ported command, the attribute-setting {@code @<attr>} commands first: C adds those before
   * the built-in table, and the first name wins.
   */
  public static List<CommandEntry> all() {
    List<CommandEntry> all = new ArrayList<>(SetCommands.attributeCommands());
    all.addAll(
        CommandScanner.scan(
            SetCommands.class,
            AdminCommands.class,
            AttributeCommands.class,
            ListCommands.class,
            InfoCommands.class,
            BuildCommands.class,
            ChownCommands.class,
            ControlCommands.class,
            ConnectionCommands.class,
            CronCommands.class,
            DumpCommands.class,
            DestroyCommands.class,
            ItemCommands.class,
            ExamineCommands.class,
            MoveCommands.class,
            QueueCommands.class,
            ScriptCommands.class,
            QuotaCommands.class,
            RepairCommands.class,
            SearchCommands.class,
            PlayerCommands.class,
            ProgramCommands.class,
            SpeechCommands.class,
            TableCommands.class,
            WizardCommands.class));
    all.addAll(ConnectionCommands.commands());
    return List.copyOf(all);
  }
}
