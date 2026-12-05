import { db, SCHEMA } from "./db.js";

const p = db();
if (!p) {
  console.error("DATABASE_URL is not set");
  process.exit(1);
}
await p.query(SCHEMA);
console.log("schema ready");
await p.end();
