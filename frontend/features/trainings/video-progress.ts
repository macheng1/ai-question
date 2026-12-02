/** Track uninterrupted 1x playback separately from the server-confirmed resume point. */
export function createVideoProgressTracker(initial: number, now: number) {
  let furthest = initial, lastPosition = initial, lastTime = now, playing = false;
  const sample = (position: number, time: number) => {
    const elapsed = Math.max(0, (time - lastTime) / 1000);
    if (playing && Number.isFinite(position) && position >= lastPosition &&
        lastPosition <= furthest + 0.05 && position - lastPosition <= elapsed + 0.5) {
      furthest = Math.max(furthest, position);
    }
    // If an event is early relative to its media timestamp, keep the last
    // valid anchor so later samples can catch up instead of getting stuck.
    if (playing && position > furthest && position > lastPosition + elapsed + 0.5) return;
    lastPosition = position;
    lastTime = time;
  };
  return {
    sample,
    position: () => furthest,
    start(position: number, time: number) { lastPosition = Math.min(position, furthest); lastTime = time; playing = true; },
    stop(position: number, time: number) { sample(position, time); playing = false; },
    seek(position: number, time: number, completed: boolean) {
      const target = completed ? position : Math.min(position, furthest);
      lastPosition = target; lastTime = time;
      return target;
    },
    reset(position: number, time: number) {
      furthest = position; lastPosition = position; lastTime = time; playing = false;
    },
  };
}

export function isTransientVideoSaveError(error: unknown) {
  const status = error && typeof error === 'object' && 'status' in error ? Number(error.status) : 0;
  return !status || status === 408 || status === 429 || status >= 500;
}

/** Preserve the caller's immutable request ID across transport retries. */
export async function retryVideoSave<T>(send: () => Promise<T>, options: {
  active: () => boolean;
  wait?: (ms: number) => Promise<void>;
  onRetry?: () => void;
}): Promise<T> {
  const wait = options.wait ?? (ms => new Promise(resolve => setTimeout(resolve, ms)));
  for (let attempt = 0; ; attempt++) {
    if (!options.active()) throw new Error('播放器已切换');
    try {
      const result = await send();
      if (!options.active()) throw new Error('播放器已切换');
      return result;
    } catch (error) {
      if (!options.active() || !isTransientVideoSaveError(error) || attempt >= 2) throw error;
      options.onRetry?.();
      await wait(1000 * (attempt + 1));
    }
  }
}
