package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeScript;
import com.github.unchuckable.jmush.model.AttributeTable;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.Connections;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.module.Modules;
import com.github.unchuckable.jmush.module.ScriptLanguage;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * {@code @script <object>/<attribute>=<language>} (jmush-only): the following typed lines, up to a
 * lone {@code .}, are the script stored in the attribute. {@code .abort} gives up; a line of two or
 * more dots loses one. Lines are swallowed even when the upload is refused, so a pasted file never
 * runs as commands.
 */
public final class ScriptCommands {

  private static final int DISCARD = 1;

  /** Names that can be written into commands and {@code require()} as they are. */
  private static final Pattern NAME = Pattern.compile("[A-Z][A-Z0-9_]*");

  /** Telnet negotiation: IAC, WILL..DONT and its option, or IAC and a command. */
  private static final Pattern TELNET = Pattern.compile("\\xff[\\xfb-\\xfe].|\\xff.");

  private ScriptCommands() {}

  @MushCommand(
      name = "@script",
      perms = CommandAccess.NO_SLAVE | CommandAccess.NO_GUEST,
      callSequence = CallSequence.TWO_ARG,
      switches = @CommandSwitch(name = "discard", minLength = 7, key = DISCARD))
  static void script(
      ExecutionContext ctx,
      MushObject player,
      Database db,
      int key,
      String target,
      String languageName) {
    if (ctx.getEnactor() != player || !db.connections().isTyping(player)) {
      Notify.notify(ctx, player, "Only a connected player can type @script.");
      return;
    }
    if (key == DISCARD) {
      db.connections().capture(player, new Discard());
      return;
    }
    String refusal = null;
    MushObject thing = null;
    AttributeDefinition attribute = null;
    ScriptLanguage language =
        Modules.of(db).scriptLanguage(CLocale.toLower(languageName == null ? "" : languageName));
    int slash = target.indexOf('/');
    if (slash < 0) {
      refusal = "Usage: @script <object>/<attribute>=<language>.";
    } else if (language == null) {
      refusal = "No such script language.";
    } else {
      thing = Matching.matchControlled(ctx, target.substring(0, slash));
      if (thing == null) {
        refusal = "";
      } else {
        attribute = db.attributes().getOrCreate(target.substring(slash + 1)).orElse(null);
        if (attribute == null
            || attribute.id() < AttributeTable.FIRST_USER_ID
            || !NAME.matcher(attribute.name()).matches()) {
          refusal = "A script's attribute is your own, of letters, digits and _.";
        } else if (!maySet(ctx, player, thing, attribute)) {
          refusal = Matching.NOPERM_MESSAGE;
        }
      }
    }
    if (refusal != null) {
      db.connections().capture(player, new Discard());
      Notify.notify(
          ctx, player, (refusal + " Ignoring lines up to a single '.' or '.abort'.").strip());
      return;
    }
    db.connections().capture(player, new Upload(db, player, thing, attribute, language, target));
    Notify.notify(
        ctx,
        player,
        "Enter " + language.name() + " source; '.' on its own saves, '.abort' gives up.");
  }

  private static boolean maySet(
      ExecutionContext ctx, MushObject player, MushObject thing, AttributeDefinition attribute) {
    AttributeValue own = thing.getAttribute(attribute);
    return AttributeAccess.setAttr(
        ctx, player, thing, attribute, own == null ? Set.of() : own.flags());
  }

  /** The line without telnet negotiation. */
  private static String clean(String line) {
    return line.indexOf((char) 0xff) < 0 ? line : TELNET.matcher(line).replaceAll("");
  }

  /** A refused upload: its lines go nowhere. */
  private static final class Discard implements Connections.LineCapture {
    @Override
    public String line(String raw) {
      String line = clean(raw);
      return line.equals(".") || line.equals(".abort") ? "Upload ignored." : null;
    }

    @Override
    public List<String> replay() {
      return List.of("@script/discard");
    }
  }

  /** The lines collected so far, and the first reason not to save them. */
  private static final class Upload implements Connections.LineCapture {
    private final Database db;
    private final MushObject player;
    private final MushObject thing;
    private final AttributeDefinition attribute;
    private final ScriptLanguage language;
    private final String target;
    private final List<String> typed = new ArrayList<>();
    private final StringBuilder source = new StringBuilder();
    private int lines;
    private String failure;

    Upload(
        Database db,
        MushObject player,
        MushObject thing,
        AttributeDefinition attribute,
        ScriptLanguage language,
        String target) {
      this.db = db;
      this.player = player;
      this.thing = thing;
      this.attribute = attribute;
      this.language = language;
      this.target = target;
    }

    @Override
    public String line(String raw) {
      String line = clean(raw);
      if (line.equals(".abort")) {
        return "Upload abandoned.";
      }
      if (line.equals(".")) {
        return save();
      }
      if (failure != null) {
        return null;
      }
      typed.add(line);
      lines++;
      if (line.endsWith("\0")) {
        failure = "line " + lines + " is too long";
      } else if (!line.chars().allMatch(c -> c == '\t' || (c >= ' ' && c <= '~'))) {
        failure = "line " + lines + " has a character that isn't ASCII text";
      } else {
        if (lines > 1) {
          source.append('\n');
        }
        boolean dots = line.startsWith("..") && line.chars().allMatch(c -> c == '.');
        source.append(dots ? line.substring(1) : line);
        if (source.length() > AttributeScript.MAX_LENGTH) {
          failure = "it is longer than " + AttributeScript.MAX_LENGTH + " characters";
        }
      }
      return null;
    }

    @Override
    public List<String> replay() {
      if (failure != null) {
        return List.of("@script/discard");
      }
      List<String> replay = new ArrayList<>(typed.size() + 1);
      replay.add("@script " + target + "=" + language.name());
      replay.addAll(typed);
      return replay;
    }

    private String save() {
      if (failure != null) {
        return "Script not saved: " + failure + ".";
      }
      String text = source.toString();
      if (text.isBlank()) {
        return "Nothing uploaded; the attribute is unchanged.";
      }
      ExecutionContext ctx = CommandProcessor.of(db).context(player);
      if (db.get(thing.getDbRef()) != thing || !maySet(ctx, player, thing, attribute)) {
        return Matching.NOPERM_MESSAGE;
      }
      Optional<String> error = language.check(text);
      if (error.isPresent()) {
        return "Script not saved: " + error.get();
      }
      AttributeScript script = new AttributeScript(language.name(), text);
      if (script.encoded().length() > AttributeScript.MAX_LENGTH) {
        return "Script not saved: it doesn't compress enough to be stored.";
      }
      AttributeValue own = thing.getAttribute(attribute);
      thing.setAttribute(
          attribute,
          AttributeValue.builder()
              .script(script)
              .flags(own == null ? Set.of() : own.flags())
              .setterOwner(player.getOwner())
              .objectOwner(thing.getOwner())
              .build());
      return "Script saved: " + lines + " lines, " + text.length() + " characters.";
    }
  }
}
