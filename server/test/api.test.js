process.env.NODE_ENV = "test";
import { test } from "node:test";
import assert from "node:assert";
const { app } = await import("../src/index.js");
const { ownsKey, userPrefix } = await import("../src/r2.js");

const start = () => new Promise((r) => { const s = app.listen(0, () => r(s)); });

test("health reports which services are configured", async () => {
  const s = await start();
  const r = await fetch(`http://127.0.0.1:${s.address().port}/health`).then((x) => x.json());
  s.close();
  assert.equal(r.ok, true);
  assert.equal(typeof r.storage, "boolean");
});

test("backup routes refuse without a configured auth", async () => {
  const s = await start();
  const r = await fetch(`http://127.0.0.1:${s.address().port}/v1/backup/list`);
  s.close();
  assert.ok([401, 503].includes(r.status));
});

test("a user can only touch keys under their own prefix", () => {
  assert.equal(userPrefix("abc"), "users/abc/");
  assert.equal(ownsKey("abc", "users/abc/photos/1.jpg"), true);
  assert.equal(ownsKey("abc", "users/xyz/photos/1.jpg"), false);
  assert.equal(ownsKey("abc", "users/abc/../xyz/1.jpg"), false);
});

test("admin push needs the admin key", async () => {
  const s = await start();
  const r = await fetch(`http://127.0.0.1:${s.address().port}/admin/push`, { method: "POST", headers: { "content-type": "application/json" }, body: "{}" });
  s.close();
  assert.equal(r.status, 401);
});
