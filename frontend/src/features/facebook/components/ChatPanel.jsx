import { Avatar, Box, Button, Card, Chip, CircularProgress, IconButton, Stack, TextField, Tooltip, Typography } from '@mui/material';
import { PictureOutlined, SendOutlined, UserOutlined } from '@ant-design/icons';
import { C } from '../constants';

/** Cột 2: khung chat 2 chiều (tin nhắn, trả lời nhanh, gửi tin / ảnh). */
export default function ChatPanel({
  activeConversation,
  selectedPsid,
  chatBoxRef,
  handleChatScroll,
  currentChatMessages,
  handleChatImageLoad,
  renderMessageText,
  atBottom,
  scrollChatToBottom,
  unseenCount,
  quickReplies,
  handleSendMessage,
  imageInputRef,
  handleSendImages,
  sendingImages,
  sendingMsg,
  replyText,
  setReplyText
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
      {/* Header khung chat */}
      <Box sx={{ px: 1.5, py: 0.75, flexShrink: 0, borderBottom: `1px solid ${C.border}`, bgcolor: '#FAFAFA' }}>
        <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center' }}>
          <Stack direction="row" spacing={1.25} sx={{ alignItems: 'center' }}>
            <Avatar src={activeConversation?.avatar} sx={{ bgcolor: '#087F8C', width: 28, height: 28, fontSize: 12 }}>
              {activeConversation?.name ? activeConversation.name[0] : <UserOutlined />}
            </Avatar>
            {/* Tên + trạng thái trên một dòng cho gọn */}
            <Box sx={{ display: 'flex', alignItems: 'baseline', gap: 1, flexWrap: 'wrap', minWidth: 0 }}>
              <Typography sx={{ fontWeight: 700, fontSize: 14, color: C.text }}>
                {activeConversation?.name || (selectedPsid ? `Khách hàng Facebook (#${selectedPsid})` : 'Chọn khách hàng để chat')}
              </Typography>
              <Typography sx={{ fontSize: 11.5, color: C.success, fontWeight: 600 }}>● Messenger</Typography>
            </Box>
          </Stack>
        </Stack>
      </Box>

      {/* Danh sách tin nhắn */}
      <Box sx={{ position: 'relative', flex: 1, minHeight: 0, display: 'flex', flexDirection: 'column' }}>
        <Box
          ref={chatBoxRef}
          onScroll={handleChatScroll}
          sx={{ flex: 1, minHeight: 0, overflowY: 'auto', overflowX: 'hidden', p: 2, bgcolor: '#F8FAFC' }}
        >
          {!selectedPsid ? (
            <Box sx={{ textAlign: 'center', py: 10 }}>
              <Typography sx={{ color: C.muted, fontSize: 13 }}>Vui lòng chọn một cuộc trò chuyện ở cột bên trái</Typography>
            </Box>
          ) : currentChatMessages.length === 0 ? (
            <Box sx={{ textAlign: 'center', py: 10 }}>
              <Typography sx={{ color: C.muted, fontSize: 13 }}>Chưa có lịch sử tin nhắn với khách hàng này</Typography>
            </Box>
          ) : (
            currentChatMessages.map((msg, i) => {
              const isShop = msg.from === 'SHOP';
              return (
                <Box
                  key={msg.mid || i}
                  sx={{
                    display: 'flex',
                    justifyContent: isShop ? 'flex-end' : 'flex-start',
                    mb: 1.75
                  }}
                >
                  {/* Bong bóng rộng hơn (90%), đệm và giãn dòng nhỏ lại: tin dài (xác nhận đơn) thấp hơn, thấy được nhiều tin */}
                  <Box sx={{ maxWidth: '90%', minWidth: 0 }}>
                    <Box
                      sx={{
                        px: 1.5,
                        py: 1,
                        borderRadius: isShop ? '14px 14px 2px 14px' : '14px 14px 14px 2px',
                        bgcolor: isShop ? '#E6FAFC' : '#fff',
                        color: C.text,
                        border: isShop ? '1px solid #BDEFF5' : `1px solid ${C.border}`,
                        whiteSpace: 'pre-wrap',
                        // Link / chuỗi dài tự xuống dòng thay vì làm tràn ngang khung chat
                        overflowWrap: 'anywhere',
                        wordBreak: 'break-word',
                        fontSize: 13,
                        lineHeight: 1.35
                      }}
                    >
                      {msg.imageUrl && (
                        <Box
                          component="img"
                          src={msg.imageUrl}
                          alt="Hình ảnh"
                          onLoad={handleChatImageLoad}
                          sx={{
                            maxWidth: '100%',
                            maxHeight: 220,
                            borderRadius: '8px',
                            mb: msg.text ? 1 : 0,
                            display: 'block'
                          }}
                        />
                      )}
                      {/* Không có chữ: chỉ hiện ảnh / nhãn dán (nếu có); không còn dòng chữ thay thế */}
                      {msg.text ? renderMessageText(msg.text) : null}
                    </Box>
                    <Typography
                      sx={{
                        fontSize: 11.5,
                        color: C.muted,
                        mt: 0.4,
                        textAlign: isShop ? 'right' : 'left'
                      }}
                    >
                      {isShop ? 'Shop THORS' : msg.senderName || 'Khách hàng'} • {msg.timestamp || ''}
                    </Typography>
                  </Box>
                </Box>
              );
            })
          )}
        </Box>

        {/* Nút xuống tin mới nhất: hiện khi đang cuộn lên đọc tin cũ */}
        {selectedPsid && !atBottom && (
          <Button
            size="small"
            onClick={() => scrollChatToBottom(true)}
            sx={{
              position: 'absolute',
              bottom: 12,
              left: '50%',
              transform: 'translateX(-50%)',
              zIndex: 2,
              textTransform: 'none',
              fontSize: 13,
              fontWeight: 700,
              px: 1.75,
              py: 0.5,
              borderRadius: 99,
              bgcolor: unseenCount > 0 ? C.main : '#fff',
              color: '#0F172A',
              border: `1px solid ${unseenCount > 0 ? '#74DCE7' : C.border}`,
              boxShadow: '0 4px 12px rgba(15, 23, 42, 0.12)',
              '&:hover': { bgcolor: unseenCount > 0 ? '#76E5EF' : '#F8FAFC' }
            }}
          >
            {unseenCount > 0 ? `↓ ${unseenCount} tin nhắn mới` : '↓ Tin mới nhất'}
          </Button>
        )}
      </Box>

      {/* Các nút trả lời nhanh: một hàng, kéo ngang khi không đủ chỗ (không xuống nhiều dòng chiếm chỗ khung tin nhắn) */}
      <Box
        sx={{
          px: 1.25,
          pt: 0.75,
          bgcolor: '#fff',
          borderTop: `1px solid ${C.border}`,
          display: 'flex',
          gap: 0.75,
          flexWrap: 'nowrap',
          overflowX: 'auto',
          flexShrink: 0,
          scrollbarWidth: 'none',
          '&::-webkit-scrollbar': { display: 'none' },
          '& .MuiChip-root': { flexShrink: 0 }
        }}
      >
        {quickReplies.map((qr, index) => (
          <Chip
            key={index}
            label={qr}
            size="small"
            clickable
            onClick={() => handleSendMessage(qr)}
            sx={{
              fontSize: 12,
              fontWeight: 500,
              height: 24,
              bgcolor: '#fff',
              border: `1px solid ${C.border}`,
              borderRadius: '999px',
              '&:hover': { bgcolor: C.selected, borderColor: '#BDEFF5' }
            }}
          />
        ))}
      </Box>

      {/* Ô nhập tin nhắn */}
      <Box sx={{ px: 1.25, py: 0.75, flexShrink: 0, bgcolor: '#fff' }}>
        <Stack direction="row" spacing={1}>
          {/* Gửi ảnh mẫu cho khách: chọn 1 hoặc nhiều ảnh từ máy */}
          <input
            ref={imageInputRef}
            type="file"
            accept="image/*"
            multiple
            hidden
            onChange={(e) => {
              handleSendImages(e.target.files);
              e.target.value = '';
            }}
          />
          <Tooltip title={sendingImages ? `Đang gửi ${sendingImages} ảnh...` : 'Gửi ảnh cho khách'}>
            <span>
              <IconButton
                aria-label="Gửi ảnh cho khách"
                disabled={!selectedPsid || sendingImages > 0}
                onClick={() => imageInputRef.current?.click()}
                sx={{ border: `1px solid ${C.border}`, borderRadius: '10px', width: 40, height: 40, color: '#087F8C' }}
              >
                {sendingImages > 0 ? <CircularProgress size={16} /> : <PictureOutlined />}
              </IconButton>
            </span>
          </Tooltip>
          <TextField
            fullWidth
            size="small"
            placeholder={selectedPsid ? 'Nhập tin nhắn phản hồi cho khách...' : 'Chọn khách để gửi tin...'}
            disabled={!selectedPsid || sendingMsg}
            value={replyText}
            onChange={(e) => setReplyText(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && !e.shiftKey) {
                e.preventDefault();
                handleSendMessage();
              }
            }}
            sx={{ '& .MuiOutlinedInput-root': { borderRadius: '10px', fontSize: 13 } }}
          />
          <Button
            variant="contained"
            disabled={!selectedPsid || !replyText.trim() || sendingMsg}
            onClick={() => handleSendMessage()}
            sx={{
              bgcolor: '#087F8C',
              color: '#fff',
              borderRadius: '10px',
              minWidth: 48,
              px: 2,
              '&:hover': { bgcolor: '#066670' }
            }}
          >
            {sendingMsg ? <CircularProgress size={16} sx={{ color: '#fff' }} /> : <SendOutlined />}
          </Button>
        </Stack>
      </Box>
    </Card>
  );
}
