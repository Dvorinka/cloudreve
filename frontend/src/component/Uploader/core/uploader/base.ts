// 所有 Uploader 的基类
import axios, { CanceledError, CancelTokenSource } from "axios";
import { EncryptionCipher, PolicyType } from "../../../../api/explorer.ts";
import CrUri from "../../../../util/uri.ts";
import { createUploadSession, deleteUploadSession } from "../api";
import { UploaderError } from "../errors";
import UploadManager from "../index";
import Logger from "../logger";
import { Task } from "../types";
import * as utils from "../utils";
import { CancelToken } from "../utils/request";
import { validate } from "../utils/validator";
import { EncryptedBlob } from "./encrypt/blob.ts";

export enum Status {
  added,
  resumable,
  initialized,
  queued,
  preparing,
  processing,
  finishing,
  finished,
  error,
  canceled,
}

export interface UploadHandlers {
  onTransition: (newStatus: Status) => void;
  onError: (err: Error) => void;
  onProgress: (data: UploadProgress) => void;
  onMsg: (msg: string, color: MessageColor) => void;
}
export type MessageColor = "error" | "default" | "success" | "warning" | "info" | "loading" | undefined;

export interface UploadProgress {
  total: ProgressCompose;
  chunks?: ProgressCompose[];
}

export interface ProgressCompose {
  size: number;
  loaded: number;
  percent: number;
  fromCache?: boolean;
}

export interface Progress {
  total?: number;
  loaded: number;
}

export interface RetryOption {
  overwrite?: boolean;
  new_prefix?: string;
}

const resumePolicy = [
  PolicyType.local,
  PolicyType.remote,
  PolicyType.qiniu,
  PolicyType.oss,
  PolicyType.onedrive,
  PolicyType.s3,
  PolicyType.ks3,
];
const fingerprintedPolicy = [...resumePolicy, PolicyType.cos, PolicyType.obs];
const deleteUploadSessionDelay = 500;

export const uploadPromisePool: {
  [key: string]: {
    resolve: (value: Task | PromiseLike<Task>) => void;
    reject: (reason?: unknown) => void;
  };
} = {};

export default abstract class Base {
  public child?: Base[];
  public status: Status = Status.added;
  public error?: Error;
  public progress?: UploadProgress;

  public id = ++Base.id;
  private static id = 0;

  protected logger: Logger;
  protected subscriber: UploadHandlers;
  // 用于取消请求
  protected cancelToken: CancelTokenSource = CancelToken.source();

  public lastTime = Date.now();
  public startTime = Date.now();
  public promiseId: string | undefined;

  constructor(
    public task: Task,
    protected manager: UploadManager,
  ) {
    this.logger = new Logger(this.manager.logger.level, "UPLOADER", this.id);
    this.logger.info("Initialize new uploader for task: ", task);
    this.subscriber = {
       
      onTransition: (_newStatus: Status) => {},
      onError: (_err: Error) => {},
      onProgress: (_data: UploadProgress) => {},
      onMsg: (_msg, _color: MessageColor) => {},
       
    };
  }

  public subscribe = (handlers: UploadHandlers) => {
    this.subscriber = handlers;
  };

  public start = async () => {
    this.logger.info("Activate uploading task");
    this.transit(Status.initialized);
    this.lastTime = this.startTime = Date.now();

    try {
      validate(this.task.file, this.task.policy);
    } catch (e) {
      this.logger.error("File validate failed with error:", e);
      this.setError(e as Error);
      return;
    }

    this.logger.info("Enqueued in manager pool");
    this.transit(Status.queued);
    this.manager.pool.enqueue(this).catch((e) => {
      this.logger.info("Upload task failed with error:", e);
      this.setError(e);
    });
  };

  public run = async () => {
    this.logger.info("Start upload task, create upload session...");
    this.transit(Status.preparing);

    // Bind resumable progress to the file content, not just name/size/mtime:
    // two different files with the same metadata must never share chunks.
    if (fingerprintedPolicy.includes(this.task.policy.type)) {
      try {
        this.task.fileHash = await utils.sha256File(this.task.file);
      } catch (e) {
        this.logger.warn("Failed to fingerprint file for resume safety; starting a fresh upload:", e);
        this.task.fileHash = `unavailable-${Date.now()}-${Math.random().toString(36).slice(2)}`;
      }
    }

    let cachedInfo = utils.getResumeCtx(this.task, this.logger);
    if (
      cachedInfo != null &&
      this.task.fileHash != null &&
      cachedInfo.fileHash !== this.task.fileHash
    ) {
      this.logger.warn(
        "Resume context belongs to different file content; starting a fresh upload without discarding the pending session.",
      );
      cachedInfo = null;
    }
    if (cachedInfo == null) {
      const crUri = new CrUri(this.task.dst);
      crUri.join(this.task.name);
      // Content hash enables server-side dedup / instant upload. Skipped for
      // encrypted policies: the blob is ciphertext with a random IV, so a
      // plaintext hash would never match — and storing it would leak content
      // identity.
      let hash: string | undefined;
      // Imported lazily: a static edge to the redux store creates an
      // initialization cycle (store -> slices -> uploader core -> store).
      const { store } = await import("../../../../redux/store.ts");
      if (store.getState().siteConfig.basic.config.upload_dedup && !this.task.policy.encryption) {
        hash = this.task.fileHash;
        if (!hash) {
          try {
            hash = await utils.sha256File(this.task.file);
          } catch (e) {
            this.logger.warn("Failed to hash file for dedup, uploading without hash:", e);
          }
        }
      }
      this.task.session = await createUploadSession(
        {
          uri: crUri.toString(),
          size: this.task.file.size,
          policy_id: this.task.policy.id,
          last_modified: this.task.file.lastModified,
          mime_type: this.task.file.type,
          entity_type: this.task.overwrite ? "version" : undefined,
          encryption_supported:
            this.task.policy.encryption && "crypto" in window ? [EncryptionCipher.aes256ctr] : undefined,
          hash,
        },
        this.cancelToken.token,
      );
      this.logger.info("Upload session created:", this.task.session);
    } else {
      this.task.session = cachedInfo.session;
      this.task.resumed = true;
      this.task.chunkProgress = cachedInfo.chunkProgress;
      this.logger.info("Resume upload from cached ctx:", cachedInfo);
    }

    if (this.task.session?.rapid_uploaded) {
      // Instant upload: server materialized the file from an identical
      // existing entity — nothing to transfer.
      this.logger.info("Rapid upload: identical content already exists on server");
      this.transit(Status.finished);
      return;
    }

    if (this.task.session?.encrypt_metadata && !this.task.policy?.relay) {
      // Check browser support for encryption
      if (!("crypto" in window)) {
        this.logger.error("Encryption is not supported in this browser");
        this.setError(new Error("Web Crypto API is not supported in this browser"));
        return;
      }

      const encryptedBlob = new EncryptedBlob(this.task.file, this.task.session?.encrypt_metadata);
      this.task.blob = encryptedBlob;
    } else {
      this.task.blob = this.task.file;
    }

    this.transit(Status.processing);
    await this.upload();
    await this.afterUpload();
    utils.removeResumeCtx(this.task, this.logger);
    this.transit(Status.finished);
    this.logger.info("Upload task completed");
  };

  public abstract upload(): Promise<unknown>;
  protected async afterUpload(): Promise<unknown> {
    return;
  }

  public cancel = async () => {
    if (this.status === Status.finished) {
      return;
    }

    this.cancelToken.cancel();
    await this.cancelUploadSession();
    this.transit(Status.canceled);
  };

  public retry = (opt?: RetryOption) => {
    this.reset();
    if (opt?.overwrite) {
      this.task.overwrite = true;
    } else if (opt?.new_prefix) {
      this.task.name = opt.new_prefix + this.task.name;
    }
    this.start();
  };

  protected reset = () => {
    this.cancelToken = axios.CancelToken.source();
    this.progress = {
      total: {
        size: 0,
        loaded: 0,
        percent: 0,
      },
    };
  };

  protected setError(e: Error) {
    if (e instanceof CanceledError) {
      return;
    }

    if (!(e instanceof UploaderError && e.Retryable()) || !resumePolicy.includes(this.task.policy.type)) {
      this.logger.warn("Non-resume error occurs, clean resume ctx cache");
      this.cancelUploadSession();
    }

    this.status = Status.error;
    this.error = e;
    this.subscriber.onError(e);
  }

  protected cancelUploadSession = (): Promise<void> => {
    return new Promise<void>((resolve) => {
      utils.removeResumeCtx(this.task, this.logger);
      const session = this.task.session;
      if (session?.session_id) {
        setTimeout(() => {
          deleteUploadSession(session.session_id as string, session.uri as string)
            .catch((e) => {
              this.logger.warn("Failed to cancel upload session: ", e);
            })
            .finally(() => {
              resolve();
            });
        }, deleteUploadSessionDelay);
      } else {
        resolve();
      }
    });
  };

  protected transit(status: Status) {
    this.status = status;
    if (this.promiseId && status === Status.finished) {
      const promise = uploadPromisePool[this.promiseId];
      delete uploadPromisePool[this.promiseId];
      this.promiseId = undefined;
      if (promise) {
        switch (status) {
          case Status.finished:
            promise.resolve(this.task);
            break;
          default:
            promise.reject(this.error);
            break;
        }
      }
    }
    this.subscriber.onTransition(status);
  }

  public getProgressInfoItem(loaded: number, size: number, fromCache?: boolean): ProgressCompose {
    return {
      size,
      loaded,
      percent: (loaded / size) * 100,
      ...(fromCache == null ? {} : { fromCache }),
    };
  }

  public key(): string {
    return utils.getResumeCtxKey(this.task);
  }
}
