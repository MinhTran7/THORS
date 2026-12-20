// Ảnh minh chứng cho system test: mỗi case chụp màn hình trang vừa thao tác, ngay lúc case kết thúc
// (trước khi trang bị đóng). Bọc quanh recorder của st-lib.mjs, không sửa file chung đó.
// Ảnh lưu ở st-output/evidence/<suite>/<mã case>.png; case lỗi thì ảnh bị xóa (st-lib tự chụp ảnh lỗi riêng).
import { mkdirSync, rmSync } from 'node:fs';
import path from 'node:path';
import { OUT } from './st-lib.mjs';

/** Chờ một chút cho câu báo / bảng hiện xong rồi mới chụp. */
const SETTLE_MS = 400;
/** Chờ tối đa bấy nhiêu ms cho trang tải xong (hết vòng xoay, hết request) trước khi chụp. */
const LOAD_WAIT_MS = 8000;
/** Vòng xoay đang tải của MUI. */
const SPINNER = '.MuiCircularProgress-root';
/** Request đổi dữ liệu (bấm nút Lưu, Xác nhận...); GET định kỳ (chuông thông báo) không tính là thao tác. */
const ACTION_METHODS = new Set(['POST', 'PUT', 'PATCH', 'DELETE']);

export function withEvidence(rec, suite) {
  const dir = path.join(OUT, 'evidence', suite);
  mkdirSync(dir, { recursive: true });
  const pages = [];
  let current = null; // mã case đang chạy
  let last = null; // trang vừa được thao tác trong case
  let taken = false;

  const fileOf = (id) => path.join(dir, `${id}.png`);
  // quick: chụp ngay (câu báo chỉ hiện vài giây), không chờ trang tải xong
  async function snap(page, quick = false) {
    if (!current || taken || !page || page.isClosed()) return;
    if (!quick) {
      await page.waitForLoadState('networkidle', { timeout: LOAD_WAIT_MS }).catch(() => {});
      await page.locator(SPINNER).first().waitFor({ state: 'hidden', timeout: LOAD_WAIT_MS }).catch(() => {});
    }
    await page.waitForTimeout(SETTLE_MS).catch(() => {});
    await page.screenshot({ path: fileOf(current) }).catch(() => {});
    taken = true;
  }

  const track = rec.track.bind(rec);
  rec.track = (page) => {
    pages.push(page);
    page.on('framenavigated', (f) => {
      if (f === page.mainFrame()) last = page;
    });
    page.on('request', (r) => {
      if (ACTION_METHODS.has(r.method())) last = page;
    });
    // Case tự đóng trang khi xong: chụp trước khi đóng
    const ctx = page.context();
    const close = ctx.close.bind(ctx);
    ctx.close = async (...args) => {
      if (last === page) await snap(page);
      return close(...args);
    };
    return track(page);
  };

  /** Chụp đúng khoảnh khắc chứng minh kết quả (vd lúc vừa hiện câu báo); case sau đó không chụp lại. */
  rec.shot = (page, { quick = false } = {}) => snap(page, quick);

  const tc = rec.tc.bind(rec);
  rec.tc = (id, fn) =>
    tc(id, async () => {
      current = id;
      last = null;
      taken = false;
      try {
        await fn();
        // Case chỉ gọi API (không thao tác giao diện): chụp trang đầu tiên còn mở
        await snap(last && !last.isClosed() ? last : pages.find((p) => !p.isClosed()));
      } catch (e) {
        rmSync(fileOf(id), { force: true });
        throw e;
      } finally {
        current = null;
      }
    });
  return rec;
}
