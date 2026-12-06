// Which training register a screen shows. The Staff Training tabs used to read the dashboard
// scope themselves; they take it as a prop now, so the platform console — which has no firm or
// branch in scope at all — can show AMLDOCK's own register with the same components.
//
//   branchScope(firm, branch) — one branch of a reporting entity, from the dashboard scope
//   PLATFORM_SCOPE            — AMLDOCK training: no reporting entity, set by the platform

/** AMLDOCK's own register, in the platform console. The API reads "no firm" as exactly this. */
export const PLATFORM_SCOPE = Object.freeze({
  firmId: null, branchId: null, branchName: null, platform: true,
});

/** One branch of a reporting entity. */
export const branchScope = (firm, branch) => ({
  firmId: firm?.id ?? null,
  branchId: branch?.id ?? null,
  branchName: branch?.name ?? null,
  platform: false,
});

/** The firm/branch half of a training query key and its list params. */
export const scopeParams = (scope) => ({ firmId: scope?.firmId ?? undefined, branchId: scope?.branchId ?? undefined });
export const scopeKey = (scope) => [scope?.firmId ?? null, scope?.branchId ?? null];
