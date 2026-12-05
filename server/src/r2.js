import { S3Client, PutObjectCommand, GetObjectCommand, ListObjectsV2Command, DeleteObjectCommand } from "@aws-sdk/client-s3";
import { getSignedUrl } from "@aws-sdk/s3-request-presigner";
import { config, ready } from "./config.js";

let client = null;
function s3() {
  if (client) return client;
  if (!ready.r2()) return null;
  client = new S3Client({
    region: "auto",
    endpoint: `https://${config.r2.accountId}.r2.cloudflarestorage.com`,
    credentials: { accessKeyId: config.r2.accessKeyId, secretAccessKey: config.r2.secretAccessKey },
  });
  return client;
}

// Every object lives under users/<uid>/ — the prefix is built on the server from the verified token,
// never taken from the request, so one customer can never reach another customer's backup.
export const userPrefix = (uid) => `users/${uid}/`;
export const ownsKey = (uid, key) => typeof key === "string" && key.startsWith(userPrefix(uid)) && !key.includes("..");

const ALLOWED = new Set(["image/jpeg", "image/png", "image/heic", "application/json", "video/mp4", "video/webm"]);
const safeName = (n) => String(n || "file").normalize("NFKD").replace(/[^\w.\-]+/g, "_").slice(0, 80) || "file";

export async function uploadUrl(uid, { name, type, size, kind = "photos" }) {
  const c = s3();
  if (!c) throw Object.assign(new Error("storage_not_configured"), { status: 503 });
  if (!ALLOWED.has(type)) throw Object.assign(new Error("type_not_allowed"), { status: 400 });
  if (!(size > 0) || size > config.maxUploadBytes) throw Object.assign(new Error("too_large"), { status: 400 });
  const folder = kind === "presets" ? "presets" : "photos";
  const key = `${userPrefix(uid)}${folder}/${Date.now()}-${safeName(name)}`;
  const url = await getSignedUrl(c, new PutObjectCommand({ Bucket: config.r2.bucket, Key: key, ContentType: type, ContentLength: size }), { expiresIn: config.signedUrlSeconds });
  return { key, url, expiresIn: config.signedUrlSeconds };
}

export async function listFiles(uid, kind) {
  const c = s3();
  if (!c) throw Object.assign(new Error("storage_not_configured"), { status: 503 });
  const Prefix = userPrefix(uid) + (kind ? `${kind}/` : "");
  const out = [];
  let ContinuationToken;
  do {
    const r = await c.send(new ListObjectsV2Command({ Bucket: config.r2.bucket, Prefix, ContinuationToken, MaxKeys: 1000 }));
    for (const o of r.Contents || []) {
      const url = await getSignedUrl(c, new GetObjectCommand({ Bucket: config.r2.bucket, Key: o.Key }), { expiresIn: config.signedUrlSeconds });
      out.push({ key: o.Key, size: o.Size, modified: o.LastModified, url });
    }
    ContinuationToken = r.IsTruncated ? r.NextContinuationToken : undefined;
  } while (ContinuationToken && out.length < 5000);
  return out;
}

export async function removeFile(uid, key) {
  const c = s3();
  if (!c) throw Object.assign(new Error("storage_not_configured"), { status: 503 });
  if (!ownsKey(uid, key)) throw Object.assign(new Error("forbidden"), { status: 403 });
  await c.send(new DeleteObjectCommand({ Bucket: config.r2.bucket, Key: key }));
}
