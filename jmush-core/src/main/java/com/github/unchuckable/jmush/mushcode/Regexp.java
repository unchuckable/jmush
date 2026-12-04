package com.github.unchuckable.jmush.mushcode;

import java.util.Arrays;

/**
 * Henry Spencer's V8 {@code regexp(3)}, as TinyMUSH 3.0 ships it in {@code regexp.c} -- the engine
 * behind {@code regmatch()}/{@code regparse()} (and later {@code $}-commands on {@code AF_REGEXP}
 * attributes). A line-for-line port rather than a translation to {@link java.util.regex}, whose
 * syntax differs in ways softcode sees: here a backslash only ever quotes the next character
 * (backslash-d is a literal {@code d}), an opening brace is literal, there are at most nine groups,
 * matching is case-sensitive and character-wise, and errors have C's texts ({@code nested *?+},
 * {@code *+ operand could be empty}, ...).
 *
 * <p>{@link #compile} emits C's bytecode into a {@code char} array: nodes of an opcode and a
 * two-byte relative "next" offset, {@code EXACTLY}/{@code ANYOF}/{@code ANYBUT} followed by a
 * NUL-terminated operand. Simple operands of {@code *}/{@code +} become {@code STAR}/{@code PLUS}
 * nodes, complex ones loops of {@code BRANCH} and {@code BACK} nodes; {@link #exec} is C's
 * backtracking {@code regmatch}, with C's recursion kept on an explicit stack, and the same
 * start-character, anchoring and must-appear shortcuts. The program holds {@code char}s rather than
 * C's bytes, so a character outside Latin-1 is itself (C's bytes are all below {@code 0x100}, where
 * the two agree) rather than being cut to its low byte -- which could turn it into the terminating
 * NUL.
 *
 * <p>The end of a string is C's terminating NUL: reading past it gives {@code 0}.
 *
 * <p>Like C's, some patterns take exponential time ({@code (a|aa)*[bc]} against a few dozen {@code
 * a}s); in C a single {@code regmatch()} can freeze the whole game. Here one {@link #exec} gives up
 * after a {@link #STEP_BUDGET budget} of steps and reports no match -- a deliberate divergence
 * (DESIGN.md), far beyond what any of the recorded random patterns need.
 */
public final class Regexp {

  /** C's {@code NSUBEXP}: the whole match plus groups 1 to 9. */
  public static final int NSUBEXP = 10;

  /**
   * How many matcher steps (nodes visited, characters scanned by a repeat, backtracks) one {@link
   * #exec} may take before it gives up with no match -- plus {@link #STEPS_PER_CHARACTER} for each
   * character of the subject, so that a linear match is never cut short however long its subject.
   */
  public static final int STEP_BUDGET = 1_000_000;

  /** See {@link #STEP_BUDGET}. */
  public static final int STEPS_PER_CHARACTER = 16;

  private static final int MAGIC = 0234;

  // opcodes (regexp.c's #defines)
  private static final int END = 0;
  private static final int BOL = 1;
  private static final int EOL = 2;
  private static final int ANY = 3;
  private static final int ANYOF = 4;
  private static final int ANYBUT = 5;
  private static final int BRANCH = 6;
  private static final int BACK = 7;
  private static final int EXACTLY = 8;
  private static final int NOTHING = 9;
  private static final int STAR = 10;
  private static final int PLUS = 11;
  private static final int OPEN = 20;
  private static final int CLOSE = 30;

  // flags passed up and down the compiler
  private static final int HASWIDTH = 01;
  private static final int SIMPLE = 02;
  private static final int SPSTART = 04;
  private static final int WORST = 0;

  private static final String META = "^$.[()|?+*\\";

  /** A {@code regcomp} failure; the message is C's {@code regexp_errbuf} text. */
  public static final class RegexpException extends Exception {
    private static final long serialVersionUID = 1L;

    RegexpException(String message) {
      super(message, null, false, false);
    }
  }

  private final char[] program;
  private final int regstart; // 0 if none
  private final boolean reganch;
  private final int regmust; // operand index into program, -1 if none
  private final int regmlen;

  private Regexp(char[] program, int regstart, boolean reganch, int regmust, int regmlen) {
    this.program = program;
    this.regstart = regstart;
    this.reganch = reganch;
    this.regmust = regmust;
    this.regmlen = regmlen;
  }

  // --- regcomp ---

  /** {@code regcomp}: compiles {@code exp}, or throws with C's error message. */
  public static Regexp compile(String exp) throws RegexpException {
    Compiler c = new Compiler(exp);
    c.regc(MAGIC);
    int[] flags = new int[1];
    c.reg(false, flags);
    if (c.size >= 32767) {
      throw new RegexpException("regexp too big");
    }
    char[] program = Arrays.copyOf(c.code, c.size);

    int regstart = 0;
    boolean reganch = false;
    int regmust = -1;
    int regmlen = 0;
    int scan = 1; // first BRANCH
    if (op(program, next(program, scan)) == END) { // only one top-level choice
      scan = operand(scan);
      if (op(program, scan) == EXACTLY) {
        regstart = program[operand(scan)];
      } else if (op(program, scan) == BOL) {
        reganch = true;
      }
      if ((flags[0] & SPSTART) != 0) {
        int len = 0;
        for (; scan >= 0; scan = next(program, scan)) {
          if (op(program, scan) == EXACTLY && strlen(program, operand(scan)) >= len) {
            regmust = operand(scan);
            len = strlen(program, operand(scan));
          }
        }
        regmlen = len;
      }
    }
    return new Regexp(program, regstart, reganch, regmust, regmlen);
  }

  private static final class Compiler {
    private final String exp;
    private int regparse; // input-scan index
    private int regnpar = 1;
    private char[] code = new char[64];
    private int size;

    Compiler(String exp) {
      this.exp = exp;
    }

    /** The pattern character at {@code i}, {@code 0} at and past the end (C's NUL). */
    private int at(int i) {
      return i < exp.length() ? exp.charAt(i) : 0;
    }

    private int reg(boolean paren, int[] flagp) throws RegexpException {
      int ret;
      int parno = 0;
      int[] flags = new int[1];
      flagp[0] = HASWIDTH;
      if (paren) {
        if (regnpar >= NSUBEXP) {
          throw new RegexpException("too many ()");
        }
        parno = regnpar;
        regnpar++;
        ret = regnode(OPEN + parno);
      } else {
        ret = -1;
      }
      int br = regbranch(flags);
      if (ret >= 0) {
        regtail(ret, br);
      } else {
        ret = br;
      }
      if ((flags[0] & HASWIDTH) == 0) {
        flagp[0] &= ~HASWIDTH;
      }
      flagp[0] |= flags[0] & SPSTART;
      while (at(regparse) == '|') {
        regparse++;
        br = regbranch(flags);
        regtail(ret, br);
        if ((flags[0] & HASWIDTH) == 0) {
          flagp[0] &= ~HASWIDTH;
        }
        flagp[0] |= flags[0] & SPSTART;
      }
      int ender = regnode(paren ? CLOSE + parno : END);
      regtail(ret, ender);
      for (br = ret; br >= 0; br = next(code, br)) {
        regoptail(br, ender);
      }
      if (paren) {
        if (at(regparse++) != ')') {
          throw new RegexpException("unmatched ()");
        }
      } else if (at(regparse) != 0) {
        throw new RegexpException(at(regparse) == ')' ? "unmatched ()" : "junk on end");
      }
      return ret;
    }

    private int regbranch(int[] flagp) throws RegexpException {
      int[] flags = new int[1];
      flagp[0] = WORST;
      int ret = regnode(BRANCH);
      int chain = -1;
      while (at(regparse) != 0 && at(regparse) != '|' && at(regparse) != ')') {
        int latest = regpiece(flags);
        flagp[0] |= flags[0] & HASWIDTH;
        if (chain < 0) {
          flagp[0] |= flags[0] & SPSTART;
        } else {
          regtail(chain, latest);
        }
        chain = latest;
      }
      if (chain < 0) {
        regnode(NOTHING);
      }
      return ret;
    }

    private static boolean ismult(int c) {
      return c == '*' || c == '+' || c == '?';
    }

    private int regpiece(int[] flagp) throws RegexpException {
      int[] flags = new int[1];
      int ret = regatom(flags);
      int op = at(regparse);
      if (!ismult(op)) {
        flagp[0] = flags[0];
        return ret;
      }
      if ((flags[0] & HASWIDTH) == 0 && op != '?') {
        throw new RegexpException("*+ operand could be empty");
      }
      flagp[0] = op != '+' ? (WORST | SPSTART) : (WORST | HASWIDTH);
      if (op == '*' && (flags[0] & SIMPLE) != 0) {
        reginsert(STAR, ret);
      } else if (op == '*') {
        // x* as (x&|), where & means "self"
        reginsert(BRANCH, ret);
        regoptail(ret, regnode(BACK));
        regoptail(ret, ret);
        regtail(ret, regnode(BRANCH));
        regtail(ret, regnode(NOTHING));
      } else if (op == '+' && (flags[0] & SIMPLE) != 0) {
        reginsert(PLUS, ret);
      } else if (op == '+') {
        // x+ as x(&|)
        int next = regnode(BRANCH);
        regtail(ret, next);
        regtail(regnode(BACK), ret);
        regtail(next, regnode(BRANCH));
        regtail(ret, regnode(NOTHING));
      } else {
        // x? as (x|)
        reginsert(BRANCH, ret);
        regtail(ret, regnode(BRANCH));
        int next = regnode(NOTHING);
        regtail(ret, next);
        regoptail(ret, next);
      }
      regparse++;
      if (ismult(at(regparse))) {
        throw new RegexpException("nested *?+");
      }
      return ret;
    }

    private int regatom(int[] flagp) throws RegexpException {
      int ret;
      int[] flags = new int[1];
      flagp[0] = WORST;
      int c = at(regparse++);
      switch (c) {
        case '^':
          ret = regnode(BOL);
          break;
        case '$':
          ret = regnode(EOL);
          break;
        case '.':
          ret = regnode(ANY);
          flagp[0] |= HASWIDTH | SIMPLE;
          break;
        case '[':
          if (at(regparse) == '^') {
            ret = regnode(ANYBUT);
            regparse++;
          } else {
            ret = regnode(ANYOF);
          }
          if (at(regparse) == ']' || at(regparse) == '-') {
            regc(at(regparse++));
          }
          while (at(regparse) != 0 && at(regparse) != ']') {
            if (at(regparse) == '-') {
              regparse++;
              if (at(regparse) == ']' || at(regparse) == 0) {
                regc('-');
              } else {
                int cls = at(regparse - 2) + 1;
                int classend = at(regparse);
                if (cls > classend + 1) {
                  throw new RegexpException("invalid [] range");
                }
                for (; cls <= classend; cls++) {
                  regc(cls);
                }
                regparse++;
              }
            } else {
              regc(at(regparse++));
            }
          }
          regc(0);
          if (at(regparse) != ']') {
            throw new RegexpException("unmatched []");
          }
          regparse++;
          flagp[0] |= HASWIDTH | SIMPLE;
          break;
        case '(':
          ret = reg(true, flags);
          flagp[0] |= flags[0] & (HASWIDTH | SPSTART);
          break;
        case 0:
        case '|':
        case ')':
          throw new RegexpException("internal urp"); // caught earlier
        case '?':
        case '+':
        case '*':
          throw new RegexpException("?+* follows nothing");
        case '\\':
          if (at(regparse) == 0) {
            throw new RegexpException("trailing \\");
          }
          ret = regnode(EXACTLY);
          regc(at(regparse++));
          regc(0);
          flagp[0] |= HASWIDTH | SIMPLE;
          break;
        default:
          {
            regparse--;
            int len = 0;
            while (at(regparse + len) != 0 && META.indexOf(at(regparse + len)) < 0) {
              len++;
            }
            if (len <= 0) {
              throw new RegexpException("internal disaster");
            }
            int ender = at(regparse + len);
            if (len > 1 && ismult(ender)) {
              len--; // back off clear of the ?+* operand
            }
            flagp[0] |= HASWIDTH;
            if (len == 1) {
              flagp[0] |= SIMPLE;
            }
            ret = regnode(EXACTLY);
            while (len > 0) {
              regc(at(regparse++));
              len--;
            }
            regc(0);
          }
          break;
      }
      return ret;
    }

    private void ensure(int extra) {
      if (size + extra > code.length) {
        code = Arrays.copyOf(code, Math.max(code.length * 2, size + extra));
      }
    }

    private int regnode(int op) {
      ensure(3);
      int ret = size;
      code[size++] = (char) op;
      code[size++] = 0;
      code[size++] = 0;
      return ret;
    }

    private void regc(int b) {
      ensure(1);
      code[size++] = (char) b;
    }

    /** Inserts an operator node in front of the already-emitted operand at {@code opnd}. */
    private void reginsert(int op, int opnd) {
      ensure(3);
      System.arraycopy(code, opnd, code, opnd + 3, size - opnd);
      size += 3;
      code[opnd] = (char) op;
      code[opnd + 1] = 0;
      code[opnd + 2] = 0;
    }

    /** Sets the next-pointer at the end of the node chain from {@code p}. */
    private void regtail(int p, int val) {
      int scan = p;
      for (int temp = next(code, scan); temp >= 0; temp = next(code, scan)) {
        scan = temp;
      }
      int offset = op(code, scan) == BACK ? scan - val : val - scan;
      code[scan + 1] = (char) ((offset >> 8) & 0xFF);
      code[scan + 2] = (char) (offset & 0xFF);
    }

    /** {@link #regtail} on the operand of a {@code BRANCH}; nothing for other nodes. */
    private void regoptail(int p, int val) {
      if (p < 0 || op(code, p) != BRANCH) {
        return;
      }
      regtail(operand(p), val);
    }
  }

  private static int op(char[] program, int p) {
    return program[p];
  }

  private static int operand(int p) {
    return p + 3;
  }

  /** {@code regnext}: the node after {@code p}, or {@code -1}. */
  private static int next(char[] program, int p) {
    int offset = (program[p + 1] << 8) + program[p + 2];
    if (offset == 0) {
      return -1;
    }
    return op(program, p) == BACK ? p - offset : p + offset;
  }

  private static int strlen(char[] program, int p) {
    int len = 0;
    while (program[p + len] != 0) {
      len++;
    }
    return len;
  }

  // --- regexec ---

  /**
   * A successful match: the start and end index of the whole match ({@code 0}) and of each group
   * that took part, {@code -1} for the others -- C's {@code startp}/{@code endp}.
   */
  public static final class Match {
    private final String subject;
    private final int[] startp;
    private final int[] endp;

    private Match(String subject, int[] startp, int[] endp) {
      this.subject = subject;
      this.startp = startp;
      this.endp = endp;
    }

    /**
     * The text of group {@code n} (0 is the whole match), or {@code null} if it didn't take part.
     */
    public String group(int n) {
      if (n < 0 || n >= NSUBEXP || startp[n] < 0 || endp[n] < 0) {
        return null;
      }
      return subject.substring(startp[n], Math.max(startp[n], endp[n]));
    }
  }

  /** {@code regexec}: the first match in {@code string}, or {@code null}. */
  public Match exec(String string) {
    if (regmust >= 0 && !contains(string)) {
      return null;
    }
    Executor e = new Executor(string);
    if (reganch) {
      return e.regtry(0) ? e.match() : null;
    }
    if (regstart != 0) {
      for (int s = indexOf(string, regstart, 0); s >= 0; s = indexOf(string, regstart, s + 1)) {
        if (e.regtry(s)) {
          return e.match();
        }
        if (e.exhausted()) {
          return null;
        }
      }
    } else {
      for (int s = 0; s <= string.length(); s++) {
        if (e.regtry(s)) {
          return e.match();
        }
        if (e.exhausted()) {
          return null;
        }
      }
    }
    return null;
  }

  /** {@code strchr}. */
  private static int indexOf(String s, int c, int from) {
    for (int i = from; i < s.length(); i++) {
      if (s.charAt(i) == c) {
        return i;
      }
    }
    return -1;
  }

  /** Whether the must-appear operand occurs in {@code s} ({@code strchr} + {@code strncmp}). */
  private boolean contains(String s) {
    int first = program[regmust];
    for (int i = indexOf(s, first, 0); i >= 0; i = indexOf(s, first, i + 1)) {
      int k = 0;
      while (k < regmlen && i + k < s.length() && s.charAt(i + k) == program[regmust + k]) {
        k++;
      }
      if (k == regmlen) {
        return true;
      }
    }
    return false;
  }

  private final class Executor {
    private final String subject;
    private int reginput;
    private final int[] startp = new int[NSUBEXP];
    private final int[] endp = new int[NSUBEXP];

    /** What's left of the {@link #STEP_BUDGET}; below zero, every attempt fails. */
    private long steps;

    Executor(String subject) {
      this.subject = subject;
      this.steps = STEP_BUDGET + (long) STEPS_PER_CHARACTER * subject.length();
    }

    boolean exhausted() {
      return steps < 0;
    }

    /** The subject character at {@code i}, {@code 0} at and past the end (C's NUL). */
    private int at(int i) {
      return i < subject.length() ? subject.charAt(i) : 0;
    }

    Match match() {
      return new Match(subject, startp.clone(), endp.clone());
    }

    boolean regtry(int string) {
      reginput = string;
      Arrays.fill(startp, -1);
      Arrays.fill(endp, -1);
      if (regmatch(1)) {
        startp[0] = string;
        endp[0] = reginput;
        return true;
      }
      return false;
    }

    // backtracking stack entries: kind and three operands
    private static final int ALT = 0; // a BRANCH's remaining alternatives: node, input
    private static final int REPEAT = 1; // a STAR/PLUS: node, start, count to try next
    private static final int UNDO_START = 2; // group, old startp
    private static final int UNDO_END = 3; // group, old endp

    private int[] stack = new int[64];
    private int sp;

    private void push(int kind, int a, int b, int c) {
      if (sp + 4 > stack.length) {
        stack = Arrays.copyOf(stack, stack.length * 2);
      }
      stack[sp++] = kind;
      stack[sp++] = a;
      stack[sp++] = b;
      stack[sp++] = c;
    }

    /**
     * C's recursive {@code regmatch}, with its recursion on an explicit stack so a long subject
     * can't overflow Java's. Every recursive call in C carries the whole rest of the match (each
     * branch's tail is linked to what follows), so it's plain backtracking: a {@code BRANCH} tries
     * its alternatives in order, a {@code STAR}/{@code PLUS} its counts from the most down, and the
     * first path to reach {@code END} wins. C records a group's start and end while unwinding that
     * path, keeping the innermost -- i.e. the last time the path passed the {@code OPEN}/{@code
     * CLOSE}; here they're set when passed and undone on backtracking, which ends the same.
     */
    private boolean regmatch(int prog) {
      sp = 0;
      int scan = prog;
      while (true) {
        if (--steps < 0) {
          return false;
        }
        boolean ok = true;
        if (scan < 0) {
          ok = false; // "corrupted pointers"
        } else {
          int next = Regexp.next(program, scan);
          int op = op(program, scan);
          switch (op) {
            case BOL:
              ok = reginput == 0;
              break;
            case EOL:
              ok = at(reginput) == 0;
              break;
            case ANY:
              ok = at(reginput) != 0;
              reginput++;
              break;
            case EXACTLY:
              {
                int opnd = operand(scan);
                int len = strlen(program, opnd);
                for (int k = 0; k < len && ok; k++) {
                  ok = (program[opnd + k]) == at(reginput + k);
                }
                reginput += len;
              }
              break;
            case ANYOF:
              ok = at(reginput) != 0 && inOperand(operand(scan), at(reginput));
              reginput++;
              break;
            case ANYBUT:
              ok = at(reginput) != 0 && !inOperand(operand(scan), at(reginput));
              reginput++;
              break;
            case NOTHING:
            case BACK:
              break;
            case BRANCH:
              if (op(program, next) == BRANCH) {
                push(ALT, next, reginput, 0);
              }
              next = operand(scan);
              break;
            case STAR:
            case PLUS:
              {
                int save = reginput;
                int no = regrepeat(operand(scan));
                next = tryRepeat(scan, save, no);
                ok = next >= 0;
              }
              break;
            case END:
              return true;
            default:
              if (op > OPEN && op < OPEN + NSUBEXP) {
                push(UNDO_START, op - OPEN, startp[op - OPEN], 0);
                startp[op - OPEN] = reginput;
              } else if (op > CLOSE && op < CLOSE + NSUBEXP) {
                push(UNDO_END, op - CLOSE, endp[op - CLOSE], 0);
                endp[op - CLOSE] = reginput;
              } else {
                ok = false; // "memory corruption"
              }
              break;
          }
          if (ok) {
            scan = next;
            continue;
          }
        }
        scan = backtrack();
        if (scan == FAILED) {
          return false;
        }
      }
    }

    private static final int FAILED = Integer.MIN_VALUE;

    /**
     * Tries a STAR/PLUS at {@code scan} with {@code no} repetitions from {@code save}, then fewer,
     * down to its minimum -- skipping counts where the next node's known first character doesn't
     * follow. Returns the node to continue with (having pushed the remaining counts), or {@code
     * -1}.
     */
    private int tryRepeat(int scan, int save, int no) {
      int next = Regexp.next(program, scan);
      int nextch = op(program, next) == EXACTLY ? program[operand(next)] : 0;
      int min = op(program, scan) == STAR ? 0 : 1;
      for (; no >= min && --steps >= 0; no--) {
        reginput = save + no;
        if (nextch == 0 || at(reginput) == nextch) {
          push(REPEAT, scan, save, no - 1);
          return next;
        }
      }
      return -1;
    }

    /** Pops to the last open choice and returns the node to resume at, or {@link #FAILED}. */
    private int backtrack() {
      while (sp > 0 && --steps >= 0) {
        sp -= 4;
        int kind = stack[sp];
        int a = stack[sp + 1];
        int b = stack[sp + 2];
        int c = stack[sp + 3];
        switch (kind) {
          case UNDO_START:
            startp[a] = b;
            break;
          case UNDO_END:
            endp[a] = b;
            break;
          case ALT:
            reginput = b;
            if (op(program, a) == BRANCH) {
              int after = Regexp.next(program, a);
              if (after >= 0 && op(program, after) == BRANCH) {
                push(ALT, after, b, 0);
              }
              return operand(a);
            }
            break;
          default: // REPEAT
            {
              int next = tryRepeat(a, b, c);
              if (next >= 0) {
                return next;
              }
            }
            break;
        }
      }
      return FAILED;
    }

    /** {@code strchr(OPERAND, c)} for a non-NUL {@code c}. */
    private boolean inOperand(int opnd, int c) {
      for (int k = opnd; program[k] != 0; k++) {
        if (program[k] == c) {
          return true;
        }
      }
      return false;
    }

    /** {@code regrepeat}: how often the simple node {@code p} matches here, consuming that much. */
    private int regrepeat(int p) {
      int count = 0;
      int scan = reginput;
      int opnd = operand(p);
      switch (op(program, p)) {
        case ANY:
          count = Math.max(subject.length() - scan, 0);
          scan += count;
          break;
        case EXACTLY:
          while (program[opnd] == at(scan)) {
            count++;
            scan++;
          }
          break;
        case ANYOF:
          while (at(scan) != 0 && inOperand(opnd, at(scan))) {
            count++;
            scan++;
          }
          break;
        case ANYBUT:
          while (at(scan) != 0 && !inOperand(opnd, at(scan))) {
            count++;
            scan++;
          }
          break;
        default:
          count = 0; // "internal foulup"
          break;
      }
      reginput = scan;
      steps -= count;
      return count;
    }
  }
}
