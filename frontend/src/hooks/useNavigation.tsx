import { useEffect, useRef } from "react";
import { FileManagerIndex } from "../component/FileManager/FileManager.tsx";
import { useAppDispatch, useAppSelector } from "../redux/hooks.ts";
import {
  beforePathChange,
  checkOpenViewerQuery,
  checkReadMeEnabled,
  navigateReconcile,
  setTargetPath,
} from "../redux/thunks/filemanager.ts";
import { useQuery } from "../util";
import { defaultPath } from "../util/uri.ts";

const pathQueryKey = "path";
export { defaultPath, defaultTrashPath, defaultSharedWithMePath } from "../util/uri.ts";

const useNavigation = (index: number, initialPath?: string) => {
  const dispatch = useAppDispatch();
  const query = useQuery();
  const path = useAppSelector((s) => s.fileManager[index].path);

  // Update path in redux when path in query changes. Single unconditional
  // effect with stable deps: branching between two hook calls (or a
  // variable-length deps array) violates the rules of hooks if the same
  // mount ever changed index (React #310). Selector instances sync their
  // initial path once on mount, guarded by a ref.
  const selectorSynced = useRef(false);
  useEffect(() => {
    if (index === FileManagerIndex.main) {
      const path = query.get(pathQueryKey) ? (query.get(pathQueryKey) as string) : defaultPath;
      dispatch(setTargetPath(index, path));
    } else if (!selectorSynced.current) {
      selectorSynced.current = true;
      dispatch(setTargetPath(index, initialPath ?? defaultPath));
    }
  }, [dispatch, index, initialPath, query]);

  // When path state changed, dispatch to load file list
  useEffect(() => {
    if (path) {
      dispatch(navigateReconcile(index)).then(() => {
        dispatch(checkReadMeEnabled(index));
        dispatch(checkOpenViewerQuery(index));
      });
      dispatch(beforePathChange(index));
    }
  }, [path]);
};

export default useNavigation;
