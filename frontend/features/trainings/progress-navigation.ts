const savers = new Set<(leaving: boolean) => Promise<void>>();

/** Includes directory/header controls outside the active player component. */
export function registerProgressSaver(save: (leaving: boolean) => Promise<void>) {
  savers.add(save);
  return () => { savers.delete(save); };
}

export async function flushActiveProgress(leaving = true) {
  await Promise.all([...savers].map(save => save(leaving)));
}

// Used only by controls that leave learning. Switching lessons and submitting
// training still use their ordinary save and eligibility checks.
export async function mayLeaveLearning(
  save = flushActiveProgress,
  confirmLeave = (message: string) => window.confirm(message),
  notify?: (message: string) => void,
) {
  try {
    await save();
    return true;
  } catch (error) {
    const status = error instanceof Error && "status" in error ? Number(error.status) : 0;
    const message = error instanceof Error ? error.message : "";
    if ((status === 403 && ["你不在本培训的学习范围内", "你不在本考试的考生范围内", "姓名或手机号与在用员工名单不匹配，请联系管理员"].includes(message))
      || (status === 404 && ["培训不存在", "考试不存在"].includes(message))) {
      notify?.(message + "。进度以最后一次保存为准。");
      return true;
    }
    if (!status || status === 408 || status === 429 || status >= 500) {
      return confirmLeave("本次学习进度暂未确认保存。确定离开？最近一段可能需要重新学习。取消可留在本页重试。");
    }
    throw error;
  }
}
