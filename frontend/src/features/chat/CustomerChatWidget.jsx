import { useCallback, useRef, useState } from 'react';
import { Badge, Box, IconButton, Paper } from '@mui/material';
import { CloseOutlined, ExpandAltOutlined, MessageOutlined, ShrinkOutlined } from '@ant-design/icons';
import useSWR, { useSWRConfig } from 'swr';
import { C, SANS } from 'features/shop/storeTheme';
import ChatThread from './ChatThread';
import { CHAT_STATUS_KEY, chatApi, useChatStatus, useOpenChatListener } from './api';

// Bảng màu cửa hàng cho khung chat của khách
const STORE_PALETTE = {
  bg: C.cream,
  ink: C.ink,
  muted: C.muted,
  line: C.line,
  mine: C.primary,
  mineInk: '#FFFFFF',
  theirs: '#FFFFFF',
  accent: C.primary
};

// Kích thước khung chat trên máy tính (điện thoại luôn chiếm gần hết màn hình); nhớ lại ở trình duyệt của khách
const SIZE_KEY = 'thors-chat-size';
const DEFAULT_SIZE = { width: 360, height: 520 };
const MIN_SIZE = { width: 320, height: 380 };
const MARGIN = 48; // chừa 24px mỗi bên màn hình

// Giữ kích thước khung chat không nhỏ quá mức tối thiểu và không vượt màn hình
const clampSize = ({ width, height }) => ({
  width: Math.round(Math.max(MIN_SIZE.width, Math.min(width, window.innerWidth - MARGIN))),
  height: Math.round(Math.max(MIN_SIZE.height, Math.min(height, window.innerHeight - MARGIN)))
});

// Kích thước khách đã chọn lần trước
const savedSize = () => {
  try {
    const s = JSON.parse(localStorage.getItem(SIZE_KEY));
    if (Number.isFinite(s?.width) && Number.isFinite(s?.height)) return { width: s.width, height: s.height };
  } catch {
    // không đọc được thì dùng kích thước mặc định
  }
  return DEFAULT_SIZE;
};

// Nhớ kích thước khung chat trên trình duyệt này
const saveSize = (size) => {
  try {
    localStorage.setItem(SIZE_KEY, JSON.stringify(size));
  } catch {
    // trình duyệt chặn lưu thì chỉ giữ tới khi tải lại trang
  }
};

// Khung neo ở góc phải dưới nên kéo từ cạnh trái, cạnh trên hoặc góc trái trên
const HANDLES = [
  { key: 'left', x: 1, y: 0, sx: { left: 0, top: 18, bottom: 0, width: 8, cursor: 'ew-resize' } },
  { key: 'top', x: 0, y: 1, sx: { top: 0, left: 18, right: 0, height: 6, cursor: 'ns-resize' } },
  { key: 'corner', x: 1, y: 1, sx: { top: 0, left: 0, width: 18, height: 18, cursor: 'nwse-resize' } }
];

/**
 * Khung chat "Liên hệ người bán" của khách: nút tròn ở góc phải dưới (kèm số tin cửa hàng gửi chưa đọc),
 * bấm vào mở khung chat. Nơi khác mở bằng openCustomerChat({ orderId, orderNumber } | { productId, productName })
 * để đính kèm thẻ đơn / sản phẩm vào tin nhắn tiếp theo. Ẩn khi database chưa chạy migration chat.
 */
export default function CustomerChatWidget() {
  const { available, unread } = useChatStatus(true);
  const { mutate } = useSWRConfig();
  const [open, setOpen] = useState(false);
  const [context, setContext] = useState(null);
  const [size, setSize] = useState(savedSize);
  const dragRef = useRef(null);
  const large = size.width > DEFAULT_SIZE.width || size.height > DEFAULT_SIZE.height;

  const startResize = (handle) => (e) => {
    if (e.button !== 0) return;
    e.preventDefault();
    e.currentTarget.setPointerCapture(e.pointerId);
    dragRef.current = { handle, x: e.clientX, y: e.clientY, from: clampSize(size) };
  };
  const onResize = (e) => {
    const d = dragRef.current;
    if (!d) return;
    setSize(
      clampSize({
        width: d.from.width + d.handle.x * (d.x - e.clientX),
        height: d.from.height + d.handle.y * (d.y - e.clientY)
      })
    );
  };
  const endResize = () => {
    if (!dragRef.current) return;
    dragRef.current = null;
    saveSize(size);
  };
  const toggleSize = () => {
    const next = large ? DEFAULT_SIZE : clampSize({ width: 560, height: 760 });
    setSize(next);
    saveSize(next);
  };

  useOpenChatListener(
    useCallback((detail) => {
      setContext(detail?.orderId || detail?.productId ? detail : null);
      setOpen(true);
    }, [])
  );

  const refreshStatus = useCallback(() => mutate(CHAT_STATUS_KEY), [mutate]);
  const load = useCallback((after, before) => chatApi.myThread(after || undefined, before || undefined), []);
  const send = useCallback((message) => chatApi.sendMine(message), []);
  const markRead = useCallback((upTo) => chatApi.readMine(upTo), []);
  const askFaq = useCallback((id) => chatApi.askFaq(id), []);
  // Câu hỏi thường gặp: chỉ tải khi đã mở khung chat
  const faqs = useSWR(available && open ? ['chat-faqs'] : null, () => chatApi.faqs(), { revalidateOnFocus: false });

  if (!available) return null;

  return (
    <Box sx={{ position: 'fixed', right: { xs: 12, sm: 24 }, bottom: { xs: 12, sm: 24 }, zIndex: 1300, fontFamily: SANS }}>
      {open ? (
        <Paper
          elevation={8}
          role="dialog"
          aria-label="Chat với cửa hàng"
          sx={{
            position: 'relative',
            width: { xs: 'calc(100vw - 24px)', sm: `min(${size.width}px, calc(100vw - ${MARGIN}px))` },
            height: { xs: 'min(560px, calc(100vh - 24px))', sm: `min(${size.height}px, calc(100vh - ${MARGIN}px))` },
            display: 'flex',
            flexDirection: 'column',
            overflow: 'hidden',
            borderRadius: '16px',
            border: `1px solid ${C.line}`
          }}
        >
          {/* Kéo cạnh trái / cạnh trên / góc trái trên để đổi kích thước */}
          {HANDLES.map((h) => (
            <Box
              key={h.key}
              data-chat-resize={h.key}
              onPointerDown={startResize(h)}
              onPointerMove={onResize}
              onPointerUp={endResize}
              onPointerCancel={endResize}
              sx={{ display: { xs: 'none', sm: 'block' }, position: 'absolute', zIndex: 2, touchAction: 'none', ...h.sx }}
            />
          ))}
          <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, px: 2, py: 1.25, bgcolor: C.primary, color: '#FFFFFF' }}>
            <MessageOutlined />
            <Box sx={{ flex: 1, minWidth: 0 }}>
              <Box sx={{ fontSize: 15, fontWeight: 600 }}>Chat với cửa hàng</Box>
              <Box sx={{ fontSize: 11.5, opacity: 0.85 }}>Cửa hàng sẽ trả lời sớm nhất có thể</Box>
            </Box>
            <IconButton
              size="small"
              aria-label={large ? 'Thu nhỏ khung chat' : 'Phóng to khung chat'}
              title={large ? 'Thu nhỏ' : 'Phóng to'}
              onClick={toggleSize}
              sx={{ display: { xs: 'none', sm: 'inline-flex' }, color: '#FFFFFF' }}
            >
              {large ? <ShrinkOutlined /> : <ExpandAltOutlined />}
            </IconButton>
            <IconButton size="small" aria-label="Đóng khung chat" onClick={() => setOpen(false)} sx={{ color: '#FFFFFF' }}>
              <CloseOutlined />
            </IconButton>
          </Box>
          <Box sx={{ flex: 1, minHeight: 0 }}>
            <ChatThread
              threadKey="me"
              load={load}
              send={send}
              markRead={markRead}
              mySide="CUSTOMER"
              context={context}
              onClearContext={() => setContext(null)}
              onActivity={refreshStatus}
              palette={STORE_PALETTE}
              emptyText="Bạn cần hỗ trợ gì? Chọn một câu hỏi bên dưới hoặc nhắn cho cửa hàng, chúng tôi sẽ trả lời sớm nhất."
              faqs={faqs.data ?? []}
              askFaq={askFaq}
            />
          </Box>
        </Paper>
      ) : (
        <Badge badgeContent={unread} color="error" max={99} overlap="circular">
          <IconButton
            aria-label={unread ? `Chat với cửa hàng, ${unread} tin chưa đọc` : 'Chat với cửa hàng'}
            onClick={() => setOpen(true)}
            sx={{
              width: 56,
              height: 56,
              bgcolor: C.primary,
              color: '#FFFFFF',
              boxShadow: '0 8px 24px rgba(0,0,0,.18)',
              '&:hover': { bgcolor: C.primaryDark }
            }}
          >
            <MessageOutlined style={{ fontSize: 24 }} />
          </IconButton>
        </Badge>
      )}
    </Box>
  );
}
