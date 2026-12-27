import {
  alpha,
  Alert,
  Box,
  Button,
  ButtonGroup,
  Chip,
  Divider,
  IconButton,
  LinearProgress,
  List,
  Stack,
  Tooltip,
  Typography,
} from "@mui/material";
import {
  Close as CloseIcon,
  CloudSync as CloudSyncIcon,
  DeleteOutline as TrashIcon,
  FolderOpen as FolderOpenIcon,
  Folder as FolderIcon,
  CheckCircle as CheckCircleIcon,
  CheckCircleOutline as CheckCircleOutlineIcon,
  Refresh as RefreshIcon,
  SyncAlt as SyncAltIcon,
} from "@mui/icons-material";
import { listen } from "@tauri-apps/api/event";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { invoke } from "@tauri-apps/api/core";
import { getCurrentWindow } from "@tauri-apps/api/window";
import { useTranslation } from "react-i18next";
import Settings from "../../common/icons/Settings";
import CloudreveLogo from "../../common/CloudreveLogo";
import type { StatusSummary } from "./types";
import { formatBytes } from "./utils";
import DriveChips from "./DriveChips";
import TaskItem from "./TaskItem";
import ConflictItem from "./ConflictItem";

export default function Popup() {
  const { t } = useTranslation();
  const [summary, setSummary] = useState<StatusSummary | null>(null);
  const [selectedDrive, setSelectedDrive] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState(false);
  const [connected, setConnected] = useState(true);
  const [syncing, setSyncing] = useState(false);
  const isFetchingRef = useRef(false);
  const suppressBlurCloseUntilRef = useRef(0);

  // Close the tray popup on ordinary focus loss, but keep it alive while a native
  // context menu is open. On Linux/Wayland and macOS, opening the browser/system
  // right-click menu can temporarily move focus away from the webview; closing
  // immediately would destroy the popup before the user can choose a menu item.
  useEffect(() => {
    let unlisten: () => void;
    const currentWindow = getCurrentWindow();
    const handleContextMenu = () => {
      suppressBlurCloseUntilRef.current = Date.now() + 3000;
    };
    const handlePointerDown = (event: PointerEvent) => {
      if (event.button !== 2) {
        suppressBlurCloseUntilRef.current = 0;
      }
    };

    window.addEventListener("contextmenu", handleContextMenu);
    window.addEventListener("pointerdown", handlePointerDown);

    currentWindow
      .onFocusChanged(({ payload: focused }) => {
        if (focused) {
          suppressBlurCloseUntilRef.current = 0;
          return;
        }

        if (Date.now() < suppressBlurCloseUntilRef.current) {
          return;
        }

        currentWindow.close();
      })
      .then((fn) => {
        unlisten = fn;
      });

    return () => {
      window.removeEventListener("contextmenu", handleContextMenu);
      window.removeEventListener("pointerdown", handlePointerDown);
      if (unlisten) {
        unlisten();
      }
    };
  }, []);

  // Fetch status summary
  const fetchSummary = useCallback(async () => {
    if (isFetchingRef.current) return;

    isFetchingRef.current = true;
    try {
      const result = await invoke<StatusSummary>("get_status_summary", {
        driveId: selectedDrive,
      });
      setSummary(result);
      setLoadError(false);
    } catch (error) {
      console.error("Failed to fetch status summary:", error);
      setLoadError(true);
    } finally {
      isFetchingRef.current = false;
      setLoading(false);
    }
  }, [selectedDrive]);

  // Initial fetch and polling
  useEffect(() => {
    const initialTimer = window.setTimeout(() => {
      void fetchSummary();
    }, 0);

    const intervalId = setInterval(() => {
      void fetchSummary();
    }, 1000);

    return () => {
      window.clearTimeout(initialTimer);
      clearInterval(intervalId);
    };
  }, [fetchSummary]);

  // Track server connectivity pushed by the sync service so the footer can
  // say "offline" instead of implying everything is up to date.
  useEffect(() => {
    let unlisten: (() => void) | undefined;
    listen<{ data?: { connected?: boolean } }>(
      "ConnectionStatusChanged",
      (event) => {
        const payload = event.payload as {
          data?: { connected?: boolean };
        };
        setConnected(payload?.data?.connected !== false);
      },
    ).then((fn) => {
      unlisten = fn;
    });
    return () => unlisten?.();
  }, []);

  const handleSyncNow = async () => {
    setSyncing(true);
    try {
      await invoke("sync_now");
      fetchSummary();
    } catch (error) {
      console.error("Failed to sync now:", error);
    } finally {
      setSyncing(false);
    }
  };

  const handleDriveSelect = (driveId: string | null) => {
    setSelectedDrive(driveId);
  };

  const handleAddDrive = async () => {
    try {
      await invoke("show_add_drive_window");
    } catch (error) {
      console.error("Failed to open add drive window:", error);
    }
  };

  const handleSettings = async () => {
    try {
      await invoke("show_settings_window");
    } catch (error) {
      console.error("Failed to open settings window:", error);
    }
  };

  const handleTrash = async () => {
    try {
      await invoke("show_trash_window");
    } catch (error) {
      console.error("Failed to open trash window:", error);
    }
  };

  const handleTransfers = async () => {
    try {
      await invoke("show_transfers_window");
    } catch (error) {
      console.error("Failed to open transfers window:", error);
    }
  };

  const handleResolveAll = async (action: "keep_remote" | "overwrite_remote") => {
    try {
      await invoke("resolve_all_conflicts", {
        driveId: selectedDrive,
        action,
      });
      fetchSummary();
    } catch (error) {
      console.error("Failed to resolve all conflicts:", error);
    }
  };

  const hasActiveTasks =
    summary?.active_tasks && summary.active_tasks.length > 0;
  const hasFinishedTasks =
    summary?.finished_tasks && summary.finished_tasks.length > 0;
  const hasPendingConflicts =
    summary?.pending_conflicts && summary.pending_conflicts.length > 0;

  const focusedDrive = useMemo(() => {
    const drives = summary?.drives ?? [];
    if (selectedDrive) return drives.find((d) => d.id === selectedDrive) ?? null;
    if (drives.length === 1) return drives[0];
    return null;
  }, [summary?.drives, selectedDrive]);

  const throughput = useMemo(() => {
    const active = summary?.active_tasks ?? [];
    if (active.length === 0) return null;
    let totalSpeed = 0;
    let sumProgress = 0;
    for (const task of active) {
      totalSpeed += task.live_progress?.speed_bytes_per_sec ?? 0;
      sumProgress += task.live_progress?.progress ?? task.progress ?? 0;
    }
    return {
      count: active.length,
      totalSpeed,
      avgPct: Math.max(0, Math.min(100, Math.round((sumProgress / active.length) * 100))),
    };
  }, [summary?.active_tasks]);

  const statusPill = !connected
    ? { label: t("popup.offlineShort", "Offline"), color: "warning" as const }
    : hasPendingConflicts
      ? {
          label: t("popup.conflictPill", "{{count}} conflict(s)", {
            count: summary?.pending_conflicts.length ?? 0,
          }),
          color: "warning" as const,
        }
      : hasActiveTasks
        ? {
            label: t("popup.syncingPill", "Syncing {{count}}", {
              count: summary?.active_tasks.length ?? 0,
            }),
            color: "primary" as const,
          }
        : { label: t("popup.connected", "Connected"), color: "success" as const };

  const handleOpenFocusedDrive = async () => {
    if (!focusedDrive) return;
    try {
      await invoke("show_file_in_explorer", { path: focusedDrive.sync_path });
    } catch (error) {
      console.error("Failed to open folder:", error);
    }
  };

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
      {/* Header — deep drag region: the popup has no native decorations on
          any platform, so this is the only way to move it. Buttons inside
          stay clickable (Tauri excludes interactive elements from drag). */}
      <Box
        data-tauri-drag-region="deep"
        sx={{
          px: 2,
          pt: 1.5,
          pb: 1.25,
          borderBottom: 1,
          borderColor: "divider",
          backgroundColor: (theme) =>
            theme.palette.mode === "light" ? theme.palette.grey[100] : theme.palette.grey[900],
        }}
      >
        {/* Top row: Logo, Status pill, and Actions */}
        <Box
          sx={{
            display: "flex",
            alignItems: "center",
            justifyContent: "space-between",
            mb: 1.25,
          }}
        >
          <Box sx={{ display: "flex", alignItems: "center", gap: 1, minWidth: 0 }}>
            <CloudreveLogo height={24} />
            <Chip
              size="small"
              icon={
                <Box
                  component="span"
                  sx={{
                    width: 7,
                    height: 7,
                    borderRadius: "50%",
                    ml: 1,
                    bgcolor: `${statusPill.color}.main`,
                  }}
                />
              }
              label={statusPill.label}
              sx={{
                height: 22,
                fontSize: "0.7rem",
                fontVariantNumeric: "tabular-nums",
                bgcolor: (theme) => alpha(theme.palette[statusPill.color].main, theme.palette.mode === "dark" ? 0.16 : 0.12),
                color: `${statusPill.color}.main`,
              }}
            />
          </Box>
          <Box sx={{ display: "flex", alignItems: "center", flexShrink: 0 }}>
            <Tooltip title={t("popup.syncNow", "Sync now")}>
              <span>
                <IconButton
                  size="small"
                  onClick={handleSyncNow}
                  disabled={syncing}
                  aria-label={t("popup.syncNow", "Sync now")}
                >
                  <CloudSyncIcon fontSize="small" />
                </IconButton>
              </span>
            </Tooltip>
            <Tooltip title={t("transfers.title", "Transfers")}>
              <IconButton
                size="small"
                onClick={handleTransfers}
                aria-label={t("transfers.title", "Transfers")}
              >
                <SyncAltIcon fontSize="small" />
              </IconButton>
            </Tooltip>
            <Tooltip title={t("trash.title", "Trash")}>
              <IconButton
                size="small"
                onClick={handleTrash}
                aria-label={t("trash.title", "Trash")}
              >
                <TrashIcon fontSize="small" />
              </IconButton>
            </Tooltip>
            <Tooltip title={t("settings.title", "Settings")}>
              <IconButton size="small" onClick={handleSettings} aria-label={t("settings.title", "Settings")}>
                <Settings fontSize="small" />
              </IconButton>
            </Tooltip>
            <Tooltip title={t("popup.close", "Close")}>
              <IconButton
                size="small"
                onClick={() => getCurrentWindow().close()}
                aria-label={t("popup.close", "Close")}
              >
                <CloseIcon fontSize="small" />
              </IconButton>
            </Tooltip>
          </Box>
        </Box>

        {/* Drive filter chips */}
        <DriveChips
          drives={summary?.drives ?? []}
          selectedDrive={selectedDrive}
          onDriveSelect={handleDriveSelect}
          onAddDrive={handleAddDrive}
        />

        {focusedDrive && (
          <Stack
            direction="row"
            spacing={1}
            alignItems="center"
            justifyContent="space-between"
            sx={{
              mt: 1,
              px: 1.25,
              py: 0.75,
              borderRadius: 1.5,
              border: 1,
              borderColor: "divider",
              bgcolor: "background.paper",
            }}
          >
            <Box sx={{ minWidth: 0, flex: 1 }}>
              <Typography variant="caption" fontWeight={600} noWrap sx={{ display: "block" }}>
                {focusedDrive.name}
              </Typography>
              <Typography variant="caption" color="text.secondary" noWrap sx={{ display: "block", fontFamily: "monospace", fontSize: "0.7rem" }}>
                {focusedDrive.sync_path}
              </Typography>
            </Box>
            <Button
              size="small"
              variant="text"
              startIcon={<FolderOpenIcon sx={{ fontSize: 16 }} />}
              onClick={handleOpenFocusedDrive}
              sx={{ flexShrink: 0, py: 0.25 }}
            >
              {t("popup.openFolderShort", "Open")}
            </Button>
          </Stack>
        )}
      </Box>

      {/* Live Throughput Banner */}
      {throughput && (
        <Box
          sx={{
            px: 2,
            py: 1,
            borderBottom: 1,
            borderColor: "divider",
            bgcolor: (theme) => alpha(theme.palette.primary.main, theme.palette.mode === "dark" ? 0.12 : 0.06),
          }}
        >
          <Stack direction="row" justifyContent="space-between" alignItems="center" sx={{ mb: 0.5 }}>
            <Typography variant="caption" fontWeight={600} color="primary.main">
              {t("popup.syncingStatus", "Syncing {{count}} file(s)...", { count: throughput.count })}
            </Typography>
            <Typography variant="caption" color="text.secondary" sx={{ fontVariantNumeric: "tabular-nums" }}>
              {formatBytes(throughput.totalSpeed)}/s - {throughput.avgPct}%
            </Typography>
          </Stack>
          <LinearProgress variant="determinate" value={throughput.avgPct} sx={{ height: 4 }} />
        </Box>
      )}

      {/* Task List */}
      <Box sx={{ flex: 1, overflow: "auto" }}>
        {loading ? (
          <Box
            sx={{
              display: "flex",
              justifyContent: "center",
              alignItems: "center",
              height: "100%",
            }}
          >
            <Typography variant="body2" color="text.secondary">
              {t("popup.loading", "Loading...")}
            </Typography>
          </Box>
        ) : loadError && !summary ? (
          <Alert severity="error" sx={{ m: 2 }}>
            {t(
              "popup.loadError",
              "Couldn't load sync status. Retrying automatically...",
            )}
          </Alert>
        ) : !hasPendingConflicts && !hasActiveTasks && !hasFinishedTasks ? (
          <Box
            sx={{
              display: "flex",
              flexDirection: "column",
              justifyContent: "center",
              alignItems: "center",
              height: "100%",
              gap: 1.25,
              px: 3,
              textAlign: "center",
            }}
          >
            <Box
              sx={{
                width: 52,
                height: 52,
                borderRadius: "50%",
                display: "flex",
                alignItems: "center",
                justifyContent: "center",
                bgcolor: (theme) => alpha(theme.palette.success.main, theme.palette.mode === "dark" ? 0.16 : 0.12),
                color: "success.main",
              }}
            >
              <CheckCircleOutlineIcon sx={{ fontSize: 28 }} />
            </Box>
            <Typography variant="body2" fontWeight={600}>
              {t("popup.upToDate", "Your files are up to date")}
            </Typography>
            <Typography variant="caption" color="text.secondary">
              {t("popup.noActivity", "No recent activity")}
            </Typography>
            <Button
              size="small"
              variant="outlined"
              startIcon={<CloudSyncIcon />}
              onClick={handleSyncNow}
              disabled={syncing}
              sx={{ mt: 0.5 }}
            >
              {t("popup.syncNow", "Sync now")}
            </Button>
          </Box>
        ) : (
          <List disablePadding>
            {/* Pending Conflicts */}
            {hasPendingConflicts && (
              <>
                <Box
                  sx={{
                    px: 2,
                    py: 1,
                    pb: 0,
                    display: "flex",
                    alignItems: "center",
                    justifyContent: "space-between",
                    gap: 1,
                  }}
                >
                  <Stack direction="row" spacing={0.75} alignItems="center">
                    <Typography
                      variant="caption"
                      color="warning.main"
                      sx={{ fontWeight: 700, textTransform: "uppercase" }}
                    >
                      {t("popup.conflicts", "Conflicts")}
                    </Typography>
                    <Chip
                      size="small"
                      color="warning"
                      label={summary?.pending_conflicts.length ?? 0}
                      sx={{ height: 18, fontSize: "0.68rem", fontVariantNumeric: "tabular-nums" }}
                    />
                  </Stack>
                  <ButtonGroup size="small" variant="text" color="warning">
                    <Button onClick={() => handleResolveAll("keep_remote")}>
                      {t("popup.keepAllRemote", "Keep all remote")}
                    </Button>
                    <Button onClick={() => handleResolveAll("overwrite_remote")}>
                      {t("popup.overwriteAllRemote", "Overwrite all remote")}
                    </Button>
                  </ButtonGroup>
                </Box>
                {summary?.pending_conflicts.map((conflict) => (
                  <ConflictItem
                    key={conflict.id}
                    conflict={conflict}
                    onResolved={fetchSummary}
                  />
                ))}
              </>
            )}

            {/* Divider between conflicts and tasks */}
            {hasPendingConflicts && (hasActiveTasks || hasFinishedTasks) && (
              <Divider sx={{ my: 1 }} />
            )}

            {/* Active Tasks */}
            {hasActiveTasks && (
              <>
                <Stack direction="row" spacing={0.75} alignItems="center" sx={{ px: 2, py: 1, pb: 0 }}>
                  <Typography
                    variant="caption"
                    color="text.secondary"
                    sx={{ fontWeight: 600, textTransform: "uppercase" }}
                  >
                    {t("popup.syncing", "Syncing")}
                  </Typography>
                  <Chip
                    size="small"
                    color="primary"
                    variant="outlined"
                    label={summary?.active_tasks.length ?? 0}
                    sx={{ height: 18, fontSize: "0.68rem", fontVariantNumeric: "tabular-nums" }}
                  />
                </Stack>
                {summary?.active_tasks.map((task) => (
                  <TaskItem key={task.id} task={task} isActive />
                ))}
              </>
            )}

            {/* Divider between active and finished */}
            {hasActiveTasks && hasFinishedTasks && (
              <Divider sx={{ my: 1 }} />
            )}

            {/* Finished Tasks */}
            {hasFinishedTasks && (
              <>
                <Stack direction="row" spacing={0.75} alignItems="center" sx={{ px: 2, py: 1, pb: 0 }}>
                  <Typography
                    variant="caption"
                    color="text.secondary"
                    sx={{ fontWeight: 600, textTransform: "uppercase" }}
                  >
                    {t("popup.recent", "Recent")}
                  </Typography>
                  <Chip
                    size="small"
                    variant="outlined"
                    label={summary?.finished_tasks.length ?? 0}
                    sx={{ height: 18, fontSize: "0.68rem", fontVariantNumeric: "tabular-nums" }}
                  />
                  {(summary?.finished_tasks.some(
                    (task) => task.status === "Failed",
                  ) ?? false) && (
                    <Button
                      size="small"
                      variant="text"
                      onClick={async () => {
                        try {
                          await invoke("retry_failed_tasks", { driveId: selectedDrive });
                          fetchSummary();
                        } catch (error) {
                          console.error("Failed to retry failed tasks:", error);
                        }
                      }}
                      sx={{ ml: "auto", py: 0, minHeight: 0 }}
                    >
                      {t("popup.retryAllFailed", "Retry failed")}
                    </Button>
                  )}
                </Stack>
                {summary?.finished_tasks.map((task) => (
                  <TaskItem key={task.id} task={task} />
                ))}
              </>
            )}
          </List>
        )}
      </Box>

      {/* Footer Status */}
      <Box
        sx={{
          px: 2,
          py: 1,
          borderTop: 1,
          borderColor: "divider",
          display: "flex",
          alignItems: "center",
          justifyContent: "space-between",
          gap: 1,
        }}
      >
        <Box sx={{ display: "flex", alignItems: "center", gap: 1, minWidth: 0 }}>
          {!connected ? (
            <CloudSyncIcon sx={{ fontSize: 18, color: "warning.main" }} />
          ) : hasActiveTasks ? (
            <RefreshIcon
              sx={{
                fontSize: 18,
                color: "primary.main",
                animation: "spin 1s linear infinite",
                "@keyframes spin": {
                  "0%": { transform: "rotate(0deg)" },
                  "100%": { transform: "rotate(360deg)" },
                },
              }}
            />
          ) : hasPendingConflicts ? (
            <FolderIcon sx={{ fontSize: 18, color: "warning.main" }} />
          ) : (
            <CheckCircleIcon sx={{ fontSize: 18, color: "success.main" }} />
          )}
          <Typography
            variant="caption"
            color={connected ? "text.secondary" : "warning.main"}
            noWrap
          >
            {!connected
              ? t("popup.offline", "Offline - will sync when reconnected")
              : hasActiveTasks
              ? t("popup.syncingStatus", "Syncing {{count}} file(s)...", {
                  count: summary?.active_tasks.length ?? 0,
                })
              : hasPendingConflicts
                ? t("popup.conflictStatus", "{{count}} conflict(s) need attention", {
                    count: summary?.pending_conflicts.length ?? 0,
                  })
              : t("popup.upToDate", "Your files are up to date")}
          </Typography>
        </Box>
        <Button size="small" variant="text" onClick={handleTransfers} sx={{ flexShrink: 0, py: 0 }}>
          {t("transfers.title", "Transfers")}
        </Button>
      </Box>
    </Box>
  );
}
