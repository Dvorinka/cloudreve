import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    environment: "jsdom",
    setupFiles: ["./src/component/Viewers/MarkdownEditor/testSetup.ts"],
    include: ["src/**/*.test.{ts,tsx}"],
    testTimeout: 10000,
  },
});
