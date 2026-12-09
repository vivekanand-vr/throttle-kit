// Re-exports generated OpenAPI types with friendly names. Regenerate with `pnpm contracts:gen`.
import type { components } from "./generated/api.js";

export type { components, paths } from "./generated/api.js";

type Schemas = components["schemas"];

export type CheckRequest = Schemas["CheckRequest"];
export type CheckResponse = Schemas["CheckResponse"];
export type Rule = Schemas["Rule"];
export type RuleInput = Schemas["RuleInput"];
export type RuleOverride = Schemas["RuleOverride"];
export type Algorithm = Schemas["Algorithm"];
export type FailureMode = Schemas["FailureMode"];
export type SimulateRequest = Schemas["SimulateRequest"];
export type SimulateResponse = Schemas["SimulateResponse"];
export type ServiceKey = Schemas["ServiceKey"];
export type CreatedServiceKey = Schemas["CreatedServiceKey"];
export type ApiError = Schemas["Error"];
export type AuditEntry = Schemas["AuditEntry"];
