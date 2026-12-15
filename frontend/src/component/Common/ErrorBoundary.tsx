import { useEffect } from "react";
import { useTranslation } from "react-i18next";
import { useRouteError } from "react-router";

/**
 * Root route error boundary.
 *
 * Rendered by react-router *instead of* <App/>, so there is no MUI
 * ThemeProvider, SnackbarProvider or CssBaseline around it — any MUI
 * component used here can itself crash. Keep this component plain
 * HTML/CSS with inline styles that mirror the app design (12px button
 * radius, --defaultThemeColor brand variable, system font stack).
 *
 * Most errors reaching this boundary on a fresh window are transient:
 * a stale service-worker precache after a deploy, or a render that
 * happened before the restored session was available. A reload fixes
 * both, so the primary action is always "Reload page".
 */

const CHUNK_LOAD_ERROR = /dynamically imported module|Loading chunk|ChunkLoadError|Importing a module script failed/i;
const AUTO_RELOAD_KEY = "cloudreve:auto-reload-at";
const AUTO_RELOAD_COOLDOWN_MS = 30_000;

/** True for errors caused by a stale precache serving a chunk from a previous deploy. */
export function isChunkLoadError(message: string): boolean {
  return CHUNK_LOAD_ERROR.test(message);
}

/** Reload at most once per cooldown window so a broken deploy cannot loop forever. */
export function shouldAutoReload(message: string, storage: Pick<Storage, "getItem" | "setItem">, now = Date.now()): boolean {
  if (!isChunkLoadError(message)) {
    return false;
  }
  try {
    const last = Number(storage.getItem(AUTO_RELOAD_KEY) ?? 0);
    if (Number.isFinite(last) && now - last < AUTO_RELOAD_COOLDOWN_MS) {
      return false;
    }
    storage.setItem(AUTO_RELOAD_KEY, String(now));
    return true;
  } catch {
    return true;
  }
}

function ErrorBoundary() {
  const error = useRouteError() as Error | undefined;
  const { t } = useTranslation();

  useEffect(() => {
    const loader = document.getElementById("app-loader");
    if (loader) loader.style.display = "none";
  }, []);

  const message = error?.toString() ?? "";
  const isMinifiedReactError = message.includes("Minified React error");

  useEffect(() => {
    if (message && shouldAutoReload(message, window.sessionStorage)) {
      const timer = window.setTimeout(() => window.location.reload(), 800);
      return () => window.clearTimeout(timer);
    }
  }, [message]);

  return (
    <div className="cr-error-page" style={styles.page} role="alert">
      <style>{`@media (prefers-color-scheme: dark) {
        .cr-error-page { background-color: #121212 !important; color: #e0e0e0 !important; }
        .cr-error-card { background-color: #1e1e1e !important; border-color: rgba(255,255,255,0.12) !important; }
        .cr-error-secondary { border-color: rgba(255,255,255,0.23) !important; color: #e0e0e0 !important; }
        .cr-error-details { color: #a8a8a8 !important; }
      }`}</style>
      <main className="cr-error-card" style={styles.card}>
        <span style={styles.iconBadge} aria-hidden="true">
          <svg viewBox="0 0 24 24" width="30" height="30" fill="currentColor" focusable="false">
            <path d="M10.909 2.782a2.25 2.25 0 0 1 2.975.74l.083.138 7.759 14.009a2.25 2.25 0 0 1-1.814 3.334l-.154.006H4.242A2.25 2.25 0 0 1 2.2 17.812l.072-.143L10.03 3.66a2.25 2.25 0 0 1 .879-.878ZM12 16.002a.999.999 0 1 0 0 1.997.999.999 0 0 0 0-1.997Zm-.002-8.004a1 1 0 0 0-.993.884L11 8.998 11 14l.007.117a1 1 0 0 0 1.987 0l.006-.117L13 8.998l-.007-.117a1 1 0 0 0-.994-.883Z" />
          </svg>
        </span>
        <h1 style={styles.title}>{t("common:renderErrorTitle", { defaultValue: "Something went wrong" })}</h1>
        <p style={styles.body}>
          {t("common:renderErrorHint", {
            defaultValue:
              "Your files are safe — nothing was changed. This usually happens right after an update or when opening a link in a fresh window, and a reload fixes it.",
          })}
        </p>
        {isMinifiedReactError && (
          <p style={styles.body}>
            {t("common:renderErrorReactHint", {
              defaultValue: "The app hit a temporary rendering problem while it was still starting up.",
            })}
          </p>
        )}
        <div style={styles.actions}>
          <button type="button" style={styles.primaryButton} onClick={() => window.location.reload()}>
            {t("common:reloadPage", { defaultValue: "Reload page" })}
          </button>
          <a className="cr-error-secondary" style={styles.secondaryButton} href="/">
            {t("common:goHome", { defaultValue: "Go to homepage" })}
          </a>
        </div>
        {!!error && (
          <details className="cr-error-details" style={styles.details}>
            <summary style={styles.summary}>{t("common:errorDetails")}</summary>
            <pre style={styles.pre}>
              <code>{message}</code>
            </pre>
            {error.stack && (
              <pre style={styles.pre}>
                <code>{error.stack}</code>
              </pre>
            )}
          </details>
        )}
      </main>
    </div>
  );
}

const styles: Record<string, React.CSSProperties> = {
  page: {
    minHeight: "100dvh",
    display: "flex",
    alignItems: "center",
    justifyContent: "center",
    padding: "24px 16px",
    boxSizing: "border-box",
    backgroundColor: "#f5f5f5",
    color: "#1a1a1a",
    fontFamily:
      'system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif',
  },
  card: {
    width: "100%",
    maxWidth: 440,
    boxSizing: "border-box",
    textAlign: "center",
    backgroundColor: "#ffffff",
    border: "1px solid rgba(0,0,0,0.12)",
    borderRadius: 16,
    padding: "36px 28px 28px",
    boxShadow: "0 8px 32px rgba(0,0,0,0.08)",
  },
  iconBadge: {
    display: "inline-flex",
    alignItems: "center",
    justifyContent: "center",
    width: 64,
    height: 64,
    borderRadius: "50%",
    marginBottom: 20,
    color: "#b26a00",
    backgroundColor: "rgba(255, 193, 7, 0.18)",
  },
  title: {
    margin: "0 0 12px",
    fontSize: 22,
    fontWeight: 600,
    lineHeight: 1.3,
  },
  body: {
    margin: "0 0 12px",
    fontSize: 15,
    lineHeight: 1.55,
    opacity: 0.75,
  },
  actions: {
    display: "flex",
    gap: 12,
    justifyContent: "center",
    flexWrap: "wrap",
    marginTop: 24,
  },
  primaryButton: {
    appearance: "none",
    border: "none",
    cursor: "pointer",
    borderRadius: 12,
    padding: "10px 22px",
    fontSize: 15,
    fontWeight: 500,
    fontFamily: "inherit",
    color: "#ffffff",
    backgroundColor: "var(--defaultThemeColor, #1976d2)",
  },
  secondaryButton: {
    display: "inline-flex",
    alignItems: "center",
    boxSizing: "border-box",
    borderRadius: 12,
    padding: "10px 22px",
    fontSize: 15,
    fontWeight: 500,
    fontFamily: "inherit",
    textDecoration: "none",
    color: "inherit",
    border: "1px solid rgba(0,0,0,0.23)",
    backgroundColor: "transparent",
  },
  details: {
    marginTop: 24,
    textAlign: "left",
    fontSize: 13,
    color: "#666666",
  },
  summary: {
    cursor: "pointer",
    textAlign: "center",
  },
  pre: {
    overflowX: "auto",
    whiteSpace: "pre-wrap",
    wordBreak: "break-word",
    fontSize: 12,
    lineHeight: 1.5,
    margin: "10px 0 0",
  },
};

export default ErrorBoundary;
