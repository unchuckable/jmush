package com.github.unchuckable.jmush.command;

import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.config.ProductionPatch;
import com.github.unchuckable.jmush.log.GameLog;
import com.github.unchuckable.jmush.log.LogCategory;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.AttributeValue;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.Money;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectMatching;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.model.Power;
import com.github.unchuckable.jmush.mushcode.EvalFlags;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Lbuf;
import com.github.unchuckable.jmush.mushcode.Matching;
import com.github.unchuckable.jmush.mushcode.Notify;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * {@code speech.c}: {@code think}, {@code say}, {@code pose}, the {@code "}/{@code :}/{@code ;}/
 * {@code \\} lead-ins, {@code @emit}, the shouts ({@code @wall}), {@code @pemit} (with {@code
 * @npemit}), {@code @oemit}, {@code whisper}, the forced forms ({@code @fsay}, {@code @fpose},
 * {@code @femit}) and {@code page}.
 */
final class SpeechCommands {

  // do_say's keys
  static final int SAY_SAY = 1;
  static final int SAY_NOSPACE = 1;
  static final int SAY_POSE = 2;
  static final int SAY_POSE_NOSPC = 3;
  static final int SAY_PREFIX = 4;
  static final int SAY_EMIT = 5;
  static final int SAY_SHOUT = 8;
  static final int SAY_WALLPOSE = 9;
  static final int SAY_WALLEMIT = 10;
  static final int SAY_WIZSHOUT = 12;
  static final int SAY_WIZPOSE = 13;
  static final int SAY_WIZEMIT = 14;
  static final int SAY_ADMINSHOUT = 15;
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
  static final int PEMIT_FSAY = 4;
  static final int PEMIT_FEMIT = 5;
  static final int PEMIT_FPOSE = 6;
  static final int PEMIT_FPOSE_NS = 7;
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

  private static final List<Switch> PEMIT_SWITCHES =
      List.of(
          Switch.of("contents", 1, PEMIT_CONTENTS | Switch.MULTIPLE),
          Switch.of("object", 1, 0),
          Switch.of("silent", 1, 0),
          Switch.of("list", 1, PEMIT_LIST | Switch.MULTIPLE),
          Switch.of("noeval", 1, Switch.NOEVAL | Switch.MULTIPLE),
          Switch.of("html", 1, PEMIT_HTML | Switch.MULTIPLE));

  /** Who may speak: someone somewhere, not a SLAVE. */
  private static final int SPEAK = CommandAccess.LOCATION | CommandAccess.NO_SLAVE;

  /** The lead-ins' calling sequence. */
  private static final int LEADIN =
      CallSequence.ONE_ARG | CallSequence.INTERP | CallSequence.LEADIN;

  private SpeechCommands() {
    // static helpers, do not instantiate
  }

  /** {@code do_think}: the message evaluated (without the command's arguments), to the player. */
  @MushCommand(name = "think", perms = CommandAccess.NO_SLAVE, callSequence = CallSequence.ONE_ARG)
  static void think(ExecutionContext ctx, MushObject player, String message) {
    ExecutionContext frame = ctx.withFrame(player, ctx.getEnactor(), List.of());
    Notify.notify(ctx, player, CommandProcessor.evaluate(frame, message, EvalFlags.DEFAULT));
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

  /** {@code do_say}, for say, pose, @emit, @wall and the lead-ins. */
  @MushCommand(
      name = "@wall",
      perms = CommandAccess.PUBLIC,
      key = SAY_SHOUT,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(name = "emit", minLength = 1, key = SAY_WALLEMIT),
        @CommandSwitch(name = "no_prefix", minLength = 1, key = SAY_NOTAG, multiple = true),
        @CommandSwitch(name = "pose", minLength = 1, key = SAY_WALLPOSE),
        @CommandSwitch(name = "wizard", minLength = 1, key = SAY_WIZSHOUT, multiple = true),
        @CommandSwitch(
            name = "admin",
            minLength = 1,
            key = SAY_ADMINSHOUT,
            perms = CommandAccess.ADMIN)
      })
  @MushCommand(
      name = "@emit",
      perms = CommandAccess.LOCATION | CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE,
      key = SAY_EMIT,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(name = "here", minLength = 1, key = SAY_HERE, multiple = true),
        @CommandSwitch(name = "room", minLength = 1, key = SAY_ROOM, multiple = true),
        @CommandSwitch(name = "html", minLength = 1, key = SAY_HTML, multiple = true)
      })
  @MushCommand(
      name = "pose",
      perms = SPEAK,
      key = SAY_POSE,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(name = "default", minLength = 1, key = 0),
        @CommandSwitch(name = "nospace", minLength = 1, key = SAY_NOSPACE)
      })
  @MushCommand(
      name = "say",
      perms = SPEAK,
      key = SAY_SAY,
      callSequence = CallSequence.ONE_ARG | CallSequence.INTERP)
  @MushCommand(
      name = "\\",
      perms = CommandAccess.NO_GUEST | SPEAK | CommandAccess.DARK,
      key = SAY_PREFIX,
      callSequence = LEADIN)
  @MushCommand(
      name = ":",
      perms = SPEAK | CommandAccess.DARK,
      key = SAY_PREFIX,
      callSequence = LEADIN)
  @MushCommand(
      name = ";",
      perms = SPEAK | CommandAccess.DARK,
      key = SAY_PREFIX,
      callSequence = LEADIN)
  @MushCommand(
      name = "\"",
      perms = SPEAK | CommandAccess.DARK,
      key = SAY_PREFIX,
      callSequence = LEADIN)
  static void say(ExecutionContext ctx, MushObject player, int key, String message) {
    Database db = ctx.database();
    if ((key & SAY_SHOUT) != 0 && !announce(db, player)) {
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
      return;
    }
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
    if (key >= SAY_SHOUT) {
      shout(ctx, player, key, message, (sayFlags & SAY_NOTAG) != 0);
      return;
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
        // C does nothing for other keys
      }
    }
  }

  /** {@code Announce}: the announce power, or a wizard. */
  private static boolean announce(Database db, MushObject player) {
    return player.hasPower(Power.ANNOUNCE) || AttributeAccess.isWizard(db, player);
  }

  /**
   * {@code do_say}'s shouts: to everyone connected (Announcement), the wizards (Broadcast) or the
   * wizards and then the royalty (Admin -- a wizard with ROYALTY hears it twice, as in C). Without
   * {@code noTag}, the prefix comes first.
   */
  private static void shout(
      ExecutionContext ctx, MushObject player, int key, String message, boolean noTag) {
    String name = player.getName();
    GameLog.at(ctx.database().config(), LogCategory.SHOUTS)
        .addKeyValue("player", GameLog.object(player))
        .addKeyValue(
            "to",
            key == SAY_SHOUT || key == SAY_WALLPOSE || key == SAY_WALLEMIT ? "all" : "wizards")
        .addKeyValue("message", message)
        .log("shout");
    switch (key) {
      case SAY_SHOUT ->
          broadcast(ctx, null, "Announcement: ", noTag, name, shoutText(message, " shouts \""));
      case SAY_WIZSHOUT ->
          broadcast(ctx, Flag.WIZARD, "Broadcast: ", noTag, name, shoutText(message, " says \""));
      case SAY_ADMINSHOUT -> {
        String text = shoutText(message, " says \"");
        broadcast(ctx, Flag.WIZARD, "Admin: ", noTag, name, text);
        broadcast(ctx, Flag.ROYALTY, "Admin: ", noTag, name, text);
      }
      case SAY_WALLPOSE -> broadcast(ctx, null, "Announcement: ", noTag, name, " " + message);
      case SAY_WIZPOSE -> broadcast(ctx, Flag.WIZARD, "Broadcast: ", noTag, name, " " + message);
      case SAY_WALLEMIT ->
          Notify.rawBroadcast(ctx, null, noTag ? message : "Announcement: " + message);
      case SAY_WIZEMIT ->
          Notify.rawBroadcast(ctx, Flag.WIZARD, noTag ? message : "Broadcast: " + message);
      default -> {
        // no other combination of @wall's switches has a key of its own
      }
    }
  }

  /**
   * The speech commands' pose rule: what follows the actor's name for a message starting with
   * {@code :} (after a space) or {@code ;} (directly), else null -- the message is spoken.
   */
  private static String poseText(String message) {
    if (message.startsWith(":")) {
      return " " + message.substring(1);
    }
    return message.startsWith(";") ? message.substring(1) : null;
  }

  /** A spoken message's text: without a leading {@code "}. */
  private static String spokenText(String message) {
    return message.startsWith("\"") ? message.substring(1) : message;
  }

  /**
   * A shout's text after the speaker's name: {@code :} poses (the colon becomes a space), {@code ;}
   * poses without a space, else (a leading {@code "} dropped) {@code verb} and the quoted message.
   */
  private static String shoutText(String message, String verb) {
    String pose = poseText(message);
    if (pose != null) {
      return pose;
    }
    StringBuilder out = new StringBuilder(verb);
    Lbuf.appendSafeStr(out, spokenText(message));
    Lbuf.appendTruncating(out, "\"");
    return out.toString();
  }

  /** {@code say_shout}: the prefix (unless {@code noTag}), the name and the text. */
  private static void broadcast(
      ExecutionContext ctx, Flag flag, String prefix, boolean noTag, String name, String text) {
    Notify.rawBroadcast(ctx, flag, (noTag ? "" : prefix) + name + text);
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

  /** {@code do_pemit}, for @pemit, @npemit, @oemit, whisper and the forced forms. */
  @MushCommand(
      name = "@femit",
      perms = CommandAccess.LOCATION | CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE,
      key = PEMIT_FEMIT,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(name = "here", minLength = 1, key = PEMIT_HERE, multiple = true),
        @CommandSwitch(name = "room", minLength = 1, key = PEMIT_ROOM, multiple = true)
      })
  @MushCommand(
      name = "@fpose",
      perms = SPEAK,
      key = PEMIT_FPOSE,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switches = {
        @CommandSwitch(name = "default", minLength = 1, key = 0),
        @CommandSwitch(name = "nospace", minLength = 1, key = SAY_NOSPACE)
      })
  @MushCommand(
      name = "@fsay",
      perms = SPEAK,
      key = PEMIT_FSAY,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP)
  @MushCommand(
      name = "@oemit",
      perms = CommandAccess.LOCATION | CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE,
      key = PEMIT_OEMIT,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP)
  @MushCommand(
      name = "@pemit",
      perms = CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE,
      key = PEMIT_PEMIT,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP,
      switchTable = "PEMIT_SWITCHES")
  @MushCommand(
      name = "@npemit",
      perms = CommandAccess.NO_GUEST | CommandAccess.NO_SLAVE,
      key = PEMIT_PEMIT,
      callSequence = CallSequence.TWO_ARG | CallSequence.UNPARSE | CallSequence.NOSQUISH,
      switchTable = "PEMIT_SWITCHES")
  @MushCommand(
      name = "whisper",
      perms = SPEAK,
      key = PEMIT_WHISPER,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP)
  static void pemit(
      ExecutionContext ctx,
      MushObject player,
      Database db,
      int key,
      String recipient,
      String message) {
    boolean doContents = (key & PEMIT_CONTENTS) != 0;
    key &= ~PEMIT_CONTENTS;
    if ((key & PEMIT_LIST) != 0) {
      pemitList(ctx, player, recipient, message, doContents);
      return;
    }
    int pemitFlags = key & PEMIT_FLAGS;
    key &= ~PEMIT_FLAGS;
    if (key >= PEMIT_FSAY && key <= PEMIT_FPOSE_NS) {
      MushObject target = Matching.matchControlled(ctx, recipient);
      if (target != null) {
        forced(ctx, player, target, key, pemitFlags, message);
      }
      return;
    }

    ObjectMatching md = ObjectMatching.init(ctx, player, recipient, ObjectType.PLAYER);
    md.matchEverything(ObjectMatching.NO_OPTIONS);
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
      Notify.notify(ctx, player, Matching.NOPERM_MESSAGE);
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
        // the forced forms went to forced()
      }
    }
  }

  /** {@code do_pemit}'s forced forms: {@code target} (controlled) speaks where it is. */
  private static void forced(
      ExecutionContext ctx,
      MushObject player,
      MushObject target,
      int key,
      int pemitFlags,
      String message) {
    Database db = ctx.database();
    MushObject loc = db.get(Locations.whereIs(target));
    switch (key) {
      case PEMIT_FSAY -> {
        Notify.notify(ctx, target, "You say \"" + message + "\"");
        if (loc != null) {
          Notify.notifyExcept(
              ctx, loc, player, target, target.getName() + " says \"" + message + "\"");
        }
      }
      case PEMIT_FPOSE ->
          Notify.notifyAllFromInside(ctx, loc, player, target.getName() + " " + message);
      case PEMIT_FPOSE_NS ->
          Notify.notifyAllFromInside(ctx, loc, player, target.getName() + message);
      default -> {
        // PEMIT_FEMIT: here, and/or in the containing room
        if (loc == null) {
          return;
        }
        if ((pemitFlags & PEMIT_HERE) != 0 || pemitFlags == 0) {
          Notify.notifyAllFromInside(ctx, loc, player, message);
        }
        if ((pemitFlags & PEMIT_ROOM) != 0) {
          if (loc.getType() == ObjectType.ROOM && (pemitFlags & PEMIT_HERE) != 0) {
            return;
          }
          MushObject room = containingRoom(db, loc);
          if (room != null) {
            Notify.notifyAllFromInside(ctx, room, player, message);
          }
        }
      }
    }
  }

  private static void whisper(
      ExecutionContext ctx, MushObject player, MushObject target, String message) {
    Database db = ctx.database();
    String pose = poseText(message);
    if (pose != null) {
      whisperPose(ctx, player, target, pose);
    } else {
      String text = spokenText(message);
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
   * {@code page_check}: may {@code player} page {@code target}? It pays {@code page_cost} (guests
   * nothing); a target not connected answers with its {@code @away}, one whose page lock refuses
   * with its {@code @reject} (or {@code @away}, if it's hiding); and the target must be able to
   * page back, which only a wizard may ignore (with a warning).
   */
  private static boolean pageCheck(ExecutionContext ctx, MushObject player, MushObject target) {
    Database db = ctx.database();
    int cost = player.hasPower(Power.GUEST) ? 0 : db.config().pageCost();
    if (!Money.payFor(db, player, cost)) {
      Notify.notify(ctx, player, "You don't have enough " + db.config().moneyNamePlural() + ".");
      return false;
    }
    if (!target.hasFlag(Flag.CONNECTED)) {
      pageReturn(
          ctx,
          player,
          target,
          "Away",
          BuiltinAttributes.AWAY,
          "Sorry, " + target.getName() + " is not connected.");
      return false;
    }
    if (!ctx.couldDoit(player, target, BuiltinAttributes.LPAGE)) {
      if (AttributeAccess.canHide(db, target)
          && target.hasFlag(Flag.DARK)
          && !AttributeAccess.seeHidden(db, player)) {
        pageReturn(
            ctx,
            player,
            target,
            "Away",
            BuiltinAttributes.AWAY,
            "Sorry, " + target.getName() + " is not connected.");
      } else {
        pageReturn(
            ctx,
            player,
            target,
            "Reject",
            BuiltinAttributes.REJECT,
            "Sorry, " + target.getName() + " is not accepting pages.");
      }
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
  static void pemitList(
      ExecutionContext ctx, MushObject player, String list, String message, boolean doContents) {
    if (message.isEmpty() || list.isEmpty()) {
      return;
    }
    // PEMIT_FIX: pemit_any_object lets the list reach anything, as a single @pemit (production-
    // verified with it on: a remote thing hears, no "You cannot do that."). Guesses: a far player
    // whose page lock refuses is still skipped, and without pemit_any_object nothing changes.
    Database db = ctx.database();
    boolean anyObject =
        db.config().patchEnabled(ProductionPatch.PEMIT_FIX) && db.config().pemitAnyObject();
    for (String name : list.split(" ")) {
      if (name.isEmpty()) {
        continue;
      }
      ObjectMatching md = ObjectMatching.init(ctx, player, name, ObjectType.PLAYER);
      md.matchEverything(ObjectMatching.NO_OPTIONS);
      MushObject who = md.result();
      Reach reach = reach(ctx, player, who, true);
      if (reach == Reach.REFUSED) {
        continue;
      }
      if (who == null && !md.matchedHome()) {
        Notify.notify(
            ctx, player, md.isAmbiguous() ? "I don't know who you mean!" : "Emit to whom?");
      } else if (reach != Reach.REACHED && !anyObject) {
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

  /**
   * {@code page_return}: {@code target}'s {@code attribute} message ({@code @away}, {@code
   * @reject}, {@code @idle}), evaluated by the target with {@code player} as enactor, goes to
   * {@code player} -- and the target hears that it was sent, with the time; without one, {@code
   * dflt} (if any) goes to {@code player}.
   */
  private static void pageReturn(
      ExecutionContext ctx,
      MushObject player,
      MushObject target,
      String tag,
      AttributeDefinition attribute,
      String dflt) {
    Database db = ctx.database();
    String text = AttributeAccess.getInherited(db, target, attribute).text();
    if (!text.isEmpty()) {
      ExecutionContext frame = ctx.withFrame(target, player, List.of());
      String reply = ctx.parser().evaluate(frame, text, EvalFlags.DEFAULT).asString();
      if (!reply.isEmpty()) {
        LocalTime now = LocalTime.ofInstant(ctx.command().now(db.clock()), db.clock().getZone());
        Notify.notifyWithCause(
            ctx, player, target, tag + " message from " + target.getName() + ": " + reply);
        Notify.notifyWithCause(
            ctx,
            target,
            player,
            String.format(
                Locale.ROOT,
                "[%d:%02d] %s message sent to %s.",
                now.getHour(),
                now.getMinute(),
                tag,
                player.getName()));
      }
    } else if (dflt != null && !dflt.isEmpty()) {
      Notify.notifyWithCause(ctx, player, target, dflt);
    }
  }

  /**
   * {@code do_page}: {@code page <players>=<message>}; without a message the arguments swap (unless
   * {@code page_requires_equals}), so {@code page <message>} pages whoever was paged last ({@code
   * Lastpage}), and a bare {@code page} says who that was. The players are one name, or a list
   * split at spaces and commas; each recipient passes {@link #pageCheck} (and pays) first. {@code
   * :} and {@code ;} page poses.
   */
  @MushCommand(
      name = "page",
      perms = CommandAccess.NO_SLAVE,
      callSequence = CallSequence.TWO_ARG | CallSequence.INTERP)
  static void page(
      ExecutionContext ctx, MushObject player, Database db, String tname, String message) {
    if (message.isEmpty()) {
      if (db.config().pageRequiresEquals()) {
        Notify.notify(ctx, player, "No one to page.");
        return;
      }
      message = tname;
      tname = "";
    }
    List<MushObject> targets = new ArrayList<>();
    if (tname.isEmpty()) {
      AttributeValue last = player.getAttribute(BuiltinAttributes.LASTPAGE);
      for (String word : (last == null ? "" : last.text()).split(" ")) {
        if (word.isEmpty()) {
          continue;
        }
        int number = CNumbers.atoi(word);
        MushObject target = db.get(number);
        if (!MushObject.isGood(target) || target.getType() != ObjectType.PLAYER) {
          Notify.notify(ctx, player, "I don't recognize #" + number + ".");
          continue;
        }
        targets.add(target);
      }
    } else {
      MushObject whole = ObjectMatching.lookupPlayer(db, player, tname);
      if (whole != null) {
        targets.add(whole);
      } else {
        for (String name : tname.split("[ ,]")) {
          if (name.isEmpty()) {
            continue;
          }
          MushObject target = ObjectMatching.lookupPlayer(db, player, name);
          if (target != null) {
            targets.add(target);
          } else {
            Notify.notify(ctx, player, "I don't recognize " + name + ".");
          }
        }
      }
    }
    // filter out the disconnected and page-locked, if there's a message to send
    if (!message.isEmpty()) {
      targets.removeIf(target -> !pageCheck(ctx, player, target));
    }
    StringBuilder lastPage = new StringBuilder();
    for (MushObject target : targets) {
      if (lastPage.length() > 0) {
        Lbuf.appendTruncating(lastPage, " ");
      }
      Lbuf.appendTruncating(lastPage, Integer.toString(target.getDbRef().number()));
    }
    player.setAttribute(BuiltinAttributes.LASTPAGE, lastPage.toString());
    if (targets.isEmpty()) {
      Notify.notify(
          ctx, player, message.isEmpty() ? "You have not paged anyone." : "No one to page.");
      return;
    }
    String names;
    if (targets.size() == 1) {
      names = targets.get(0).getName();
    } else {
      StringBuilder list = new StringBuilder("(");
      for (MushObject target : targets) {
        if (list.length() > 1) {
          Lbuf.appendTruncating(list, ", ");
        }
        Lbuf.appendTruncating(list, target.getName());
      }
      Lbuf.appendTruncating(list, ")");
      names = list.toString();
    }
    boolean many = targets.size() != 1;
    String name = player.getName();
    String omessage;
    String imessage;
    if (message.isEmpty()) {
      Notify.notify(ctx, player, "You last paged " + names + ".");
      return;
    } else if (poseText(message) != null) {
      String pose = poseText(message);
      omessage = "From afar, " + (many ? "to " + names + ": " : "") + name + pose;
      imessage = "Long distance to " + names + ": " + name + pose;
    } else {
      String text = spokenText(message);
      omessage = (many ? "To " + names + ", " : "") + name + " pages: " + text;
      imessage = "You paged " + names + " with '" + text + "'.";
    }
    omessage = Lbuf.cap(omessage);
    for (MushObject target : targets) {
      Notify.notifyWithCause(ctx, target, player, omessage);
      pageReturn(ctx, player, target, "Idle", BuiltinAttributes.IDLE, null);
    }
    Notify.notify(ctx, player, Lbuf.cap(imessage));
  }
}
