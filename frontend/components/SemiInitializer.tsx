"use client";

import type { ReactNode } from "react";
import { LocaleProvider } from "@douyinfe/semi-ui";
import zh_CN from "@douyinfe/semi-ui/lib/es/locale/source/zh_CN";
import "@douyinfe/semi-ui/react19-adapter";

const semiLocale = {
  ...zh_CN,
  VideoPlayer: {
    ...zh_CN.VideoPlayer,
    stall: "网络缓冲中…",
  },
};

/** Load Semi's React 19 adapter and Chinese locale overrides in the browser. */
export function SemiInitializer({ children }: { children?: ReactNode }) {
  return <LocaleProvider locale={semiLocale}>{children}</LocaleProvider>;
}
