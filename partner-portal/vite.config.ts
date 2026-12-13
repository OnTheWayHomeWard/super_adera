/// <reference types="vitest/config" />
import react from "@vitejs/plugin-react";
import { defineConfig } from "vite";

// In dev the portal runs on :5174 and forwards API calls to the gateway, so the browser sees one origin (no CORS).
const gateway = process.env.GATEWAY_URL ?? "http://127.0.0.1:9080";

export default defineConfig({
  base: "/partners/",
  plugins: [react()],
  build: { chunkSizeWarningLimit: 2500 },
  server: {
    port: 5174,
    proxy: {
      "/partner/api": { target: gateway, changeOrigin: true },
      "/kratos": { target: gateway, changeOrigin: true },
      "/public": { target: gateway, changeOrigin: true },
    },
  },
  test: {
    environment: "jsdom",
    globals: true,
    setupFiles: ["./src/test-setup.ts"],
    include: ["src/**/*.test.{ts,tsx}"],
  },
});
