package com.github.unchuckable.jmush.model;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.unchuckable.jmush.TestGames;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Both ways to walk up parents, which must visit the same objects. */
class ParentsTest {

  @TempDir Path dir;

  /** Things #0, #1, ... with the given parents. */
  private Database things(int limit, int... parents) throws IOException {
    Database db = new Database(TestGames.config(dir, "parent_recursion_limit " + limit + "\n"));
    for (int i = 0; i < parents.length; i++) {
      db.add(
          TestGames.object(i, "Thing" + i, ObjectType.THING, 0).setParent(new DbRef(parents[i])));
    }
    return db;
  }

  private static List<Integer> walk(Database db, MushObject thing) {
    List<Integer> stepped = new ArrayList<>();
    MushObject current = thing;
    for (int level = 0; Parents.visits(db, current, level); level++) {
      stepped.add(current.getDbRef().number());
      current = db.get(current.getParent());
    }
    List<Integer> iterated = new ArrayList<>();
    for (MushObject x : Parents.chain(db, thing)) {
      iterated.add(x.getDbRef().number());
    }
    assertEquals(stepped, iterated);
    return stepped;
  }

  @Test
  void walksUpToTheTop() throws IOException {
    Database db = things(10, 1, 2, -1);
    assertEquals(List.of(0, 1, 2), walk(db, db.get(0)));
    assertEquals(List.of(2), walk(db, db.get(2)));
  }

  @Test
  void stopsAtTheLimitEvenInACircle() throws IOException {
    Database db = things(3, 1, 0);
    assertEquals(List.of(0, 1, 0), walk(db, db.get(0)));
    Database none = things(0, 1, -1);
    assertEquals(List.of(), walk(none, none.get(0)));
  }

  @Test
  void stopsAtAnObjectThatIsNotGood() throws IOException {
    Database db = things(10, 1, 7);
    assertEquals(List.of(0, 1), walk(db, db.get(0))); // there is no #7
    assertEquals(List.of(), walk(db, null));
  }
}
