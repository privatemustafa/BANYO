// All settings come from environment variables (set them in Railway → Variables).
const env = process.env;

export const config = {
  port: Number(env.PORT || 8080),
  // Firebase service account JSON, base64-encoded (Firebase console → Project settings → Service accounts)
  firebaseServiceAccount: env.FIREBASE_SERVICE_ACCOUNT_B64 || "",
  // Cloudflare R2 (Cloudflare → R2 → Manage API tokens)
  r2: {
    accountId: env.R2_ACCOUNT_ID || "",
    accessKeyId: env.R2_ACCESS_KEY_ID || "",
    secretAccessKey: env.R2_SECRET_ACCESS_KEY || "",
    bucket: env.R2_BUCKET || "tonea-backups",
  },
  // Postgres from the Railway Postgres plugin
  databaseUrl: env.DATABASE_URL || "",
  // protects /admin routes (push notifications)
  adminKey: env.ADMIN_KEY || "",
  // backup limits
  maxUploadBytes: Number(env.MAX_UPLOAD_MB || 60) * 1024 * 1024,
  signedUrlSeconds: Number(env.SIGNED_URL_SECONDS || 600),
};

export const ready = {
  firebase: () => !!config.firebaseServiceAccount,
  r2: () => !!(config.r2.accountId && config.r2.accessKeyId && config.r2.secretAccessKey),
  db: () => !!config.databaseUrl,
};
