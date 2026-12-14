import { FilterListOutlined } from "@mui/icons-material";
import { alpha, IconButton, InputAdornment, Tooltip, useMediaQuery, useTheme } from "@mui/material";
import { useContext, useEffect, useRef } from "react";
import { useTranslation } from "react-i18next";
import { setListFilter } from "../../../redux/fileManagerSlice.ts";
import { setSearchPopup, setSearchPopupKeyword } from "../../../redux/globalStateSlice.ts";
import { useAppDispatch, useAppSelector } from "../../../redux/hooks.ts";
import {
  isEditableTarget,
  isInputInActiveOverlayScope,
  isTypeToFilterKey,
} from "../../../util/listFilter.ts";
import { OutlineIconTextField } from "../../Common/Form/OutlineIconTextField.tsx";
import Dismiss from "../../Icons/Dismiss.tsx";
import { FileManagerIndex } from "../FileManager.tsx";
import { FmIndexContext } from "../FmIndexContext.tsx";

const OVERLAY_SELECTOR = ".MuiModal-root:not(.MuiModal-hidden), .PhotoView-Portal";

/// Inline quick filter for the file list: narrows the current folder page as
/// you start typing anywhere in the explorer (both personal and shared views).
/// `Esc` clears the active filter; `Enter` escalates to full search.
const ListFilter = () => {
  const { t } = useTranslation();
  const theme = useTheme();
  const isMobile = useMediaQuery(theme.breakpoints.down("sm"));
  const fmIndex = useContext(FmIndexContext);
  const dispatch = useAppDispatch();
  const filter = useAppSelector((state) => state.fileManager[fmIndex].filter);
  const path = useAppSelector((state) => state.fileManager[fmIndex].path);
  const singleFileView = useAppSelector((state) => state.fileManager[fmIndex].list?.single_file_view);
  const loading = useAppSelector((state) => state.fileManager[fmIndex].loading);
  const showError = useAppSelector((state) => state.fileManager[fmIndex].showError);
  const inputRef = useRef<HTMLInputElement>(null);
  const filterRef = useRef(filter);
  filterRef.current = filter;

  // Return focus away from the inline filter when navigating to another folder
  // so fresh typing starts cleanly in the new folder.
  useEffect(() => {
    if (inputRef.current && document.activeElement === inputRef.current) {
      inputRef.current.blur();
    }
  }, [path]);

  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (singleFileView || loading || showError) {
        return;
      }

      const overlays = document.querySelectorAll(OVERLAY_SELECTOR);
      if (!isInputInActiveOverlayScope(inputRef.current, fmIndex === FileManagerIndex.main, overlays)) {
        return;
      }

      if (e.key === "Escape" && filterRef.current) {
        if (e.target !== inputRef.current && !isEditableTarget(e.target)) {
          e.preventDefault();
          e.stopPropagation();
          dispatch(setListFilter({ index: fmIndex, value: undefined }));
        }
        return;
      }

      if (e.target === inputRef.current || isEditableTarget(e.target)) {
        return;
      }

      if (e.key === "Backspace" && filterRef.current && !e.ctrlKey && !e.metaKey && !e.altKey) {
        e.preventDefault();
        const nextValue = Array.from(filterRef.current).slice(0, -1).join("");
        const input = inputRef.current;
        if (input) {
          input.value = nextValue;
          input.focus();
          input.setSelectionRange(nextValue.length, nextValue.length);
        }
        dispatch(setListFilter({ index: fmIndex, value: nextValue || undefined }));
        return;
      }

      // Inside FolderPicker modal (`selector`), keep `/` as a quick-focus shortcut
      // without colliding with SearchBar's `/` shortcut on the main explorer.
      if (e.key === "/" && !e.ctrlKey && !e.metaKey && !e.altKey && fmIndex === FileManagerIndex.selector) {
        e.preventDefault();
        inputRef.current?.focus();
        return;
      }

      const keyKind = isTypeToFilterKey(e);
      if (keyKind === "dead") {
        inputRef.current?.focus();
        return;
      }
      if (keyKind === "char") {
        e.preventDefault();
        const input = inputRef.current;
        const nextValue = e.key;
        if (input) {
          // Update the DOM input synchronously before React commits so rapid
          // consecutive keystrokes append after this first character cleanly.
          input.value = nextValue;
          input.focus();
          input.setSelectionRange(nextValue.length, nextValue.length);
        }
        dispatch(setListFilter({ index: fmIndex, value: nextValue }));
      }
    };

    document.addEventListener("keydown", onKeyDown);
    return () => document.removeEventListener("keydown", onKeyDown);
  }, [dispatch, fmIndex, loading, showError, singleFileView]);

  if (singleFileView) {
    return null;
  }

  return (
    <Tooltip title={t("application:fileManager.filterListHint")} placement="bottom" enterDelay={400}>
      <OutlineIconTextField
        inputRef={inputRef}
        variant="outlined"
        size="small"
        icon={<FilterListOutlined fontSize="small" color={filter ? "primary" : "inherit"} />}
        placeholder={t("application:fileManager.filterList")}
        value={filter ?? ""}
        onChange={(e) => dispatch(setListFilter({ index: fmIndex, value: e.target.value }))}
        onKeyDown={(e) => {
          if (e.key === "Escape") {
            if (filter) {
              e.stopPropagation();
              dispatch(setListFilter({ index: fmIndex, value: undefined }));
            } else {
              inputRef.current?.blur();
            }
          } else if (e.key === "Enter" && filter && fmIndex === FileManagerIndex.main) {
            // Escalate to full search — the inline filter is page-local.
            dispatch(setSearchPopupKeyword(filter));
            dispatch(setSearchPopup(true));
          }
        }}
        inputProps={{
          "data-testid": "list-filter-input",
        }}
        InputProps={{
          endAdornment: filter ? (
            <InputAdornment position="end">
              <IconButton
                size="small"
                edge="end"
                aria-label={t("application:fileManager.clearFilter")}
                onClick={() => dispatch(setListFilter({ index: fmIndex, value: undefined }))}
              >
                <Dismiss fontSize="small" />
              </IconButton>
            </InputAdornment>
          ) : undefined,
          sx: { fontSize: theme.typography.body2.fontSize },
        }}
        sx={{
          my: "auto",
          ml: "auto",
          flexShrink: 0,
          width: isMobile ? 115 : filter ? 190 : 160,
          transition: theme.transitions.create("width", { duration: theme.transitions.duration.shorter }),
          borderRadius: 1,
          backgroundColor: filter ? alpha(theme.palette.primary.main, 0.06) : undefined,
          "& .MuiOutlinedInput-notchedOutline": { border: "none" },
        }}
      />
    </Tooltip>
  );
};

export default ListFilter;
