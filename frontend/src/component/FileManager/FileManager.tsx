import { Box, Stack, useMediaQuery, useTheme } from "@mui/material";
import { useEffect, useRef } from "react";
import { getAllowedPolicies } from "../../api/api.ts";
import useNavigation from "../../hooks/useNavigation.tsx";
import { clearSelected } from "../../redux/fileManagerSlice.ts";
import { resetDialogs, setPolicyOptionCache } from "../../redux/globalStateSlice.ts";
import { useAppDispatch, useAppSelector } from "../../redux/hooks.ts";
import { resetFm, selectAll, shortCutDelete } from "../../redux/thunks/filemanager.ts";
import SessionManager from "../../session/index.ts";
import { ACTIVE_OVERLAY_SELECTOR, isFileManagerShortcutActive } from "../../util/listFilter.ts";
import ImageViewer from "../Viewers/ImageViewer/ImageViewer.tsx";
import Explorer from "./Explorer/Explorer.tsx";
import { FmIndexContext } from "./FmIndexContext.tsx";
import PaginationFooter from "./Pagination/PaginationFooter.tsx";
import { ReadMe } from "./ReadMe/ReadMe.tsx";
import Sidebar from "./Sidebar/Sidebar.tsx";
import SidebarDialog from "./Sidebar/SidebarDialog.tsx";
import NavHeader from "./TopBar/NavHeader.tsx";

export const FileManagerIndex = {
  main: 0,
  selector: 1,
};

export interface FileManagerProps {
  index?: number;
  initialPath?: string;
  skipRender?: boolean;
}

export const FileManager = ({ index = 0, initialPath, skipRender }: FileManagerProps) => {
  const dispatch = useAppDispatch();
  const theme = useTheme();
  const isMobile = useMediaQuery(theme.breakpoints.down("sm"));
  const isTablet = useMediaQuery(theme.breakpoints.down("md"));

  useNavigation(index, initialPath);

  const policyCache = useAppSelector((state) => state.globalState.policyOptionCache);
  const hasSelection = useAppSelector((state) => Object.keys(state.fileManager[index]?.selected ?? {}).length > 0);
  const hasSelectionRef = useRef(hasSelection);
  hasSelectionRef.current = hasSelection;

  useEffect(() => {
    if (index == FileManagerIndex.main) {
      dispatch(resetDialogs());
      // Populate the allowed-policy cache for context-menu gating when the
      // session was restored from storage rather than a fresh login.
      if (policyCache === undefined && SessionManager.currentLoginOrNull()) {
        dispatch(getAllowedPolicies())
          .then((policies) => dispatch(setPolicyOptionCache(policies)))
          .catch(() => {});
      }
      return () => {
        dispatch(resetFm(index));
      };
    }
  }, []);

  // Listen at window scope so Ctrl/Cmd+A, Delete, and Esc work anywhere in
  // the main explorer without requiring manual click-to-focus on the container (#2184).
  useEffect(() => {
    if (index !== FileManagerIndex.main) {
      return;
    }
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.defaultPrevented || e.isComposing) {
        return;
      }
      const overlays = document.querySelectorAll(ACTIVE_OVERLAY_SELECTOR);
      if (!isFileManagerShortcutActive(e.target, overlays)) {
        return;
      }

      if ((e.ctrlKey || e.metaKey) && !e.altKey && !e.shiftKey && e.key.toLowerCase() === "a") {
        e.preventDefault();
        dispatch(selectAll(index));
        return;
      }

      if (
        (e.key === "Delete" && !e.ctrlKey && !e.metaKey && !e.altKey) ||
        (e.key === "Backspace" && e.metaKey && !e.ctrlKey && !e.altKey)
      ) {
        e.preventDefault();
        dispatch(shortCutDelete(index));
        return;
      }

      if (e.key === "Escape" && !e.ctrlKey && !e.metaKey && !e.altKey && hasSelectionRef.current) {
        dispatch(clearSelected({ index, value: {} }));
      }
    };

    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [dispatch, index]);

  if (skipRender) {
    return null;
  }

  return (
    <FmIndexContext.Provider value={index}>
      <Stack
        onClick={(e) => {
          e.currentTarget.focus();
        }}
        direction={"column"}
        sx={{
          flexGrow: 1,
          mb: index == FileManagerIndex.main && !isMobile ? 1 : 0,
          overflow: "auto",
          "&:focus": {
            outline: "none",
          },
        }}
        tabIndex={0}
        spacing={1}
      >
        <NavHeader />
        <Box sx={{ display: "flex", flexGrow: 1, overflowY: "auto" }}>
          <Explorer />
          {index == FileManagerIndex.main && (isTablet ? <SidebarDialog /> : <Sidebar />)}
          {index == FileManagerIndex.main && <ReadMe />}
        </Box>
        <PaginationFooter />
      </Stack>
      {index == FileManagerIndex.main && <ImageViewer />}
    </FmIndexContext.Provider>
  );
};
