import { parseMsgTime } from './messageUtils';

// Thời điểm nhân viên đã xem tới của từng khách (psid -> mốc tin cuối đã đọc), lưu trên trình duyệt (không thêm gì vào DB).
// Dùng chung cho trang Facebook (đánh dấu đã đọc) và nút Facebook trên thanh đầu trang (đếm số khách chờ trả lời).
export const FB_SEEN_KEY = 'thors.fb.seen';
// Báo cho các chỗ khác trong cùng tab biết vừa đánh dấu đã đọc (sự kiện 'storage' chỉ báo sang tab khác)
export const FB_SEEN_EVENT = 'thors:fb-seen';

export const readSeenMap = () => {
  try {
    return JSON.parse(localStorage.getItem(FB_SEEN_KEY)) || {};
  } catch {
    return {};
  }
};

export const writeSeenMap = (next) => {
  try {
    localStorage.setItem(FB_SEEN_KEY, JSON.stringify(next));
  } catch {
    // hết dung lượng / chặn localStorage: vẫn đánh dấu trong phiên này
  }
  window.dispatchEvent(new Event(FB_SEEN_EVENT));
};

/** Tin cuối của hội thoại là của khách (không phải "Bạn: ...") và mới hơn lần nhân viên xem gần nhất. */
export const isWaitingReply = (conv, seenMap) => {
  if (!conv?.lastMessage || /^Bạn( |:)/.test(conv.lastMessage)) return false; // tin cuối của shop = đã xử lý
  const t = parseMsgTime({ timestamp: conv.lastTimestamp || '' });
  return t > (seenMap[conv.psid] || 0);
};

export const unreadPsidSet = (conversations, seenMap) =>
  new Set((conversations || []).filter((c) => isWaitingReply(c, seenMap)).map((c) => c.psid));
