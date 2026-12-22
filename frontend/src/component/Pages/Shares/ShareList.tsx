import { useCallback, useEffect, useMemo, useState } from "react";
import {
  Box,
  Button,
  Chip,
  Container,
  FormControl,
  Grid,
  InputAdornment,
  ListItemText,
  SelectChangeEvent,
  Stack,
  TextField,
  Typography,
} from "@mui/material";
import { useSnackbar } from "notistack";
import { useTranslation } from "react-i18next";
import PageHeader from "../PageHeader.tsx";
import { getShares, sendDeleteShares } from "../../../api/api.ts";
import { useAppDispatch, useAppSelector } from "../../../redux/hooks.ts";
import { confirmOperation } from "../../../redux/thunks/dialog.ts";
import Nothing from "../../Common/Nothing.tsx";
import { DefaultCloseAction } from "../../Common/Snackbar/snackbar.tsx";
import { setSelected } from "../../../redux/fileManagerSlice.ts";
import ShareCard from "./ShareCard.tsx";
import SaveShareLinkDialog from "./SaveShareLinkDialog.tsx";
import { Share } from "../../../api/explorer.ts";
import { DenseSelect } from "../../Common/StyledComponents.tsx";
import { SquareMenuItem } from "../../FileManager/ContextMenu/ContextMenu.tsx";
import PageContainer from "../PageContainer.tsx";
import Search from "../../Icons/Search.tsx";

const defaultPageSize = 50;
type ShareFilter = "all" | "active" | "expired" | "upload_only";

const isShareExpired = (share: Share): boolean => {
  if (share.expired) return true;
  if (share.remain_downloads === 0) return true;
  if (share.expires && new Date(share.expires).getTime() <= Date.now()) return true;
  return false;
};

const ShareList = () => {
  const { t } = useTranslation();
  const dispatch = useAppDispatch();
  const { enqueueSnackbar } = useSnackbar();
  const [nextPageToken, setNextPageToken] = useState<string | undefined>("");
  const [shares, setShares] = useState<Share[]>([]);
  const [loading, setLoading] = useState(false);
  const [orderDirection, setOrderDirection] = useState("desc");
  const [selecting, setSelecting] = useState(false);
  const [selected, setSelectedIds] = useState<Set<string>>(new Set());
  const [saveLinkOpen, setSaveLinkOpen] = useState(false);
  const [search, setSearch] = useState("");
  const [filter, setFilter] = useState<ShareFilter>("all");
  const lastUpdatedShare = useAppSelector((state) => state.globalState.lastUpdatedShare);

  useEffect(() => {
    if (!lastUpdatedShare) {
      return;
    }
    setShares((prev) =>
      prev.map((share) => (share.id === lastUpdatedShare.id ? { ...share, note: lastUpdatedShare.note } : share)),
    );
  }, [lastUpdatedShare]);

  const loadNextPage = useCallback(
    (originShares: Share[], token?: string, direction?: string) => () => {
      setLoading(true);
      dispatch(
        getShares({
          page_size: defaultPageSize,
          order_direction: direction ?? orderDirection,
          next_page_token: token,
        }),
      )
        .then((res) => {
          setShares([...originShares, ...res.shares]);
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
    [dispatch, orderDirection, setSelected],
  );

  const refresh = (direction?: string) => {
    loadNextPage([], "", direction)();
  };

  const onShareDeleted = useCallback(
    (id: string) => {
      setShares((shares) => shares.filter((share) => share.id !== id));
    },
    [setShares],
  );

  const onToggleSelect = useCallback(
    (id: string) => {
      setSelectedIds((prev) => {
        const next = new Set(prev);
        if (next.has(id)) {
          next.delete(id);
        } else {
          next.add(id);
        }
        return next;
      });
    },
    [setSelectedIds],
  );

  const exitSelecting = useCallback(() => {
    setSelecting(false);
    setSelectedIds(new Set());
  }, []);

  const deleteSelected = useCallback(() => {
    dispatch(confirmOperation(t("fileManager.deleteShareWarning"))).then(() => {
      dispatch(sendDeleteShares([...selected])).then(() => {
        enqueueSnackbar({
          message: t("application:share.shareCanceled"),
          variant: "success",
          action: DefaultCloseAction,
        });
        setShares((shares) => shares.filter((share) => !selected.has(share.id)));
        exitSelecting();
      });
    });
  }, [dispatch, selected, t, enqueueSnackbar, exitSelecting]);

  const onSelectChange = useCallback(
    (e: SelectChangeEvent<unknown>) => {
      setOrderDirection(e.target.value as string);
      refresh(e.target.value as string);
    },
    [refresh, setOrderDirection],
  );

  const counts = useMemo(() => {
    let active = 0;
    let expired = 0;
    let uploadOnly = 0;
    for (const s of shares) {
      if (isShareExpired(s)) expired++;
      else active++;
      if (s.upload_only) uploadOnly++;
    }
    return { all: shares.length, active, expired, upload_only: uploadOnly };
  }, [shares]);

  const filteredShares = useMemo(() => {
    const q = search.trim().toLowerCase();
    return shares.filter((s) => {
      if (filter === "active" && isShareExpired(s)) return false;
      if (filter === "expired" && !isShareExpired(s)) return false;
      if (filter === "upload_only" && !s.upload_only) return false;
      if (!q) return true;
      return (
        (s.name ?? "").toLowerCase().includes(q) ||
        (s.slug ?? "").toLowerCase().includes(q) ||
        s.id.toLowerCase().includes(q) ||
        (s.note ?? "").toLowerCase().includes(q)
      );
    });
  }, [shares, search, filter]);

  const hasFilter = search.trim().length > 0 || filter !== "all";
  const showToolbar = shares.length > 0 || hasFilter;

  return (
    <PageContainer>
      <Container maxWidth="lg">
        <PageHeader
          secondaryAction={
            <Stack direction="row" spacing={1} alignItems="center" sx={{ flexShrink: 0, whiteSpace: "nowrap" }}>
              {selecting && (
                <>
                  <Button size="small" variant="text" onClick={() => setSelectedIds(new Set(shares.map((s) => s.id)))}>
                    {t("application:fileManager.selectAll")}
                  </Button>
                  <Button
                    size="small"
                    variant="text"
                    color="error"
                    disabled={selected.size == 0}
                    onClick={deleteSelected}
                  >
                    {t("fileManager.delete")} ({selected.size})
                  </Button>
                </>
              )}
              <Button size="small" variant="text" onClick={() => setSaveLinkOpen(true)}>
                {t("application:share.saveShareLink")}
              </Button>
              <Button size="small" variant="text" onClick={selecting ? exitSelecting : () => setSelecting(true)}>
                {selecting ? t("common:cancel") : t("common:select")}
              </Button>
              <FormControl variant="outlined">
                <DenseSelect variant="outlined" value={orderDirection} onChange={onSelectChange}>
                  <SquareMenuItem value={"desc"}>
                    <ListItemText
                      slotProps={{
                        primary: { variant: "body2" },
                      }}
                    >
                      {t("application:share.createdAtDesc")}
                    </ListItemText>
                  </SquareMenuItem>
                  <SquareMenuItem value={"asc"}>
                    <ListItemText
                      slotProps={{
                        primary: { variant: "body2" },
                      }}
                    >
                      {t("application:share.createdAtAsc")}
                    </ListItemText>
                  </SquareMenuItem>
                </DenseSelect>
              </FormControl>
            </Stack>
          }
          onRefresh={() => refresh()}
          loading={loading}
          title={t("application:navbar.myShare")}
        />

        {showToolbar && (
          <Stack
            direction={{ xs: "column", md: "row" }}
            spacing={1.5}
            alignItems={{ xs: "stretch", md: "center" }}
            justifyContent="space-between"
            sx={{ mb: 2 }}
          >
            <Stack direction="row" spacing={1} alignItems="center" flexWrap="wrap" useFlexGap>
              {(
                [
                  { id: "all", label: t("application:share.filterAll", "All") },
                  { id: "active", label: t("application:share.filterActive", "Active") },
                  { id: "expired", label: t("application:share.filterExpired", "Expired") },
                  { id: "upload_only", label: t("application:share.filterUploadOnly", "Upload only") },
                ] as const
              ).map(({ id, label }) => (
                <Chip
                  key={id}
                  size="small"
                  clickable
                  label={`${label} (${counts[id]})`}
                  color={filter === id ? "primary" : "default"}
                  variant={filter === id ? "filled" : "outlined"}
                  onClick={() => setFilter(id)}
                  sx={{ fontVariantNumeric: "tabular-nums" }}
                />
              ))}
            </Stack>
            <Stack direction="row" spacing={1} alignItems="center">
              <TextField
                size="small"
                placeholder={t("application:share.searchPlaceholder", "Search name, slug, or note")}
                value={search}
                onChange={(e) => setSearch(e.target.value)}
                slotProps={{
                  input: {
                    startAdornment: (
                      <InputAdornment position="start">
                        <Search sx={{ fontSize: 18, color: "text.secondary" }} />
                      </InputAdornment>
                    ),
                  },
                }}
                sx={{ minWidth: { xs: 0, sm: 275 }, flex: { xs: 1, sm: "none" } }}
              />
              {hasFilter && (
                <Typography variant="caption" color="text.secondary" sx={{ whiteSpace: "nowrap", fontVariantNumeric: "tabular-nums" }}>
                  {t("application:share.matchingCount", "{{count}} shown", { count: filteredShares.length })}
                </Typography>
              )}
            </Stack>
          </Stack>
        )}

        <Grid container spacing={1}>
          {filteredShares.map((share) => (
            <ShareCard
              share={share}
              key={share.id}
              onShareDeleted={onShareDeleted}
              selecting={selecting}
              selected={selected.has(share.id)}
              onToggleSelect={onToggleSelect}
            />
          ))}
          {nextPageToken != undefined && (
            <>
              {[...Array(4)].map((_, i) => (
                <ShareCard
                  onShareDeleted={onShareDeleted}
                  onLoad={i == 0 ? loadNextPage(shares, nextPageToken) : undefined}
                  loading={true}
                  key={i == 0 ? nextPageToken : i}
                />
              ))}
            </>
          )}
        </Grid>

        {hasFilter && filteredShares.length == 0 && nextPageToken == undefined && (
          <Stack spacing={1.5} alignItems="center" sx={{ py: 6 }}>
            <Typography variant="body2" color="text.secondary">
              {t("application:share.noFilterMatches", "No shares match your current search or filter.")}
            </Typography>
            <Button
              size="small"
              variant="outlined"
              onClick={() => {
                setSearch("");
                setFilter("all");
              }}
            >
              {t("application:share.clearFilters", "Clear filters")}
            </Button>
          </Stack>
        )}

        {!hasFilter && nextPageToken == undefined && shares.length == 0 && (
          <Box sx={{ p: 1, width: "100%", textAlign: "center" }}>
            <Nothing size={0.8} top={63} primary={t("setting.listEmpty")} />
          </Box>
        )}
        <SaveShareLinkDialog open={saveLinkOpen} onClose={() => setSaveLinkOpen(false)} />
      </Container>
    </PageContainer>
  );
};

export default ShareList;
