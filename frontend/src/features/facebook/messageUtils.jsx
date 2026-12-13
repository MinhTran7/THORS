import { Box } from '@mui/material';

// Chuyển đổi mốc thời gian sang millisecond để sắp xếp chuẩn xác 100%
export const parseMsgTime = (msg) => {
  if (msg.rawTime) {
    const d = new Date(msg.rawTime);
    if (!isNaN(d.getTime())) return d.getTime();
  }
  if (msg.timestamp && msg.timestamp.includes('/')) {
    try {
      const [timePart, datePart] = msg.timestamp.split(' ');
      if (datePart && timePart) {
        const [day, month, year] = datePart.split('/');
        const [hour, min, sec] = timePart.split(':');
        const d = new Date(year, month - 1, day, hour, min, sec);
        if (!isNaN(d.getTime())) return d.getTime();
      }
    } catch (ignored) {}
  }
  return 0;
};

// Đọc chuỗi "HH:mm:ss dd/MM/yyyy" (định dạng backend trả) thành Date; sai định dạng trả null
const parseVnTime = (s) => {
  const t = parseMsgTime({ timestamp: s || '' });
  return t ? new Date(t) : null;
};
const WEEKDAYS = ['CN', 'T2', 'T3', 'T4', 'T5', 'T6', 'T7'];
const pad2 = (n) => String(n).padStart(2, '0');
const startOfDay = (d) => new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();

// Giờ ở danh sách hội thoại kiểu Messenger: hôm nay "14:52", trong tuần "T5", cùng năm "1 Tháng 12", khác năm "01/12/2025"
export const formatConvTime = (s) => {
  const d = parseVnTime(s);
  if (!d) return '';
  const now = new Date();
  const days = Math.round((startOfDay(now) - startOfDay(d)) / 86400000);
  if (days <= 0) return `${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
  if (days < 7) return WEEKDAYS[d.getDay()];
  if (d.getFullYear() === now.getFullYear()) return `${d.getDate()} Tháng ${d.getMonth() + 1}`;
  return `${pad2(d.getDate())}/${pad2(d.getMonth() + 1)}/${d.getFullYear()}`;
};

// Mốc giờ giữa khung chat: hôm nay "14:42", trong tuần "14:42 T5", xa hơn "14:42 1 Tháng 12"
export const formatChatDivider = (ms) => {
  if (!ms) return '';
  const d = new Date(ms);
  const hm = `${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
  const days = Math.round((startOfDay(new Date()) - startOfDay(d)) / 86400000);
  if (days <= 0) return hm;
  if (days < 7) return `${hm} ${WEEKDAYS[d.getDay()]}`;
  return `${hm} ${d.getDate()} Tháng ${d.getMonth() + 1}${d.getFullYear() === new Date().getFullYear() ? '' : ` ${d.getFullYear()}`}`;
};

// Hiển thị link trong tin nhắn thành link bấm được, tự xuống dòng (không tràn ngang khung chat)
export const renderMessageText = (text) =>
  String(text)
    .split(/(https?:\/\/[^\s]+)/g)
    .map((part, idx) =>
      /^https?:\/\//.test(part) ? (
        <Box
          key={idx}
          component="a"
          href={part}
          target="_blank"
          rel="noopener noreferrer"
          onClick={(event) => event.stopPropagation()}
          sx={{ color: 'inherit', textDecoration: 'underline', textUnderlineOffset: 2, wordBreak: 'break-all' }}
        >
          {part}
        </Box>
      ) : (
        part
      )
    );
