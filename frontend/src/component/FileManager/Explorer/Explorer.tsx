import { FilterListOutlined } from "@mui/icons-material";
import { Box, Button, Stack, Typography, useMediaQuery, useTheme } from "@mui/material";
import React, { RefCallback, useCallback, useContext, useEffect, useMemo, useState } from "react";
import { useTranslation } from "react-i18next";
import { CSSTransition, SwitchTransition } from "react-transition-group";
import { useAreaSelection } from "../../../hooks/areaSelection.ts";
import { useFilteredFiles } from "../../../hooks/useFilteredFiles.ts";
import { Layouts, setListFilter } from "../../../redux/fileManagerSlice.ts";
import { setSearchPopup, setSearchPopupKeyword } from "../../../redux/globalStateSlice.ts";
import { useAppDispatch, useAppSelector } from "../../../redux/hooks.ts";
import { ConfigLoadState } from "../../../redux/siteConfigSlice.ts";
import { openEmptyContextMenu } from "../../../redux/thunks/filemanager.ts";
import { loadSiteConfig } from "../../../redux/thunks/site.ts";
import { queueLoadShareInfo } from "../../../redux/thunks/share.ts";
import { Share } from "../../../api/explorer.ts";
import CircularProgress from "../../Common/CircularProgress.tsx";
import "../../Common/FadeTransition.css";
import { RadiusFrame } from "../../Frame/RadiusFrame.tsx";
import PaidShareGate from "../PaidShareGate.tsx";
import ExplorerError from "./ExplorerError.tsx";
import GridView, { FmFile } from "./GridView/GridView.tsx";

import CrUri, { Filesystem, SearchParam } from "../../../util/uri.ts";
import { FileManagerIndex } from "../FileManager.tsx";
import { FmIndexContext } from "../FmIndexContext.tsx";
import EmptyFileList, { SearchLimitReached } from "./EmptyFileList.tsx";
import GalleryView from "./GalleryView/GalleryView.tsx";
import { ListViewColumn } from "./ListView/Column.tsx";
import ListView from "./ListView/ListView.tsx";
import SingleFileView from "./SingleFileView.tsx";

export const ExplorerPage = {
  Error: 1,
  Loading: 2,
  GridView: 0,
  SingleFileView: 3,
  Empty: 4,
  ListView: 5,
  GalleryView: 6,
};

export interface FileBlockProps {
  showThumb?: boolean;
  file: FmFile;
  isDragging?: boolean;
  isDropOver?: boolean;
  dragRef?: RefCallback<HTMLElement>;
  index?: number;
  search?: SearchParam;
  columns?: ListViewColumn[];
  boxHeight?: number;
  showLock?: boolean;
}

const Explorer = () => {
  const { t } = useTranslation();
  const dispatch = useAppDispatch();
  const theme = useTheme();
  const isTouch = useMediaQuery("(pointer: coarse)");
  const isMobile = useMediaQuery(theme.breakpoints.down("sm"));
  const fmIndex = useContext(FmIndexContext);
  const loading = useAppSelector((state) => state.fileManager[fmIndex].loading);
  const error = useAppSelector((state) => state.fileManager[fmIndex].error);
  const showError = useAppSelector((state) => state.fileManager[fmIndex].showError);
  const singleFileView = useAppSelector((state) => state.fileManager[fmIndex].list?.single_file_view);
  const explorerConfigLoading = useAppSelector((state) => state.siteConfig.explorer.loaded);
  const files = useAppSelector((state) => state.fileManager[fmIndex].list?.files);
  const filter = useAppSelector((state) => state.fileManager[fmIndex].filter);
  const filteredFiles = useFilteredFiles(fmIndex);
  const recursion_limit_reached = useAppSelector((state) => state.fileManager[fmIndex].list?.recursion_limit_reached);
  const layout = useAppSelector((state) => state.fileManager[fmIndex].layout);
  const currentFs = useAppSelector((state) => state.fileManager[fmIndex].current_fs);
  const purePath = useAppSelector((state) => state.fileManager[fmIndex].pure_path);
  const [shareInfo, setShareInfo] = useState<Share | null>(null);

  useEffect(() => {
    setShareInfo(null);
    if (currentFs == Filesystem.share && purePath) {
      try {
        dispatch(queueLoadShareInfo(new CrUri(purePath)))
          .then(setShareInfo)
          .catch(() => setShareInfo(null));
      } catch {
        setShareInfo(null);
      }
    }
  }, [currentFs, purePath, dispatch]);

  const selectContainerRef = React.useRef<HTMLElement | null>(null);

  useEffect(() => {
    dispatch(loadSiteConfig("explorer"));
  }, []);

  const index = useMemo(() => {
    if (showError) {
      return ExplorerPage.Error;
    } else if (loading || explorerConfigLoading == ConfigLoadState.NotLoaded) {
      return ExplorerPage.Loading;
    } else {
      if (files?.length === 0) {
        return ExplorerPage.Empty;
      }

      if (singleFileView && fmIndex == FileManagerIndex.main) {
        return ExplorerPage.SingleFileView;
      }

      switch (layout) {
        case Layouts.grid:
          return ExplorerPage.GridView;
        case Layouts.list:
          return ExplorerPage.ListView;
        case Layouts.gallery:
          return ExplorerPage.GalleryView;
        default:
          return ExplorerPage.GridView;
      }
    }
  }, [loading, showError, explorerConfigLoading, singleFileView, fmIndex, files?.length, layout]);

  const enableAreaSelection = index == ExplorerPage.GridView;
  const isFilterEmpty = Boolean(
    filter &&
      files &&
      files.length > 0 &&
      filteredFiles &&
      filteredFiles.length === 0 &&
      (index == ExplorerPage.GridView || index == ExplorerPage.ListView || index == ExplorerPage.GalleryView),
  );

  const [handleMouseDown, handleMouseUp, handleMouseMove] = useAreaSelection(
    selectContainerRef,
    fmIndex,
    enableAreaSelection,
  );

  const onContextMenu = useCallback(
    (e: React.MouseEvent<HTMLElement>) => {
      if (index == ExplorerPage.Error || index == ExplorerPage.Loading) return;
      dispatch(openEmptyContextMenu(fmIndex, e));
    },
    [dispatch, index],
  );

  return (
    <RadiusFrame
      withBorder={!isMobile}
      square={isMobile}
      sx={{ flexGrow: 1, overflow: "auto" }}
      ref={selectContainerRef}
      onContextMenu={onContextMenu}
      onMouseDown={isMobile || isTouch ? undefined : handleMouseDown}
      onMouseUp={isMobile || isTouch ? undefined : handleMouseUp}
      onMouseMove={isMobile || isTouch ? undefined : handleMouseMove}
    >
      {fmIndex == FileManagerIndex.main && shareInfo && (shareInfo.price ?? 0) > 0 && !shareInfo.paid && (
        <Box sx={{ px: 2, pt: 1 }}>
          <PaidShareGate shareInfo={shareInfo} onPurchased={() => window.location.reload()} />
        </Box>
      )}
      <SwitchTransition>
        <CSSTransition
          timeout={500}
          addEndListener={(node, done) => node.addEventListener("transitionend", done, false)}
          classNames="fade"
          key={index}
        >
          <Box sx={{ height: "100%" }}>
            {index == ExplorerPage.Error && <ExplorerError error={error} />}
            {index == ExplorerPage.Loading && (
              <Box
                sx={{
                  height: "100%",
                  display: "flex",
                  justifyContent: "center",
                  alignItems: "center",
                }}
              >
                <CircularProgress />
              </Box>
            )}
            {isFilterEmpty ? (
              <Box
                data-testid="list-filter-empty"
                sx={{
                  p: 3,
                  height: "100%",
                  display: "flex",
                  flexDirection: "column",
                  alignItems: "center",
                  justifyContent: "center",
                  textAlign: "center",
                  gap: 1.5,
                }}
              >
                <FilterListOutlined sx={{ fontSize: 40, color: "text.disabled" }} />
                <Typography variant="body1" color="text.secondary">
                  {t("application:fileManager.filterNoMatch", { keyword: filter })}
                </Typography>
                <Stack direction="row" spacing={1}>
                  <Button
                    variant="outlined"
                    size="small"
                    onClick={() => dispatch(setListFilter({ index: fmIndex, value: undefined }))}
                  >
                    {t("application:fileManager.clearFilter")}
                  </Button>
                  {fmIndex === FileManagerIndex.main && (
                    <Button
                      variant="contained"
                      size="small"
                      onClick={() => {
                        dispatch(setSearchPopupKeyword(filter));
                        dispatch(setSearchPopup(true));
                      }}
                    >
                      {t("application:fileManager.searchAllFiles")}
                    </Button>
                  )}
                </Stack>
              </Box>
            ) : (
              <>
                {index == ExplorerPage.GridView && <GridView />}
                {index == ExplorerPage.SingleFileView && <SingleFileView />}
                {index == ExplorerPage.Empty && <EmptyFileList />}
                {index == ExplorerPage.ListView && <ListView />}
                {index == ExplorerPage.GalleryView && <GalleryView />}
                {recursion_limit_reached &&
                  (index == ExplorerPage.GridView || index == ExplorerPage.GalleryView) && (
                    <Box sx={{ px: 2, pb: 1 }}>
                      <SearchLimitReached />
                    </Box>
                  )}
              </>
            )}
          </Box>
        </CSSTransition>
      </SwitchTransition>
    </RadiusFrame>
  );
};

export default Explorer;
