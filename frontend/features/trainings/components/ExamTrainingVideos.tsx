"use client";
import { formatDuration } from "@/lib/duration";
import { Typography } from "@douyinfe/semi-ui";
import { Layout } from "@douyinfe/semi-ui";

import { useEffect, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import { Button, Progress, Spin, VideoPlayer, Toast } from "@douyinfe/semi-ui";
import { IconPlay, IconTick, IconClock, IconArrowRight } from "@douyinfe/semi-icons";
import { confirmLearner } from "@/features/auth/learner-session";
import { flushActiveProgress, mayLeaveLearning, registerProgressSaver } from "../progress-navigation";
import { createVideoProgressTracker, isTransientVideoSaveError, retryVideoSave } from "../video-progress";
import { progressInterruption } from "../progress-interruption";
import { createProgressQueue } from "../progress-queue";
import { saveLearningProgress, nextProgressRequestId } from "../progress-transport";
import { createPlaybackReporter, reportPlayerError, reportPlayerStall } from "../player-error";
import { videoPlaybackUrl } from "../video-playback";
import { apiClient } from "@/lib/api/client";

export type ExamVideo = { id: number; trainingId: number; title: string; positionSeconds: number; completed: boolean; optional?: boolean };
export type ExamLearning = { learnerIdentity?: { name: string; phone: string }; materials?: import("./TrainingMaterials").Material[]; token: string; videos: ExamVideo[]; trainings: { id: number; name: string; category?: string; requirementType?: string; surveyEnabled: boolean }[] };
export const learningBase = (id:string) => Number(id)<0?`/public/courses/${-Number(id)}/learning`:`/public/exams/${id}/learning`;
export async function loadExamLearning(examId: string, name: string, phone: string, loginEntry?: string) {
  const id = Number(examId);
  await confirmLearner(id < 0 ? "TRAINING" : "EXAM", Math.abs(id), name, phone, loginEntry);
  const learnerIdentity = { name: name.trim(), phone: phone.trim() };
  const learning = await apiClient.post<ExamLearning>(learningBase(examId), learnerIdentity);
  return { ...learning, learnerIdentity };
}

const STALL_RECOVERY_MS = 10_000;
const MAX_AUTO_STALL_RELOADS = 2;

/** 观看完成以服务端确认的进度为准，尚未观看的片段不能通过拖动跳过。 */
export function ExamTrainingVideos({ examId, data, onBack, onContinue, starting, continueLabel = "开始考试", onProgress, reviewTrainingId, onDirectoryChange }: {
  onDirectoryChange?: (data: ExamLearning) => void; reviewTrainingId?: string; examId: string; data: ExamLearning; onBack: () => void; onContinue: () => void; starting: boolean; continueLabel?: string; onProgress?: (video: ExamVideo) => void;
}) {
  const router = useRouter();
  const [leaving, setLeaving] = useState(false);
  const leavingRef = useRef(false);
  const [videos, setVideos] = useState(data.videos);
  const [selectedId, setSelectedId] = useState(data.videos.find(v => !v.optional && !v.completed)?.id ?? data.videos[0]?.id);
  const [retry, setRetry] = useState(0);
  const [source, setSource] = useState<{ videoId: number; url: string; retry: number }>();
  const src = source && source.videoId === selectedId && source.retry === retry ? source.url : "";
  const [error, setError] = useState("");
  const [saveError, setSaveError] = useState("");
  const [notice, setNotice] = useState("");
  const [recovering, setRecovering] = useState(false);
  const [learningToken, setLearningToken] = useState(data.token);
  const recover = useRef<((resumeEpoch?: number) => Promise<void>) | null>(null);
  const backgroundEpoch = useRef(0);
  const resumeAfterReload = useRef<number | undefined>(undefined);
  const [saving, setSaving] = useState(false);
  const player = useRef<HTMLVideoElement>(null);
  const retrySave = useRef<(() => Promise<void>) | null>(null);
  const autoStallReloads = useRef(0);
  const reviewResume = useRef<{ training: string; video: number; position: number } | null>(null);
  const video = videos.find(v => v.id === selectedId);
  const requiredVideos = videos.filter(v => !v.optional);
  const completedCount = requiredVideos.filter(v => v.completed).length;
  const allCompleted = completedCount === requiredVideos.length;

  useEffect(() => { if (error) Toast.error(error); }, [error]);
  useEffect(() => { if (saveError) Toast.warning(saveError); }, [saveError]);
  useEffect(() => { if (saving) Toast.info("正在确认本节学习完成，请稍候…"); }, [saving]);
  useEffect(() => {
    if (!notice) return;
    let shown = false;
    const show = () => {
      if (!shown && document.visibilityState === "visible") { shown = true; Toast.info(notice); }
    };
    // A background toast could expire before the learner returns.
    show();
    document.addEventListener("visibilitychange", show);
    return () => document.removeEventListener("visibilitychange", show);
  }, [notice]);

  async function backToPersonalCenter() {
    if (leavingRef.current || saving || starting || recovering) return;
    leavingRef.current = true;
    setLeaving(true);
    try {
      player.current?.pause();
      if (!await mayLeaveLearning(undefined,undefined,m=>Toast.warning(m))) return;
      router.push("/learner");
    } catch (e) {
      Toast.error(e instanceof Error ? e.message : "进度保存失败，请重试");
    } finally {
      leavingRef.current = false;
      setLeaving(false);
    }
  }


  function reloadReviewVideo() {
    const position = player.current?.currentTime;
    if (reviewTrainingId && selectedId && position !== undefined && Number.isFinite(position) && position > 0) {
      reviewResume.current = { training: reviewTrainingId, video: selectedId, position };
    }
    setRetry(n => n + 1);
  }

  useEffect(() => {
    const onVisibility = () => {
      if (document.visibilityState === "hidden") backgroundEpoch.current++;
    };
    document.addEventListener("visibilitychange", onVisibility);
    return () => document.removeEventListener("visibilitychange", onVisibility);
  }, []);

  useEffect(() => {
    autoStallReloads.current = 0;
    reviewResume.current = null;
    resumeAfterReload.current = undefined;
  }, [selectedId, reviewTrainingId, examId]);

  useEffect(() => {
    const controller = new AbortController();
    setSource(undefined); setError("");
    if (!selectedId) return;
    const base = reviewTrainingId ? `/learner/trainings/${reviewTrainingId}/review` : learningBase(examId);
    videoPlaybackUrl(`${base}/videos/${selectedId}`, selectedId, controller.signal, reviewTrainingId ? undefined : learningToken)
      .then(url => { if (!controller.signal.aborted) setSource({ videoId: selectedId, url, retry }); })
      .catch(e => { if (!controller.signal.aborted) setError(e.message || "视频加载失败，请重试"); });
    return () => controller.abort();
  }, [examId, selectedId, learningToken, retry, reviewTrainingId]);

  useEffect(() => {
    const element = player.current;
    if (!element || !src || !video) return;
    const report = createPlaybackReporter(src, element);
    let alive = true, reported = false, stallReported = false, stallNotified = false, stalledAt = -1;
    let stallTimer: ReturnType<typeof setTimeout> | null = null;
    const mediaFailure = () => {
      if (!element.error || reported) return;
      reported = true;
      void reportPlayerError(src, element).catch(() => {});
    };
    const clearStallWatch = () => {
      if (stallTimer !== null) { clearTimeout(stallTimer); stallTimer = null; }
    };
    // Semi VideoPlayer only hides its stalled badge on `canplay`; clear it once playback is healthy or paused.
    const clearStallBadge = () => {
      if (!stallNotified || !alive || element.error) return;
      stallNotified = false;
      element.dispatchEvent(new Event("canplay"));
    };
    if (reviewTrainingId) {
      let resumedAt = 0;
      const restorePosition = () => {
        const mark = reviewResume.current;
        if (mark?.training !== reviewTrainingId || mark.video !== video.id || !Number.isFinite(element.duration)) return;
        resumedAt = Math.min(mark.position, element.duration);
        element.currentTime = resumedAt;
        reviewResume.current = null;
      };
      const failed = () => { clearStallWatch(); setError("视频无法播放，请重新加载。"); mediaFailure(); };
      const watchStall = (isStalled: boolean) => {
        if (isStalled) {
          stallNotified = true;
          if (element.paused && element.readyState >= 2) { queueMicrotask(clearStallBadge); return; }
        }
        if (element.paused || element.ended || element.error || stallTimer !== null) return;
        stalledAt = element.currentTime;
        stallTimer = setTimeout(() => {
          stallTimer = null;
          if (!alive || element.paused || element.ended || element.error || document.visibilityState === "hidden") return;
          if (Math.abs(element.currentTime - stalledAt) >= 0.5) return;
          if (!stallReported) { stallReported = true; void reportPlayerStall(src, element).catch(() => {}); }
          if ((typeof navigator === "undefined" || navigator.onLine !== false) && autoStallReloads.current < MAX_AUTO_STALL_RELOADS) {
            autoStallReloads.current += 1;
            setNotice("视频缓冲超时，正在自动重新加载…");
            reloadReviewVideo();
          } else {
            setError("视频缓冲超时。可点击「重新加载视频」继续观看。");
          }
        }, STALL_RECOVERY_MS);
      };
      const onStalled = () => watchStall(true);
      const onWaiting = () => watchStall(false);
      const onResume = () => { clearStallWatch(); clearStallBadge(); if (!element.error) setError(""); };
      const onCanPlay = () => { clearStallWatch(); stallNotified = false; };
      const onPause = () => { clearStallWatch(); if (element.readyState >= 2) clearStallBadge(); };
      const onTimeUpdate = () => {
        if (stallTimer !== null && Math.abs(element.currentTime - stalledAt) >= 0.5) { clearStallWatch(); clearStallBadge(); }
        if (autoStallReloads.current > 0 && element.currentTime - resumedAt > 1) autoStallReloads.current = 0;
      };
      const reviewListeners = { play: () => report("PLAY_REQUESTED"), loadedmetadata: restorePosition, error: failed, stalled: onStalled, waiting: onWaiting, playing: () => { report("PLAYING"); onResume(); }, canplay: onCanPlay, pause: onPause, ended: onResume, timeupdate: onTimeUpdate };
      for (const [event, listener] of Object.entries(reviewListeners)) element.addEventListener(event, listener);
      if (element.readyState >= 1) restorePosition();
      if (element.error) failed();
      return () => {
        alive = false; clearStallWatch();
        for (const [event, listener] of Object.entries(reviewListeners)) element.removeEventListener(event, listener);
      };
    }
    let lastSaved = video.positionSeconds, confirmed = video.positionSeconds;
    let requested = false, finishRequested = false, initialized = false, blocked = false;
    let refreshRequested = false, savedComplete = video.completed, synchronizing = false;
    let playbackSync = false, synchronizedPlay = false;
    let progressRetired = false;
    let savingPromise: Promise<void> | null = null;
    const tracker = createVideoProgressTracker(confirmed, performance.now());
    setSaveError(""); setNotice(""); setSaving(false);
    const sample = () => { if (!element.seeking) tracker.sample(element.currentTime, performance.now()); };
    type Result = { positionSeconds: number; completed: boolean };
    const queue = createProgressQueue({
      snapshot: () => {
        if (!requested || !Number.isFinite(element.duration) || element.duration <= 0) return null;
        requested = false; sample();
        const position = savedComplete ? element.currentTime : Math.min(element.currentTime, tracker.position());
        const completed = finishRequested;
        finishRequested = false;
        if (initialized && !refreshRequested && position === lastSaved && (!completed || savedComplete)) return null;
        refreshRequested = false;
        return { token: learningToken, position, duration: element.duration, completed, requestId: nextProgressRequestId() };
      },
      send: payload => retryVideoSave(() => saveLearningProgress<Result>(`${learningBase(examId)}/videos/${video.id}/progress`, payload), {
        active: () => alive,
        onRetry: () => { if (alive) setSaveError("进度保存暂时失败，正在自动重试，请暂勿关闭页面。"); },
      }),
      acknowledge: (payload, progress) => {
        if (!alive) return;
        initialized = true; lastSaved = payload.position;
        confirmed = progress.positionSeconds; savedComplete = progress.completed;
        onProgress?.({ ...video, ...progress });
        setVideos(old => old.map(v => v.id === video.id ? { ...v, ...progress } : v));
      },
    });
    const persist = (finished = false): Promise<void> => {
      if (!alive || progressRetired) return Promise.resolve();
      if (synchronizing) return Promise.reject(new Error("正在同步进度，请稍候"));
      requested = true; finishRequested ||= finished;
      if (finished) setSaving(true);
      if (savingPromise) { void queue.flush().catch(() => {}); return savingPromise; }
      savingPromise = (async () => {
        try { await queue.flush(); if (alive) { blocked = false; setSaveError(""); } }
        catch (e) {
          if (alive) {
            report("PROGRESS_SAVE_BLOCKED");
            blocked = true; element.pause();
            setSaveError(`${e instanceof Error ? e.message : "进度保存失败"}。已暂停，可重试保存或重新同步进度。`);
          }
          throw e;
        } finally { savingPromise = null; if (alive) setSaving(false); }
      })();
      return savingPromise;
    };
    retrySave.current = () => persist(element.ended);
    // Re-read authoritative state only after every old write has settled. The new
    // player gets a fresh queue; a permanently rejected batch cannot trap recovery.
    let syncTask: Promise<void> | undefined;
    const synchronize = async (resumeEpoch?: number) => {
      synchronizing = true; setRecovering(true); element.pause();
      try {
        await savingPromise?.catch(() => {});
        if (!data.learnerIdentity) throw new Error("请返回培训入口重新确认学员信息");
        const fresh = await apiClient.post<ExamLearning>(learningBase(examId), data.learnerIdentity);
        if (!alive) return;
        const current = fresh.videos.find(v => v.id === video.id);
        if (!current) {
          progressRetired = true;
          onDirectoryChange?.({...fresh, learnerIdentity:data.learnerIdentity});
          throw new Error("当前视频已不可用，请返回培训页面刷新目录。进度以最后一次保存为准。");
        }
        setVideos(old => old.map(v => fresh.videos.find(x => x.id === v.id) || v));
        onProgress?.(current);
        blocked = true;
        resumeAfterReload.current = resumeEpoch;
        setLearningToken(fresh.token); setSaveError(""); setRetry(n => n + 1);
      } catch (e) {
        if (alive) {
          report("RESYNC_FAILED");
          setSaveError(e instanceof Error ? e.message : "同步失败，请重试");
        }
        throw e;
      } finally { synchronizing = false; if (alive) setRecovering(false); }
    };
    recover.current = async resumeEpoch => {
      syncTask ??= synchronize(resumeEpoch).finally(() => { syncTask = undefined; });
      await syncTask.catch(() => {});
    };
    const unregister = registerProgressSaver(async () => {
      element.pause();
      try {
        if (syncTask) {
          resumeAfterReload.current = undefined;
          await syncTask;
          resumeAfterReload.current = undefined;
          return;
        }
        await persist(element.ended);
      } catch (error) {
        if (progressRetired) return;
        const identity = data.learnerIdentity;
        const reason = await progressInterruption(error, "video", identity && (async () => {
          const fresh = await apiClient.post<ExamLearning>(learningBase(examId), identity);
          const present = fresh.videos.some(item => item.id === video.id);
          if (!present && alive) onDirectoryChange?.({...fresh, learnerIdentity:identity});
          return present;
        }));
        if (!reason) throw error;
        progressRetired = true;
        Toast.warning(reason);
      }
    });
    const metadata = () => {
      tracker.reset(confirmed, performance.now());
      element.currentTime = Math.min(confirmed, element.duration);
      if (!element.paused) tracker.start(element.currentTime, performance.now());
      const resume = resumeAfterReload.current;
      resumeAfterReload.current = undefined;
      void persist().then(async () => {
        if (resume !== backgroundEpoch.current || !alive || blocked || synchronizing || leavingRef.current || document.visibilityState === "hidden") return;
        synchronizedPlay = true;
        try { await element.play(); }
        catch { if (alive) { report("PLAY_REJECTED"); setNotice("视频已重新加载，请点击继续播放。"); } }
      }).catch(() => {});
    };
    const seek = () => {
      const target = tracker.seek(element.currentTime, performance.now(), savedComplete);
      if (element.currentTime > target) element.currentTime = target;
    };
    const watchStall = (isStalled: boolean) => {
      if (isStalled) {
        stallNotified = true;
        if (element.paused && element.readyState >= 2) { queueMicrotask(clearStallBadge); return; }
      }
      if (element.paused || element.ended || blocked || synchronizing || leavingRef.current || element.error || stallTimer !== null) return;
      stalledAt = element.currentTime;
      stallTimer = setTimeout(() => {
        stallTimer = null;
        if (!alive || element.paused || element.ended || blocked || synchronizing || leavingRef.current || element.error || document.visibilityState === "hidden") return;
        if (Math.abs(element.currentTime - stalledAt) >= 0.5) return;
        if (!stallReported) { stallReported = true; void reportPlayerStall(src, element).catch(() => {}); }
        if ((typeof navigator === "undefined" || navigator.onLine !== false) && autoStallReloads.current < MAX_AUTO_STALL_RELOADS) {
          autoStallReloads.current += 1;
          setNotice("视频缓冲超时，正在自动重新加载…");
          void recover.current?.();
        } else {
          setError("视频缓冲超时。可点击「重新加载视频」，从已保存的位置继续。");
        }
      }, STALL_RECOVERY_MS);
    };
    const tick = () => {
      sample();
      if (stallTimer !== null && Math.abs(element.currentTime - stalledAt) >= 0.5) { clearStallWatch(); clearStallBadge(); }
      if (autoStallReloads.current > 0 && Math.abs(element.currentTime - confirmed) >= 1) autoStallReloads.current = 0;
      if (!queue.pending() && !blocked && Math.abs(element.currentTime - lastSaved) >= 2) void persist().catch(() => {});
    };
    const pause = () => {
      clearStallWatch();
      if (element.readyState >= 2) clearStallBadge();
      if (playbackSync) return;
      tracker.stop(element.currentTime, performance.now());
      if (!blocked && !synchronizing) void persist(element.ended).catch(() => {});
    };
    const play = () => {
      report("PLAY_REQUESTED");
      if (synchronizing || leavingRef.current) { element.pause(); return; }
      if (synchronizedPlay) { synchronizedPlay = false; setNotice(""); return; }
      if (playbackSync) { element.pause(); return; }
      // Do not play while the zero-advance refresh is in flight: its delayed arrival
      // must not erase time already watched before the server establishes the new window.
      const retryingBlockedSave = blocked;
      const playEpoch = backgroundEpoch.current;
      playbackSync = true;
      element.pause();
      tracker.stop(element.currentTime, performance.now());
      setNotice(""); refreshRequested = true;
      void (async () => {
        try {
          await persist();
          if (!alive || blocked || synchronizing || leavingRef.current) return;
          if (playEpoch !== backgroundEpoch.current || document.visibilityState === "hidden") {
            setNotice("页面进入后台，视频已暂停。返回后点击继续播放。");
            return;
          }
          // 下一次 play 事件消费这次同步结果。若浏览器拒绝自动播放，保留标记给
          // 学员的下一次手动点击，否则点击后再次异步同步会丢失浏览器的用户手势。
          playbackSync = false; synchronizedPlay = true;
          try { await element.play(); }
          catch {
            if (alive && !leavingRef.current && synchronizedPlay) {
              report("PLAY_REJECTED");
              setNotice("进度已同步，请点击继续播放。");
            }
          }
        } catch (error) {
          if (!isTransientVideoSaveError(error) && retryingBlockedSave && alive && !leavingRef.current && !synchronizing) {
            await recover.current?.(playEpoch);
          }
        }
        finally { playbackSync = false; }
      })();
    };
    const playing = () => { report("PLAYING"); clearStallWatch(); clearStallBadge(); if (!element.error) setError(""); if (!playbackSync && !element.paused) tracker.start(element.currentTime, performance.now()); };
    const waiting = () => { tracker.stop(element.currentTime, performance.now()); watchStall(false); };
    // A stalled download can still play buffered frames. Only waiting stops the playback clock.
    const stalled = () => watchStall(true);
    const canplay = () => { clearStallWatch(); stallNotified = false; };
    const ended = () => { clearStallWatch(); clearStallBadge(); tracker.stop(element.currentTime, performance.now()); void persist(true).catch(() => {}); };
    const rate = () => { if (element.playbackRate !== 1) element.playbackRate = 1; };
    const flushOnLeave = () => { if (!savedComplete && !blocked && !synchronizing) void persist(element.ended).catch(() => {}); };
    const hide = () => {
      if (document.visibilityState === "hidden") { synchronizedPlay = false; clearStallWatch(); }
      if (document.visibilityState === "hidden" && !element.paused) {
        tracker.stop(element.currentTime, performance.now()); element.pause();
        setNotice("页面进入后台，视频已暂停。返回后点击继续播放。"); flushOnLeave();
      }
    };
    const failed = () => { clearStallWatch(); setError("视频加载失败。可重新加载视频，从已保存的位置继续。"); mediaFailure(); };
    const listeners = { loadedmetadata: metadata, seeking: seek, timeupdate: tick, play, playing, waiting, stalled, canplay, pause, ended, ratechange: rate, error: failed };
    window.addEventListener("pagehide", flushOnLeave);
    document.addEventListener("visibilitychange", hide);
    for (const [event, listener] of Object.entries(listeners)) element.addEventListener(event, listener);
    if (element.error) failed();
    if (element.readyState >= 1) metadata();
    return () => {
      clearStallWatch(); unregister(); flushOnLeave(); alive = false;
      retrySave.current = null; recover.current = null;
      window.removeEventListener("pagehide", flushOnLeave);
      document.removeEventListener("visibilitychange", hide);
      for (const [event, listener] of Object.entries(listeners)) element.removeEventListener(event, listener);
    };
    // 进度回写不重新初始化播放器；只在切换视频或重载资源时恢复。
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [src, selectedId, examId, learningToken, reviewTrainingId]);

  return <Layout.Content>
    <div className="h5-content">
      {src ? <VideoPlayer key={src} ref={player} src={src} width="100%" height="auto" style={{ aspectRatio: "16 / 9", borderRadius: 15, overflow: "hidden" }} autoPlay={false} clickToPlay defaultPlaybackRate={1} muted={false} playbackRateList={[{ label: "1.0x", value: 1 }]} theme="dark" volume={80} controlsList={["play", "time", "volume", "fullscreen"]} /> : !error && <div className="flex flex-col items-center justify-center gap-3 rounded-xl bg-slate-100" style={{ aspectRatio: "16 / 9" }}><Spin size="large" /><p className="text-sm text-slate-500">正在加载视频…</p></div>}
      {video && error && <div className="mt-2 flex justify-end">
        <Button size="small" loading={recovering} disabled={saving || starting || leaving || recovering}
          onClick={() => {
            if (reviewTrainingId) reloadReviewVideo();
            else if (!src) { resumeAfterReload.current = undefined; setRetry(n => n + 1); }
            else return recover.current?.();
          }}>重新加载视频</Button>
      </div>}
      {!reviewTrainingId && video && <div className="h5-video-resume"><IconClock /> {video.completed ? "本节视频已完成，可再次观看" : video.positionSeconds > 0 ? `已保存到 ${formatDuration(video.positionSeconds)}，下次可继续观看` : (Number(examId)<0?"观看进度自动保存，退出后可继续学习":"观看进度自动保存，完成学习后进入考试")}</div>}
      <Typography.Title heading={1} className="h5-video-title !text-xl !leading-7 !mb-2">{video?.title || "培训视频学习"}</Typography.Title><p className="h5-muted">{reviewTrainingId ? "回看不计入学习时长，也不改变学习记录。" : Number(examId)<0?"请完整观看必学视频，进度自动保存。":"请完整观看必学视频。学习期间不占用考试答题时间。"}</p>
      {!reviewTrainingId && <><div className="h5-lesson-progress"><Typography.Title heading={2} className="!text-sm">课程完成进度</Typography.Title><span>{completedCount} / {requiredVideos.length} 节必学</span></div>
      <Progress percent={allCompleted ? 100 : Math.round(completedCount / requiredVideos.length * 100)} stroke="#53ab8b" showInfo={false} /></>}
      <div className="h5-lesson-list">{videos.map((v, i) => <Button key={v.id} block className={`h5-lesson ${v.id === selectedId ? "selected" : ""}`} theme="borderless" icon={v.completed ? <IconTick /> : <IconPlay />} disabled={saving || starting || leaving || recovering} onClick={async () => { try { player.current?.pause(); await flushActiveProgress(); setSelectedId(v.id); } catch(e) { Toast.error(e instanceof Error?e.message:"进度保存失败，请重试"); } }}>{i + 1}. {v.title}{!reviewTrainingId && <> · {v.optional ? "选学" : v.completed ? "已完成" : "待完成"}</>}</Button>)}</div>
      {(notice || saveError) && <div className="mt-4 flex flex-wrap gap-2" role="group" aria-label="视频恢复操作">
        {notice && <Button disabled={recovering || !!saveError} onClick={() => void player.current?.play().catch(() => setNotice("请点击播放器中的播放按钮继续。"))}>继续播放</Button>}
        {saveError && <>
          <Button disabled={saving || leaving || recovering} onClick={() => void retrySave.current?.().catch(() => {})}>重试保存进度</Button>
          <Button loading={recovering} disabled={saving || leaving || recovering} onClick={() => {
            Toast.info("同步后从已保存的位置继续，未保存的部分可能需要重看。");
            void recover.current?.();
          }}>重新同步进度</Button>
        </>}
      </div>}

    </div>
    <div className="h5-bottom">{!reviewTrainingId && <><p>{allCompleted ? "必学视频已完成，可以继续" : "请先完成必学视频"}</p><Button block theme="solid" className="h5-primary" size="large" disabled={!allCompleted || saving || starting || leaving || recovering} loading={starting} onClick={onContinue}>{allCompleted ? continueLabel : "请先完成视频学习"}<IconArrowRight /></Button></>}<Button block theme="borderless" className="h5-link" disabled={saving || starting || leaving || recovering} onClick={async () => { try { player.current?.pause(); if(await mayLeaveLearning(undefined,undefined,m=>Toast.warning(m)))onBack(); } catch(e) { Toast.error(e instanceof Error?e.message:"进度保存失败，请重试"); } }}>{reviewTrainingId ? "返回" : "返回填写信息"}</Button><Button block theme="borderless" className="h5-link" disabled={saving || starting || leaving || recovering} loading={leaving} onClick={() => void backToPersonalCenter()}>返回个人中心</Button></div>
  </Layout.Content>;
}
