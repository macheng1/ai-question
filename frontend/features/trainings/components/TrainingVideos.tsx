"use client";
import { EditTrainingAsset } from "./EditTrainingAsset";
import styles from "./TrainingVideoList.module.css";
import { DiagnosticVideoPlayer } from "./DiagnosticVideoPlayer";
import { VideoUploadStatus, type VideoUploadRow } from "./TrainingVideoUploadDialog";
import { useEffect, useState } from "react";
import { videoPlaybackUrl } from "../video-playback";
import { apiClient } from "@/lib/api/client";
import { Button, Layout, Modal, Space, Spin, Toast, Upload } from "@douyinfe/semi-ui";
import { forgetExpiredUploads, prepareDraftVideo } from "../video-upload";
type Video = { id: number; title: string };
export function TrainingVideos({ id, readOnly = false }: { id: number; readOnly?: boolean }) {
  const [editing, setEditing] = useState<Video>();
  const [videos, setVideos] = useState<Video[]>([]);
  const [busy, setBusy] = useState(false);
  const [pending, setPending] = useState<VideoUploadRow[]>([]);
  const [completed, setCompleted] = useState<Record<number, Pick<File, "name" | "size">>>({});
  const [error, setError] = useState("");
  const [preview, setPreview] = useState<Video | null>(null);
  const [previewUrl, setPreviewUrl] = useState("");
  const [previewError, setPreviewError] = useState("");
  const [previewLoading, setPreviewLoading] = useState(false);
  const [previewAttempt, setPreviewAttempt] = useState(0);
  useEffect(() => {
    setPreviewUrl(""); setPreviewError("");
    if (!preview) { setPreviewLoading(false); return; }
    const controller = new AbortController();
    setPreviewLoading(true);
    videoPlaybackUrl(`/trainings/${id}/videos/${preview.id}`, preview.id, controller.signal).then(url => {
      if (!controller.signal.aborted) setPreviewUrl(url);
    }).catch(e => {
      if (!controller.signal.aborted) setPreviewError(e instanceof Error ? e.message : "视频加载失败");
    }).finally(() => { if (!controller.signal.aborted) setPreviewLoading(false); });
    return () => controller.abort();
  }, [id, preview, previewAttempt]);
  const load = async () => { const data = await apiClient.get<{ videos: Video[] }>(`/trainings/${id}`); setVideos(data.videos); setError(""); };
  useEffect(() => { apiClient.get<{ videos: Video[] }>(`/trainings/${id}`).then(data => setVideos(data.videos)).catch(e => setError(e.message)); }, [id]);
  const move = async (index: number, offset: number) => {
    const ordered = [...videos]; [ordered[index], ordered[index + offset]] = [ordered[index + offset], ordered[index]];
    setBusy(true);
    try { await apiClient.put(`/management/trainings/${id}/videos/order`, ordered.map(v => v.id)); setVideos(ordered); Toast.success("顺序已保存"); }
    catch (e) { Toast.error(e instanceof Error ? e.message : "排序失败"); await load().catch(() => {}); }
    finally { setBusy(false); }
  };
  const remove = (video: Video) => Modal.confirm({ title: "删除视频", content: `确定删除“${video.title}”？删除后，该视频的学习进度也会一并清除。`, onOk: async () => {
    setBusy(true); try { await apiClient.delete(`/management/trainings/${id}/videos/${video.id}`); await load(); Toast.success("视频已删除"); }
    catch (e) { Toast.error(e instanceof Error ? e.message : "删除失败"); } finally { setBusy(false); }
  }});
  const upload = async (file: File) => {
    setBusy(true);
    const update = (row: VideoUploadRow) => setPending(rows => rows.some(item => item.file === file)
      ? rows.map(item => item.file === file ? row : item) : [...rows, row]);
    update({ file, phase: "waiting", uploadedBytes: 0 });
    try {
      const descriptor = await prepareDraftVideo(file, progress => update({
        ...progress, file, phase: progress.phase === "ready" ? "storing" : progress.phase,
      }));
      const form = new FormData();
      form.append("file", descriptor);
      const saved = await apiClient.post<{ videos: Video[] }>(`/management/trainings/${id}/videos`, form, { timeout: 0 });
      const added = saved.videos.filter(video => !videos.some(previous => previous.id === video.id) && video.title === descriptor.name);
      if (added.length === 1) {
        setCompleted(previous => ({ ...previous, [added[0].id]: { name: file.name, size: file.size } }));
      }
      setVideos(saved.videos);
      setPending(rows => rows.filter(row => row.file !== file));
      setError("");
      Toast.success("视频已上传");
      return true;
    } catch (error) {
      forgetExpiredUploads(error, [file]);
      const message = error instanceof Error ? error.message : "上传失败";
      update({ file, phase: "failed", uploadedBytes: 0, message });
      Toast.error(message);
      return false;
    } finally {
      setBusy(false);
    }
  };
  return <Layout.Content className="flex flex-col gap-3"><p className="text-sm">上传 MP4 / WebM 视频，建议使用 720p 分辨率，以获得更流畅的播放体验。上传、排序和删除立即生效。</p>
    {error && <p role="alert" className="text-red-600">{error}<Button theme="borderless" onClick={() => load().catch(e => setError(e.message))}>重试</Button></p>}
    <ul className={`${styles.list} divide-y divide-slate-100`}>
      {videos.map((v, i) => <li key={v.id} className={styles.row}>
        <span className="break-all">{i + 1}. {v.title}</span>
        {completed[v.id] && <VideoUploadStatus row={{ file: completed[v.id], phase: "ready", uploadedBytes: completed[v.id].size }} />}
        <Space wrap className={styles.actions}>
          <Button theme="borderless" disabled={readOnly || busy} onClick={() => setEditing(v)}>编辑</Button><Button theme="borderless" onClick={() => setPreview(v)}>预览</Button>
          <Button disabled={readOnly || busy || i === 0} onClick={() => move(i, -1)}>上移</Button>
          <Button disabled={readOnly || busy || i === videos.length - 1} onClick={() => move(i, 1)}>下移</Button>
          <Button disabled={readOnly || busy} theme="borderless" type="danger" onClick={() => remove(v)}>删除</Button>
        </Space>
      </li>)}
      {pending.map((row, i) => <li key={i} className={styles.row}>
        <span className="break-all">{videos.length + i + 1}. {row.file.name}</span>
        <div><VideoUploadStatus row={row} />
          {row.phase === "failed" && <Button disabled={busy || readOnly} onClick={() => void upload(row.file)}>重试上传</Button>}
        </div>
        <Button className={styles.actions} theme="borderless" type="danger" disabled={row.phase !== "failed" || busy || readOnly}
          onClick={() => setPending(rows => rows.filter(item => item.file !== row.file))}>删除</Button>
      </li>)}
    </ul>
    {!videos.length && !pending.length && !error && <p className="text-slate-500">暂无视频。</p>}
    <Upload aria-label="上传培训视频" disabled={readOnly || busy} accept=".mp4,.webm" fileList={[]} showUploadList={false}
      customRequest={async ({ fileInstance, onSuccess, onError }) => {
        if (!fileInstance.size || !/\.(mp4|webm)$/i.test(fileInstance.name)) {
          Toast.error("请选择有效的视频文件"); onError({}); return;
        }
        if (await upload(fileInstance)) onSuccess({});
        else onError({});
      }}>
      <Button disabled={readOnly || busy}>上传培训视频</Button>
    </Upload>
    {editing && <EditTrainingAsset key={editing.id} kind="video" endpoint={`/management/trainings/${id}/videos/${editing.id}/edit`} originalTitle={editing.title} onClose={()=>setEditing(undefined)} onSaved={load} />}
    <Modal centered bodyStyle={{ maxHeight: "calc(100dvh - 240px)", overflowY: "auto" }} title={preview ? `视频预览：${preview.title}` : "视频预览"} visible={!!preview} onCancel={() => setPreview(null)} footer={null} style={{ width: "min(900px, 94vw)" }}>
      {preview && <div className="flex flex-col gap-3">
        {previewLoading && <div role="status" className="flex items-center gap-2 py-10"><Spin />正在加载视频…</div>}
        {previewError && <p role="alert" className="text-red-600">{previewError}</p>}
        {previewUrl && <DiagnosticVideoPlayer key={previewUrl} src={previewUrl} width="100%" height="min(560px, 60dvh)" style={{ display: "block", maxHeight: "calc(100dvh - 180px)", borderRadius: 8, overflow: "hidden" }} autoPlay={false} clickToPlay muted={false} defaultPlaybackRate={1} volume={80} theme="dark" playbackRateList={[{ label: "1x", value: 1 }, { label: "1.5x", value: 1.5 }, { label: "2x", value: 2 }]} ref={element => { if (element) { element.onerror = () => setPreviewError("视频无法播放，请重试或检查视频格式。"); } }} />}
        {previewError && <Button onClick={() => setPreviewAttempt(value => value + 1)}>重新加载</Button>}
      </div>}
    </Modal>
  </Layout.Content>;
}
