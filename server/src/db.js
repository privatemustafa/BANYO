import pg from "pg";
import { config, ready } from "./config.js";

let pool = null;
export function db() {
  if (pool) return pool;
  if (!ready.db()) return null;
  pool = new pg.Pool({ connectionString: config.databaseUrl, ssl: config.databaseUrl.includes("railway") ? { rejectUnauthorized: false } : undefined, max: 5 });
  return pool;
}

export const SCHEMA = `
create table if not exists devices (
  token text primary key,
  uid text,
  platform text not null,
  lang text default 'tr',
  app_version text,
  updated_at timestamptz default now()
);
create index if not exists devices_uid on devices(uid);

create table if not exists entitlements (
  uid text primary key,
  plan text not null,              -- monthly | yearly | life
  store text not null,             -- play | appstore
  product_id text,
  original_transaction text,
  expires_at timestamptz,          -- null for lifetime
  updated_at timestamptz default now()
);
`;
