import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  reactStrictMode: true,
  // Parallel local previews must not overwrite one another's Webpack chunks.
  ...(process.env.NODE_ENV === "development" && process.env.PORT
    ? { distDir: `.next-dev-${process.env.PORT}` }
    : {}),
  experimental: {
    // 兜底弱网下的分片视频转发，避免默认 30s 代理超时中断流式响应。
    proxyTimeout: 120_000,
  },
  async rewrites() {
    // 由 Next.js 转发，浏览器无需访问内网后端。
    const origin = (process.env.API_PROXY_ORIGIN || "http://localhost:18080").replace(/\/+$/, "");
    return [{ source: "/api/:path*", destination: `${origin}/api/:path*` }];
  },
};

export default nextConfig;
