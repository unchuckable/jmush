package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.CLocale;
import com.github.unchuckable.jmush.model.CNumbers;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import java.util.List;

/**
 * {@code game.c}'s message delivery: {@code notify_check} and the {@code notify*} macros built on
 * it. A message to an object goes to its connections ({@code raw_notify}, here {@link
 * CommandState#notify}), to its owner if it's a PUPPET elsewhere, and -- by the key's forwarding
 * bits -- on to its contents, neighbors, container, forward list and audible exits, with
 * {@code @prefix}/{@code @filter} (and their {@code In} forms) evaluated on the way. Exits hear
 * nothing. A NOSPOOF target sees who sent it.
 *
 * <p>Not yet: what a heard message <em>triggers</em> -- {@code @ahear}/{@code @amhear}/{@code
 * @aahear} after an {@code @listen} match and {@code ^}-patterns on MONITOR objects -- since that
 * queues commands, and there is no queue yet. The {@code @listen} match itself is made, as it
 * decides whether a listening object relays the message to its contents.
 */
public final class Notify {

  /** {@code MSG_PUP_ALWAYS}: a puppet's owner hears it even in the same room. */
  public static final int PUP_ALWAYS = 1;

  /** {@code MSG_INV}: on to the target's contents. */
  public static final int INV = 2;

  /** {@code MSG_INV_L}: on to the contents if the message passes the target's {@code @listen}. */
  public static final int INV_L = 4;

  /** {@code MSG_INV_EXITS}: through the target's audible exits. */
  public static final int INV_EXITS = 8;

  /** {@code MSG_NBR}: on to the target's neighbors. */
  public static final int NBR = 16;

  /** {@code MSG_NBR_A}: on to the neighbors if the target is AUDIBLE. */
  public static final int NBR_A = 32;

  /** {@code MSG_NBR_EXITS}: through the audible exits of the target's location. */
  public static final int NBR_EXITS = 64;

  /** {@code MSG_NBR_EXITS_A}: the same, if the target is AUDIBLE. */
  public static final int NBR_EXITS_A = 128;

  /** {@code MSG_LOC}: on to the target's location. */
  public static final int LOC = 256;

  /** {@code MSG_LOC_A}: on to the location if the target is AUDIBLE. */
  public static final int LOC_A = 512;

  /** {@code MSG_FWDLIST}: on to the target's {@code @forwardlist}, if it is AUDIBLE. */
  public static final int FWDLIST = 1024;

  /** {@code MSG_ME}: to the target itself. */
  public static final int ME = 2048;

  /** {@code MSG_S_INSIDE}: the sender is inside the target. */
  public static final int S_INSIDE = 4096;

  /** {@code MSG_S_OUTSIDE}: the sender is outside the target. */
  public static final int S_OUTSIDE = 8192;

  /** {@code MSG_HTML}: an HTML message (Pueblo). */
  public static final int HTML = 16384;

  public static final int ME_ALL = ME | INV_EXITS | FWDLIST;
  public static final int F_CONTENTS = INV;
  public static final int F_UP = NBR_A | LOC_A;
  public static final int F_DOWN = INV_L;

  private Notify() {
    // static helpers, do not instantiate
  }

  /** {@code notify(p, m)}: to {@code target}, from itself. */
  public static void notify(ExecutionContext ctx, MushObject target, String msg) {
    notifyCheck(ctx, target, target, msg, PUP_ALWAYS | ME_ALL | F_DOWN);
  }

  /** {@code notify_quiet(p, m)}: to {@code target} only, nothing forwarded. */
  public static void notifyQuiet(ExecutionContext ctx, MushObject target, String msg) {
    notifyCheck(ctx, target, target, msg, PUP_ALWAYS | ME);
  }

  /** {@code notify_with_cause(p, c, m)}. */
  public static void notifyWithCause(
      ExecutionContext ctx, MushObject target, MushObject cause, String msg) {
    notifyCheck(ctx, target, cause, msg, PUP_ALWAYS | ME_ALL | F_DOWN);
  }

  /** {@code notify_all_from_inside(p, c, m)}: to everything in {@code loc}, and {@code loc}. */
  public static void notifyAllFromInside(
      ExecutionContext ctx, MushObject loc, MushObject cause, String msg) {
    notifyCheck(ctx, loc, cause, msg, ME_ALL | NBR_EXITS_A | F_UP | F_CONTENTS | S_INSIDE);
  }

  /** {@code notify_except(loc, player, exception, msg)}: {@code loc} and its contents but one. */
  public static void notifyExcept(
      ExecutionContext ctx, MushObject loc, MushObject player, MushObject exception, String msg) {
    notifyExcept2(ctx, loc, player, exception, exception, msg);
  }

  /** {@code notify_except2}: {@code loc} and its contents but two. */
  public static void notifyExcept2(
      ExecutionContext ctx,
      MushObject loc,
      MushObject player,
      MushObject exc1,
      MushObject exc2,
      String msg) {
    if (!MushObject.isGood(loc)) {
      return;
    }
    if (loc != exc1 && loc != exc2) {
      notifyCheck(ctx, loc, player, msg, ME_ALL | F_UP | S_INSIDE | NBR_EXITS_A);
    }
    for (MushObject first : Locations.contents(ctx.database(), loc)) {
      if (first != exc1 && first != exc2) {
        notifyCheck(ctx, first, player, msg, ME | F_DOWN | S_OUTSIDE);
      }
    }
  }

  /** {@code notify_check}: see the class description. */
  public static void notifyCheck(
      ExecutionContext ctx, MushObject target, MushObject sender, String msg, int key) {
    if (!MushObject.isGood(target) || msg == null || msg.isEmpty()) {
      return;
    }
    Database db = ctx.database();
    CommandState state = ctx.command();
    if (!state.enterNotify(db.config().notifyRecursionLimit())) {
      return;
    }
    try {
      deliver(ctx, db, state, target, sender, msg, key);
    } finally {
      state.exitNotify();
    }
  }

  private static void deliver(
      ExecutionContext ctx,
      Database db,
      CommandState state,
      MushObject target,
      MushObject sender,
      String msg,
      int key) {
    String msgNs = (key & ME) != 0 ? nospoof(db, state, target, sender, msg) : null;
    ObjectType type = target.getType();
    if (type != ObjectType.PLAYER && type != ObjectType.THING && type != ObjectType.ROOM) {
      return;
    }
    boolean checkListens = !target.hasFlag(Flag.HALTED);
    if (type == ObjectType.PLAYER) {
      if ((key & ME) != 0) {
        if ((key & HTML) == 0) {
          rawNotify(state, target, target.hasFlag(Flag.HTML) ? htmlEscape(msgNs) : msgNs);
        } else if (target.hasFlag(Flag.HTML) && !msgNs.isEmpty()) {
          // raw_notify_html: no HTML at a non-HTML player, and no line ending
          state.notifyHtml(target.getDbRef(), msgNs);
        }
      }
      if (!db.config().playerListen()) {
        checkListens = false;
      }
    }
    boolean hasNeighbors = type.hasLocation();
    DbRef targetLocRef = Locations.whereIs(target);
    MushObject targetLoc = db.get(targetLocRef);
    boolean isAudible = target.hasFlag(Flag.AUDIBLE);

    MushObject owner = db.get(target.getOwner());
    if ((key & ME) != 0
        && target.hasFlag(Flag.PUPPET)
        && owner != target
        && ((key & PUP_ALWAYS) != 0
            || (owner != null
                && !targetLocRef.equals(owner.getLocation())
                && !targetLocRef.equals(owner.getDbRef())))) {
      if (owner != null) {
        rawNotify(state, owner, target.getName() + "> " + msgNs);
      }
    }

    boolean passListen = false;
    if (checkListens && (key & (ME | INV_L)) != 0) {
      String listen = AttributeAccess.get(target, BuiltinAttributes.LISTEN).text();
      if (!listen.isEmpty() && WildcardMatcher.matches(listen, msg)) {
        passListen = true;
      }
    }
    // the USE lock decides whether @ahear and ^-listens fire -- not modeled yet (no queue), and
    // evaluating it has no other effect, so it's skipped

    if ((key & FWDLIST) != 0
        && isAudible
        && hasForwardList(target)
        && checkFilter(ctx, target, sender, BuiltinAttributes.FILTER, msg)) {
      String buff =
          addPrefix(
              ctx, target, sender, BuiltinAttributes.PREFIX, msg, fromMessage(sender, target));
      for (MushObject recipient : forwardList(db, target)) {
        if (MushObject.isGood(recipient) && recipient != target) {
          notifyCheck(ctx, recipient, sender, buff, ME | F_UP | F_CONTENTS | S_INSIDE);
        }
      }
    }

    if ((key & INV_EXITS) != 0) {
      for (MushObject exit : Locations.exits(db, target)) {
        MushObject recipient = db.get(exit.getLocation());
        if (exit.hasFlag(Flag.AUDIBLE)
            && recipient != target
            && checkFilter(ctx, exit, sender, BuiltinAttributes.FILTER, msg)) {
          String buff =
              addPrefix(ctx, exit, target, BuiltinAttributes.PREFIX, msg, "From a distance,");
          notifyCheck(ctx, recipient, sender, buff, ME | F_UP | F_CONTENTS | S_INSIDE);
        }
      }
    }

    if (hasNeighbors && ((key & NBR_EXITS) != 0 || ((key & NBR_EXITS_A) != 0 && isAudible))) {
      String buff =
          (key & S_INSIDE) != 0
              ? addPrefix(
                  ctx, target, sender, BuiltinAttributes.PREFIX, msg, fromMessage(sender, target))
              : msg;
      MushObject location = db.get(target.getLocation());
      if (MushObject.isGood(location)) {
        for (MushObject exit : Locations.exits(db, location)) {
          MushObject recipient = db.get(exit.getLocation());
          if (MushObject.isGood(recipient)
              && exit.hasFlag(Flag.AUDIBLE)
              && recipient != targetLoc
              && recipient != target
              && checkFilter(ctx, exit, sender, BuiltinAttributes.FILTER, msg)) {
            String tbuff =
                addPrefix(ctx, exit, target, BuiltinAttributes.PREFIX, buff, "From a distance,");
            notifyCheck(ctx, recipient, sender, tbuff, ME | F_UP | F_CONTENTS | S_INSIDE);
          }
        }
      }
    }

    if (target.hasFlag(Flag.BOUNCE)) {
      passListen = true;
    }

    if ((key & INV) != 0
        || ((key & INV_L) != 0
            && passListen
            && checkFilter(ctx, target, sender, BuiltinAttributes.INFILTER, msg))) {
      String buff =
          (key & S_OUTSIDE) != 0
              ? addPrefix(ctx, target, sender, BuiltinAttributes.INPREFIX, msg, "")
              : msg;
      for (MushObject obj : Locations.contents(db, target)) {
        if (obj != target) {
          notifyCheck(ctx, obj, sender, buff, ME | F_DOWN | S_OUTSIDE | (key & HTML));
        }
      }
    }

    if (hasNeighbors
        && ((key & NBR) != 0
            || ((key & NBR_A) != 0
                && isAudible
                && checkFilter(ctx, target, sender, BuiltinAttributes.FILTER, msg)))) {
      // C builds the "From <name>," default here but passes "" (kept)
      String buff =
          (key & S_INSIDE) != 0
              ? addPrefix(ctx, target, sender, BuiltinAttributes.PREFIX, msg, "")
              : msg;
      if (MushObject.isGood(targetLoc)) {
        for (MushObject obj : Locations.contents(db, targetLoc)) {
          if (obj != target && obj != targetLoc) {
            notifyCheck(ctx, obj, sender, buff, ME | F_DOWN | S_OUTSIDE);
          }
        }
      }
    }

    if (hasNeighbors
        && ((key & LOC) != 0
            || ((key & LOC_A) != 0
                && isAudible
                && checkFilter(ctx, target, sender, BuiltinAttributes.FILTER, msg)))) {
      String buff =
          (key & S_INSIDE) != 0
              ? addPrefix(
                  ctx, target, sender, BuiltinAttributes.PREFIX, msg, fromMessage(sender, target))
              : msg;
      notifyCheck(ctx, targetLoc, sender, buff, ME | F_UP | S_INSIDE);
    }
  }

  /** {@code raw_notify}: what {@code target}'s connections receive. */
  private static void rawNotify(CommandState state, MushObject target, String message) {
    state.notify(target.getDbRef(), message);
  }

  /**
   * The message as a NOSPOOF target sees it: {@code [Sender(#n){Owner}<-(#enactor)] message},
   * unless the target is the sender, the command's enactor or its player.
   */
  private static String nospoof(
      Database db, CommandState state, MushObject target, MushObject sender, String msg) {
    if (!target.hasFlag(Flag.NOSPOOF)
        || target == sender
        || target.getDbRef().equals(state.currentEnactor())
        || target.getDbRef().equals(state.currentPlayer())) {
      return msg;
    }
    StringBuilder out = new StringBuilder(msg.length() + 40);
    out.append('[').append(sender.getName()).append("(#").append(sender.getDbRef().number());
    out.append(')');
    if (!sender.getDbRef().equals(sender.getOwner())) {
      MushObject owner = db.get(sender.getOwner());
      out.append('{').append(owner == null ? "" : owner.getName()).append('}');
    }
    if (!sender.getDbRef().equals(state.currentEnactor())) {
      out.append("<-(#").append(state.currentEnactor().number()).append(')');
    }
    out.append("] ");
    Lbuf.appendSafeStr(out, msg);
    return out.toString();
  }

  /** {@code dflt_from_msg}: {@code From <container>,}. */
  private static String fromMessage(MushObject sender, MushObject sendLoc) {
    MushObject named = MushObject.isGood(sendLoc) ? sendLoc : sender;
    return "From " + named.getName() + ",";
  }

  /**
   * {@code add_prefix}: {@code object}'s {@code prefix} attribute (inherited) evaluated as {@code
   * object} for {@code player}, registers kept -- else {@code dflt} -- then a space if that's
   * non-empty, then {@code msg}.
   */
  private static String addPrefix(
      ExecutionContext ctx,
      MushObject object,
      MushObject player,
      AttributeDefinition prefix,
      String msg,
      String dflt) {
    String text = AttributeAccess.getInherited(ctx.database(), object, prefix).text();
    String head = text.isEmpty() ? dflt : evaluate(ctx, object, player, text);
    StringBuilder out = new StringBuilder(head.length() + 1 + msg.length());
    out.append(head);
    if (!head.isEmpty()) {
      out.append(' ');
    }
    Lbuf.appendSafeStr(out, msg);
    return out.toString();
  }

  /**
   * {@code check_filter}: false if {@code msg} matches one of the comma-separated wildcard patterns
   * {@code object}'s {@code filter} attribute evaluates to.
   */
  private static boolean checkFilter(
      ExecutionContext ctx,
      MushObject object,
      MushObject player,
      AttributeDefinition filter,
      String msg) {
    String text = AttributeAccess.getInherited(ctx.database(), object, filter).text();
    if (text.isEmpty()) {
      return true;
    }
    String patterns = evaluate(ctx, object, player, text);
    ParseTo cursor = new ParseTo(patterns, ctx.database().config().spaceCompress());
    do {
      String pattern = cursor.next(',', ParseTo.STRIP);
      if (WildcardMatcher.matches(pattern, msg)) {
        return false;
      }
    } while (!cursor.done());
    return true;
  }

  /** {@code exec(..., object, player, EV_FIGNORE | EV_EVAL | EV_TOP, ...)} with registers kept. */
  private static String evaluate(
      ExecutionContext ctx, MushObject object, MushObject player, String text) {
    CommandState.RegisterSnapshot saved = ctx.command().saveRegisters();
    try {
      ExecutionContext frame = ctx.withFrame(object, player, List.of());
      return ctx.parser().parseCached(text, EvalFlags.FIGNORE).evaluateExpression(frame).asString();
    } finally {
      ctx.command().restoreRegisters(saved);
    }
  }

  /** {@code H_Fwdlist}: C sets HAS_FWDLIST when the attribute is set; jmush looks at it. */
  private static boolean hasForwardList(MushObject target) {
    return !AttributeAccess.get(target, BuiltinAttributes.FORWARDLIST).text().isEmpty();
  }

  /**
   * {@code fwdlist_get}: the objects {@code @forwardlist} names, as {@code #n} words. C parses the
   * list when it's set (refusing objects the setter may not forward to) and keeps the result; jmush
   * parses it here and takes the good objects.
   */
  private static List<MushObject> forwardList(Database db, MushObject target) {
    String list = AttributeAccess.get(target, BuiltinAttributes.FORWARDLIST).text();
    java.util.ArrayList<MushObject> result = new java.util.ArrayList<>();
    int i = 0;
    int n = list.length();
    while (i < n) {
      while (i < n && CLocale.isSpace(list.charAt(i))) {
        i++;
      }
      int start = i;
      while (i < n && !CLocale.isSpace(list.charAt(i))) {
        i++;
      }
      if (start + 1 < i && list.charAt(start) == '#') {
        int number = CNumbers.parseDbref(list, start + 1, i);
        MushObject object = number < 0 ? null : db.get(number);
        if (MushObject.isGood(object)) {
          result.add(object);
        }
      }
    }
    return result;
  }

  /** {@code html_escape}: for a player with the HTML flag. */
  private static String htmlEscape(String msg) {
    StringBuilder out = new StringBuilder(msg.length());
    for (int i = 0; i < msg.length(); i++) {
      char c = msg.charAt(i);
      switch (c) {
        case '<' -> out.append("&lt;");
        case '>' -> out.append("&gt;");
        case '&' -> out.append("&amp;");
        case '"' -> out.append("&quot;");
        default -> out.append(c);
      }
    }
    return out.toString();
  }
}
