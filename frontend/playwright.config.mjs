// Cấu hình Playwright cho bộ System Test "Place Order" (ST-PO-01..75)
// Chạy: npx playwright test            (cần backend :8080 và frontend :3000 đang chạy)
import { defineConfig } from '@playwright/test';
import { config } from './tests/support/config.mjs';

export default defineConfig({
  testDir: './tests',
  timeout: 60_000,
  expect: { timeout: 10_000 },
  fullyParallel: false,
  workers: 1, // các test dùng chung tài khoản + tồn kho → chạy tuần tự
  retries: 0,
  reporter: [['list'], ['html', { outputFolder: 'playwright-report', open: 'never' }]],
  use: {
    baseURL: config.baseURL,
    locale: 'vi-VN',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    video: 'retain-on-failure'
  }
});
