import { useEffect, useRef, useState } from 'react';
import PropTypes from 'prop-types';
import { Alert, Box } from '@mui/material';

/**
 * Thông báo tự đóng sau `duration` ms, có thanh thời gian chạy ngắn dần ở đáy.
 * Rê chuột vào thông báo thì tạm dừng (để kịp đọc), rời chuột chạy tiếp phần còn lại.
 * Dùng cho thông báo thành công; thông báo lỗi nên để Alert thường (người dùng tự đóng).
 * `children` đổi (thông báo mới) thì đếm lại từ đầu.
 */
const BAR_COLOR = { success: '#16A34A', info: '#0891B2', warning: '#D97706', error: '#DC2626' };

export default function AutoDismissAlert({ severity = 'success', duration = 4000, onClose, sx, children }) {
  const [paused, setPaused] = useState(false);
  const remaining = useRef(duration);
  const startedAt = useRef(0);
  const [runKey, setRunKey] = useState(0);
  // Giữ onClose mới nhất trong ref: trang thường truyền hàm viết tại chỗ (đổi mỗi lần render), không được làm hẹn giờ chạy lại
  const closeRef = useRef(onClose);
  closeRef.current = onClose;

  // Thông báo mới -> đếm lại từ đầu
  useEffect(() => {
    remaining.current = duration;
    setPaused(false);
    setRunKey((k) => k + 1);
  }, [children, duration]);

  // Hẹn giờ đóng theo thời gian còn lại; tạm dừng thì huỷ hẹn giờ và trừ phần đã chạy
  useEffect(() => {
    if (paused) return undefined;
    startedAt.current = Date.now();
    const timer = setTimeout(() => closeRef.current?.(), remaining.current);
    return () => {
      clearTimeout(timer);
      remaining.current = Math.max(remaining.current - (Date.now() - startedAt.current), 0);
    };
  }, [paused, runKey]);

  return (
    <Alert
      severity={severity}
      onClose={onClose}
      onMouseEnter={() => setPaused(true)}
      onMouseLeave={() => setPaused(false)}
      sx={{ position: 'relative', overflow: 'hidden', ...sx }}
    >
      {children}
      {/* Thanh thời gian: chạy từ đầy về 0 trong phần thời gian còn lại; dừng khi rê chuột */}
      <Box
        key={runKey}
        aria-hidden
        sx={{
          position: 'absolute',
          left: 0,
          bottom: 0,
          height: 3,
          width: '100%',
          bgcolor: BAR_COLOR[severity] || BAR_COLOR.success,
          opacity: 0.55,
          transformOrigin: 'left',
          animation: `thors-alert-countdown ${duration}ms linear forwards`,
          animationPlayState: paused ? 'paused' : 'running',
          '@keyframes thors-alert-countdown': { from: { transform: 'scaleX(1)' }, to: { transform: 'scaleX(0)' } },
          '@media (prefers-reduced-motion: reduce)': { animation: 'none', display: 'none' }
        }}
      />
    </Alert>
  );
}

AutoDismissAlert.propTypes = {
  severity: PropTypes.oneOf(['success', 'info', 'warning', 'error']),
  duration: PropTypes.number,
  onClose: PropTypes.func,
  sx: PropTypes.object,
  children: PropTypes.node
};
