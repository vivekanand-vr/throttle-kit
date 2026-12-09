import { createHash } from "node:crypto";

/** What ThrottleKit accepts as an identity (packages/contracts/openapi.yaml → CheckRequest.identity). */
const VALID_IDENTITY = /^[A-Za-z0-9._:@/-]{1,128}$/;

/**
 * Returns the identity unchanged if ThrottleKit accepts it, otherwise `h:` + its SHA-256 (docs §10.3).
 * So any header value or user id can be used without risking a 400, and the same input always maps to
 * the same bucket.
 */
export function normalizeIdentity(raw: string): string {
  return VALID_IDENTITY.test(raw) ? raw : `h:${createHash("sha256").update(raw, "utf8").digest("hex")}`;
}
