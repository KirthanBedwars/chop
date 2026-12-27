import { resolve } from "node:path"
import tailwindcss from "@tailwindcss/vite"
import react from "@vitejs/plugin-react"
import { defineConfig } from "vite"

const root = import.meta.dirname
export default defineConfig({
  root,
  base: "./",
  publicDir: "../public",
  plugins: [
    {
      name: "android-brand",
      enforce: "pre",
      transform(code, id) {
        if (id.includes("/desktop/src/") && id.endsWith(".tsx"))
          return code.replaceAll(/\bChop\b/g, "Spliceleaf")
      },
    },
    react(),
    tailwindcss(),
  ],
  resolve: {
    alias: {
      "@": resolve(root, "../src"),
      "../art/chop.png": resolve(root, "leaf.svg"),
    },
  },
  build: {
    target: "chrome120",
    outDir: "../dist-android",
    emptyOutDir: true,
    rolldownOptions: { input: [resolve(root, "index.html"), resolve(root, "player.html")] },
  },
})
