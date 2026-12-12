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
