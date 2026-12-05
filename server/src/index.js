import express from "express";
import { config, ready } from "./config.js";
import { requireUser, sendPush } from "./firebase.js";
import { uploadUrl, listFiles, removeFile } from "./r2.js";
import { db, SCHEMA } from "./db.js";

export const app = express();
app.disable("x-powered-by");
app.use(express.json({ limit: "64kb" }));

const wrap = (fn) => (req, res) => fn(req, res).catch((e) => res.status(e.status || 500).json({ error: e.message || "error" }));

// Railway health check
app.get("/health", (_req, res) =>
  res.json({ ok: true, firebase: ready.firebase(), storage: ready.r2(), db: ready.db() }));

// ---- cloud backup: signed URLs, the photo goes straight from the phone to R2 ----
app.post("/v1/backup/upload-url", requireUser, wrap(async (req, res) => {
  const { name, type, size, kind } = req.body || {};
  res.json(await uploadUrl(req.uid, { name, type, size: Number(size), kind }));
}));

app.get("/v1/backup/list", requireUser, wrap(async (req, res) => {
  const kind = ["photos", "presets"].includes(req.query.kind) ? req.query.kind : "";
  res.json({ files: await listFiles(req.uid, kind) });
}));

app.delete("/v1/backup", requireUser, wrap(async (req, res) => {
  await removeFile(req.uid, String(req.query.key || ""));
  res.json({ ok: true });
}));

// ---- push: the app registers its FCM token ----
app.post("/v1/devices", wrap(async (req, res) => {
  const { token, platform, lang, appVersion, uid } = req.body || {};
  if (!token || !["android", "ios"].includes(platform)) return res.status(400).json({ error: "bad_request" });
  const p = db();
  if (!p) return res.status(503).json({ error: "db_not_configured" });
  await p.query(
    `insert into devices(token, uid, platform, lang, app_version, updated_at) values($1,$2,$3,$4,$5,now())
     on conflict(token) do update set uid=excluded.uid, platform=excluded.platform, lang=excluded.lang, app_version=excluded.app_version, updated_at=now()`,
    [String(token).slice(0, 512), uid || null, platform, lang === "en" ? "en" : "tr", appVersion || null]);
  res.json({ ok: true });
}));

// ---- purchases: the store receipt is checked here before Pro is granted (store keys come later) ----
app.get("/v1/entitlement", requireUser, wrap(async (req, res) => {
  const p = db();
  if (!p) return res.json({ plan: "" });
  const r = await p.query("select plan, expires_at from entitlements where uid=$1", [req.uid]);
  const e = r.rows[0];
  const active = e && (!e.expires_at || new Date(e.expires_at) > new Date());
  res.json({ plan: active ? e.plan : "", expiresAt: e?.expires_at || null });
}));

app.post("/v1/entitlement/verify", requireUser, (_req, res) =>
  res.status(501).json({ error: "store_verification_not_set_up" }));

// ---- admin: send a notification to everyone (topic "all") or to one language ----
app.post("/admin/push", wrap(async (req, res) => {
  if (!config.adminKey || req.headers["x-admin-key"] !== config.adminKey) return res.status(401).json({ error: "unauthorized" });
  const { title, body, topic = "all", data } = req.body || {};
  if (!title || !body) return res.status(400).json({ error: "title_and_body_required" });
  res.json(await sendPush({ topic, title, body, data }));
}));

if (process.env.NODE_ENV !== "test") {
  const p = db();
  if (p) await p.query(SCHEMA).catch((e) => console.error("schema", e.message));
  app.listen(config.port, () => console.log(`tonea-api on :${config.port}`));
}
