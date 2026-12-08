import { Avatar, Box, Card, InputAdornment, Stack, TextField, Typography } from '@mui/material';
import { MessageOutlined, SearchOutlined, UserOutlined } from '@ant-design/icons';
import { C } from '../constants';

/** Cột 1: danh sách khách hàng / hội thoại Messenger. */
export default function ConversationList({
  conversations,
  searchConv,
  setSearchConv,
  selectedPsid,
  setSelectedPsid
}) {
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
      <Box sx={{ px: 1.5, py: 1, flexShrink: 0, borderBottom: `1px solid ${C.border}` }}>
        <Typography sx={{ fontWeight: 700, fontSize: 14, color: C.text, mb: 0.75 }}>
          Hội thoại Messenger ({conversations.length})
        </Typography>
        <TextField
          fullWidth
          size="small"
          placeholder="Tìm khách hàng..."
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
              sx: { borderRadius: '8px', fontSize: 13, bgcolor: '#F8FAFC', height: 34 }
            }
          }}
        />
      </Box>

      <Box sx={{ flex: 1, minHeight: 0, overflowY: 'auto', p: 1 }}>
        {conversations.length === 0 ? (
          <Box sx={{ textAlign: 'center', py: 6, px: 2 }}>
            <MessageOutlined style={{ fontSize: 32, color: '#CBD5E1', marginBottom: 8 }} />
            <Typography sx={{ fontSize: 13, color: C.muted, fontWeight: 600 }}>Chưa có tin nhắn mới từ Fanpage</Typography>
            <Typography sx={{ fontSize: 12, color: C.muted, mt: 0.5 }}>Gửi tin nhắn vào Page THORS để bắt đầu hội thoại!</Typography>
          </Box>
        ) : (
          conversations
            .filter(
              (c) =>
                !searchConv ||
                c.psid.includes(searchConv) ||
                (c.name && c.name.toLowerCase().includes(searchConv.toLowerCase())) ||
                (c.lastMessage && c.lastMessage.toLowerCase().includes(searchConv.toLowerCase()))
            )
            .map((c) => {
              const isSelected = selectedPsid === c.psid;
              return (
                <Box
                  key={c.psid}
                  onClick={() => setSelectedPsid(c.psid)}
                  sx={{
                    p: 1.5,
                    mb: 1,
                    borderRadius: '10px',
                    cursor: 'pointer',
                    border: `1px solid ${isSelected ? C.main : 'transparent'}`,
                    bgcolor: isSelected ? C.selected : '#fff',
                    transition: 'all 0.15s ease',
                    '&:hover': { bgcolor: isSelected ? C.selected : '#F1F5F9' }
                  }}
                >
                  <Stack direction="row" spacing={1.25} sx={{ alignItems: 'center' }}>
                    <Avatar src={c.avatar} sx={{ bgcolor: isSelected ? '#087F8C' : '#94A3B8', width: 32, height: 32, fontSize: 13 }}>
                      {c.name ? c.name[0] : <UserOutlined />}
                    </Avatar>
                    <Box sx={{ flex: 1, minWidth: 0 }}>
                      <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center' }}>
                        <Typography sx={{ fontWeight: 700, fontSize: 13, color: C.text }}>
                          {c.name || `Khách FB #${c.psid.slice(-6)}`}
                        </Typography>
                        <Typography sx={{ fontSize: 11.5, color: C.muted }}>{c.lastTimestamp?.split(' ')[0] || ''}</Typography>
                      </Stack>
                      <Typography
                        sx={{
                          fontSize: 12.5,
                          color: C.muted,
                          whiteSpace: 'nowrap',
                          overflow: 'hidden',
                          textOverflow: 'ellipsis',
                          mt: 0.25
                        }}
                      >
                        {c.lastMessage || 'Hình ảnh / tệp đính kèm'}
                      </Typography>
                    </Box>
                  </Stack>
                </Box>
              );
            })
        )}
      </Box>
    </Card>
  );
}
