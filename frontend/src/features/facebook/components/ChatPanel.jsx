import { useMemo, useState } from 'react';
import { Avatar, Box, Button, Card, Chip, CircularProgress, Dialog, IconButton, Stack, TextField, Tooltip, Typography } from '@mui/material';
import { CloseOutlined, EditOutlined, LeftOutlined, PictureOutlined, RightOutlined, SendOutlined, UserOutlined } from '@ant-design/icons';
import { C } from '../constants';
import { formatChatDivider, parseMsgTime } from '../messageUtils';

// Hai tin cách nhau quá mốc này thì chèn một dòng giờ ở giữa khung chat (giống Messenger)
const DIVIDER_GAP_MS = 15 * 60 * 1000;
const R = 18; // bo góc bong bóng
const r = 4; // góc nối giữa các tin liên tiếp cùng người gửi
// Các ảnh (không kèm chữ) cùng người gửi, mỗi ảnh cách ảnh trước không quá mốc này thì ghép thành một album
const ALBUM_GAP_MS = 2 * 60 * 1000;
const viewerBtnSx = { bgcolor: 'rgba(15, 23, 42, 0.55)', color: '#fff', '&:hover': { bgcolor: 'rgba(15, 23, 42, 0.75)' } };

// Gom tin thành các mục hiển thị: tin thường 1 mục / tin; ảnh gửi liền nhau gộp chung 1 mục (album)
const groupMessages = (list) => {
  const items = [];
  list.forEach((m) => {
    // Bỏ tin rỗng (không chữ, không ảnh, vd. bản ghi đồng bộ của ảnh QR): nếu không sẽ hiện thành bong bóng nhỏ thừa
    if (!m.imageUrl && !(m.text && m.text.trim())) return;
    const t = parseMsgTime(m);
    const imageOnly = m.imageUrl && !m.text;
    const last = items[items.length - 1];
    if (imageOnly && last && last.imageOnly && last.from === m.from && t - last.tEnd <= ALBUM_GAP_MS) {
      last.msgs.push(m);
      last.tEnd = t;
    } else {
      items.push({ msgs: [m], from: m.from, t, tEnd: t, imageOnly: !!imageOnly });
    }
  });
  return items;
};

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
  onSaveQuickReplies,
  handleSendMessage,
  imageInputRef,
  handleSendImages,
  sendingImages,
  sendingMsg,
  replyText,
  setReplyText
}) {
  const items = useMemo(() => groupMessages(currentChatMessages), [currentChatMessages]);
  // Ảnh đang xem phóng to: { urls, index } hoặc null
  const [viewer, setViewer] = useState(null);
  // Hộp sửa câu nhắn nhanh (chỉ chủ shop): null = đóng; đang mở thì giữ nội dung đang gõ (mỗi dòng một câu)
  const [qrEdit, setQrEdit] = useState(null);
  const [qrSaving, setQrSaving] = useState(false);
  const [qrError, setQrError] = useState('');
  const saveQuickReplyEdit = async () => {
    setQrSaving(true);
    setQrError('');
    try {
      await onSaveQuickReplies(qrEdit.split('\n').map((s) => s.trim()).filter(Boolean));
      setQrEdit(null);
    } catch (e) {
      setQrError(e?.message || 'Không lưu được, vui lòng thử lại.');
    } finally {
      setQrSaving(false);
    }
  };
  const stepViewer = (d) =>
    setViewer((v) => (v && v.urls.length > 1 ? { ...v, index: (v.index + d + v.urls.length) % v.urls.length } : v));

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
      <Box sx={{ px: 2, py: 1.25, flexShrink: 0, borderBottom: `1px solid ${C.border}`, bgcolor: '#fff' }}>
        <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center' }}>
          <Stack direction="row" spacing={1.25} sx={{ alignItems: 'center' }}>
            <Avatar src={activeConversation?.avatar} sx={{ bgcolor: '#94A3B8', width: 40, height: 40, fontSize: 16 }}>
              {activeConversation?.name ? activeConversation.name[0] : <UserOutlined />}
            </Avatar>
            {/* Tên + trạng thái trên một dòng cho gọn */}
            <Box sx={{ display: 'flex', alignItems: 'baseline', gap: 1, flexWrap: 'wrap', minWidth: 0 }}>
              <Typography sx={{ fontWeight: 700, fontSize: 16, color: '#0F172A' }}>
                {activeConversation?.name || (selectedPsid ? `Khách hàng Facebook (#${selectedPsid})` : 'Chọn khách hàng để chat')}
              </Typography>
              <Typography sx={{ fontSize: 12, color: C.success, fontWeight: 600 }}>● Messenger</Typography>
            </Box>
          </Stack>
        </Stack>
      </Box>

      {/* Danh sách tin nhắn */}
      <Box sx={{ position: 'relative', flex: 1, minHeight: 0, display: 'flex', flexDirection: 'column' }}>
        <Box
          ref={chatBoxRef}
          onScroll={handleChatScroll}
          sx={{ flex: 1, minHeight: 0, overflowY: 'auto', overscrollBehavior: 'contain', overflowX: 'hidden', px: 2, py: 1.5, bgcolor: '#fff' }}
        >
          {!selectedPsid ? (
            <Box sx={{ textAlign: 'center', py: 10 }}>
              <Typography sx={{ color: C.muted, fontSize: 13 }}>Vui lòng chọn một cuộc trò chuyện ở cột bên trái</Typography>
            </Box>
          ) : items.length === 0 ? (
            <Box sx={{ textAlign: 'center', py: 10 }}>
              <Typography sx={{ color: C.muted, fontSize: 13 }}>Chưa có lịch sử tin nhắn với khách hàng này</Typography>
            </Box>
          ) : (
            items.map((item, i) => {
              const msg = item.msgs[0];
              const isShop = item.from === 'SHOP';
              const prev = items[i - 1];
              const next = items[i + 1];
              const t = item.t;
              // Dòng giờ ở giữa: tin đầu tiên hoặc cách tin trước quá 15 phút
              const showDivider = !prev || (t && t - prev.tEnd > DIVIDER_GAP_MS);
              const nextHasDivider = next && next.t - item.tEnd > DIVIDER_GAP_MS;
              // Gom tin liên tiếp cùng người gửi: khoảng cách nhỏ, góc nối bo ít (giống Messenger)
              const joinPrev = prev && prev.from === item.from && !showDivider;
              const joinNext = next && next.from === item.from && !nextHasDivider;
              const radius = isShop
                ? `${R}px ${joinPrev ? r : R}px ${joinNext ? r : R}px ${R}px`
                : `${joinPrev ? r : R}px ${R}px ${R}px ${joinNext ? r : R}px`;
              const imageOnly = msg.imageUrl && !msg.text;
              const sender = isShop ? 'Shop THORS' : msg.senderName || 'Khách hàng';
              const album = item.msgs.length > 1;
              return (
                <Box key={msg.mid || i}>
                  {showDivider && (
                    <Typography sx={{ textAlign: 'center', fontSize: 12, color: C.muted, fontWeight: 500, my: 1.5 }}>
                      {formatChatDivider(t) || msg.timestamp}
                    </Typography>
                  )}
                  <Box
                    sx={{
                      display: 'flex',
                      justifyContent: isShop ? 'flex-end' : 'flex-start',
                      alignItems: 'flex-end',
                      gap: 1,
                      mb: joinNext ? 0.25 : 1.25
                    }}
                  >
                    {/* Ảnh đại diện khách chỉ hiện ở tin cuối của mỗi cụm, các tin khác chừa chỗ cho thẳng hàng */}
                    {!isShop &&
                      (joinNext ? (
                        <Box sx={{ width: 28, flexShrink: 0 }} />
                      ) : (
                        <Avatar src={activeConversation?.avatar} sx={{ width: 28, height: 28, fontSize: 12, bgcolor: '#94A3B8', flexShrink: 0 }}>
                          {activeConversation?.name ? activeConversation.name[0] : <UserOutlined />}
                        </Avatar>
                      ))}
                    {/* Rê chuột vào bong bóng để xem người gửi + giờ đầy đủ */}
                    <Tooltip
                      title={`${sender} • ${msg.timestamp || ''}${album ? ` • ${item.msgs.length} ảnh` : ''}`}
                      placement={isShop ? 'left' : 'right'}
                      enterDelay={400}
                    >
                      {album ? (
                        // Nhiều ảnh gửi liền nhau: ghép thành lưới ô vuông (tối đa 4 ô, ô cuối ghi "+N"), bấm để xem từng ảnh
                        <Box
                          sx={{
                            display: 'grid',
                            gridTemplateColumns: '1fr 1fr',
                            gap: '2px',
                            width: 252,
                            maxWidth: '75%',
                            borderRadius: radius,
                            overflow: 'hidden'
                          }}
                        >
                          {item.msgs.slice(0, 4).map((m, k) => {
                            const more = k === 3 ? item.msgs.length - 4 : 0;
                            // 3 ảnh: ảnh đầu trải hết hàng trên, 2 ảnh còn lại chia đôi hàng dưới
                            const wide = item.msgs.length === 3 && k === 0;
                            return (
                              <Box
                                key={m.mid || k}
                                onClick={() => setViewer({ urls: item.msgs.map((x) => x.imageUrl), index: k })}
                                sx={{
                                  position: 'relative',
                                  gridColumn: wide ? 'span 2' : 'auto',
                                  aspectRatio: wide ? '2 / 1' : '1 / 1',
                                  cursor: 'zoom-in',
                                  bgcolor: '#F0F2F5'
                                }}
                              >
                                <Box
                                  component="img"
                                  src={m.imageUrl}
                                  alt={`Hình ảnh ${k + 1}`}
                                  onLoad={handleChatImageLoad}
                                  sx={{ width: '100%', height: '100%', objectFit: 'cover', display: 'block' }}
                                />
                                {more > 0 && (
                                  <Box
                                    sx={{
                                      position: 'absolute',
                                      inset: 0,
                                      bgcolor: 'rgba(15, 23, 42, 0.5)',
                                      color: '#fff',
                                      display: 'flex',
                                      alignItems: 'center',
                                      justifyContent: 'center',
                                      fontSize: 22,
                                      fontWeight: 700
                                    }}
                                  >
                                    +{more}
                                  </Box>
                                )}
                              </Box>
                            );
                          })}
                        </Box>
                      ) : (
                        <Box
                          sx={{
                            maxWidth: '75%',
                            minWidth: 0,
                            px: imageOnly ? 0 : 1.5,
                            py: imageOnly ? 0 : 1,
                            borderRadius: radius,
                            bgcolor: imageOnly ? 'transparent' : isShop ? C.main : '#F0F2F5',
                            color: '#0F172A',
                            whiteSpace: 'pre-wrap',
                            // Link / chuỗi dài tự xuống dòng thay vì làm tràn ngang khung chat
                            overflowWrap: 'anywhere',
                            wordBreak: 'break-word',
                            fontSize: 14.5,
                            lineHeight: 1.4,
                            overflow: 'hidden'
                          }}
                        >
                          {msg.imageUrl && (
                            <Box
                              component="img"
                              src={msg.imageUrl}
                              alt="Hình ảnh"
                              onLoad={handleChatImageLoad}
                              onClick={() => setViewer({ urls: [msg.imageUrl], index: 0 })}
                              sx={{
                                maxWidth: '100%',
                                maxHeight: 220,
                                borderRadius: imageOnly ? radius : '10px',
                                border: imageOnly ? `1px solid ${C.border}` : 'none',
                                mb: msg.text ? 1 : 0,
                                display: 'block',
                                cursor: 'zoom-in'
                              }}
                            />
                          )}
                          {/* Không có chữ: chỉ hiện ảnh / nhãn dán (nếu có); không còn dòng chữ thay thế */}
                          {msg.text ? renderMessageText(msg.text) : null}
                        </Box>
                      )}
                    </Tooltip>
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
        {/* Chủ shop: sửa danh sách câu nhắn nhanh */}
        {onSaveQuickReplies && (
          <Tooltip title="Sửa câu nhắn nhanh">
            <IconButton
              size="small"
              aria-label="Sửa câu nhắn nhanh"
              onClick={() => {
                setQrError('');
                setQrEdit(quickReplies.join('\n'));
              }}
              sx={{ flexShrink: 0, width: 24, height: 24, color: C.muted }}
            >
              <EditOutlined style={{ fontSize: 13 }} />
            </IconButton>
          </Tooltip>
        )}
      </Box>

      <Dialog open={qrEdit !== null} onClose={() => !qrSaving && setQrEdit(null)} fullWidth maxWidth="sm">
        <Box sx={{ p: 2.5 }}>
          <Typography sx={{ fontSize: 16, fontWeight: 800, color: C.text }}>Câu nhắn nhanh</Typography>
          <Typography sx={{ fontSize: 13, color: C.muted, mt: 0.5, mb: 1.5 }}>
            Mỗi dòng một câu (tối đa 20 câu). Nhân viên bấm vào câu là gửi ngay cho khách trên Messenger.
          </Typography>
          <TextField
            fullWidth
            multiline
            minRows={5}
            maxRows={12}
            value={qrEdit ?? ''}
            onChange={(e) => setQrEdit(e.target.value)}
            placeholder={'Dạ chào bạn! THORS có thể hỗ trợ gì cho bạn ạ?\nDạ bạn cho shop xin Số điện thoại và Địa chỉ nhận hàng nhé!'}
            disabled={qrSaving}
          />
          {qrError && <Typography sx={{ fontSize: 12.5, color: C.danger, mt: 1 }}>{qrError}</Typography>}
          <Stack direction="row" spacing={1} sx={{ justifyContent: 'flex-end', mt: 2 }}>
            <Button disabled={qrSaving} onClick={() => setQrEdit(null)} sx={{ textTransform: 'none', color: C.muted }}>
              Hủy
            </Button>
            <Button
              variant="contained"
              disabled={qrSaving}
              onClick={saveQuickReplyEdit}
              startIcon={qrSaving ? <CircularProgress size={14} color="inherit" /> : null}
              sx={{ textTransform: 'none', fontWeight: 700, bgcolor: '#8EECF5', color: '#0F172A', boxShadow: 'none', '&:hover': { bgcolor: '#76E5EF', boxShadow: 'none' } }}
            >
              Lưu
            </Button>
          </Stack>
        </Box>
      </Dialog>

      {/* Ô nhập tin nhắn */}
      <Box sx={{ px: 1.25, py: 1, flexShrink: 0, bgcolor: '#fff' }}>
        <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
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
                sx={{ borderRadius: '50%', width: 40, height: 40, color: '#0E7490', '&:hover': { bgcolor: '#F0F2F5' } }}
              >
                {sendingImages > 0 ? <CircularProgress size={16} /> : <PictureOutlined />}
              </IconButton>
            </span>
          </Tooltip>
          <TextField
            fullWidth
            size="small"
            placeholder={selectedPsid ? 'Trả lời trong Messenger...' : 'Chọn khách để gửi tin...'}
            disabled={!selectedPsid || sendingMsg}
            value={replyText}
            onChange={(e) => setReplyText(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && !e.shiftKey) {
                e.preventDefault();
                handleSendMessage();
              }
            }}
            // Ô nhập dạng viên thuốc, nền xám nhạt (kiểu Messenger)
            sx={{
              '& .MuiOutlinedInput-root': {
                borderRadius: '999px',
                fontSize: 14.5,
                bgcolor: '#F0F2F5',
                height: 40,
                '& fieldset': { border: 'none' }
              }
            }}
          />
          <Button
            variant="contained"
            disabled={!selectedPsid || !replyText.trim() || sendingMsg}
            onClick={() => handleSendMessage()}
            sx={{
              bgcolor: C.main,
              color: '#0F172A',
              borderRadius: '50%',
              minWidth: 40,
              width: 40,
              height: 40,
              p: 0,
              flexShrink: 0,
              boxShadow: 'none',
              '&:hover': { bgcolor: '#76E5EF', boxShadow: 'none' }
            }}
          >
            {sendingMsg ? <CircularProgress size={16} sx={{ color: '#0F172A' }} /> : <SendOutlined />}
          </Button>
        </Stack>
      </Box>
      {/* Xem ảnh phóng to: ‹ › hoặc phím mũi tên để chuyển ảnh, Esc / bấm nền để đóng */}
      <Dialog
        open={!!viewer}
        onClose={() => setViewer(null)}
        maxWidth={false}
        onKeyDown={(e) => {
          if (e.key === 'ArrowLeft') stepViewer(-1);
          if (e.key === 'ArrowRight') stepViewer(1);
        }}
        slotProps={{ paper: { sx: { bgcolor: 'transparent', boxShadow: 'none', m: 1, overflow: 'visible' } } }}
      >
        {viewer && (
          <Box sx={{ position: 'relative', display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
            <Box
              component="img"
              src={viewer.urls[viewer.index]}
              alt={`Ảnh ${viewer.index + 1}`}
              sx={{ maxWidth: '86vw', maxHeight: '84vh', borderRadius: '10px', display: 'block' }}
            />
            <IconButton
              aria-label="Đóng"
              onClick={() => setViewer(null)}
              sx={{ position: 'absolute', top: 8, right: 8, ...viewerBtnSx }}
            >
              <CloseOutlined />
            </IconButton>
            {viewer.urls.length > 1 && (
              <>
                <IconButton aria-label="Ảnh trước" onClick={() => stepViewer(-1)} sx={{ position: 'absolute', left: 8, ...viewerBtnSx }}>
                  <LeftOutlined />
                </IconButton>
                <IconButton aria-label="Ảnh sau" onClick={() => stepViewer(1)} sx={{ position: 'absolute', right: 8, ...viewerBtnSx }}>
                  <RightOutlined />
                </IconButton>
                <Typography
                  sx={{
                    position: 'absolute',
                    bottom: 10,
                    px: 1.25,
                    py: 0.25,
                    borderRadius: 99,
                    bgcolor: 'rgba(15, 23, 42, 0.6)',
                    color: '#fff',
                    fontSize: 13,
                    fontWeight: 600
                  }}
                >
                  {viewer.index + 1} / {viewer.urls.length}
                </Typography>
              </>
            )}
          </Box>
        )}
      </Dialog>
    </Card>
  );
}
