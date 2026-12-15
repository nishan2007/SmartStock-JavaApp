import { DurableObject } from 'cloudflare:workers';

export class EyeColorSuggestions extends DurableObject {
  constructor(ctx, env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec('CREATE TABLE IF NOT EXISTS eye_colors (color TEXT PRIMARY KEY)');
  }

  list() {
    return this.sql.exec('SELECT color FROM eye_colors ORDER BY color').toArray().map(row => row.color);
  }

  remember(color) {
    this.sql.exec('INSERT OR IGNORE INTO eye_colors (color) VALUES (?)', color);
  }
}
