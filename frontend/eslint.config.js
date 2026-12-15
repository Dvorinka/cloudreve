import pluginReact from "eslint-plugin-react";
import pluginReactHooks from "eslint-plugin-react-hooks";
import { defineConfig } from "eslint/config";
import globals from "globals";
import tseslint from "typescript-eslint";

export default defineConfig([
  {
    ignores: ["build/**", "dist/**", "dev-dist/**", "node_modules/**", "public/assets/**"],
  },
  {
    files: ["**/*.{js,mjs,cjs,ts,mts,cts,jsx,tsx}"],
    languageOptions: { globals: globals.browser },
    settings: {
      react: {
        version: "detect",
      },
    },
  },
  tseslint.configs.recommended,
  pluginReact.configs.flat.recommended,
  pluginReact.configs.flat["jsx-runtime"],
  {
    files: ["**/*.{ts,tsx,mts,cts}"],
    rules: {
      "react/prop-types": "off",
    },
  },
  {
    // Rules of Hooks only: conditional/early-return hooks crash at runtime
    // with React #310 on cold loads. exhaustive-deps stays off — the
    // codebase has many intentional dep choices that would flood warnings.
    files: ["**/*.{ts,tsx,mts,cts}"],
    plugins: {
      "react-hooks": pluginReactHooks,
    },
    rules: {
      "react-hooks/rules-of-hooks": "error",
    },
  },
  {
    // Vendored upstream code (react-photo-view port) — keep its original typing
    files: ["src/component/Viewers/ImageViewer/react-photo-view/**"],
    rules: {
      "@typescript-eslint/no-explicit-any": "off",
    },
  },
  {
    rules: {
      "@typescript-eslint/no-unused-vars": [
        "error",
        {
          argsIgnorePattern: "^_",
          varsIgnorePattern: "^_",
          caughtErrorsIgnorePattern: "^_",
        },
      ],
    },
  },
]);
