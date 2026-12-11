function hasStatus(error: unknown, status: number): error is Error {
  return error instanceof Error && "status" in error && error.status === status;
}

const ended = (error: unknown) =>
  hasStatus(error, 400) && error.message === "培训已结束，不能继续学习或考试";

export async function progressInterruption(
  error: unknown,
  kind: "video" | "page",
  stillAvailable?: () => Promise<boolean>,
): Promise<string | undefined> {
  const endedMessage = "培训已结束，可以返回。学习进度以最后一次保存为准。";
  if (ended(error)) return endedMessage;
  if (kind === "page" && hasStatus(error, 400) && error.message === "阅读会话已更新，请重新打开当前页") {
    return "阅读会话已更新，可以返回或重新加载本页。阅读进度以最后一次保存为准。";
  }
  if (hasStatus(error, 404) && stillAvailable) {
    try {
      if (!(await stillAvailable())) {
        return "当前学习内容已移除或替换，请返回培训页面刷新目录。进度以最后一次保存为准。";
      }
    } catch (lookupError) {
      if (ended(lookupError)) return endedMessage;
      throw lookupError;
    }
  }
}
