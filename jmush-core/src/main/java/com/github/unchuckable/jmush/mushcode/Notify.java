package com.github.unchuckable.jmush.mushcode;

import com.github.unchuckable.jmush.clib.CLocale;
import com.github.unchuckable.jmush.clib.CNumbers;
import com.github.unchuckable.jmush.clib.WildcardMatcher;
import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.AttributeDefinition;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * {@code game.c}'s message delivery: {@code notify_check} and the {@code notify*} macros built on
 * it. A message to an object goes to its connections ({@code raw_notify}, here {@link
 * CommandState#notify}), to its owner if it's a PUPPET elsewhere, and -- by the key's forwarding
 * bits -- on to its contents, neighbors, container, forward list and audible exits, with
 * {@code @prefix}/{@code @filter} (and their {@code In} forms) evaluated on the way. Exits hear
 * nothing. A NOSPOOF target sees who sent it.
 *
 * <p>A heard message also <em>triggers</em>: past the target's USE lock, an {@code @listen} match
 * queues {@code @ahear} (or {@code @amhear} for its own message) and {@code @aahear}, with what the
 * wildcards matched as {@code %0}-{@code %9}, and a MONITOR object's {@code ^}-patterns are matched
 * ({@link CommandPatterns}).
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

  /** {@code add_prefix}'s default for a message heard through an audible exit. */
  private static final String DISTANCE_PREFIX = "From a distance,";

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

  /**
   * {@code raw_broadcast(flag, msg)}: {@code msg} to every connected player with {@code flag}
   * (everyone for {@code null}) -- straight to their connections: no puppets, NOSPOOF, forwarding
   * or listening. Lowest dbref first (C goes by connection; only the order between different
   * players differs, which no one can see).
   */
  public static void rawBroadcast(ExecutionContext ctx, Flag flag, String msg) {
    if (msg == null || msg.isEmpty()) {
      return;
    }
    Database db = ctx.database();
    List<MushObject> players = new ArrayList<>(db.connectedPlayers());
    players.sort(Comparator.comparingInt(p -> p.getDbRef().number()));
    for (MushObject p : players) {
      if (flag == null || p.hasFlag(flag)) {
        ctx.command().broadcast(p.getDbRef(), msg);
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

  /**
   * {@code notify_check}'s deliveries, in C's order: the target itself (and a puppet's owner), its
   * forward list, its audible exits, its location's audible exits, its contents, its neighbors and
   * its location.
   */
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
        toPlayer(state, target, msgNs, key);
      }
      if (!db.config().playerListen()) {
        checkListens = false;
      }
    } else if (msgNs != null && state.pipesFor(target.getDbRef())) {
      // in a pipe a piping thing gets raw_notify too (anything else isn't connected)
      rawNotify(state, target, msgNs);
    }
    boolean hasNeighbors = type.hasLocation();
    DbRef targetLocRef = Locations.whereIs(target);
    MushObject targetLoc = db.get(targetLocRef);
    boolean isAudible = target.hasFlag(Flag.AUDIBLE);

    if ((key & ME) != 0) {
      toPuppetOwner(db, state, target, targetLocRef, msgNs, key);
    }

    String[] listenArgs = null;
    if (checkListens && (key & (ME | INV_L)) != 0) {
      String listen = AttributeAccess.get(target, BuiltinAttributes.LISTEN).text();
      if (!listen.isEmpty()) {
        listenArgs = WildcardMatcher.capture(listen, msg, LISTEN_ARGS);
      }
    }
    boolean passListen = listenArgs != null;
    boolean forMe = (key & ME) != 0;
    boolean passUseLock =
        forMe
            && checkListens
            && sender != null
            && (passListen || target.hasFlag(Flag.MONITOR))
            && Locks.couldDoit(ctx, sender, target, BuiltinAttributes.LUSE);
    if (forMe && passListen && passUseLock) {
      List<String> args = trimTrailingEmpty(listenArgs);
      Verbs.didIt(ctx, sender, target)
          .action(sender != target ? BuiltinAttributes.AHEAR : BuiltinAttributes.AMHEAR)
          .args(args)
          .perform();
      Verbs.didIt(ctx, sender, target).action(BuiltinAttributes.AAHEAR).args(args).perform();
    }
    if (forMe && passUseLock && sender != target && target.hasFlag(Flag.MONITOR)) {
      CommandPatterns.match(ctx, target, sender, CommandPatterns.LISTEN, msg, msg, false);
    }

    if ((key & FWDLIST) != 0 && isAudible) {
      toForwardList(ctx, db, target, sender, msg);
    }
    if ((key & INV_EXITS) != 0) {
      toOwnExits(ctx, db, target, sender, msg);
    }
    if (hasNeighbors && ((key & NBR_EXITS) != 0 || ((key & NBR_EXITS_A) != 0 && isAudible))) {
      toLocationExits(ctx, db, target, targetLoc, sender, msg, key);
    }

    if (target.hasFlag(Flag.BOUNCE)) {
      passListen = true;
    }

    if ((key & INV) != 0
        || ((key & INV_L) != 0
            && passListen
            && checkFilter(ctx, target, sender, BuiltinAttributes.INFILTER, msg))) {
      toContents(ctx, db, target, sender, msg, key);
    }
    if (hasNeighbors
        && ((key & NBR) != 0
            || ((key & NBR_A) != 0
                && isAudible
                && checkFilter(ctx, target, sender, BuiltinAttributes.FILTER, msg)))) {
      toNeighbors(ctx, db, target, targetLoc, sender, msg, key);
    }
    if (hasNeighbors
        && ((key & LOC) != 0
            || ((key & LOC_A) != 0
                && isAudible
                && checkFilter(ctx, target, sender, BuiltinAttributes.FILTER, msg)))) {
      String buff = (key & S_INSIDE) != 0 ? prefixFrom(ctx, target, sender, msg) : msg;
      notifyCheck(ctx, targetLoc, sender, buff, ME | F_UP | S_INSIDE);
    }
  }

  /** {@code raw_notify}, or {@code raw_notify_html} for an HTML message, to a player. */
  private static void toPlayer(CommandState state, MushObject target, String msgNs, int key) {
    if ((key & HTML) == 0) {
      rawNotify(state, target, target.hasFlag(Flag.HTML) ? Html.escape(msgNs) : msgNs);
    } else if (target.hasFlag(Flag.HTML) && !msgNs.isEmpty()) {
      // raw_notify_html: no HTML at a non-HTML player, and no line ending
      state.notifyHtml(target.getDbRef(), msgNs);
    }
  }

  /** A PUPPET's owner hears it too: always with {@link #PUP_ALWAYS}, else if it's elsewhere. */
  private static void toPuppetOwner(
      Database db,
      CommandState state,
      MushObject target,
      DbRef targetLocRef,
      String msgNs,
      int key) {
    if (!target.hasFlag(Flag.PUPPET)) {
      return;
    }
    MushObject owner = db.get(target.getOwner());
    if (owner != null
        && owner != target
        && ((key & PUP_ALWAYS) != 0
            || (!targetLocRef.equals(owner.getLocation())
                && !targetLocRef.equals(owner.getDbRef())))) {
      rawNotify(state, owner, target.getName() + "> " + msgNs);
    }
  }

  private static final int LISTEN_ARGS = 10;

  /**
   * {@code did_it}'s {@code nargs} after an {@code @listen} match: up to the last non-empty one.
   */
  private static List<String> trimTrailingEmpty(String[] args) {
    int count = args.length;
    while (count > 0 && (args[count - 1] == null || args[count - 1].isEmpty())) {
      count--;
    }
    return Arrays.asList(args).subList(0, count);
  }

  /**
   * On to the objects {@code @forwardlist} names ({@code H_Fwdlist}: C sets HAS_FWDLIST when the
   * attribute is set; jmush looks at it), if the message passes the target's {@code @filter}.
   */
  private static void toForwardList(
      ExecutionContext ctx, Database db, MushObject target, MushObject sender, String msg) {
    String list = AttributeAccess.get(target, BuiltinAttributes.FORWARDLIST).text();
    if (list.isEmpty() || !checkFilter(ctx, target, sender, BuiltinAttributes.FILTER, msg)) {
      return;
    }
    String buff = prefixFrom(ctx, target, sender, msg);
    for (MushObject recipient : forwardList(db, list)) {
      if (MushObject.isGood(recipient) && recipient != target) {
        notifyCheck(ctx, recipient, sender, buff, ME | F_UP | F_CONTENTS | S_INSIDE);
      }
    }
  }

  /** Through the target's own audible exits, to where they lead. */
  private static void toOwnExits(
      ExecutionContext ctx, Database db, MushObject target, MushObject sender, String msg) {
    for (MushObject exit : Locations.exits(db, target)) {
      MushObject recipient = db.get(exit.getLocation());
      if (exit.hasFlag(Flag.AUDIBLE)
          && recipient != target
          && checkFilter(ctx, exit, sender, BuiltinAttributes.FILTER, msg)) {
        String buff = addPrefix(ctx, exit, target, BuiltinAttributes.PREFIX, msg, DISTANCE_PREFIX);
        notifyCheck(ctx, recipient, sender, buff, ME | F_UP | F_CONTENTS | S_INSIDE);
      }
    }
  }

  /** Through the audible exits of the target's location, to where they lead. */
  private static void toLocationExits(
      ExecutionContext ctx,
      Database db,
      MushObject target,
      MushObject targetLoc,
      MushObject sender,
      String msg,
      int key) {
    String buff = (key & S_INSIDE) != 0 ? prefixFrom(ctx, target, sender, msg) : msg;
    MushObject location = db.get(target.getLocation());
    if (!MushObject.isGood(location)) {
      return;
    }
    for (MushObject exit : Locations.exits(db, location)) {
      MushObject recipient = db.get(exit.getLocation());
      if (MushObject.isGood(recipient)
          && exit.hasFlag(Flag.AUDIBLE)
          && recipient != targetLoc
          && recipient != target
          && checkFilter(ctx, exit, sender, BuiltinAttributes.FILTER, msg)) {
        String tbuff =
            addPrefix(ctx, exit, target, BuiltinAttributes.PREFIX, buff, DISTANCE_PREFIX);
        notifyCheck(ctx, recipient, sender, tbuff, ME | F_UP | F_CONTENTS | S_INSIDE);
      }
    }
  }

  /** On to the target's contents, with its {@code @inprefix} if the sender is outside. */
  private static void toContents(
      ExecutionContext ctx,
      Database db,
      MushObject target,
      MushObject sender,
      String msg,
      int key) {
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

  /** On to the target's neighbors, with its {@code @prefix} if the sender is inside. */
  private static void toNeighbors(
      ExecutionContext ctx,
      Database db,
      MushObject target,
      MushObject targetLoc,
      MushObject sender,
      String msg,
      int key) {
    // C builds the "From <name>," default here but passes "" (kept)
    String buff =
        (key & S_INSIDE) != 0
            ? addPrefix(ctx, target, sender, BuiltinAttributes.PREFIX, msg, "")
            : msg;
    if (!MushObject.isGood(targetLoc)) {
      return;
    }
    for (MushObject obj : Locations.contents(db, targetLoc)) {
      if (obj != target && obj != targetLoc) {
        notifyCheck(ctx, obj, sender, buff, ME | F_DOWN | S_OUTSIDE);
      }
    }
  }

  /**
   * {@code raw_notify(target, msg)}: straight to {@code target}'s connections, nothing forwarded.
   */
  public static void raw(ExecutionContext ctx, MushObject target, String msg) {
    rawNotify(ctx.command(), target, msg);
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
    String head = evaluatedPrefix(ctx, object, player, prefix);
    return withHead(head != null ? head : dflt, msg);
  }

  /**
   * {@link #addPrefix} with {@code target}'s {@code @prefix} and {@code dflt_from_msg}'s default,
   * built only when the attribute is empty.
   */
  private static String prefixFrom(
      ExecutionContext ctx, MushObject target, MushObject sender, String msg) {
    String head = evaluatedPrefix(ctx, target, sender, BuiltinAttributes.PREFIX);
    return withHead(head != null ? head : fromMessage(sender, target), msg);
  }

  /**
   * {@code object}'s {@code prefix} attribute evaluated as {@link #addPrefix} does; null if empty.
   */
  private static String evaluatedPrefix(
      ExecutionContext ctx, MushObject object, MushObject player, AttributeDefinition prefix) {
    String text = AttributeAccess.getInherited(ctx.database(), object, prefix).text();
    return text.isEmpty() ? null : evaluate(ctx, object, player, text);
  }

  /** {@code head}, a space if it's non-empty, then {@code msg} (cut at an LBUF). */
  private static String withHead(String head, String msg) {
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
      return ctx.parser().evaluate(frame, text, EvalFlags.FIGNORE).asString();
    } finally {
      ctx.command().restoreRegisters(saved);
    }
  }

  /**
   * {@code fwdlist_get}: the objects the {@code @forwardlist} text {@code list} names, as {@code
   * #n} words. C parses the list when it's set (refusing objects the setter may not forward to) and
   * keeps the result; jmush parses it here and takes the good objects.
   */
  public static List<MushObject> forwardList(Database db, String list) {
    List<MushObject> result = new ArrayList<>();
    int i = CLocale.skipSpace(list, 0);
    while (i < list.length()) {
      int start = i;
      i = CLocale.skipNonSpace(list, start);
      if (start + 1 < i && list.charAt(start) == '#') {
        int number = CNumbers.parseDbref(list, start + 1, i);
        MushObject object = number < 0 ? null : db.get(number);
        if (MushObject.isGood(object)) {
          result.add(object);
        }
      }
      i = CLocale.skipSpace(list, i);
    }
    return result;
  }

  /** What a command that needs a connection says in a request ({@link #refusedInRequest}). */
  public static final String NEEDS_CONNECTION = "Sorry, that needs a connection.";

  /**
   * For commands that act on the player's connections ({@code @doing}, {@code @program}): in a
   * request's context (the HTTP API) tells {@code player} so and returns true.
   */
  public static boolean refusedInRequest(ExecutionContext ctx, MushObject player) {
    if (ctx.command().request() == null) {
      return false;
    }
    notify(ctx, player, NEEDS_CONNECTION);
    return true;
  }
}
