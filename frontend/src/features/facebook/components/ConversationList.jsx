import { useState } from 'react';
import { Avatar, Badge, Box, Card, Chip, InputAdornment, Stack, TextField, Typography } from '@mui/material';
import { MessageFilled, MessageOutlined, SearchOutlined, UserOutlined, WarningOutlined } from '@ant-design/icons';
import { C } from '../constants';
import { formatConvTime } from '../messageUtils';

// Huy hiệu Messenger nhỏ ở góc ảnh đại diện (giống hộp thư Meta Business Suite)
const MessengerDot = () => (
  <Box
    sx={{
      width: 18,
      height: 18,
      borderRadius: '50%',
      bgcolor: '#0866FF',
      border: '2px solid #fff',
      display: 'flex',
      alignItems: 'center',
      justifyContent: 'center',
      color: '#fff',
      fontSize: 9
    }}
  >
    <MessageFilled />
  </Box>
);

// Xem trước tin cuối: Facebook gửi nhãn dán (vd. nút like) bằng ký tự vùng riêng (U+E000–U+F8FF) hiện thành ô vuông
// -> bỏ các ký tự đó; còn trống thì ghi "Đã gửi một nhãn dán" (giữ tiền tố "Bạn: " nếu là tin của shop)
const previewText = (msg) => {
  if (!msg) return 'Hình ảnh / tệp đính kèm';
  const clean = msg.replace(/[\uE000-\uF8FF\uFFFD]/g, '').trim();
  if (/^Bạn:?$/.test(clean)) return 'Bạn đã gửi một nhãn dán';
  return clean || 'Đã gửi một nhãn dán';
};

/** Cột 1: danh sách khách hàng / hội thoại Messenger. */
export default function ConversationList({
  conversations,
  searchConv,
  setSearchConv,
  selectedPsid,
  setSelectedPsid,
  loadError,
  unreadPsids
}) {
  // Bộ lọc: 'all' = tất cả, 'unread' = chỉ hội thoại chưa đọc
  const [readFilter, setReadFilter] = useState('all');
  const visible = conversations.filter(
    (c) =>
      (readFilter !== 'unread' || unreadPsids?.has(c.psid)) &&
      (!searchConv ||
        c.psid.includes(searchConv) ||
        (c.name && c.name.toLowerCase().includes(searchConv.toLowerCase())) ||
        (c.lastMessage && c.lastMessage.toLowerCase().includes(searchConv.toLowerCase())))
  );
  const chipSx = (active) => ({
    height: 28,
    fontSize: 13,
    fontWeight: active ? 700 : 500,
    borderRadius: '999px',
    bgcolor: active ? '#DDF7FA' : '#F0F2F5',
    color: active ? '#0E7490' : '#1E293B',
    '&:hover': { bgcolor: active ? '#C9F2F7' : '#E4E7EB' }
  });

  return (
    <Card
      sx={{
        bgcolor: '#fff',
        borderRadius: '14px',
        border: `1px solid ${C.border}`,
        display: 'flex',
        flexDirection: 'column',
        overflow: 'hidden'
      }}
    >
      <Box sx={{ px: 1.5, pt: 1.25, pb: 1, flexShrink: 0, borderBottom: `1px solid ${C.border}` }}>
        <Typography sx={{ fontWeight: 700, fontSize: 15, color: '#0F172A', mb: 1 }}>
          Hội thoại Messenger
        </Typography>
        <TextField
          fullWidth
          size="small"
          placeholder="Tìm kiếm"
          value={searchConv}
          onChange={(e) => setSearchConv(e.target.value)}
          // MUI 9 bỏ InputProps (biểu tượng trong ô bị bỏ qua) -> dùng slotProps.input
          slotProps={{
            input: {
              startAdornment: (
                <InputAdornment position="start">
                  <SearchOutlined style={{ color: C.muted }} />
                </InputAdornment>
              ),
              // Ô tìm kiếm dạng viên thuốc, nền xám nhạt, không viền (kiểu Messenger)
              sx: {
                borderRadius: '999px',
                fontSize: 14,
                bgcolor: '#F0F2F5',
                height: 36,
                '& fieldset': { border: 'none' }
              }
            }
          }}
        />
        {/* Lọc Tất cả / Chưa đọc (giống hộp thư Meta) */}
        <Stack direction="row" spacing={0.75} sx={{ mt: 1 }}>
          <Chip label="Tất cả" clickable onClick={() => setReadFilter('all')} sx={chipSx(readFilter === 'all')} />
          <Chip
            label="Chưa đọc"
            clickable
            onClick={() => setReadFilter('unread')}
            sx={chipSx(readFilter === 'unread')}
          />
        </Stack>
      </Box>

      {/* Không tải được danh sách (vd. phiên đăng nhập hết hạn): báo rõ thay vì hiện "chưa có tin nhắn" gây hiểu nhầm */}
      {loadError && (
        <Stack direction="row" spacing={1} sx={{ alignItems: 'flex-start', px: 1.5, py: 1, bgcolor: '#FEF3F2', borderBottom: `1px solid #FECDCA` }}>
          <WarningOutlined style={{ color: C.danger, marginTop: 3 }} />
          <Typography sx={{ fontSize: 12.5, color: C.danger, lineHeight: 1.4 }}>{loadError}</Typography>
        </Stack>
      )}

      <Box sx={{ flex: 1, minHeight: 0, overflowY: 'auto', overscrollBehavior: 'contain', py: 0.5 }}>
        {readFilter === 'unread' && conversations.length > 0 && visible.length === 0 ? (
          <Typography sx={{ textAlign: 'center', fontSize: 13, color: C.muted, py: 4 }}>Không có hội thoại chưa đọc</Typography>
        ) : conversations.length === 0 ? (
          loadError ? null : (
            <Box sx={{ textAlign: 'center', py: 6, px: 2 }}>
              <MessageOutlined style={{ fontSize: 32, color: '#CBD5E1', marginBottom: 8 }} />
              <Typography sx={{ fontSize: 13, color: C.muted, fontWeight: 600 }}>Chưa có tin nhắn mới từ Fanpage</Typography>
              <Typography sx={{ fontSize: 12, color: C.muted, mt: 0.5 }}>Gửi tin nhắn vào Page THORS để bắt đầu hội thoại!</Typography>
            </Box>
          )
        ) : (
          visible
            .map((c) => {
              const isSelected = selectedPsid === c.psid;
              // Chưa đọc: in đậm tên + tin cuối và có chấm xanh bên phải (giống Messenger)
              const waitingReply = !!unreadPsids?.has(c.psid);
              return (
                <Box
                  key={c.psid}
                  onClick={() => setSelectedPsid(c.psid)}
                  sx={{
                    px: 1.5,
                    py: 1.25,
                    cursor: 'pointer',
                    bgcolor: isSelected ? '#EEF2F6' : '#fff',
                    // Vạch màu chủ đạo ở mép phải hội thoại đang mở (giống Meta)
                    boxShadow: isSelected ? `inset -3px 0 0 ${C.main}` : 'none',
                    transition: 'background-color 0.15s ease',
                    '&:hover': { bgcolor: isSelected ? '#EEF2F6' : '#F5F7FA' }
                  }}
                >
                  <Stack direction="row" spacing={1.5} sx={{ alignItems: 'center' }}>
                    <Badge
                      overlap="circular"
                      anchorOrigin={{ vertical: 'bottom', horizontal: 'right' }}
                      badgeContent={<MessengerDot />}
                    >
                      <Avatar src={c.avatar} sx={{ bgcolor: '#94A3B8', width: 48, height: 48, fontSize: 18 }}>
                        {c.name ? c.name[0] : <UserOutlined />}
                      </Avatar>
                    </Badge>
                    <Box sx={{ flex: 1, minWidth: 0 }}>
                      <Stack direction="row" spacing={1} sx={{ justifyContent: 'space-between', alignItems: 'baseline' }}>
                        <Typography
                          sx={{
                            fontWeight: waitingReply ? 700 : 500,
                            fontSize: 15,
                            color: '#0F172A',
                            whiteSpace: 'nowrap',
                            overflow: 'hidden',
                            textOverflow: 'ellipsis'
                          }}
                        >
                          {c.name || `Khách FB #${c.psid.slice(-6)}`}
                        </Typography>
                        <Typography sx={{ fontSize: 12, color: C.muted, flexShrink: 0 }}>{formatConvTime(c.lastTimestamp)}</Typography>
                      </Stack>
                      <Typography
                        sx={{
                          fontSize: 13,
                          fontWeight: waitingReply ? 700 : 400,
                          color: waitingReply ? '#0F172A' : C.muted,
                          whiteSpace: 'nowrap',
                          overflow: 'hidden',
                          textOverflow: 'ellipsis',
                          mt: 0.25
                        }}
                      >
                        {previewText(c.lastMessage)}
                      </Typography>
                    </Box>
                    {waitingReply && <Box sx={{ width: 10, height: 10, borderRadius: '50%', bgcolor: '#0866FF', flexShrink: 0 }} />}
                  </Stack>
                </Box>
              );
            })
        )}
      </Box>
    </Card>
  );
}
