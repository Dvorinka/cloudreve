import * as React from "react";
import { useCallback, useEffect, useMemo, useState } from "react";
import { ListTaskCategory, TaskResponse, TaskStatus } from "../../../api/workflow.ts";
import { Box, Button, Chip, Container, FormControlLabel, FormGroup, Stack, Switch, Typography } from "@mui/material";
import { useTranslation } from "react-i18next";
import PageHeader from "../PageHeader.tsx";
import { getTasks } from "../../../api/api.ts";
import { useAppDispatch, useAppSelector } from "../../../redux/hooks.ts";
import Nothing from "../../Common/Nothing.tsx";
import TaskCard from "./TaskCard.tsx";
import PageContainer from "../PageContainer.tsx";

const defaultPageSize = 25;
const autoRefreshInterval = 20 * 1000;
type TaskFilter = "all" | "active" | "completed" | "failed";

const isActiveTask = (status: string) =>
  status === TaskStatus.queued || status === TaskStatus.processing || status === TaskStatus.suspending;
const isFailedTask = (status: string) => status === TaskStatus.error || status === TaskStatus.canceled;

const TaskList = () => {
  const { t } = useTranslation();
  const dispatch = useAppDispatch();
  const _policyOption = useAppSelector((state) => state.globalState.policyOptionCache);
  const [nextPageToken, setNextPageToken] = useState<string | undefined>("");
  const [tasks, setTasks] = useState<TaskResponse[]>([]);
  const [loading, setLoading] = useState(false);
  const [autoRefresh, setAutoRefresh] = useState(true);
  const [filter, setFilter] = useState<TaskFilter>("all");
  const interval = React.useRef<NodeJS.Timeout>();

  useEffect(() => {
    if (autoRefresh && !interval.current) {
      interval.current = setInterval(() => {
        refresh();
      }, autoRefreshInterval);
    } else {
      clearInterval(interval.current);
      interval.current = undefined;
    }
  }, [autoRefresh]);

  useEffect(() => {
    return () => {
      clearInterval(interval.current);
      interval.current = undefined;
    };
  }, []);

  const loadNextPage = useCallback(
    (originTasks: TaskResponse[], token?: string) => () => {
      setLoading(true);
      dispatch(
        getTasks({
          page_size: defaultPageSize,
          category: ListTaskCategory.general,
          next_page_token: token,
        }),
      )
        .then((res) => {
          if (token) {
            setAutoRefresh(false);
          }
          setTasks([...originTasks, ...res.tasks]);
          if (res.pagination?.next_token) {
            setNextPageToken(res.pagination.next_token);
          } else {
            setNextPageToken(undefined);
          }
        })
        .catch(() => {
          setNextPageToken(undefined);
        })
        .finally(() => {
          setLoading(false);
        });
    },
    [dispatch, setAutoRefresh, setTasks],
  );

  const refresh = () => {
    loadNextPage([], "")();
  };

  const toggleAutoRefresh = (event: React.ChangeEvent<HTMLInputElement>) => {
    if (event.target.checked && tasks.length > defaultPageSize) {
      loadNextPage([], "")();
    }
    setAutoRefresh(event.target.checked);
  };

  const counts = useMemo(() => {
    let active = 0;
    let completed = 0;
    let failed = 0;
    for (const task of tasks) {
      if (isActiveTask(task.status)) active++;
      else if (task.status === TaskStatus.completed) completed++;
      else if (isFailedTask(task.status)) failed++;
    }
    return { all: tasks.length, active, completed, failed };
  }, [tasks]);

  const filteredTasks = useMemo(() => {
    if (filter === "all") return tasks;
    if (filter === "active") return tasks.filter((task) => isActiveTask(task.status));
    if (filter === "completed") return tasks.filter((task) => task.status === TaskStatus.completed);
    return tasks.filter((task) => isFailedTask(task.status));
  }, [tasks, filter]);

  return (
    <PageContainer>
      <Container maxWidth="lg">
        <PageHeader
          secondaryAction={
            <FormGroup>
              <FormControlLabel
                sx={{ mr: 0 }}
                control={<Switch size={"small"} onChange={toggleAutoRefresh} checked={autoRefresh} />}
                label={
                  <Typography variant={"body2"} color={"text.secondary"}>
                    {t("setting.autoRefresh")}
                  </Typography>
                }
              />
            </FormGroup>
          }
          onRefresh={refresh}
          loading={loading}
          title={t("application:navbar.taskQueue")}
        />
        {(tasks.length > 0 || filter !== "all") && (
          <Stack direction="row" spacing={1} alignItems="center" flexWrap="wrap" useFlexGap sx={{ mb: 2 }}>
            {(
              [
                { id: "all", label: t("setting.taskFilterAll", "All"), color: "primary" },
                { id: "active", label: t("setting.taskFilterActive", "Active"), color: "primary" },
                { id: "completed", label: t("setting.taskFilterCompleted", "Completed"), color: "success" },
                { id: "failed", label: t("setting.taskFilterFailed", "Failed"), color: "error" },
              ] as const
            ).map(({ id, label, color }) => (
              <Chip
                key={id}
                size="small"
                clickable
                label={`${label} (${counts[id]})`}
                color={filter === id ? color : "default"}
                variant={filter === id ? "filled" : "outlined"}
                onClick={() => setFilter(id)}
                sx={{ fontVariantNumeric: "tabular-nums" }}
              />
            ))}
          </Stack>
        )}
        {filteredTasks.map((task) => (
          <TaskCard key={task.id} task={task} onRetried={refresh} />
        ))}
        {nextPageToken != undefined && (
          <TaskCard onLoad={loadNextPage(tasks, nextPageToken)} loading={true} key={nextPageToken} />
        )}

        {filter !== "all" && filteredTasks.length == 0 && nextPageToken == undefined && (
          <Stack spacing={1.5} alignItems="center" sx={{ py: 6 }}>
            <Typography variant="body2" color="text.secondary">
              {t("setting.taskNoFilterMatches", "No tasks match this status filter.")}
            </Typography>
            <Button size="small" variant="outlined" onClick={() => setFilter("all")}>
              {t("application:share.clearFilters", "Clear filters")}
            </Button>
          </Stack>
        )}

        {filter === "all" && nextPageToken == undefined && tasks.length == 0 && (
          <Box sx={{ p: 1, width: "100%", textAlign: "center" }}>
            <Nothing size={0.8} top={63} primary={t("setting.listEmpty")} />
          </Box>
        )}
      </Container>
    </PageContainer>
  );
};

export default TaskList;
