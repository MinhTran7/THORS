import { api } from './http';

// Bảng điều khiển: Owner xem toàn cửa hàng, Family Member xem doanh số của chính mình.
// from / to: chuỗi 'YYYY-MM-DD' (gồm cả hai đầu, theo ngày đặt đơn).
// groupBy: 'day' (mặc định) hoặc 'month' (lọc theo năm: biểu đồ theo tháng).
export function getDashboardSummary({ from, to, groupBy = 'day' }) {
  const params = new URLSearchParams({ from, to, groupBy });
  return api(`/dashboard/summary?${params.toString()}`);
}
