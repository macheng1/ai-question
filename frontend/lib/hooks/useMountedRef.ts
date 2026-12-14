import { useEffect, useRef } from "react";

// 后台任务可能在弹窗关闭或切换页面后才完成。
export function useMountedRef() {
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);
  return mounted;
}
