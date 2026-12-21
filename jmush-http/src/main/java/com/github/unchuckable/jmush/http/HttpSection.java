package com.github.unchuckable.jmush.http;

import com.github.unchuckable.jmush.model.Database;
import com.github.unchuckable.jmush.model.DbRef;
import com.github.unchuckable.jmush.model.Flag;
import com.github.unchuckable.jmush.model.MushObject;
import com.github.unchuckable.jmush.model.ObjectType;
import com.github.unchuckable.jmush.persist.Column;
import com.github.unchuckable.jmush.persist.Row;
import com.github.unchuckable.jmush.persist.Section;
import com.github.unchuckable.jmush.persist.SectionHandler;
import com.github.unchuckable.jmush.persist.Table;
import com.github.unchuckable.jmush.persist.TableRows;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The keys, by hash only, so they outlive an {@code @restart}: loaded back only for players still
 * connected (a restart keeps their sessions; any other start has nobody connected, so no key
 * survives it). Webhooks aren't saved.
 */
final class HttpSection implements SectionHandler {

  static final Table KEY = Table.of("key", Column.integer("player"), Column.text("hash"));

  @Override
  public List<TableRows> save(Database db) {
    List<HttpApi.Key> keys = new ArrayList<>(HttpApi.of(db).keys());
    keys.sort(Comparator.comparingInt(k -> k.player.number()));
    List<Row> rows = new ArrayList<>();
    for (HttpApi.Key key : keys) {
      rows.add(KEY.row(key.player.number(), key.hash));
    }
    return List.of(new TableRows(KEY, rows));
  }

  @Override
  public void load(Database db, Section saved) {
    HttpApi api = HttpApi.of(db);
    api.clearKeys();
    for (Row row : saved.rows(KEY.name())) {
      MushObject player = db.get(row.integer("player"));
      if (MushObject.isGood(player)
          && player.getType() == ObjectType.PLAYER
          && player.hasFlag(Flag.CONNECTED)) {
        api.add(new HttpApi.Key(new DbRef(row.integer("player")), row.text("hash"), null));
      }
    }
  }
}
