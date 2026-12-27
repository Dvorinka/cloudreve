import {
  alpha,
  Box,
  IconButton,
  LinearProgress,
  Link,
  ListItem,
  ListItemIcon,
  ListItemText,
  Stack,
  Tooltip,
  Typography,
} from "@mui/material";
import {
  CheckCircle as CheckCircleIcon,
  Error as ErrorIcon,
  CloudUpload as UploadIcon,
  CloudDownload as DownloadIcon,
  FolderOpen as FolderOpenIcon,
  Refresh as RefreshIcon,
} from "@mui/icons-material";
import { invoke } from "@tauri-apps/api/core";
import { useState } from "react";
import TimeAgo from "react-timeago";
import { useTranslation } from "react-i18next";
import type { ReactNode } from "react";
import type { TaskWithProgress, TaskRecord } from "./types";
import { formatBytes, formatEta, getFileName, getParentFolderName } from "./utils";
import FileIcon from "./FileIcon";

interface TaskItemProps {
  task: TaskWithProgress | TaskRecord;
  isActive?: boolean;
  action?: ReactNode;
}

export default function TaskItem({ task, isActive = false, action }: TaskItemProps) {
  const { t } = useTranslation();
  const activeTask = task as TaskWithProgress;
  const liveProgress = activeTask.live_progress;
  const progress = liveProgress?.progress ?? task.progress;
  const isUpload = task.task_type === "upload";
  const fileName = getFileName(task.local_path);
  const parentFolderName = getParentFolderName(task.local_path);
  const isFailed = task.status === "Failed";
  const canRetry = !isActive && (task.status === "Failed" || task.status === "Cancelled");
  const [retrying, setRetrying] = useState(false);
  const [retryError, setRetryError] = useState<string | null>(null);

  const timeAgoFormatter = (
    value: number,
    unit: string,
    suffix: string
  ): string => {
    if (unit === "second") {
      return t("timeAgo.justNow", "Just now");
    }
    const unitKey = value === 1 ? unit : `${unit}s`;
    return t(`timeAgo.${unitKey}${suffix === "ago" ? "Ago" : "FromNow"}`, `${value} ${unitKey} ${suffix}`, { value });
  };

  const handleRetry = async () => {
    setRetryError(null);
    setRetrying(true);
    try {
      await invoke("retry_task", { driveId: task.drive_id, taskId: task.id });
    } catch (error) {
      console.error("Failed to retry task:", error);
      setRetryError(String(error));
    } finally {
      setRetrying(false);
    }
  };

  const handleShowInExplorer = (e: React.MouseEvent) => {
    e.preventDefault();
    e.stopPropagation();
    invoke("show_file_in_explorer", { path: task.local_path }).catch(
      console.error,
    );
  };

  const getStatusBadge = () => {
    if (isActive) {
      return isUpload ? (
        <UploadIcon sx={{ fontSize: 14 }} color="primary" />
      ) : (
        <DownloadIcon sx={{ fontSize: 14 }} color="primary" />
      );
    }
    switch (task.status) {
      case "Completed":
        return <CheckCircleIcon sx={{ fontSize: 14 }} color="success" />;
      case "Failed":
      case "Cancelled":
        return <ErrorIcon sx={{ fontSize: 14 }} color="error" />;
      default:
        return null;
    }
  };

  const getSecondaryText = () => {
    if (isActive && liveProgress) {
      const kindLabel = isUpload ? t("popup.upload", "Upload") : t("popup.download", "Download");
      const processed = formatBytes(liveProgress.processed_bytes ?? 0);
      const total = formatBytes(liveProgress.total_bytes ?? 0);
      const speed = formatBytes(liveProgress.speed_bytes_per_sec);
      const eta = formatEta(liveProgress.eta_seconds);
      return eta
        ? `${kindLabel} - ${processed} / ${total} - ${speed}/s - ${eta}`
        : `${kindLabel} - ${processed} / ${total} - ${speed}/s`;
    }
    if (isActive) {
      return task.status === "Pending"
        ? t("popup.waiting", "Waiting...")
        : t("popup.processing", "Processing...");
    }
    return null;
  };

  const statusBadge = getStatusBadge();
  const secondaryText = getSecondaryText();
  const pct = Math.max(0, Math.min(100, Math.round(progress * 100)));

  return (
    <ListItem
      secondaryAction={
        <Stack direction="row" spacing={0.25} alignItems="center">
          {canRetry && (
            <Tooltip title={t("popup.retry", "Retry")}>
              <span>
                <IconButton
                  size="small"
                  disabled={retrying}
                  onClick={handleRetry}
                  aria-label={t("popup.retry", "Retry")}
                >
                  <RefreshIcon fontSize="small" />
                </IconButton>
              </span>
            </Tooltip>
          )}
          <Tooltip title={t("settings.openFolder", "Open folder")}>
            <IconButton size="small" onClick={handleShowInExplorer} aria-label={t("settings.openFolder", "Open folder")}>
              <FolderOpenIcon fontSize="small" />
            </IconButton>
          </Tooltip>
          {action}
        </Stack>
      }
      sx={{
        px: 2,
        py: 1,
        pr: action ? 10 : 6,
        bgcolor: isFailed ? (theme) => alpha(theme.palette.error.main, theme.palette.mode === "dark" ? 0.1 : 0.05) : "transparent",
        borderLeft: 3,
        borderColor: isFailed ? "error.main" : isActive ? "primary.main" : "transparent",
        "&:hover": {
          bgcolor: isFailed
            ? (theme) => alpha(theme.palette.error.main, theme.palette.mode === "dark" ? 0.14 : 0.08)
            : "action.hover",
        },
      }}
    >
      <ListItemIcon sx={{ minWidth: 40 }}>
        <Box sx={{ position: "relative", width: 28, height: 28 }}>
          <FileIcon path={task.local_path} size={28} />
          {statusBadge && (
            <Box
              sx={{
                position: "absolute",
                bottom: -4,
                right: -4,
                bgcolor: "background.paper",
                borderRadius: "50%",
                display: "flex",
                alignItems: "center",
                justifyContent: "center",
                width: 18,
                height: 18,
              }}
            >
              {statusBadge}
            </Box>
          )}
        </Box>
      </ListItemIcon>
      <ListItemText
        disableTypography
        primary={
          <Stack direction="row" spacing={1} alignItems="center" justifyContent="space-between">
            <Typography variant="body2" noWrap sx={{ fontWeight: 500, flex: 1, minWidth: 0 }}>
              {fileName}
            </Typography>
            {isActive && (
              <Typography
                variant="caption"
                color="primary.main"
                sx={{ fontWeight: 600, fontVariantNumeric: "tabular-nums", flexShrink: 0 }}
              >
                {pct}%
              </Typography>
            )}
          </Stack>
        }
        secondary={
          <Box>
            {retryError ? (
              <Typography variant="caption" color="error" component="span" display="block">
                {retryError}
              </Typography>
            ) : isFailed && task.error ? (
              <Typography variant="caption" color="error" component="span">
                {task.error}
              </Typography>
            ) : (
              <Typography
                variant="caption"
                color="text.secondary"
                component="span"
                sx={{ fontVariantNumeric: "tabular-nums" }}
              >
                {secondaryText ?? (
                  <TimeAgo
                    date={task.updated_at * 1000}
                    formatter={timeAgoFormatter}
                  />
                )}
              </Typography>
            )}
            {!isActive && (
              <>
                <Typography variant="caption" color="text.secondary" component="span">
                  {" · "}
                </Typography>
                <Link
                  component="button"
                  variant="caption"
                  color="text.secondary"
                  onClick={handleShowInExplorer}
                  underline="hover"
                >
                  {parentFolderName}
                </Link>
              </>
            )}
            {isActive && (
              <LinearProgress
                variant="determinate"
                value={pct}
                sx={{ mt: 0.75, height: 5 }}
              />
            )}
          </Box>
        }
      />
    </ListItem>
  );
}
