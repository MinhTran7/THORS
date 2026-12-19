import { useCallback, useEffect, useRef, useState } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { Avatar, Badge, Box, IconButton, Paper, Slide, Snackbar, Tooltip, Typography } from '@mui/material';
import { CloseOutlined, FacebookFilled, FacebookOutlined } from '@ant-design/icons';
import { useAuth } from 'features/auth/AuthProvider';
import { api } from '../../services/http';
import { FB_SEEN_EVENT, FB_SEEN_KEY, isWaitingReply, readSeenMap, unreadPsidSet } from './unread';

// Ai được vào trang Bán hàng Facebook (/facebook), khớp routes/index.jsx
const FB_ROLES = ['OWNER', 'FAMILY_MEMBER'];
// Hỏi server mỗi 4 giây: server chỉ đọc danh sách hội thoại trong bộ nhớ nên rất nhẹ
const POLL_MS = 4000;
// Thẻ báo tin mới tự ẩn sau 6 giây (rê chuột vào thì giữ lại)
const NOTICE_MS = 6000;
const MESSENGER_BLUE = '#0866FF';

const SlideLeft = (props) => <Slide {...props} direction="left" />;

/**
 * Nút Facebook trên thanh đầu trang (cạnh nút Tin nhắn), kèm số khách đang chờ trả lời.
 *  - Bấm: mở trang Bán hàng Facebook.
 *  - Đang ở trang khác mà khách nhắn tin mới: thẻ kiểu Messenger trượt ra ở góc trên bên phải
 *    (ảnh, tên khách, nội dung); bấm vào thẻ mở đúng cuộc trò chuyện.
 * Số chưa đọc tính giống hệt danh sách hội thoại trong trang Facebook (unread.js).
 */
export default function FacebookHeaderButton() {
  const { account } = useAuth();
  const navigate = useNavigate();
  const { pathname } = useLocation();
  const allowed = FB_ROLES.includes(account?.role);
  const [conversations, setConversations] = useState([]);
  const [seenMap, setSeenMap] = useState(readSeenMap);
  // Thẻ báo tin mới: { conv, more } (more = số khách khác cũng vừa nhắn)
  const [notice, setNotice] = useState(null);
  const [noticeOpen, setNoticeOpen] = useState(false);
  // psid -> lastTimestamp lần tải trước; null = chưa tải lần nào (lần đầu chỉ ghi nhận, không báo tin cũ)
  const lastStampRef = useRef(null);
  const pathRef = useRef(pathname);
  pathRef.current = pathname;

  const openConversation = useCallback(
    (psid) => {
      setNoticeOpen(false);
      navigate('/facebook', { state: { psid } });
    },
    [navigate]
  );

  // Vào trang Facebook rồi thì đóng thẻ đang hiện
  useEffect(() => {
    if (pathname === '/facebook') setNoticeOpen(false);
  }, [pathname]);

  // Trang Facebook đánh dấu đã đọc -> cập nhật số ngay (cùng tab: sự kiện riêng; tab khác: 'storage')
  useEffect(() => {
    const reload = (e) => {
      if (e?.type === 'storage' && e.key !== FB_SEEN_KEY) return;
      setSeenMap(readSeenMap());
    };
    window.addEventListener(FB_SEEN_EVENT, reload);
    window.addEventListener('storage', reload);
    return () => {
      window.removeEventListener(FB_SEEN_EVENT, reload);
      window.removeEventListener('storage', reload);
    };
  }, []);

  useEffect(() => {
    if (!allowed) return undefined;
    let alive = true;
    const load = async () => {
      try {
        const res = await api('/facebook/webhook/conversations');
        if (!alive) return;
        const list = Array.isArray(res) ? res : [];
        setConversations(list);

        const prev = lastStampRef.current;
        lastStampRef.current = Object.fromEntries(list.map((c) => [c.psid, c.lastTimestamp]));
        // Đang ở trang Facebook thì tin hiện ngay trong khung chat, không cần báo thêm
        if (!prev || pathRef.current === '/facebook') return;
        const seen = readSeenMap();
        const fresh = list.filter((c) => c.lastTimestamp !== prev[c.psid] && isWaitingReply(c, seen));
        if (fresh.length === 0) return;
        setNotice({ conv: fresh[0], more: fresh.length - 1 });
        setNoticeOpen(true);
      } catch {
        // Lỗi mạng / hết phiên: giữ số cũ, lần sau thử lại (trang Facebook mới là nơi báo lỗi chi tiết)
      }
    };
    load();
    const timer = setInterval(load, POLL_MS);
    return () => {
      alive = false;
      clearInterval(timer);
    };
  }, [allowed]);

  if (!allowed) return null;
  const unread = unreadPsidSet(conversations, seenMap).size;
  const title = unread > 0 ? `${unread} khách Facebook đang chờ trả lời` : 'Bán hàng Facebook';
  const c = notice?.conv;
  return (
    <>
      <Tooltip title={title}>
        <IconButton aria-label={title} onClick={() => navigate('/facebook')}>
          <Badge color="error" badgeContent={unread} max={99}>
            <FacebookOutlined style={{ fontSize: 18 }} />
          </Badge>
        </IconButton>
      </Tooltip>

      <Snackbar
        open={noticeOpen && !!c}
        autoHideDuration={NOTICE_MS}
        onClose={(_, reason) => reason !== 'clickaway' && setNoticeOpen(false)}
        anchorOrigin={{ vertical: 'top', horizontal: 'right' }}
        slots={{ transition: SlideLeft }}
        sx={{ top: { xs: 64, sm: 72 } }}
      >
        <Paper
          elevation={8}
          role="button"
          tabIndex={0}
          onClick={() => c && openConversation(c.psid)}
          onKeyDown={(e) => e.key === 'Enter' && c && openConversation(c.psid)}
          sx={{
            width: 340,
            p: 1.5,
            borderRadius: 3,
            cursor: 'pointer',
            display: 'flex',
            alignItems: 'center',
            gap: 1.5,
            '&:hover': { bgcolor: 'grey.50' }
          }}
        >
          {/* Ảnh khách + logo Messenger nhỏ ở góc, giống thông báo của Facebook */}
          <Badge
            overlap="circular"
            anchorOrigin={{ vertical: 'bottom', horizontal: 'right' }}
            badgeContent={
              <Box sx={{ bgcolor: '#fff', borderRadius: '50%', display: 'flex', p: '1px' }}>
                <FacebookFilled style={{ fontSize: 16, color: MESSENGER_BLUE }} />
              </Box>
            }
          >
            <Avatar src={c?.avatar || undefined} alt={c?.name} sx={{ width: 48, height: 48 }}>
              {(c?.name || 'K').charAt(0)}
            </Avatar>
          </Badge>
          <Box sx={{ minWidth: 0, flex: 1 }}>
            <Typography variant="caption" sx={{ color: MESSENGER_BLUE, fontWeight: 600 }}>
              Tin nhắn Facebook mới
            </Typography>
            <Typography variant="subtitle2" noWrap sx={{ fontWeight: 700 }}>
              {c?.name || 'Khách Facebook'}
            </Typography>
            <Typography variant="body2" noWrap sx={{ color: 'text.secondary' }}>
              {c?.lastMessage || 'Đã gửi một tin nhắn'}
            </Typography>
            {notice?.more > 0 && (
              <Typography variant="caption" sx={{ color: 'text.secondary' }}>
                và {notice.more} khách khác vừa nhắn
              </Typography>
            )}
          </Box>
          <IconButton
            size="small"
            aria-label="Đóng"
            onClick={(e) => {
              e.stopPropagation();
              setNoticeOpen(false);
            }}
            sx={{ alignSelf: 'flex-start', color: 'text.secondary' }}
          >
            <CloseOutlined style={{ fontSize: 12 }} />
          </IconButton>
        </Paper>
      </Snackbar>
    </>
  );
}
