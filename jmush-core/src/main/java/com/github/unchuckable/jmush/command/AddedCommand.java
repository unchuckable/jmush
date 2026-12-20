package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.config.MushConfig;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeFlag;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.CommandPatterns;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Locks;
import com.github.unchuckable.jmush.mushcode.Notify;
import com.github.unchuckable.jmush.mushcode.Queue;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * An {@code @addcommand}'s body: the table entry's {@code CS_ADDED} {@code info.added} list -- the
 * {@code $}-command attributes it runs, newest first ({@code ADDENT}). Typed, its name (and
 * switches) and arguments are matched against each attribute's pattern as {@code process_cmdent}
 * does; it is never run as an ordinary handler.
 */
final class AddedCommand implements CommandHandler {

  /** One {@code ADDENT}: an object and its {@code $}-command attribute. */
  record Source(DbRef thing, AttributeDefinition attribute) {}

  private final List<Source> sources;

  AddedCommand() {
    this(new ArrayList<>());
  }

  private AddedCommand(List<Source> sources) {
    this.sources = sources;
  }

  /** The attributes, newest first. */
  List<Source> sources() {
    return List.copyOf(sources);
  }

  boolean has(Source source) {
    return sources.contains(source);
  }

  /** Tacks {@code source} on in front ({@code add->next = old->info.added}). */
  void addFirst(Source source) {
    sources.add(0, source);
  }

  boolean remove(Source source) {
    return sources.remove(source);
  }

  int size() {
    return sources.size();
  }

  /** The same attributes, a list of its own (for a copied table). */
  AddedCommand copy() {
    return new AddedCommand(new ArrayList<>(sources));
  }

  @Override
  public void handle(CommandCall call) {
    throw new IllegalStateException("an @addcommand runs through process_cmdent");
  }

  /**
   * {@code process_cmdent}'s {@code CS_ADDED} branch: the line rebuilt as the command's own name,
   * {@code /switches} and the rest ({@code unparsed} past its first word; for a lead-in past its
   * first character), matched against each attribute's pattern (its text past the first character
   * up to the first unescaped {@code :}, whatever that first character is; a text without one ends
   * the search). A match queues the rest for the attribute's object, the player as enactor, with
   * what the wildcards (or, for a {@code REGEXP} attribute, the groups) matched as {@code
   * %0}-{@code %9}; {@code addcommands_obey_uselocks} and {@code addcommands_obey_stop} as in C.
   * Nothing matched answers {@code Huh?} unless {@code addcommands_match_blindly}.
   */
  void run(ExecutionContext ctx, CommandEntry entry, String switches, String unparsed) {
    MushObject player = ctx.getExecutor();
    Database db = ctx.database();
    MushConfig config = db.config();
    boolean leadin = entry.has(CallSequence.LEADIN);
    int j;
    if (leadin) {
      j = Math.min(1, unparsed.length());
    } else {
      j = unparsed.indexOf(' ');
      if (j < 0) {
        j = unparsed.length();
      }
    }
    StringBuilder subject = new StringBuilder();
    if (j >= unparsed.length()) {
      subject.append(leadin ? unparsed : entry.name());
      if (switches != null) {
        subject.append('/').append(switches);
      }
    } else {
      if (!leadin) {
        j++;
      }
      subject.append(entry.name());
      if (switches != null) {
        subject.append('/').append(switches);
      }
      if (!leadin) {
        subject.append(' ');
      }
      subject.append(unparsed, j, unparsed.length());
    }
    String line = subject.toString();

    int matches = 0;
    for (Source source : sources()) {
      MushObject thing = db.get(source.thing());
      AttributeValue value = thing == null ? null : thing.getAttribute(source.attribute());
      String text = value == null ? "" : value.text();
      int colon = 2;
      while (colon < text.length()
          && (text.charAt(colon) != ':' || text.charAt(colon - 1) == '\\')) {
        colon++;
      }
      if (colon >= text.length()) {
        break;
      }
      String[] args =
          CommandPatterns.matchArgs(
              text.substring(1, colon), value.hasFlag(AttributeFlag.REGEXP), line);
      if (args != null
          && (!config.addcommandsObeyUselocks()
              || Locks.couldDoit(ctx, player, thing, BuiltinAttributes.LUSE))) {
        Queue.waitQue(
            ctx,
            thing,
            player,
            0,
            null,
            null,
            text.substring(colon + 1),
            Arrays.asList(args),
            ctx.command().registerTexts());
        matches++;
      }
      if (matches > 0 && config.addcommandsObeyStop() && thing.hasFlag(Flag.STOP)) {
        break;
      }
    }
    if (matches == 0 && !config.addcommandsMatchBlindly()) {
      Notify.notify(ctx, player, CommandProcessor.HUH_MESSAGE);
      GameLog.at(config, LogCategory.BAD_COMMANDS)
          .addKeyValue("player", GameLog.object(player))
          .addKeyValue("location", GameLog.object(ctx.database().get(player.getLocation())))
          .addKeyValue("command", line)
          .log("command");
    }
  }
}
