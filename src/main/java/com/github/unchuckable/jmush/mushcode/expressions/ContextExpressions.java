package com.github.unchuckable.jmush.mushcode.expressions;

import com.github.unchuckable.jmush.model.AttributeAccess;
import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.Locations;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.ExecutionContext;
import com.github.unchuckable.jmush.mushcode.Expression;
import com.github.unchuckable.jmush.mushcode.Value;

/** Substitutions that read the executor/enactor straight off the {@link ExecutionContext}. */
public enum ContextExpressions implements Expression {
  /** {@code %#}. */
  ENACTOR_REF {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      return Value.ofDbRef(context.getEnactor().getDbRef());
    }
  },

  /** {@code %!}: the executor's dbref. */
  EXECUTOR_REF {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      return Value.ofDbRef(context.getExecutor().getDbRef());
    }
  },

  /** {@code %@} with production's {@code SAVE_INVOKER} patch: {@code Database.invoker()}. */
  INVOKER_REF {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      return Value.ofDbRef(context.database().invoker());
    }
  },

  /** {@code %l}: where the enactor is ({@code where_is}). */
  ENACTOR_LOCATION {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      return Value.ofDbRef(Locations.whereIs(context.getEnactor()));
    }
  },

  /** {@code %c} (vanilla): the current command line, {@code mudstate.curr_cmd}. */
  CURRENT_COMMAND {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      return Value.of(context.command().currentCommand());
    }
  },

  /** {@code %n}. */
  ENACTOR_NAME {
    @Override
    public Value evaluateExpression(ExecutionContext context) {
      return Value.of(context.getEnactor().getName());
    }
  },

  /** {@code %s}: the enactor's subjective pronoun -- it, she, he, they. */
  SUBJECTIVE(0),

  /** {@code %o}: the enactor's objective pronoun -- it, her, him, them. */
  OBJECTIVE(1),

  /** {@code %p}: the enactor's possessive pronoun -- its, her, his, their. */
  POSSESSIVE(2),

  /** {@code %a}: the enactor's absolute possessive -- its, hers, his, theirs. */
  ABSOLUTE_POSSESSIVE(3);

  /** The row of {@link #PRONOUNS} a pronoun substitution reads; -1 for the others. */
  private final int pronounRow;

  ContextExpressions() {
    this(-1);
  }

  ContextExpressions(int pronounRow) {
    this.pronounRow = pronounRow;
  }

  /** The pronoun substitutions' shared body; the others override it. */
  @Override
  public Value evaluateExpression(ExecutionContext context) {
    return pronoun(context.database(), context.getEnactor(), this);
  }

  /**
   * {@code of}'s pronoun of the kind {@code pronoun} stands for ({@link #SUBJECTIVE}, {@link
   * #OBJECTIVE}, {@link #POSSESSIVE} or {@link #ABSOLUTE_POSSESSIVE}) -- {@code subj()} and
   * friends.
   */
  public static Value pronoun(Database db, MushObject of, ContextExpressions pronoun) {
    if (pronoun.pronounRow < 0) {
      throw new IllegalArgumentException("not a pronoun: " + pronoun);
    }
    return PRONOUNS[pronoun.pronounRow][gender(db, of)];
  }

  /** {@code eval.c}'s {@code subj}/{@code obj}/{@code poss}/{@code absp}, by {@link #gender}. */
  private static final Value[][] PRONOUNS = {
    {Value.of(""), Value.of("it"), Value.of("she"), Value.of("he"), Value.of("they")},
    {Value.of(""), Value.of("it"), Value.of("her"), Value.of("him"), Value.of("them")},
    {Value.of(""), Value.of("its"), Value.of("her"), Value.of("his"), Value.of("their")},
    {Value.of(""), Value.of("its"), Value.of("hers"), Value.of("his"), Value.of("theirs")}
  };

  /**
   * {@code get_gender}: from the first letter of the enactor's (inherited) {@code Sex} -- {@code P}
   * plural (4), {@code M} male (3), {@code F}/{@code W} female (2), anything else neuter (1).
   */
  private static int gender(Database db, MushObject of) {
    String sex = AttributeAccess.getInherited(db, of, BuiltinAttributes.SEX).text();
    if (sex.isEmpty()) {
      return 1;
    }
    return switch (sex.charAt(0)) {
      case 'P', 'p' -> 4;
      case 'M', 'm' -> 3;
      case 'F', 'f', 'W', 'w' -> 2;
      default -> 1;
    };
  }

  @Override
  public boolean isConstant() {
    return false;
  }
}
