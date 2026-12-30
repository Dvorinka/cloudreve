const isNotFoundError = (error: unknown): boolean =>
  typeof error === "object" &&
  error !== null &&
  ((error as { name?: string }).name === "NotFoundError" || (error as { code?: number }).code === 8);

export interface FileSystemFileSnapshot {
  size: number;
  lastModified: number;
}

export const getFileSystemFileInfo = async (
  handle: FileSystemDirectoryHandle,
  path: string,
): Promise<FileSystemFileSnapshot | null> => {
  const paths = path.split("/");
  const fileName = paths.pop();
  if (!fileName) return null;

  let dir = handle;
  for (const part of paths) {
    if (!part) continue;
    try {
      dir = await dir.getDirectoryHandle(part, { create: false });
    } catch (e) {
      if (isNotFoundError(e)) return null;
      throw e;
    }
  }
  try {
    const fileHandle = await dir.getFileHandle(fileName, { create: false });
    const file = await fileHandle.getFile();
    return { size: file.size, lastModified: file.lastModified };
  } catch (e) {
    if (isNotFoundError(e)) return null;
    throw e;
  }
};

// get the paths of files (no directories) in the directory
// parent: "" or "/"
export const getFileSystemDirectoryPaths = async (
  handle: FileSystemDirectoryHandle,
  parent = "",
): Promise<Map<string, string>> => {
  const paths: Map<string, string> = new Map();

  for await (const [path, fileSystemHandle] of handle.entries()) {
    if (fileSystemHandle instanceof window.FileSystemFileHandle) {
      let snapshot = "1";
      try {
        const file = await fileSystemHandle.getFile();
        snapshot = `${file.size}:${file.lastModified}`;
      } catch {
        // keep existence marker when metadata is unavailable
      }
      paths.set(`${parent}${path}`, snapshot);
    } else {
      (await getFileSystemDirectoryPaths(fileSystemHandle, `${parent}${path}/`)).forEach((value, key) => {
        paths.set(key, value);
      });
    }
  }

  return paths;
};

// create the dst directory if it doesn't exist
// return the dst directory handle
// paths: "/dir1/dir2" => ["dir1","dir2"]
export const createFileSystemDirectory = async (handle: FileSystemDirectoryHandle, paths: string[]) => {
  let cur = handle;
  while (paths.length > 0) {
    const path = paths.shift();
    if (!path) {
      break;
    }
    cur = await cur.getDirectoryHandle(path, { create: true });
  }
  return cur;
};

// save file into the dst directory
// create the dst file if it doesn't exist by default
// path: a/b/c.jpg
export const saveFileToFileSystemDirectory = async (
  handle: FileSystemDirectoryHandle,
  stream: FileSystemWriteChunkType,
  path: string,
  create = true,
) => {
  const paths = path.split("/");
  const fileName = paths.pop();
  if (!fileName) return;

  const dir = await createFileSystemDirectory(handle, paths);
  const file = await dir.getFileHandle(fileName, { create });
  const writable = await file.createWritable();
  await writable.write(stream);
  await writable.close();
};

// stream response body directly to a file in the dst directory,
// calling onProgress for each chunk written
export const streamFileToFileSystemDirectory = async (
  handle: FileSystemDirectoryHandle,
  reader: ReadableStreamDefaultReader<Uint8Array>,
  path: string,
  onProgress: (bytesWritten: number) => void,
  create = true,
  expectedSize?: number,
  beforeCommit?: (context: {
    createdByUs: boolean;
    initialSize: number | undefined;
    initialLastModified: number | undefined;
  }) => Promise<boolean>,
): Promise<{ bytesWritten: number; skipped: boolean }> => {
  const paths = path.split("/");
  const fileName = paths.pop();
  if (!fileName) return { bytesWritten: 0, skipped: true };

  const dir = await createFileSystemDirectory(handle, paths);
  let createdByUs = false;
  let file: FileSystemFileHandle;
  try {
    file = await dir.getFileHandle(fileName, { create: false });
  } catch (e) {
    if (!isNotFoundError(e) || !create) throw e;
    file = await dir.getFileHandle(fileName, { create: true });
    createdByUs = true;
  }
  let initialSize: number | undefined;
  let initialLastModified: number | undefined;
  if (createdByUs) {
    try {
      const initial = await file.getFile();
      initialSize = initial.size;
      initialLastModified = initial.lastModified;
    } catch {
      // best effort
    }
  }
  const writable = await file.createWritable();
  let bytesWritten = 0;
  try {
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      await writable.write(value as unknown as FileSystemWriteChunkType);
      bytesWritten += value.byteLength;
      onProgress(value.byteLength);
    }
    if (expectedSize !== undefined && bytesWritten !== expectedSize) {
      throw new Error(`Downloaded ${bytesWritten} bytes, expected ${expectedSize}`);
    }
    if (beforeCommit && !(await beforeCommit({ createdByUs, initialSize, initialLastModified }))) {
      await writable.abort();
      return { bytesWritten, skipped: true };
    }
    await writable.close();
    return { bytesWritten, skipped: false };
  } catch (e) {
    try {
      await writable.abort();
    } catch {
      // ignore abort failure while propagating the original error
    }
    throw e;
  }
};

// verify or request the permission of the readwrite permission
export async function verifyFileSystemRWPermission(fileHandle: FileSystemDirectoryHandle) {
  const opts = { mode: "readwrite" as FileSystemPermissionMode };

  // Check if we already have permission, if so, return true.
  if ((await fileHandle.queryPermission(opts)) === "granted") {
    return true;
  }

  // Request permission to the file, if the user grants permission, return true.
  if ((await fileHandle.requestPermission(opts)) === "granted") {
    return true;
  }

  // The user did not grant permission, return false.
  return false;
}
