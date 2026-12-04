package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.util.EnumSet;
import java.util.List;

/**
 * {@code speech.c}: {@code think}, {@code say}, {@code pose}, the {@code "}/{@code :}/{@code ;}/
 * {@code \\} lead-ins, {@code @emit}, {@code @pemit} (with {@code @npemit}), {@code @oemit} and
 * {@code whisper}. Not yet: {@code page}, the shouts ({@code @wall}) and the forced forms ({@code
 * @fsay} etc.).
 */
final class SpeechCommands {

  // do_say's keys
  static final int SAY_SAY = 1;
  static final int SAY_NOSPACE = 1;
  static final int SAY_POSE = 2;
  static final int SAY_POSE_NOSPC = 3;
  static final int SAY_PREFIX = 4;
  static final int SAY_EMIT = 5;
  static final int SAY_NOTAG = 32;
  static final int SAY_HERE = 64;
  static final int SAY_ROOM = 128;
  static final int SAY_HTML = 256;

  /** The {@code @emit} switch bits {@code do_say} takes off its key. */
  private static final int SAY_FLAGS = SAY_NOTAG | SAY_HERE | SAY_ROOM | SAY_HTML;

  // do_pemit's keys
  static final int PEMIT_PEMIT = 1;
  static final int PEMIT_OEMIT = 2;
  static final int PEMIT_WHISPER = 3;
  static final int PEMIT_CONTENTS = 8;
  static final int PEMIT_HERE = 16;
  static final int PEMIT_ROOM = 32;
  static final int PEMIT_LIST = 64;
  static final int PEMIT_HTML = 128;

  /** The switch bits {@code do_pemit} takes off its key. */
  private static final int PEMIT_FLAGS = PEMIT_HERE | PEMIT_ROOM | PEMIT_HTML;

  /** How many containers {@code @emit/room} walks out through to find a room. */
  private static final int ROOM_WALK_LIMIT = 20;

  /** {@code do_pemit}'s reach check: {@link #reach}. */
  private enum Reach {
    REACHED,
    OUT_OF_REACH,
    /** {@code page_check} refused (and said so). */
    REFUSED
  }

  private static final List<Switch> EMIT_SWITCHES =
      List.of(
          Switch.of("here", 1, SAY_HERE | Switch.MULTIPLE),
          Switch.of("room", 1, SAY_ROOM | Switch.MULTIPLE),
          Switch.of("html", 1, SAY_HTML | Switch.MULTIPLE));

  private static final List<Switch> PEMIT_SWITCHES =
      List.of(
          Switch.of("contents", 1, PEMIT_CONTENTS | Switch.MULTIPLE),
          Switch.of("object", 1, 0),
          Switch.of("silent", 1, 0),
          Switch.of("list", 1, PEMIT_LIST | Switch.MULTIPLE),
          Switch.of("noeval", 1, Switch.NOEVAL | Switch.MULTIPLE),
          Switch.of("html", 1, PEMIT_HTML | Switch.MULTIPLE));

  private static final List<Switch> POSE_SWITCHES =
      List.of(Switch.of("default", 1, 0), Switch.of("nospace", 1, SAY_NOSPACE));

  private SpeechCommands() {
    // static helpers, do not instantiate
  }

  static List<CommandEntry> commands() {
    int speak = CommandAccess.LOCATION | CommandAccess.NO_SLAVE;
    int leadin = CallSequence.ONE_ARG | CallSequence.INTERP | CallSequence.LEADIN;
    return List.of(
        new CommandEntry(
            "@emit",
            EMIT_SWITCHES,
            CommandAccess.LOCATION | CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE,
            SAY_EMIT,
            CallSequence.ONE_ARG | CallSequence.INTERP,
            SpeechCommands::say),
        new CommandEntry(
            "@oemit",
            List.of(),
            CommandAccess.LOCATION | CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE,
            PEMIT_OEMIT,
            CallSequence.TWO_ARG | CallSequence.INTERP,
            SpeechCommands::pemit),
        new CommandEntry(
            "@pemit",
            PEMIT_SWITCHES,
            CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE,
            PEMIT_PEMIT,
            CallSequence.TWO_ARG | CallSequence.INTERP,
            SpeechCommands::pemit),
        new CommandEntry(
            "@npemit",
            PEMIT_SWITCHES,
            CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE,
            PEMIT_PEMIT,
            CallSequence.TWO_ARG | CallSequence.UNPARSE | CallSequence.NOSQUISH,
            SpeechCommands::pemit),
        new CommandEntry(
            "pose",
            POSE_SWITCHES,
            speak,
            SAY_POSE,
            CallSequence.ONE_ARG | CallSequence.INTERP,
            SpeechCommands::say),
        new CommandEntry(
            "say",
            List.of(),
            speak,
            SAY_SAY,
            CallSequence.ONE_ARG | CallSequence.INTERP,
            SpeechCommands::say),
        new CommandEntry(
            "think",
            List.of(),
            CommandAccess.NO_SLAVE,
            0,
            CallSequence.ONE_ARG,
            SpeechCommands::think),
        new CommandEntry(
            "whisper",
            List.of(),
            speak,
            PEMIT_WHISPER,
            CallSequence.TWO_ARG | CallSequence.INTERP,
            SpeechCommands::pemit),
        new CommandEntry(
            "\\",
            List.of(),
            CommandAccess.NO_GUEST | speak | CommandAccess.DARK,
            SAY_PREFIX,
            leadin,
            SpeechCommands::say),
        new CommandEntry(
            ":", List.of(), speak | CommandAccess.DARK, SAY_PREFIX, leadin, SpeechCommands::say),
        new CommandEntry(
            ";", List.of(), speak | CommandAccess.DARK, SAY_PREFIX, leadin, SpeechCommands::say),
        new CommandEntry(
            "\"", List.of(), speak | CommandAccess.DARK, SAY_PREFIX, leadin, SpeechCommands::say));
  }

  /** {@code do_think}: the message evaluated (without the command's arguments), to the player. */
  static void think(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    ExecutionContext frame = ctx.withFrame(call.player(), call.cause(), List.of());
    Notify.notify(
        ctx, call.player(), CommandProcessor.evaluate(frame, call.arg1(), EvalFlags.DEFAULT));
  }

  /** {@code sp_ok}: may the player speak where it is? */
  private static boolean speechAllowed(ExecutionContext ctx, MushObject player) {
    Database db = ctx.database();
    if (player.hasFlag(Flag.GAGGED) && !AttributeAccess.isWizard(db, player)) {
      Notify.notify(ctx, player, "Sorry. Gagged players cannot speak.");
      return false;
    }
    MushObject location = db.get(player.getLocation());
    if (!db.config().robotSpeech()
        && player.getType() == ObjectType.PLAYER
        && player.hasFlag(Flag.ROBOT)
        && !AttributeAccess.controls(ctx, player, location)) {
      Notify.notify(ctx, player, "Sorry robots may not speak in public.");
      return false;
    }
    if (location != null
        && location.hasFlag(Flag.AUDITORIUM)
        && !ctx.couldDoit(player, location, BuiltinAttributes.LSPEECH)) {
      Notify.notify(ctx, player, "Sorry, you may not speak in this place.");
      return false;
    }
    return true;
  }

  /** {@code do_say}, for say, pose, @emit and the lead-ins. */
  static void say(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    Database db = ctx.database();
    MushObject player = call.player();
    int key = call.key();
    String message = call.arg1();
    int sayFlags = key & SAY_FLAGS;
    key &= ~SAY_FLAGS;
    if (key == SAY_PREFIX) {
      char lead = message.isEmpty() ? '\0' : message.charAt(0);
      message = message.isEmpty() ? message : message.substring(1);
      switch (lead) {
        case '"' -> key = SAY_SAY;
        case ':' -> {
          if (message.startsWith(" ")) {
            message = message.substring(1);
            key = SAY_POSE_NOSPC;
          } else {
            key = SAY_POSE;
          }
        }
        case ';' -> key = SAY_POSE_NOSPC;
        case '\\' -> key = SAY_EMIT;
        default -> {
          return;
        }
      }
    }
    MushObject loc = db.get(Locations.whereIs(player));
    if (loc == null || !speechAllowed(ctx, player)) {
      return;
    }
    switch (key) {
      case SAY_SAY -> {
        Notify.notify(ctx, player, "You say \"" + message + "\"");
        Notify.notifyExcept(
            ctx, loc, player, player, player.getName() + " says \"" + message + "\"");
      }
      case SAY_POSE ->
          Notify.notifyAllFromInside(ctx, loc, player, player.getName() + " " + message);
      case SAY_POSE_NOSPC ->
          Notify.notifyAllFromInside(ctx, loc, player, player.getName() + message);
      case SAY_EMIT -> emit(ctx, loc, player, message, sayFlags);
      default -> {
        // the shouts aren't ported yet
      }
    }
  }

  /** {@code do_say}'s {@code SAY_EMIT}: here, and/or in the containing room. */
  private static void emit(
      ExecutionContext ctx, MushObject loc, MushObject player, String message, int sayFlags) {
    if (sayFlags == 0
        || (sayFlags & SAY_HERE) != 0
        || ((sayFlags & SAY_HTML) != 0 && (sayFlags & SAY_ROOM) == 0)) {
      emitInside(ctx, loc, player, message, (sayFlags & SAY_HTML) != 0);
    }
    if ((sayFlags & SAY_ROOM) != 0) {
      if (loc.getType() == ObjectType.ROOM && (sayFlags & SAY_HERE) != 0) {
        return;
      }
      MushObject room = containingRoom(ctx.database(), loc);
      if (room != null) {
        emitInside(ctx, room, player, message, (sayFlags & SAY_HTML) != 0);
      }
    }
  }

  private static void emitInside(
      ExecutionContext ctx, MushObject loc, MushObject player, String message, boolean html) {
    int key =
        Notify.ME_ALL
            | Notify.NBR_EXITS_A
            | Notify.F_UP
            | Notify.F_CONTENTS
            | Notify.S_INSIDE
            | (html ? Notify.HTML : 0);
    Notify.notifyCheck(ctx, loc, player, message, key);
  }

  /**
   * The {@link #ROOM_WALK_LIMIT}-level walk out to a room both {@code @emit/room} and
   * {@code @femit/room} make.
   */
  private static MushObject containingRoom(Database db, MushObject loc) {
    MushObject current = loc;
    int depth = 0;
    while (current.getType() != ObjectType.ROOM && depth++ < ROOM_WALK_LIMIT) {
      MushObject next = db.get(current.getLocation());
      if (next == null || next.getDbRef().equals(next.getLocation())) {
        return null;
      }
      current = next;
    }
    return current.getType() == ObjectType.ROOM ? current : null;
  }

  /** {@code do_pemit}, for @pemit, @npemit, @oemit and whisper. */
  static void pemit(CommandCall call) {
    ExecutionContext ctx = call.ctx();
    Database db = ctx.database();
    MushObject player = call.player();
    int key = call.key();
    String recipient = call.arg1();
    String message = call.arg2();
    boolean doContents = (key & PEMIT_CONTENTS) != 0;
    key &= ~PEMIT_CONTENTS;
    if ((key & PEMIT_LIST) != 0) {
      pemitList(ctx, player, recipient, message, doContents);
      return;
    }
    int pemitFlags = key & PEMIT_FLAGS;
    key &= ~PEMIT_FLAGS;

    ObjectMatching md = ObjectMatching.init(ctx, player, recipient, ObjectType.PLAYER);
    md.matchEverything(EnumSet.noneOf(ObjectMatching.Option.class));
    MushObject target = md.result();
    if (target == null && !md.matchedHome()) {
      if (md.isAmbiguous()) {
        Notify.notify(ctx, player, "I don't know who you mean!");
      } else {
        Notify.notify(
            ctx,
            player,
            switch (key) {
              case PEMIT_WHISPER -> "Whisper to whom?";
              case PEMIT_PEMIT -> "Emit to whom?";
              case PEMIT_OEMIT -> "Emit except to whom?";
              default -> "Sorry.";
            });
      }
      return;
    }
    // target null here means C's HOME: no object, so only the permission messages can happen
    Reach reach = reach(ctx, player, target, key == PEMIT_PEMIT);
    if (reach == Reach.REFUSED) {
      return;
    }
    boolean ok = reach == Reach.REACHED;
    boolean pemitAny = db.config().pemitAnyObject();
    if (!ok && (!pemitAny || key != PEMIT_PEMIT)) {
      Notify.notify(ctx, player, "You are too far away to do that.");
      return;
    }
    if (doContents
        && !(target != null && AttributeAccess.controls(ctx, player, target))
        && !pemitAny) {
      Notify.notify(ctx, player, CommandProcessor.NOPERM_MESSAGE);
      return;
    }
    if (target == null) {
      return;
    }
    switch (key) {
      case PEMIT_PEMIT -> {
        if (doContents) {
          if (target.getType().hasContents()) {
            Notify.notifyAllFromInside(ctx, target, player, message);
          }
        } else {
          int html = (pemitFlags & PEMIT_HTML) != 0 ? Notify.HTML : 0;
          Notify.notifyCheck(
              ctx,
              target,
              player,
              message,
              Notify.PUP_ALWAYS | Notify.ME_ALL | Notify.F_DOWN | html);
        }
      }
      case PEMIT_OEMIT ->
          Notify.notifyExcept(ctx, db.get(target.getLocation()), player, target, message);
      case PEMIT_WHISPER -> whisper(ctx, player, target, message);
      default -> {
        // the forced forms (@fsay etc.) aren't ported yet
      }
    }
  }

  private static void whisper(
      ExecutionContext ctx, MushObject player, MushObject target, String message) {
    Database db = ctx.database();
    if (message.startsWith(":")) {
      whisperPose(ctx, player, target, " " + message.substring(1));
    } else if (message.startsWith(";")) {
      whisperPose(ctx, player, target, message.substring(1));
    } else {
      String text = message.startsWith("\"") ? message.substring(1) : message;
      Notify.notify(ctx, player, "You whisper \"" + text + "\" to " + target.getName() + ".");
      Notify.notifyWithCause(ctx, target, player, player.getName() + " whispers \"" + text + "\"");
    }
    if (!db.config().quietWhisper() && !AttributeAccess.isWizard(db, player)) {
      MushObject loc = db.get(Locations.whereIs(player));
      if (loc != null) {
        Notify.notifyExcept2(
            ctx,
            loc,
            player,
            player,
            target,
            player.getName() + " whispers something to " + target.getName());
      }
    }
  }

  /**
   * {@code page_check}, without money (not modeled yet: C's {@code payfor} of {@code page_cost}
   * always succeeds here) and without {@code @away}/{@code @reject} messages (no attribute-message
   * delivery yet) -- a listed simplification.
   */
  private static boolean pageCheck(ExecutionContext ctx, MushObject player, MushObject target) {
    if (!target.hasFlag(Flag.CONNECTED)) {
      Notify.notify(ctx, player, "Sorry, " + target.getName() + " is not connected.");
      return false;
    }
    if (!ctx.couldDoit(player, target, BuiltinAttributes.LPAGE)) {
      Notify.notify(ctx, player, "Sorry, " + target.getName() + " is not accepting pages.");
      return false;
    }
    if (!ctx.couldDoit(target, player, BuiltinAttributes.LPAGE)) {
      boolean wiz = AttributeAccess.isWizard(ctx.database(), player);
      Notify.notify(
          ctx,
          player,
          (wiz ? "Warning: " : "Sorry, ") + target.getName() + " can't return your page.");
      return wiz;
    }
    return true;
  }

  /**
   * Whether {@code player} may send to {@code target} ({@code null}: C's HOME, no object): nearby,
   * Long_Fingers or control; else, for a player when {@code farPlayers} and {@code
   * pemit_far_players} allow it, whatever {@link #pageCheck} says.
   */
  private static Reach reach(
      ExecutionContext ctx, MushObject player, MushObject target, boolean farPlayers) {
    Database db = ctx.database();
    if ((target != null && Locations.nearby(player, target))
        || AttributeAccess.longFingers(db, player)
        || (target != null && AttributeAccess.controls(ctx, player, target))) {
      return Reach.REACHED;
    }
    if (farPlayers
        && target != null
        && target.getType() == ObjectType.PLAYER
        && db.config().pemitFarPlayers()) {
      return pageCheck(ctx, player, target) ? Reach.REACHED : Reach.REFUSED;
    }
    return Reach.OUT_OF_REACH;
  }

  /** {@code whisper_pose}. */
  private static void whisperPose(
      ExecutionContext ctx, MushObject player, MushObject target, String message) {
    Notify.notify(ctx, player, target.getName() + " senses \"" + player.getName() + message + "\"");
    Notify.notifyWithCause(ctx, target, player, "You sense " + player.getName() + message);
  }

  /** {@code do_pemit_list}: the message to each space-separated name or dbref. */
  private static void pemitList(
      ExecutionContext ctx, MushObject player, String list, String message, boolean doContents) {
    if (message.isEmpty() || list.isEmpty()) {
      return;
    }
    for (String name : list.split(" ")) {
      if (name.isEmpty()) {
        continue;
      }
      ObjectMatching md = ObjectMatching.init(ctx, player, name, ObjectType.PLAYER);
      md.matchEverything(EnumSet.noneOf(ObjectMatching.Option.class));
      MushObject who = md.result();
      Reach reach = reach(ctx, player, who, true);
      if (reach == Reach.REFUSED) {
        continue;
      }
      if (who == null && !md.matchedHome()) {
        Notify.notify(
            ctx, player, md.isAmbiguous() ? "I don't know who you mean!" : "Emit to whom?");
      } else if (reach != Reach.REACHED) {
        Notify.notify(ctx, player, "You cannot do that.");
      } else if (who != null) {
        if (doContents && who.getType().hasContents()) {
          Notify.notifyAllFromInside(ctx, who, player, message);
        } else {
          Notify.notifyWithCause(ctx, who, player, message);
        }
      }
    }
  }
}
