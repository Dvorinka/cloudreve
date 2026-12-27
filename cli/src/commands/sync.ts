import type { Context } from "../composition.js";
import { arg } from "../input.js";
import { CliError } from "../output/errors.js";

export async function syncStatus(c: Context) {
  const summary = await c.sync.status();

  if (c.inv.flags["fail-on-issues"] && Object.values(summary.issues).some((count) => count > 0)) {
    throw new CliError("sync", "Sync status has issues that need attention", 1, summary);
  }

  return summary;
}

export async function conflictList(c: Context) {
  const conflicts = await c.sync.listConflicts();
  const state = c.inv.flags.state === undefined ? undefined : String(c.inv.flags.state);

  if (state && !["pending", "override", "keep_remote", "save_as_new"].includes(state)) {
    throw new CliError("usage", "--state must be pending, override, keep_remote or save_as_new");
  }

  return state ? conflicts.filter((item) => item.conflict_state === state) : conflicts;
}

export async function conflictShow(c: Context) {
  return c.sync.getConflict(arg(c.inv, 0));
}

export async function conflictResolve(
  c: Context,
  action?: "keep-local" | "keep-remote" | "save-as-new",
) {
  const target = arg(c.inv, 0);
  const keepLocal = !!c.inv.flags["keep-local"];
  const keepRemote = !!c.inv.flags["keep-remote"];
  const saveAsNew = !!c.inv.flags["save-as-new"];
  const selected = [keepLocal, keepRemote, saveAsNew].filter(Boolean).length;

  if (action && selected > 0) {
    throw new CliError(
      "usage",
      "Do not combine an action subcommand with --keep-local/--keep-remote/--save-as-new",
    );
  }

  if (!action && selected !== 1) {
    throw new CliError("usage", "Choose exactly one: --keep-local, --keep-remote or --save-as-new");
  }

  const chosen = action ?? (keepLocal ? "keep-local" : keepRemote ? "keep-remote" : "save-as-new");

  return c.sync.resolveConflict(target, chosen);
}

export async function syncTasks(c: Context) {
  const status = c.inv.flags.status === undefined ? undefined : String(c.inv.flags.status);

  if (status && !["pending", "running", "completed", "failed", "cancelled"].includes(status)) {
    throw new CliError(
      "usage",
      "--status must be pending, running, completed, failed or cancelled",
    );
  }

  return c.sync.listTasks(status);
}

export async function syncRetry(c: Context) {
  const ids = [...c.inv.args];
  const allFailed = !!c.inv.flags["all-failed"];
  const allCancelled = !!c.inv.flags["all-cancelled"];

  if (!ids.length && !allFailed && !allCancelled) {
    throw new CliError("usage", "Choose task IDs, --all-failed or --all-cancelled");
  }

  return c.sync.retryTasks({ ids, allFailed, allCancelled });
}

export async function syncReconcile(c: Context) {
  return c.sync.reconcileDrift();
}
