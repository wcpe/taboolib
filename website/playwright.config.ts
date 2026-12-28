import {defineConfig} from '@playwright/test'

const baseURL = 'http://127.0.0.1:4177'
const executablePath = process.env.CHROMIUM_PATH

export default defineConfig({
  testDir: './tests',
  outputDir: '../.tmp/docs-playwright',
  use: {
    baseURL,
    channel: executablePath ? undefined : 'chrome',
    launchOptions: {executablePath},
  },
  webServer: {
    command: 'pnpm serve --host 127.0.0.1 --port 4177 --no-open',
    url: baseURL,
  },
})
