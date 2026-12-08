import { useLayoutEffect, useRef, useState } from 'react';
import useMediaQuery from '@mui/material/useMediaQuery';

/** Chiều cao vừa khít màn hình cho trang POS (desktop); rootRef gắn vào khung ngoài cùng của trang. */
export default function useFitHeight() {
  // ==========================================
  // VỪA KHÍT MÀN HÌNH (desktop): trang không cuộn, từng cột tự cuộn bên trong.
  // Chiều cao = phần còn trống từ đầu trang POS tới trên footer (trừ padding dưới của <main>),
  // tính lại khi đổi kích thước cửa sổ. Màn hình nhỏ (< md) giữ cuộn bình thường vì 3 cột xếp dọc.
  // ==========================================
  const rootRef = useRef(null);
  const isDesktop = useMediaQuery((theme) => theme.breakpoints.up('md'));
  const [fitHeight, setFitHeight] = useState(null);

  useLayoutEffect(() => {
    if (!isDesktop) {
      setFitHeight(null);
      return undefined;
    }

    const measure = () => {
      const el = rootRef.current;
      if (!el) return;
      const top = el.getBoundingClientRect().top + window.scrollY;
      const main = el.closest('main');
      const mainPaddingBottom = main ? parseFloat(window.getComputedStyle(main).paddingBottom) || 0 : 0;
      const footer = document.querySelector('footer');
      const footerHeight = footer ? footer.getBoundingClientRect().height : 0;
      // Tối thiểu 480px để vẫn dùng được trên màn hình thấp (khi đó trang cuộn nhẹ)
      setFitHeight(Math.max(480, Math.floor(window.innerHeight - top - mainPaddingBottom - footerHeight)));
    };

    measure();
    window.addEventListener('resize', measure);
    return () => window.removeEventListener('resize', measure);
  }, [isDesktop]);

  return { rootRef, fitHeight };
}
