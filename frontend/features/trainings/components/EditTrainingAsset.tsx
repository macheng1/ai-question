"use client";

import { Input, Modal, Toast } from "@douyinfe/semi-ui";
import { useState } from "react";
import { apiClient } from "@/lib/api/client";
import { forgetExpiredUploads, prepareDraftVideo } from "../video-upload";

export function EditTrainingAsset({ kind, endpoint, originalTitle, onClose, onSaved }: {
  kind: "video" | "document";
  endpoint: string;
  originalTitle: string;
  onClose: () => void;
  onSaved: () => Promise<void>;
}) {
  const [title, setTitle] = useState(originalTitle);
  const [file, setFile] = useState<File>();
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState("");
  const video = kind === "video";
  async function save() {
    if (saving || !title.trim()) return;
    setSaving(true);
    setError("");
    try {
      const form = new FormData();
      form.append("title", title.trim());
      if (file) form.append("file", video ? await prepareDraftVideo(file, () => {}) : file);
      await apiClient.post(endpoint, form, { timeout: 0 });
    } catch (e) {
      if (video && file) forgetExpiredUploads(e, [file]);
      setError(e instanceof Error ? e.message : "保存失败，请重试");
      setSaving(false);
      return;
    }
    Toast.success("修改已保存");
    onClose();
    try { await onSaved(); } catch { Toast.error("修改已保存，请刷新列表"); }
  }
  return <Modal visible title={video ? "编辑视频" : "编辑文件"} okText="保存修改"
    confirmLoading={saving} maskClosable={false} closable={!saving} closeOnEsc={!saving}
    cancelButtonProps={{ disabled: saving }} okButtonProps={{ disabled: !title.trim() || (!file && title.trim() === originalTitle) }}
    onOk={() => void save()} onCancel={() => { if (!saving) onClose(); }}>
    <div className="flex flex-col gap-4">
      <label>名称<Input value={title} maxLength={255} disabled={saving} onChange={setTitle} /></label>
      <label>替换文件（可选）<input className="block" type="file" disabled={saving}
        accept={video ? ".mp4,.webm" : ".pdf,.png,.jpg,.jpeg"} onChange={event => setFile(event.target.files?.[0])} /></label>
      {file && <p>替换会清除这份材料原有的学习进度，学员需重新学习新内容。</p>}
      {error && <p role="alert" className="text-red-600">{error}</p>}
    </div>
  </Modal>;
}
