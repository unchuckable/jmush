package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.unchuckable.jmush.TestGames;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** {@link MushcodeParser#parseBound}: the same as replacing {@code ##} in the text, or refused. */
class ParseBoundTest {

  /** {@code ##} as a node whose dbref changes between evaluations. */
  private static final class Token implements Expression {
    private Value value;

    @Override
    public Value evaluateExpression(ExecutionContext context) {
      return value;
    }

    @Override
    public boolean isConstant() {
      return false;
    }
  }

  private Database db;
  private MushObject player;

  @BeforeEach
  void setUp() {
    db = new Database();
    player = TestGames.object(1, "One", ObjectType.PLAYER, 1);
    db.add(TestGames.object(0, "Room", ObjectType.ROOM, 1)).add(player);
    db.add(TestGames.object(23, "A Thing", ObjectType.THING, 1));
  }

  private String evaluate(Expression expression) {
    ExecutionContext ctx =
        ExecutionContext.builder().parser(TestParsers.PARSER).database(db).player(player).build();
    ctx.command().setRegister(0, Value.of("strlen"));
    return expression.evaluateExpression(ctx).asString();
  }

  /** Whether {@code text} can be bound; if so, it must give what replacing gives. */
  private boolean check(String text) {
    Token token = new Token();
    Expression bound = TestParsers.PARSER.parseBound(text, EvalFlags.DEFAULT, token);
    if (bound == null) {
      return false;
    }
    for (int n : new int[] {1, 23, 1234567, 0}) {
      token.value = Value.ofDbRef(DbRef.of(n));
      String replaced = StringUtils.replaceString("##", "#" + n, text);
      String expected = evaluate(TestParsers.PARSER.parse(replaced, EvalFlags.DEFAULT));
      assertEquals(expected, evaluate(bound), text + " for #" + n);
    }
    return true;
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "##",
        "1",
        "a ## b ##  ",
        "[name(##)]",
        "[strmatch(name(##),*o*)]",
        "gt(strlen(name(##)),5)",
        "[switch(##,#1,one,#23,{##},#$)]x",
        "[iter(a b,##-#@)]",
        "[iter(1 2,iter(3 4,##))]",
        "[setq(1,##)][ifelse(strmatch(##,%#),%q1%q1,no)]",
        "###",
        "####",
        "###@",
        "#!##",
        "%#,##",
        "[nosuch(##)]"
      })
  void isTheSameAsReplacingTheText(String text) {
    boolean mayRefuse = text.contains("{");
    assertTrue(check(text) || mayRefuse, text);
  }

  /** Where the text itself matters, the caller has to replace it. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "\\##",
        "%##",
        "%q##",
        "%_<a##>",
        "[strlen(#\\#)]##",
        "[switch(1,1,#{#})]##",
        "##(1)",
        "[##strlen(abc)]",
        "[lit(##)]",
        "[parse(a b,##)]",
        "[%q0(##)]",
        "[iter(a,lit(##))]"
      })
  void refusesWhatNeedsTheText(String text) {
    assertNull(TestParsers.PARSER.parseBound(text, EvalFlags.DEFAULT, new Token()), text);
  }

  @Test
  void refusesWhatMightNotFit() {
    MushcodeParser parser = TestParsers.PARSER;
    assertNotNull(parser.parseBound("##".repeat(100), EvalFlags.DEFAULT, new Token()));
    assertNull(parser.parseBound("##".repeat(1000), EvalFlags.DEFAULT, new Token()));
    assertNull(parser.parseBound("x".repeat(9000), EvalFlags.DEFAULT, new Token()));
  }

  /** Random texts of what matters to the scanner, always the same ones. */
  @Test
  void randomTextsAreTheSameOrRefused() {
    List<String> pieces =
        List.of(
            "##",
            "##",
            "##",
            "#",
            "#",
            "@",
            "!",
            "$",
            "%",
            "%q0",
            "%_<",
            ">",
            "%xr",
            "%xn",
            "%#",
            "[",
            "[",
            "]",
            "]",
            "(",
            "(",
            ")",
            ")",
            ",",
            ",",
            " ",
            "  ",
            "a",
            "5",
            "strlen(",
            "add(",
            "cat(",
            "switch(",
            "iter(a b,",
            "ifelse(",
            "lit(",
            "u(",
            "name(",
            "[name(##)]",
            "\\",
            "{",
            "}");
    Random random = new Random(20261227);
    int bound = 0;
    for (int i = 0; i < 60_000; i++) {
      StringBuilder text = new StringBuilder();
      for (int n = 1 + random.nextInt(12); n > 0; n--) {
        // the last three always refuse: mostly without them
        int range = i % 10 == 0 ? pieces.size() : pieces.size() - 3;
        text.append(pieces.get(random.nextInt(range)));
      }
      if (check(text.toString())) {
        bound++;
      }
    }
    assertTrue(bound > 20_000, "only " + bound + " could be bound");
  }
}
