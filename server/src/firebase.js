import admin from "firebase-admin";
import { config, ready } from "./config.js";

let app = null;

export function firebase() {
  if (app) return app;
  if (!ready.firebase()) return null;
  const json = JSON.parse(Buffer.from(config.firebaseServiceAccount, "base64").toString("utf8"));
  app = admin.initializeApp({ credential: admin.credential.cert(json) });
  return app;
}

// Express middleware: the app sends "Authorization: Bearer <Firebase ID token>".
// Every request that touches a user's data must pass through here, so a user only ever sees their own files.
export async function requireUser(req, res, next) {
  const fb = firebase();
  if (!fb) return res.status(503).json({ error: "auth_not_configured" });
  const h = req.headers.authorization || "";
  const token = h.startsWith("Bearer ") ? h.slice(7) : "";
  if (!token) return res.status(401).json({ error: "missing_token" });
  try {
    const decoded = await admin.auth(fb).verifyIdToken(token);
    req.uid = decoded.uid;
    next();
  } catch {
    res.status(401).json({ error: "invalid_token" });
  }
}

export async function sendPush({ tokens = [], topic = "", title, body, data = {} }) {
  const fb = firebase();
  if (!fb) throw new Error("firebase_not_configured");
  const msg = { notification: { title, body }, data };
  if (topic) return admin.messaging(fb).send({ ...msg, topic });
  if (!tokens.length) return { successCount: 0, failureCount: 0 };
  return admin.messaging(fb).sendEachForMulticast({ ...msg, tokens });
}
