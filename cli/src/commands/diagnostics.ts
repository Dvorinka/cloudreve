import type { Context } from "../composition.js";

export async function diagnostics(c: Context) {
  const profile = c.config.profiles[c.name];

  const resolution = profile
    ? await c.endpointRoute(c.name, !!c.inv.flags["probe-endpoints"])
    : null;

  const result = {
    runtime: c.runtime(),
    configuredProfiles: Object.keys(c.config.profiles).length,
    profile: profile
      ? {
          name: c.name,
          endpoint: profile.endpoint,
          accountId: profile.accountId,
          authentication: profile.authContext ?? "password",
          routingMode: profile.routingMode ?? "auto",
          alternateEndpoints: profile.alternateEndpoints ?? [],
          pinnedInstanceId: profile.pinnedInstanceId ?? null,
        }
      : null,
    route: resolution
      ? {
          activeEndpoint: resolution.activeEndpoint,
          primary: resolution.primary,
          routingMode: resolution.routingMode,
          pinnedInstanceId: resolution.pinnedInstanceId ?? null,
          expectedInstanceId: resolution.expectedInstanceId,
          verifiedAlternates: resolution.verifiedAlternates,
          probes: resolution.probes,
        }
      : null,
    online: false,
  };

  if (c.inv.flags.online) {
    await (await c.backend()).account.me(c.signal);
    result.online = true;
  }

  return result;
}
