import {
  alpha,
  Alert,
  Box,
  Button,
  ButtonGroup,
  Chip,
  Divider,
  IconButton,
  InputAdornment,
  LinearProgress,
  List,
  Stack,
  TextField,
  Tooltip,
  Typography,
} from "@mui/material";
import {
  Cancel as CancelIcon,
  CheckCircle as CheckCircleIcon,
  Close as CloseIcon,
  CloudSync as CloudSyncIcon,
  Folder as FolderIcon,
  Search as SearchIcon,
  SyncAlt as SyncAltIcon,
} from "@mui/icons-material";
import { invoke } from "@tauri-apps/api/core";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { useCallback, useEffect, useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import type { StatusSummary } from "./popup/types";
import { formatBytes } from "./popup/utils";
import DriveChips from "./popup/DriveChips";
import TaskItem from "./popup/TaskItem";
import ConflictItem from "./popup/ConflictItem";

type TransferFilter = "all" | "active" | "conflicts" | "failed" | "completed";

export default function Transfers() {
  const { t } = useTranslation();
  const [selectedDrive, setSelectedDrive] = useState<string | null>(null);
  const [snapshot, setSnapshot] = useState<{ drive: string | null; summary: StatusSummary } | null>(null);
  const [pollError, setPollError] = useState<{ drive: string | null; message: string } | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [revision, setRevision] = useState(0);
  const [filter, setFilter] = useState<TransferFilter>("all");
  const [search, setSearch] = useState("");
  const [syncing, setSyncing] = useState(false);
  const error = pollError?.drive === selectedDrive ? pollError.message : null;
  const summary = !error && snapshot?.drive === selectedDrive ? snapshot.summary : null;
  const refresh = () => setRevision((value) => value + 1);

  useEffect(() => {
    let active = true;
    let timeout: ReturnType<typeof setTimeout>;
    const poll = async () => {
      try {
        const result = await invoke<StatusSummary>("get_status_summary", { driveId: selectedDrive });
        if (active) {
          setSnapshot({ drive: selectedDrive, summary: result });
          setPollError(null);
        }
      } catch (e) {
        if (active) {
          setPollError({ drive: selectedDrive, message: String(e) });
        }
      } finally {
        if (active) timeout = setTimeout(poll, 1000);
      }
    };
    void poll();
    return () => {
      active = false;
      clearTimeout(timeout);
    };
  }, [selectedDrive, revision]);

  const handleAddDrive = async () => {
    try {
      await invoke("show_add_drive_window");
    } catch (e) {
      setActionError(String(e));
    }
  };

  const handleCancel = async (driveId: string, path: string) => {
    try {
      await invoke("cancel_transfer", { driveId, path });
      refresh();
    } catch (e) {
      setActionError(String(e));
    }
  };

  const handleSyncNow = async () => {
    setSyncing(true);
    try {
      await invoke("sync_now");
      refresh();
    } catch (e) {
      setActionError(String(e));
    } finally {
      setSyncing(false);
    }
  };

  const handleResolveAll = async (action: "keep_remote" | "overwrite_remote") => {
    try {
      await invoke("resolve_all_conflicts", {
        driveId: selectedDrive,
        action,
      });
      refresh();
    } catch (e) {
      setActionError(String(e));
    }
  };

  const activeTasks = useMemo(() => summary?.active_tasks ?? [], [summary]);
  const finishedTasks = useMemo(() => summary?.finished_tasks ?? [], [summary]);
  const pendingConflicts = useMemo(() => summary?.pending_conflicts ?? [], [summary]);

  const stats = useMemo(() => {
    let totalSpeed = 0;
    for (const task of activeTasks) {
      totalSpeed += task.live_progress?.speed_bytes_per_sec ?? 0;
    }
    const failedCount = finishedTasks.filter((task) => task.status === "Failed" || task.status === "Cancelled").length;
    const completedCount = finishedTasks.filter((task) => task.status === "Completed").length;
    return {
      totalSpeed,
      failedCount,
      completedCount,
      allCount: activeTasks.length + pendingConflicts.length + finishedTasks.length,
    };
  }, [activeTasks, pendingConflicts, finishedTasks]);

  const query = search.trim().toLowerCase();
  const matchesQuery = useCallback(
    (localPath: string, errorText?: string) =>
      !query || localPath.toLowerCase().includes(query) || (errorText ?? "").toLowerCase().includes(query),
    [query],
  );

  const visibleConflicts = useMemo(
    () =>
      filter === "all" || filter === "conflicts"
        ? pendingConflicts.filter((c) => matchesQuery(c.local_path))
        : [],
    [pendingConflicts, filter, matchesQuery],
  );
  const visibleActive = useMemo(
    () =>
      filter === "all" || filter === "active"
        ? activeTasks.filter((tItem) => matchesQuery(tItem.local_path, tItem.error))
        : [],
    [activeTasks, filter, matchesQuery],
  );
  const visibleFinished = useMemo(
    () =>
      finishedTasks.filter((tItem) => {
        if (filter === "active" || filter === "conflicts") return false;
        if (filter === "failed" && tItem.status !== "Failed" && tItem.status !== "Cancelled") return false;
        if (filter === "completed" && tItem.status !== "Completed") return false;
        return matchesQuery(tItem.local_path, tItem.error);
      }),
    [finishedTasks, filter, matchesQuery],
  );

  const hasActiveTasks = activeTasks.length > 0;
  const hasPendingConflicts = pendingConflicts.length > 0;
  const hasVisibleConflicts = visibleConflicts.length > 0;
  const hasVisibleActive = visibleActive.length > 0;
  const hasVisibleFinished = visibleFinished.length > 0;
  const isEmpty = !hasVisibleConflicts && !hasVisibleActive && !hasVisibleFinished;
  const hasFilter = filter !== "all" || query.length > 0;

  return (
    <Box
      sx={{
        height: "100vh",
        display: "flex",
        flexDirection: "column",
        bgcolor: "background.paper",
        overflow: "hidden",
      }}
    >
      {/* Header */}
      <Box
        sx={{
          px: 2,
          pt: 1.5,
          pb: 1.25,
          borderBottom: 1,
          borderColor: "divider",
          bgcolor: (theme) => (theme.palette.mode === "dark" ? theme.palette.grey[900] : theme.palette.grey[50]),
        }}
      >
        <Box
          sx={{
            display: "flex",
            alignItems: "center",
            justifyContent: "space-between",
            mb: 1,
          }}
        >
          <Box sx={{ display: "flex", alignItems: "center", gap: 1 }}>
            <SyncAltIcon sx={{ color: "primary.main" }} />
            <Typography variant="h6" fontWeight={600}>
              {t("transfers.title", "Transfers")}
            </Typography>
          </Box>
          <Stack direction="row" spacing={0.5} alignItems="center">
            <Button
              size="small"
              variant="outlined"
              startIcon={<CloudSyncIcon fontSize="small" />}
              onClick={handleSyncNow}
              disabled={syncing}
            >
              {t("popup.syncNow", "Sync now")}
            </Button>
            <IconButton
              size="small"
              onClick={() => getCurrentWindow().close()}
              aria-label={t("popup.close", "Close")}
            >
              <CloseIcon fontSize="small" />
            </IconButton>
          </Stack>
        </Box>
        <DriveChips
          drives={snapshot?.summary.drives ?? []}
          selectedDrive={selectedDrive}
          onDriveSelect={setSelectedDrive}
          onAddDrive={handleAddDrive}
        />
      </Box>

      {/* KPI Summary & Filters */}
      {summary && (
        <Box sx={{ px: 2, pt: 1.5, pb: 1, borderBottom: 1, borderColor: "divider" }}>
          <Box
            sx={{
              display: "grid",
              gridTemplateColumns: "repeat(3, minmax(0, 1fr))",
              gap: 1,
              mb: 1.25,
            }}
          >
            <Box
              sx={{
                p: 1.25,
                borderRadius: 1.5,
                border: 1,
                borderColor: hasActiveTasks ? "primary.main" : "divider",
                bgcolor: (theme) =>
                  hasActiveTasks ? alpha(theme.palette.primary.main, theme.palette.mode === "dark" ? 0.1 : 0.05) : "background.default",
              }}
            >
              <Typography variant="caption" color="text.secondary" sx={{ display: "block" }}>
                {t("transfers.kpiActive", "Active")}
              </Typography>
              <Typography variant="subtitle1" fontWeight={700} sx={{ fontVariantNumeric: "tabular-nums", lineHeight: 1.25 }}>
                {activeTasks.length}
              </Typography>
              <Typography variant="caption" color="primary.main" sx={{ fontVariantNumeric: "tabular-nums" }}>
                {hasActiveTasks ? `${formatBytes(stats.totalSpeed)}/s` : t("transfers.idle", "Idle")}
              </Typography>
            </Box>
            <Box
              sx={{
                p: 1.25,
                borderRadius: 1.5,
                border: 1,
                borderColor: hasPendingConflicts ? "warning.main" : "divider",
                bgcolor: (theme) =>
                  hasPendingConflicts ? alpha(theme.palette.warning.main, theme.palette.mode === "dark" ? 0.12 : 0.07) : "background.default",
              }}
            >
              <Typography variant="caption" color="text.secondary" sx={{ display: "block" }}>
                {t("popup.conflicts", "Conflicts")}
              </Typography>
              <Typography
                variant="subtitle1"
                fontWeight={700}
                color={hasPendingConflicts ? "warning.main" : "text.primary"}
                sx={{ fontVariantNumeric: "tabular-nums", lineHeight: 1.25 }}
              >
                {pendingConflicts.length}
              </Typography>
              <Typography variant="caption" color="text.secondary">
                {hasPendingConflicts ? t("transfers.needsAction", "Needs action") : t("transfers.clear", "Clear")}
              </Typography>
            </Box>
            <Box
              sx={{
                p: 1.25,
                borderRadius: 1.5,
                border: 1,
                borderColor: stats.failedCount > 0 ? "error.main" : "divider",
                bgcolor: (theme) =>
                  stats.failedCount > 0 ? alpha(theme.palette.error.main, theme.palette.mode === "dark" ? 0.1 : 0.05) : "background.default",
              }}
            >
              <Typography variant="caption" color="text.secondary" sx={{ display: "block" }}>
                {t("popup.recent", "Recent")}
              </Typography>
              <Typography variant="subtitle1" fontWeight={700} sx={{ fontVariantNumeric: "tabular-nums", lineHeight: 1.25 }}>
                {finishedTasks.length}
              </Typography>
              <Typography variant="caption" color={stats.failedCount > 0 ? "error.main" : "success.main"} sx={{ fontVariantNumeric: "tabular-nums" }}>
                {stats.failedCount > 0
                  ? t("transfers.failedSummary", "{{done}} ok / {{fail}} failed", { done: stats.completedCount, fail: stats.failedCount })
                  : t("transfers.completedCount", "{{done}} completed", { done: stats.completedCount })}
              </Typography>
            </Box>
          </Box>
          <Stack
            direction={{ xs: "column", sm: "row" }}
            spacing={1}
            alignItems={{ xs: "stretch", sm: "center" }}
            justifyContent="space-between"
          >
            <Stack direction="row" spacing={0.75} flexWrap="wrap" useFlexGap>
              {(
                [
                  { id: "all", label: t("transfers.filterAll", "All"), count: stats.allCount, color: "primary" },
                  { id: "active", label: t("transfers.kpiActive", "Active"), count: activeTasks.length, color: "primary" },
                  { id: "conflicts", label: t("popup.conflicts", "Conflicts"), count: pendingConflicts.length, color: "warning" },
                  { id: "failed", label: t("transfers.filterFailed", "Failed"), count: stats.failedCount, color: "error" },
                  { id: "completed", label: t("transfers.filterCompleted", "Done"), count: stats.completedCount, color: "success" },
                ] as const
              ).map(({ id, label, count, color }) => (
                <Chip
                  key={id}
                  size="small"
                  clickable
                  label={`${label} (${count})`}
                  color={filter === id ? color : "default"}
                  variant={filter === id ? "filled" : "outlined"}
                  onClick={() => setFilter(id)}
                  sx={{ height: 24, fontVariantNumeric: "tabular-nums" }}
                />
              ))}
            </Stack>
            <TextField
              size="small"
              placeholder={t("transfers.searchPlaceholder", "Filter files...")}
              value={search}
              onChange={(e) => setSearch(e.target.value)}
              slotProps={{
                input: {
                  startAdornment: (
                    <InputAdornment position="start">
                      <SearchIcon sx={{ fontSize: 16, color: "text.secondary" }} />
                    </InputAdornment>
                  ),
                },
              }}
              sx={{ minWidth: { xs: 0, sm: 170 }, "& .MuiInputBase-input": { py: 0.6, fontSize: "0.82rem" } }}
            />
          </Stack>
        </Box>
      )}

      {(error || actionError) && (
        <Alert
          severity="error"
          sx={{ m: 1 }}
          onClose={actionError ? () => setActionError(null) : undefined}
        >
          {actionError || error}
        </Alert>
      )}

      {/* Task list */}
      <Box sx={{ flex: 1, overflow: "auto" }}>
        {!summary ? (
          !error && <LinearProgress aria-label={t("transfers.loading", "Loading transfers")} />
        ) : isEmpty ? (
          <Box
            sx={{
              display: "flex",
              flexDirection: "column",
              justifyContent: "center",
              alignItems: "center",
              height: "100%",
              gap: 1,
            }}
          >
            <FolderIcon sx={{ fontSize: 44, color: "text.disabled" }} />
            <Typography variant="body2" color="text.secondary">
              {hasFilter
                ? t("transfers.noFilterMatches", "No transfers match this filter")
                : t("popup.noActivity", "No recent activity")}
            </Typography>
            {hasFilter && (
              <Button
                size="small"
                variant="outlined"
                onClick={() => {
                  setFilter("all");
                  setSearch("");
                }}
              >
                {t("transfers.clearFilters", "Clear filters")}
              </Button>
            )}
          </Box>
        ) : (
          <List disablePadding>
            {/* Pending conflicts */}
            {hasVisibleConflicts && (
              <>
                <Box
                  sx={{
                    px: 2,
                    py: 1,
                    pb: 0,
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                  }}
                >
                  <Typography
                    variant="caption"
                    color="warning.main"
                    sx={{ fontWeight: 700, textTransform: "uppercase" }}
                  >
                    {t("popup.conflicts", "Conflicts")}
                  </Typography>
                  <ButtonGroup size="small" variant="text" color="warning">
                    <Button onClick={() => handleResolveAll("keep_remote")}>
                      {t("popup.keepAllRemote", "Keep all remote")}
                    </Button>
                    <Button onClick={() => handleResolveAll("overwrite_remote")}>
                      {t("popup.overwriteAllRemote", "Overwrite all remote")}
                    </Button>
                  </ButtonGroup>
                </Box>
                {visibleConflicts.map((conflict) => (
                  <ConflictItem
                    key={conflict.id}
                    conflict={conflict}
                    onResolved={refresh}
                  />
                ))}
              </>
            )}

            {hasVisibleConflicts && (hasVisibleActive || hasVisibleFinished) && (
              <Divider sx={{ my: 1 }} />
            )}

            {/* Active transfers */}
            {hasVisibleActive && (
              <>
                <Typography
                  variant="caption"
                  color="text.secondary"
                  sx={{
                    px: 2,
                    py: 1,
                    pb: 0,
                    display: "block",
                    fontWeight: 600,
                    textTransform: "uppercase",
                  }}
                >
                  {t("popup.syncing", "Syncing")}
                </Typography>
                {visibleActive.map((task) => (
                  <TaskItem
                    key={task.id}
                    task={task}
                    isActive
                    action={
                      <Tooltip title={t("transfers.cancel", "Cancel")}>
                        <IconButton
                          edge="end"
                          size="small"
                          onClick={() => handleCancel(task.drive_id, task.local_path)}
                          aria-label={t("transfers.cancel", "Cancel")}
                        >
                          <CancelIcon fontSize="small" />
                        </IconButton>
                      </Tooltip>
                    }
                  />
                ))}
              </>
            )}

            {hasVisibleActive && hasVisibleFinished && <Divider sx={{ my: 1 }} />}

            {/* Recent transfers */}
            {hasVisibleFinished && (
              <>
                <Typography
                  variant="caption"
                  color="text.secondary"
                  sx={{
                    px: 2,
                    py: 1,
                    pb: 0,
                    display: "block",
                    fontWeight: 600,
                    textTransform: "uppercase",
                  }}
                >
                  {t("popup.recent", "Recent")}
                </Typography>
                {visibleFinished.map((task) => (
                  <TaskItem key={task.id} task={task} />
                ))}
              </>
            )}
          </List>
        )}
      </Box>

      {/* Footer status */}
      <Box
        sx={{
          px: 2,
          py: 1,
          borderTop: 1,
          borderColor: "divider",
          display: "flex",
          alignItems: "center",
          gap: 1,
        }}
      >
        {hasActiveTasks ? (
          <SyncAltIcon sx={{ fontSize: 18, color: "primary.main" }} />
        ) : hasPendingConflicts ? (
          <FolderIcon sx={{ fontSize: 18, color: "warning.main" }} />
        ) : (
          <CheckCircleIcon sx={{ fontSize: 18, color: "success.main" }} />
        )}
        <Typography variant="caption" color="text.secondary" sx={{ fontVariantNumeric: "tabular-nums" }}>
          {hasActiveTasks
            ? t("popup.syncingStatus", "Syncing {{count}} file(s)...", {
                count: activeTasks.length,
              })
            : hasPendingConflicts
              ? t("popup.conflictStatus", "{{count}} conflict(s) need attention", {
                  count: pendingConflicts.length,
                })
              : t("popup.upToDate", "Your files are up to date")}
        </Typography>
      </Box>
    </Box>
  );
}
