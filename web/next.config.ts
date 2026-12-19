import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  basePath: "/web",
  allowedDevOrigins: ["192.168.1.43", "192.168.1.51"],
  cacheComponents: true,
  partialPrefetching: true,
  reactCompiler: true,
  turbopack: {
    rules: {
      "*.css": {
        loaders: ["@tailwindcss/turbopack"],
        as: "*.css",
      },
    },
  },
};

export default nextConfig;
