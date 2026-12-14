// Lưu bằng chứng test (ảnh chụp màn hình + request/response API) vào thư mục frontend/evidence/<ST-PO-xx>/
// đồng thời đính kèm vào báo cáo HTML (npx playwright show-report).
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from '@playwright/test';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..', 'evidence');
let counter = 0;
let apiLog = [];

const slug = (s) =>
  s.normalize('NFD').replace(/[̀-ͯ]/g, '').replace(/[đĐ]/g, 'd')
    .replace(/[^a-zA-Z0-9]+/g, '-').replace(/^-|-$/g, '').toLowerCase();

function current() {
  const info = test.info();
  const id = (info.title.match(/ST-PO-\d+/) || ['khac'])[0];
  const dir = path.join(ROOT, id);
  fs.mkdirSync(dir, { recursive: true });
  return { info, dir };
}

/** Gọi ở đầu mỗi test: xóa bằng chứng của lần chạy trước cho test này */
export function startEvidence() {
  counter = 0;
  apiLog = [];
  const id = (test.info().title.match(/ST-PO-\d+/) || [null])[0];
  if (id) fs.rmSync(path.join(ROOT, id), { recursive: true, force: true });
}

/** Chụp toàn trang, lưu thành 01_ten-buoc.png, 02_... theo thứ tự */
export async function snap(page, label) {
  const { info, dir } = current();
  counter += 1;
  const file = path.join(dir, `${String(counter).padStart(2, '0')}_${slug(label)}.png`);
  await page.screenshot({ path: file, fullPage: true });
  await info.attach(label, { path: file, contentType: 'image/png' });
}

/** api.mjs gọi hàm này để ghi lại request đặt hàng / xem đơn làm bằng chứng */
export function logApi(entry) {
  if (/\/api\/checkout|\/api\/orders\/\d+$/.test(entry.url)) apiLog.push({ time: new Date().toISOString(), ...entry });
}

/** Gọi ở cuối mỗi test: ghi file api.json nếu test có gọi API đặt hàng */
export async function finishEvidence() {
  if (!apiLog.length) return;
  const { info, dir } = current();
  const file = path.join(dir, 'api-request-response.json');
  fs.writeFileSync(file, JSON.stringify(apiLog, null, 2), 'utf8');
  await info.attach('API request / response', { path: file, contentType: 'application/json' });
}
