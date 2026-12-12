import { useEffect, useRef, useState } from 'react';

/**
 * Tự cuộn khung chat (chatBoxRef) theo danh sách tin nhắn của khách đang chọn.
 * Trả về trạng thái nút "↓ N tin nhắn mới" và các hàm gắn vào khung chat.
 */
export default function useChatAutoScroll(chatBoxRef, currentChatMessages, selectedPsid) {
  // ==========================================
  // TỰ CUỘN KHUNG CHAT
  // Trang tải lại tin nhắn mỗi 3,5 giây; KHÔNG kéo về đáy mỗi lần tải (làm mất vị trí khi đang đọc tin cũ).
  // Chỉ cuộn xuống đáy khi: đổi khách hàng; shop vừa gửi tin; hoặc có tin mới và người dùng đang ở sát đáy.
  // Đang cuộn lên đọc tin cũ mà khách nhắn mới => hiện nút "↓ N tin nhắn mới" thay vì tự kéo xuống.
  // ==========================================
  const stickToBottomRef = useRef(true);
  const lastChatRef = useRef({ psid: null, count: 0, lastMid: null });
  const [atBottom, setAtBottom] = useState(true);
  const [unseenCount, setUnseenCount] = useState(0);

  const scrollChatToBottom = (smooth = false) => {
    const el = chatBoxRef.current;
    if (!el) return;
    el.scrollTo({ top: el.scrollHeight, behavior: smooth ? 'smooth' : 'auto' });
    stickToBottomRef.current = true;
    setAtBottom(true);
    setUnseenCount(0);
  };

  const handleChatScroll = () => {
    const el = chatBoxRef.current;
    if (!el) return;
    const nearBottom = el.scrollHeight - el.scrollTop - el.clientHeight < 80;
    stickToBottomRef.current = nearBottom;
    setAtBottom(nearBottom);
    if (nearBottom) setUnseenCount(0);
  };

  useEffect(() => {
    const prev = lastChatRef.current;
    const last = currentChatMessages[currentChatMessages.length - 1];
    const lastMid = last?.mid ?? null;
    const switched = prev.psid !== selectedPsid;
    const changed = !switched && lastMid !== prev.lastMid && currentChatMessages.length > 0;
    const added = Math.max(0, currentChatMessages.length - prev.count);

    lastChatRef.current = { psid: selectedPsid, count: currentChatMessages.length, lastMid };

    if (switched) {
      // Mở hội thoại khác: luôn bắt đầu ở tin mới nhất
      requestAnimationFrame(() => scrollChatToBottom(false));
      return;
    }
    if (!changed) return; // Lần tải lại không có tin mới => giữ nguyên vị trí cuộn

    if (stickToBottomRef.current || last?.from === 'SHOP') {
      requestAnimationFrame(() => scrollChatToBottom(true));
    } else if (added > 0) {
      setUnseenCount((count) => count + added);
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [currentChatMessages, selectedPsid]);

  // Ảnh (mã QR...) tải xong làm khung cao thêm: nếu đang ở đáy thì giữ ở đáy
  const handleChatImageLoad = () => {
    if (stickToBottomRef.current) scrollChatToBottom(false);
  };

  return { atBottom, unseenCount, scrollChatToBottom, handleChatScroll, handleChatImageLoad };
}
