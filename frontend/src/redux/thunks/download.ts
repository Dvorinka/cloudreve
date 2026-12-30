import dayjs from "dayjs";
import i18next from "i18next";
import { closeSnackbar, enqueueSnackbar } from "notistack";
import streamSaver from "streamsaver";
import { getFileEntityUrl, getFileList } from "../../api/api.ts";
import { FileResponse, FileType, ListResponse, Metadata } from "../../api/explorer.ts";
import { GroupPermission } from "../../api/user.ts";
import {
  DefaultCloseAction,
  BatchDownloadProgressAction,
  BatchDownloadSecondaryAction,
  BatchDownloadCompleteAction,
} from "../../component/Common/Snackbar/snackbar.tsx";
import SessionManager, { UserSettings } from "../../session";
import { getFileLinkedUri, sizeToString } from "../../util";
import Boolset from "../../util/boolset.ts";
import { formatLocalTime } from "../../util/datetime.ts";
import {
  getFileSystemDirectoryPaths,
  getFileSystemFileInfo,
  streamFileToFileSystemDirectory,
  verifyFileSystemRWPermission,
} from "../../util/filesystem.ts";
import "../../util/zip.js";
import { closeContextMenu } from "../fileManagerSlice.ts";
import { DialogSelectOption, setBatchDownloadLog, setBatchDownloadProgress } from "../globalStateSlice.ts";
import { AppThunk } from "../store.ts";
import { promiseId, selectOption } from "./dialog.ts";
import { longRunningTaskWithSnackbar, refreshSingleFileSymbolicLinks, walk } from "./file.ts";

interface ZipWriter {
  close: () => void;
  enqueue: (item: {
    name?: string;
    stream: () => ReadableStream<Uint8Array> | null;
    size?: number;
  }) => void;
}

declare global {
  interface Window {
    ZIP: new (source: {
      start?: (ctrl: ZipWriter) => void;
      pull?: (ctrl: ZipWriter) => void | Promise<void>;
    }) => ReadableStream;
  }
}

export enum MultipleDownloadOption {
  Browser,
  StreamSaver,
  Backend,
}

enum DownloadOverwriteOption {
  Skip,
  Overwrite,
  OverwriteAll,
  SkipAll,
}

export function downloadFiles(index: number, files: FileResponse[]): AppThunk {
  return async (dispatch, _getState) => {
    dispatch(closeContextMenu({ index, value: undefined }));
    if (files.length == 1 && files[0].type == FileType.file) {
      await dispatch(downloadSingleFile(files[0]));
    } else {
      await dispatch(downloadMultipleFiles(files));
    }
  };
}

// downloadAll fetches every page of the current directory listing and
// downloads the whole set — the visible list may be only the first page.
export function downloadAll(index: number): AppThunk {
  return async (dispatch, getState) => {
    const path = getState().fileManager[index]?.path;
    if (!path) {
      return;
    }

    const files: FileResponse[] = [];
    let token: string | undefined = undefined;
    do {
      const res: ListResponse = await dispatch(
        getFileList({ uri: path, next_page_token: token, page_size: 1000 }),
      );
      files.push(...(res.files ?? []));
      token = res.pagination?.next_token;
    } while (token);

    if (files.length == 0) {
      return;
    }
    await dispatch(downloadFiles(index, files));
  };
}

export function downloadMultipleFiles(files: FileResponse[]): AppThunk {
  return async (dispatch, _getState) => {
    // Prepare download options
    const options: MultipleDownloadOption[] = [MultipleDownloadOption.StreamSaver];
    // @ts-expect-error -- showDirectoryPicker not in DOM lib types
    if (window.isSecureContext && window.showDirectoryPicker) {
      options.push(MultipleDownloadOption.Browser);
    }

    const groupPermission = new Boolset(SessionManager.currentUser()?.group?.permission);
    if (
      groupPermission.enabled(GroupPermission.archive_download) &&
      (files.length > 1 || !files[0].metadata?.[Metadata.share_redirect])
    ) {
      options.push(MultipleDownloadOption.Backend);
    }

    const totalSize = files.reduce((sum, f) => sum + (f.size || 0), 0);

    // A remembered choice (checkbox in the picker or Preferences setting)
    // skips the prompt when the method is still available.
    const remembered = SessionManager.get(UserSettings.ArchiveDownloadMethod) as
      | MultipleDownloadOption
      | undefined;
    let finalOption = options[0];
    const rememberedUsable =
      remembered !== undefined &&
      options.includes(remembered) &&
      !(remembered === MultipleDownloadOption.StreamSaver && totalSize > browserArchiveMaxSize);
    if (rememberedUsable) {
      finalOption = remembered;
    } else if (options.length > 1) {
      try {
        const fileCount = files.filter((f) => f.type === FileType.file).length;
        const folderCount = files.filter((f) => f.type === FileType.folder).length;
        const subtitle =
          (fileCount > 0 ? `${fileCount} ${i18next.t("fileManager.files")}` : "") +
          (fileCount > 0 && folderCount > 0 ? ", " : "") +
          (folderCount > 0 ? `${folderCount} ${i18next.t("fileManager.folders")}` : "") +
          " · " +
          sizeToString(totalSize);
        const res = await dispatch(
          selectOption(getDownloadSelectOption(options, totalSize), "fileManager.selectArchiveMethod", true, subtitle),
        );
        finalOption = res.value as MultipleDownloadOption;
        if (res.remember) {
          SessionManager.set(UserSettings.ArchiveDownloadMethod, finalOption);
        }
      } catch {
        // User cancel selection
        return;
      }
    }

    if (finalOption == MultipleDownloadOption.Backend) {
      await dispatch(backendBatchDownload(files));
    } else if (finalOption == MultipleDownloadOption.Browser) {
      await dispatch(browserBatchDownload(files));
    } else {
      await dispatch(streamSaverDownload(files));
    }
  };
}

export function backendBatchDownload(files: FileResponse[]): AppThunk {
  return async (dispatch, _getState) => {
    const downloadUrl = await longRunningTaskWithSnackbar(
      dispatch(
        getFileEntityUrl({
          uris: files.map((f) => getFileLinkedUri(f)),
          archive: true,
        }),
      ),
      "application:fileManager.preparingBathDownload",
    );

    window.location.assign(await dispatch(pickDownloadRoute(downloadUrl.urls[0].url)));
  };
}

// pickDownloadRoute lets the user choose one of the admin-configured CDN
// mirror endpoints (#2987); the signed URL keeps its path+query so the
// signature stays valid through the CDN. Cancel falls back to direct.
export function pickDownloadRoute(url: string): AppThunk<Promise<string>> {
  return async (dispatch, getState) => {
    const config = getState().siteConfig.basic.config;
    // With server-side shuffling the URL already points at a random
    // endpoint; the manual picker would only confuse (#173).
    if (config.download_cdn_shuffle) {
      return url;
    }

    const routes = config.download_cdn_routes;
    if (!routes || routes.length === 0) {
      return url;
    }

    const options: DialogSelectOption[] = [
      {
        value: -1,
        name: i18next.t("fileManager.downloadRouteDirect"),
        description: i18next.t("fileManager.downloadRouteDirectDescription"),
      },
      ...routes.map((r, i): DialogSelectOption => ({ value: i, name: r.name, description: r.url })),
    ];

    let picked: number;
    try {
      picked = (await dispatch(selectOption(options, "fileManager.selectDownloadRoute"))) as number;
    } catch {
      return url;
    }
    if (picked < 0 || picked >= routes.length) {
      return url;
    }

    try {
      const u = new URL(url);
      return routes[picked].url.replace(/\/+$/, "") + u.pathname + u.search + u.hash;
    } catch {
      return url;
    }
  };
}

export const cancelSignals: {
  [key: string]: AbortController;
} = {};

export function browserBatchDownload(files: FileResponse[]): AppThunk {
  return async (dispatch, getState) => {
    const downloadId = promiseId();
    cancelSignals[downloadId] = new AbortController();

    // Select download folder
    let handle: FileSystemDirectoryHandle;
    if (!window.showDirectoryPicker || !window.isSecureContext) {
      return;
    }
    try {
      // can't use suggestedName for showDirectoryPicker (only available showSaveFilePicker)
      handle = await window.showDirectoryPicker({
        startIn: "downloads",
        mode: "readwrite",
      });
      // we should obtain the readwrite permission for the directory at first
      if (!(await verifyFileSystemRWPermission(handle))) {
        enqueueSnackbar({
          message: i18next.t("application:fileManager.directoryDownloadPermissionError"),
          variant: "error",
        });
        throw new Error(i18next.t("application:fileManager.directoryDownloadPermissionError"));
      }
    } catch {
      return;
    }

    dispatch(
      setBatchDownloadProgress({
        id: downloadId,
        progress: {
          isDownloading: true,
          filesCompleted: 0,
          totalFiles: 0,
          totalBytes: 0,
          totalExpectedBytes: 0,
          currentFile: "",
          speed: 0,
        },
      }),
    );

    const beforeUnloadHandler = (e: BeforeUnloadEvent) => {
      e.preventDefault();
      e.returnValue = "";
    };
    window.addEventListener("beforeunload", beforeUnloadHandler);

    const snackbarId = enqueueSnackbar({
      message: i18next.t("fileManager.batchDownloadStarted"),
      variant: "loading",
      persist: true,
      action: BatchDownloadProgressAction(downloadId),
      secondaryAction: BatchDownloadSecondaryAction(downloadId),
      getProgress: () => {
        const progress = getState().globalState.batchDownloadProgress?.[downloadId];
        if (!progress || progress.totalExpectedBytes === 0) return 0;
        return Math.min(100, Math.round((progress.totalBytes / progress.totalExpectedBytes) * 100));
      },
    });

    // Track cancellation locally because walk() catches and swallows AbortError
    // rather than re-throwing it, so the download resolves normally after cancel.
    let cancelled = false;
    const origAbort = cancelSignals[downloadId].abort.bind(cancelSignals[downloadId]);
    cancelSignals[downloadId].abort = () => {
      cancelled = true;
      origAbort();
    };

    try {
      const failed = await dispatch(startBrowserBatchDownloadTo(handle, downloadId, files));
      dispatch(setBatchDownloadProgress({ id: downloadId, progress: { isDownloading: false } }));
      closeSnackbar(snackbarId);
      if (!cancelled) {
        if (failed > 0) {
          enqueueSnackbar({
            message: i18next.t("fileManager.directoryDownloadFinishedWithError", { failed }),
            variant: "warning",
            autoHideDuration: 8000,
            action: BatchDownloadCompleteAction(downloadId),
          });
        } else {
          enqueueSnackbar({
            message: i18next.t("fileManager.downloadComplete"),
            variant: "success",
            autoHideDuration: 5000,
            action: BatchDownloadCompleteAction(downloadId),
          });
        }
      } else {
        enqueueSnackbar({
          message: i18next.t("modals.directoryDownloadCancelled"),
          variant: "warning",
          autoHideDuration: 3000,
          action: DefaultCloseAction,
        });
      }
    } catch {
      closeSnackbar(snackbarId);
      dispatch(setBatchDownloadProgress({ id: downloadId, progress: { isDownloading: false } }));
    } finally {
      window.removeEventListener("beforeunload", beforeUnloadHandler);
    }
  };
}

function isUsableDownloadUrl(raw: string | undefined): raw is string {
  if (!raw || !raw.trim()) return false;
  try {
    const base = typeof window !== "undefined" && window.location ? window.location.href : "https://localhost/";
    const parsed = new URL(raw, base);
    return parsed.protocol === "http:" || parsed.protocol === "https:" || parsed.protocol === "blob:";
  } catch {
    return false;
  }
}

function startBrowserBatchDownloadTo(
  handle: FileSystemDirectoryHandle,
  downloadId: string,
  files: FileResponse[],
): AppThunk<Promise<number>> {
  return async (dispatch, _getState): Promise<number> => {
    let log = "";
    let failed = 0;
    let skipAll = false;
    let overwriteAll = false;
    let filesCompleted = 0;
    let totalBytes = 0;
    let totalFiles = 0;
    let totalExpectedBytes = 0;

    // Speed tracking
    let lastBytes = 0;
    let lastTime = Date.now();
    const speedSamples: number[] = [];

    let lastDispatchTime = 0;
    let currentFile = "";

    const appendLog = (msg: string) => {
      log = log + msg + "\n";
      dispatch(setBatchDownloadLog({ id: downloadId, logs: log }));
    };

    const dispatchProgress = () => {
      const speed = speedSamples.length > 0 ? speedSamples.reduce((a, b) => a + b, 0) / speedSamples.length : 0;

      dispatch(
        setBatchDownloadProgress({
          id: downloadId,
          progress: {
            filesCompleted,
            totalFiles,
            totalBytes,
            totalExpectedBytes,
            currentFile,
            speed,
            isDownloading: true,
          },
        }),
      );
      lastDispatchTime = Date.now();
    };

    const updateProgress = (force?: boolean) => {
      // Calculate speed (rolling 5-sample average, sampled every 500ms)
      const now = Date.now();
      const elapsed = (now - lastTime) / 1000;
      if (elapsed >= 0.5) {
        const recentBytes = totalBytes - lastBytes;
        const instantSpeed = recentBytes / elapsed;
        speedSamples.push(instantSpeed);
        if (speedSamples.length > 5) speedSamples.shift();
        lastBytes = totalBytes;
        lastTime = now;
      }

      // Throttle dispatches to at most every 500ms unless forced (file complete, etc.)
      if (force || now - lastDispatchTime >= 500) {
        dispatchProgress();
      }
    };

    // Build one consistent manifest for counting and writing. A failed child
    // listing marks the batch incomplete instead of silently dropping entries.
    const manifest: { file: FileResponse; relativePath: string }[] = [];
    await dispatch(
      walk(
        files,
        async (children, relativePath) => {
          for (const child of children) {
            if (child.type == FileType.file) {
              manifest.push({ file: child, relativePath });
            }
          }
        },
        [],
        "",
        async (error, path) => {
          failed++;
          appendLog(
            i18next.t("modals.directoryDownloadError", {
              msg: `${path}: ${error instanceof Error ? error.message : String(error)}`,
            }),
          );
        },
      ),
    );

    totalFiles = manifest.length;
    totalExpectedBytes = manifest.reduce((sum, entry) => sum + (entry.file.size || 0), 0);
    updateProgress(true);

    // get the files in the directory to compare with queue files
    const fsPaths = await getFileSystemDirectoryPaths(handle, "");

    const resolveDestinationConflict = async (
      name: string,
      createdByUs: boolean,
      initialSize: number | undefined,
      initialLastModified: number | undefined,
    ): Promise<"write" | "skip"> => {
      const actual = await getFileSystemFileInfo(handle, name);
      if (!actual) return "write";
      if (
        createdByUs &&
        actual.size === 0 &&
        initialSize === 0 &&
        (initialLastModified === undefined || actual.lastModified === initialLastModified)
      ) {
        // The target we created for this download is still untouched.
        return "write";
      }
      const actualSnapshot = `${actual.size}:${actual.lastModified}`;
      const scanned = fsPaths.get(name);
      if (scanned === undefined || scanned !== actualSnapshot) {
        appendLog(
          i18next.t("modals.directoryDownloadErrorNotification", {
            name,
            msg: "local file appeared or changed after the initial scan",
          }),
        );
      }
      if (skipAll) {
        appendLog(i18next.t("modals.directoryDownloadSkipNotifiction", { name }));
        return "skip";
      }
      if (overwriteAll) {
        appendLog(i18next.t("modals.directoryDownloadReplaceNotifiction", { name }));
        return "write";
      }

      let overwriteOption = DownloadOverwriteOption.Skip;
      try {
        overwriteOption = (await dispatch(
          selectOption(getDownloadOverwriteOption(name), "fileManager.selectDirectoryDuplicationMethod"),
        )) as DownloadOverwriteOption;
      } catch {
        overwriteOption = DownloadOverwriteOption.Skip;
      }

      switch (overwriteOption) {
        case DownloadOverwriteOption.Skip:
          appendLog(i18next.t("modals.directoryDownloadSkipNotifiction", { name }));
          return "skip";
        case DownloadOverwriteOption.SkipAll:
          skipAll = true;
          appendLog(i18next.t("modals.directoryDownloadSkipNotifiction", { name }));
          return "skip";
        case DownloadOverwriteOption.OverwriteAll:
          overwriteAll = true;
          appendLog(i18next.t("modals.directoryDownloadReplaceNotifiction", { name }));
          return "write";
        default:
          appendLog(i18next.t("modals.directoryDownloadReplaceNotifiction", { name }));
          return "write";
      }
    };

    const groups = new Map<string, FileResponse[]>();
    for (const entry of manifest) {
      const list = groups.get(entry.relativePath) ?? [];
      list.push(entry.file);
      groups.set(entry.relativePath, list);
    }

    for (const [relativePath, childFiles] of groups) {
      try {
        const entityUrls = await dispatch(
          getFileEntityUrl({
            uris: childFiles.map((f) => getFileLinkedUri(f)),
            download: true,
            skip_error: true,
          }),
        );

        for (let i = 0; i < childFiles.length; i++) {
          const name = (relativePath == "" ? "" : relativePath + "/") + childFiles[i].name;
          const url = entityUrls.urls[i]?.url;
          if (!isUsableDownloadUrl(url)) {
            appendLog(
              i18next.t("modals.directoryDownloadErrorNotification", {
                name: childFiles[i].name,
                msg: "failed to get download url",
              }),
            );
            failed++;
            filesCompleted++;
            updateProgress(true);
            continue;
          }

          appendLog(i18next.t("modals.directoryDownloadStarted", { name }));
          currentFile = name;
          updateProgress(true);
          try {
            const res = await fetch(url, {
              signal: cancelSignals[downloadId].signal,
            });
            if (!res.ok) {
              throw new Error(`HTTP ${res.status}${res.statusText ? ` ${res.statusText}` : ""}`);
            }

            // Stream the response directly to disk to avoid buffering
            // the entire file in memory. The length and destination conflict
            // are checked before committing, so a failed write preserves the
            // previous local file.
            const reader = res.body?.getReader();
            if (!reader) {
              throw new Error("Response body is not readable");
            }

            const expectedSize = typeof childFiles[i].size === "number" ? childFiles[i].size : undefined;
            const result = await streamFileToFileSystemDirectory(
              handle,
              reader,
              name,
              (bytes) => {
                totalBytes += bytes;
                updateProgress();
              },
              true,
              expectedSize,
              async ({ createdByUs, initialSize, initialLastModified }) =>
                (await resolveDestinationConflict(name, createdByUs, initialSize, initialLastModified)) === "write",
            );
            if (result.skipped) {
              totalBytes -= result.bytesWritten;
            } else {
              const info = await getFileSystemFileInfo(handle, name);
              if (info) {
                fsPaths.set(name, `${info.size}:${info.lastModified}`);
              }
            }
            filesCompleted++;
            updateProgress(true);
            if (!result.skipped) {
              appendLog(i18next.t("modals.directoryDownloadFinished", { name }));
            }
          } catch (e) {
            // User cancel download
            if (e instanceof Error && e.name == "AbortError") {
              appendLog(i18next.t("modals.directoryDownloadCancelled"));
              throw e;
            }
            failed++;
            filesCompleted++;
            updateProgress(true);
            appendLog(
              i18next.t("modals.directoryDownloadErrorNotification", {
                name: name,
                msg: (e as Error).message,
              }),
            );
          }
        }
      } catch (e) {
        if (e instanceof Error && e.name == "AbortError") {
          throw e;
        }
        failed += childFiles.length;
        filesCompleted += childFiles.length;
        updateProgress(true);
        appendLog(
          i18next.t("modals.directoryDownloadError", {
            msg: (e as Error).message,
          }),
        );
      }
    }

    if (failed === 0) {
      appendLog(i18next.t("fileManager.directoryDownloadFinished"));
    } else {
      appendLog(i18next.t("fileManager.directoryDownloadFinishedWithError", { failed }));
    }
    return failed;
  };
}

export function streamSaverDownload(files: FileResponse[]): AppThunk {
  return async (dispatch, getState) => {
    let failed = 0;
    const failedNames: string[] = [];
    const collected: (FileResponse & { relativePath: string })[] = [];
    const allFiles = (
      await longRunningTaskWithSnackbar(
        (async () => {
          await dispatch(
            walk(
              files,
              async (children, relativePath) => {
                for (const file of children) {
                  if (file.type == FileType.file) {
                    collected.push({
                      ...file,
                      relativePath: (relativePath == "" ? "" : relativePath + "/") + file.name,
                    });
                  }
                }
              },
              [],
              "",
              (error, path) => {
                failed++;
                failedNames.push(path);
                console.warn("Failed to list folder for archive", path, error);
              },
            ),
          );
          return collected;
        })(),
        "application:fileManager.preparingBathDownload",
      )
    ).filter((f) => f.type == FileType.file);

    const fileStream = streamSaver.createWriteStream(formatLocalTime(dayjs()) + ".zip");
    const {
      siteConfig: {
        explorer: {
          config: { max_batch_size },
        },
      },
    } = getState();
    const maxBatch = Math.min(10, max_batch_size ?? 1);
    let current = 0;
    let notified = false;
    const notifyIncomplete = (count: number) => {
      if (notified) return;
      notified = true;
      enqueueSnackbar({
        message: i18next.t("fileManager.directoryDownloadFinishedWithError", { failed: count }),
        variant: "warning",
        autoHideDuration: 8000,
      });
    };

    const readableZipStream = new window.ZIP({
      start(_ctrl) {
        // ctrl.close()
      },
      async pull(ctrl) {
        while (true) {
          const batch = allFiles.slice(current, current + maxBatch);
          current += batch.length;
          if (batch.length == 0) {
            ctrl.close();
            if (failed > 0) {
              console.warn("Archive incomplete; failed entries:", failedNames);
              notifyIncomplete(failed);
            }
            return;
          }

          let entityUrls;
          try {
            entityUrls = await dispatch(
              getFileEntityUrl({
                uris: batch.map((f) => getFileLinkedUri(f)),
                skip_error: true,
                download: true,
              }),
            );
          } catch (e) {
            failed += batch.length;
            failedNames.push(...batch.map((f) => f.relativePath));
            console.warn("Failed to get entity urls for archive batch", e);
            continue;
          }

          let enqueued = 0;
          for (let i = 0; i < batch.length; i++) {
            const url = entityUrls.urls[i]?.url;
            if (!isUsableDownloadUrl(url)) {
              failed++;
              failedNames.push(batch[i].relativePath);
              console.warn("Missing download URL for archive entry", batch[i].relativePath);
              continue;
            }
            try {
              const res = await fetch(url);
              if (!res.ok) {
                throw new Error(`HTTP ${res.status}${res.statusText ? ` ${res.statusText}` : ""}`);
              }
              const body = res.body;
              if (!body) {
                throw new Error("Response body is not readable");
              }
              ctrl.enqueue({ name: batch[i].relativePath, stream: () => body, size: batch[i].size });
              enqueued++;
            } catch (e) {
              failed++;
              failedNames.push(batch[i].relativePath);
              console.warn("Failed to fetch archive entry", batch[i].relativePath, e);
            }
          }
          if (enqueued > 0) {
            return;
          }
        }
      },
    });

    if (window.WritableStream && readableZipStream.pipeTo) {
      try {
        await longRunningTaskWithSnackbar(readableZipStream.pipeTo(fileStream), "fileManager.batchDownloadStarted");
      } catch (e) {
        console.log(e);
        failed = Math.max(failed + 1, 1);
        console.warn("Failed to create archive; failed entries:", failedNames);
        notifyIncomplete(failed);
      }
    }
  };
}

export function downloadSingleFile(file: FileResponse, preferredEntity?: string): AppThunk {
  return async (dispatch, _getState) => {
    const isSharedFile = file.metadata?.[Metadata.share_redirect] ?? false;
    if (isSharedFile) {
      file = await dispatch(refreshSingleFileSymbolicLinks(file));
    }

    const urlRes = await longRunningTaskWithSnackbar(
      dispatch(
        getFileEntityUrl({
          uris: [getFileLinkedUri(file)],
          entity: preferredEntity,
          download: true,
        }),
      ),
      "application:fileManager.preparingDownload",
    );

    const downloadUrl = await dispatch(pickDownloadRoute(urlRes.urls[0].url));
    const streamSaverName = urlRes.urls[0].stream_saver_display_name;
    if (streamSaverName) {
      // remove streamSaverParam from query
      const fileStream = streamSaver.createWriteStream(streamSaverName);
      const res = await fetch(downloadUrl);
      if (!res.ok) {
        throw new Error(`HTTP ${res.status}${res.statusText ? ` ${res.statusText}` : ""}`);
      }
      const readableStream = res.body;
      if (!readableStream) {
        return;
      }

      // more optimized
      if (window.WritableStream && readableStream.pipeTo) {
        const downloadingSnackbar = enqueueSnackbar({
          message: i18next.t("fileManager.downloadingFile", {
            name: streamSaverName,
          }),
          variant: "loading",
          persist: true,
        });
        return readableStream.pipeTo(fileStream).finally(() => closeSnackbar(downloadingSnackbar));
      }
    } else {
      window.location.assign(downloadUrl);
    }
  };
}

// browserArchiveMaxSize mirrors the practical limit of browser-side zip
// packaging (StreamSaver/Blob backends) — beyond it the picker disables that
// option (cloudreve/frontend#333).
const browserArchiveMaxSize = 4 * 1024 * 1024 * 1024;

const getDownloadSelectOption = (options: MultipleDownloadOption[], totalSize?: number): DialogSelectOption[] => {
  const exceedsBrowserLimit = totalSize !== undefined && totalSize > browserArchiveMaxSize;
  return options.map((option): DialogSelectOption => {
    switch (option) {
      case MultipleDownloadOption.Backend:
        return {
          value: MultipleDownloadOption.Backend,
          name: i18next.t("fileManager.serverBatchDownload"),
          description: i18next.t("fileManager.serverBatchDownloadDescription"),
        };
      case MultipleDownloadOption.Browser:
        return {
          value: MultipleDownloadOption.Browser,
          name: i18next.t("fileManager.browserDownload"),
          description: i18next.t("fileManager.browserDownloadDescription"),
        };
      default:
        return {
          value: MultipleDownloadOption.StreamSaver,
          name: i18next.t("fileManager.browserBatchDownload"),
          description: exceedsBrowserLimit
            ? i18next.t("fileManager.browserBatchDownloadSizeExceededDescription", {
                size: sizeToString(totalSize),
              })
            : i18next.t("fileManager.browserBatchDownloadDescription"),
          disabled: exceedsBrowserLimit,
        };
    }
  });
};

const getDownloadOverwriteOption = (name: string): DialogSelectOption[] => {
  return [
    {
      name: i18next.t("fileManager.directoryDownloadReplace"),
      description: i18next.t("fileManager.directoryDownloadReplaceDescription", { name }),
      value: DownloadOverwriteOption.Overwrite,
    },
    {
      name: i18next.t("fileManager.directoryDownloadSkip"),
      description: i18next.t("fileManager.directoryDownloadSkipDescription", {
        name,
      }),
      value: DownloadOverwriteOption.Skip,
    },
    {
      name: i18next.t("fileManager.directoryDownloadReplaceAll"),
      description: i18next.t("fileManager.directoryDownloadReplaceAllDescription", { name }),
      value: DownloadOverwriteOption.OverwriteAll,
    },
    {
      name: i18next.t("fileManager.directoryDownloadSkipAll"),
      description: i18next.t("fileManager.directoryDownloadSkipAllDescription", { name }),
      value: DownloadOverwriteOption.SkipAll,
    },
  ];
};
