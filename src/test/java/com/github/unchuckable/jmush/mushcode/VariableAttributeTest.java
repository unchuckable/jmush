package com.github.unchuckable.jmush.mushcode;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.model.BuiltinAttributes;
import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.mushcode.functions.FunctionRegistry;
import com.github.unchuckable.jmush.mushcode.functions.builtin.BuiltinFunctions;
import org.junit.jupiter.api.Test;

class VariableAttributeTest {

  private static final MushcodeParser PARSER =
      new MushcodeParser(FunctionRegistry.build(BuiltinFunctions.providers()));

  @Test
  void percentVInheritsFromTheExecutorsParent() {
    Database db = new Database();
    MushObject parent = new MushObject().setDbRef(DbRef.of(5)).setOwner(DbRef.of(1));
    MushObject child =
        new MushObject().setDbRef(DbRef.of(6)).setOwner(DbRef.of(1)).setParent(DbRef.of(5));
    db.add(parent).add(child);
    parent.setAttribute(BuiltinAttributes.VA, "inherited");
    child.setAttribute(BuiltinAttributes.VB, "own");
    ExecutionContext ctx = ExecutionContext.builder().database(db).player(child).build();
    // %VB: uppercase substitution letter capitalizes the result, as %N does
    assertEquals("inherited|Own|", PARSER.parse("%va|%VB|%vc").evaluateExpression(ctx).asString());
  }
}
