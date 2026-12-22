import { fetch } from "./fetch";
import { CALLBACK_PATH, CLIENT_ID, CLIENT_SECRET } from "./constants";

export const MIN_VERSION = "4.12.0";

/** Upper bound for a single API round-trip so the UI never hangs silently. */
const REQUEST_TIMEOUT_MS = 20000;

export interface PingResponse {
  code: number;
  data: string;
  msg: string;
}

export type ValidationErrorType =
  | "httpError"
  | "apiError"
  | "versionTooLow"
  | "connectionFailed";

export interface ValidationDiagnostic {
  stage: string;
  url: string;
  status?: number;
  detail: string;
  hint?: string;
}

export interface ValidationError {
  type: ValidationErrorType;
  params: Record<string, string>;
  diagnostic?: ValidationDiagnostic;
}

function httpHint(status: number): string | undefined {
  if (status === 403 || status === 401) {
    return "Access was blocked before reaching Cloudreve (check Cloudflare Access, WAF rules, or reverse-proxy auth headers).";
  }
  if (status === 502 || status === 503 || status === 504 || (status >= 520 && status <= 530)) {
    return "The proxy or Cloudflare Tunnel could not reach the origin server. Confirm Cloudreve is running and the tunnel origin URL is reachable.";
  }
  return undefined;
}

function networkHint(): string {
  return "Check TLS certificates, DNS resolution, proxy or Cloudflare Tunnel reachability, and verify the URL opens in your browser. Certificate validation remains enabled.";
}

/**
 * Compare two semver version strings
 * Returns: -1 if a < b, 0 if a == b, 1 if a > b
 */
export function compareSemver(a: string, b: string): number {
  const partsA = a.split(".").map(Number);
  const partsB = b.split(".").map(Number);

  for (let i = 0; i < Math.max(partsA.length, partsB.length); i++) {
    const numA = partsA[i] || 0;
    const numB = partsB[i] || 0;
    if (numA < numB) return -1;
    if (numA > numB) return 1;
  }
  return 0;
}

export interface TokenResponse {
  access_token: string;
  refresh_token: string;
  token_type: string;
  expires_in: number;
  refresh_token_expires_in: number;
}

interface TokenErrorResponse {
  error: string;
  error_description?: string;
}

/**
 * Exchange authorization code for access and refresh tokens
 * @param siteUrl - The base URL of the Cloudreve site
 * @param code - The authorization code from OAuth callback
 * @param pkceVerifier - The PKCE code verifier used during authorization
 * @returns TokenResponse containing access_token, refresh_token, etc.
 * @throws ValidationError on failure
 */
export async function exchangeTokens(
  siteUrl: string,
  code: string,
  pkceVerifier: string
): Promise<TokenResponse> {
  const url = new URL("/api/v4/session/oauth/token", siteUrl);
  const endpoint = url.toString();

  const body = new URLSearchParams({
    grant_type: "authorization_code",
    client_id: CLIENT_ID,
    client_secret: CLIENT_SECRET,
    code: code,
    redirect_uri: CALLBACK_PATH,
    code_verifier: pkceVerifier,
  });

  let response: Response;
  try {
    response = await fetch(endpoint, {
      method: "POST",
      headers: {
        "Content-Type": "application/x-www-form-urlencoded",
      },
      body: body.toString(),
      signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
    });
  } catch (e) {
    const message = e instanceof Error ? e.message : String(e);
    throw {
      type: "connectionFailed",
      params: { message },
      diagnostic: {
        stage: "Network / TLS handshake",
        url: endpoint,
        detail: message,
        hint: networkHint(),
      },
    } as ValidationError;
  }

  let data: unknown;
  try {
    data = await response.json();
  } catch {
    throw {
      type: "apiError",
      params: { message: `Received non-JSON response (HTTP ${response.status})` },
      diagnostic: {
        stage: "API response",
        url: endpoint,
        status: response.status,
        detail: "Received non-JSON response (possible proxy or Cloudflare Access login page).",
        hint: httpHint(response.status) ?? "Confirm the site URL points directly to Cloudreve and /api/v4/* bypasses interactive login walls.",
      },
    } as ValidationError;
  }

  if (!response.ok) {
    const errorData = data as TokenErrorResponse;
    const message = errorData.error_description || errorData.error || "Token exchange failed";
    throw {
      type: "apiError",
      params: { message },
      diagnostic: {
        stage: "HTTP response",
        url: endpoint,
        status: response.status,
        detail: message,
        hint: httpHint(response.status),
      },
    } as ValidationError;
  }

  if (typeof data !== "object" || data === null || !("access_token" in data)) {
    throw {
      type: "apiError",
      params: { message: "Invalid token response from server: " + JSON.stringify(data) },
      diagnostic: {
        stage: "API response",
        url: endpoint,
        status: response.status,
        detail: "Missing access_token in OAuth response.",
      },
    } as ValidationError;
  }

  return data as TokenResponse;
}

/**
 * Validate site version by pinging the API endpoint
 * @param siteUrl - The base URL of the Cloudreve site
 * @returns The version string if valid, throws a ValidationError otherwise
 */
export async function validateSiteVersion(siteUrl: string): Promise<string> {
  const endpoint = new URL("/api/v4/site/ping", siteUrl).toString();
  let response: Response;
  try {
    response = await fetch(endpoint, {
      signal: AbortSignal.timeout(REQUEST_TIMEOUT_MS),
    });
  } catch (e) {
    const message = e instanceof Error ? e.message : String(e);
    throw {
      type: "connectionFailed",
      params: { message },
      diagnostic: {
        stage: "Network / TLS handshake",
        url: endpoint,
        detail: message,
        hint: networkHint(),
      },
    } as ValidationError;
  }

  if (!response.ok) {
    throw {
      type: "httpError",
      params: { status: String(response.status) },
      diagnostic: {
        stage: "HTTP response",
        url: endpoint,
        status: response.status,
        detail: `Server returned HTTP ${response.status} (${response.statusText || "error"})`,
        hint: httpHint(response.status),
      },
    } as ValidationError;
  }

  let data: PingResponse;
  try {
    data = (await response.json()) as PingResponse;
  } catch {
    throw {
      type: "apiError",
      params: { message: "Received non-JSON response from /api/v4/site/ping" },
      diagnostic: {
        stage: "API response",
        url: endpoint,
        status: response.status,
        detail: "Received non-JSON response (possible proxy or Cloudflare Access login page).",
        hint: "Verify /api/v4/site/ping returns JSON directly without an HTML login redirect.",
      },
    } as ValidationError;
  }
  if (data.code !== 0) {
    throw {
      type: "apiError",
      params: { message: data.msg || "Unknown error" },
      diagnostic: {
        stage: "API response",
        url: endpoint,
        status: response.status,
        detail: data.msg || `API code ${data.code}`,
      },
    } as ValidationError;
  }

  // Normalize version: servers built from git tags report e.g. "v4.20.0-pro"
  const version = data.data.trim().replace(/^v/i, "").replace(/-pro$/, "");

  // Check if version is >= MIN_VERSION
  if (compareSemver(version, MIN_VERSION) < 0) {
    throw {
      type: "versionTooLow",
      params: { version, minVersion: MIN_VERSION },
    } as ValidationError;
  }

  return version;
}

/**
 * Type guard to check if an error is a ValidationError
 */
export function isValidationError(error: unknown): error is ValidationError {
  return (
    typeof error === "object" &&
    error !== null &&
    "type" in error &&
    "params" in error
  );
}
