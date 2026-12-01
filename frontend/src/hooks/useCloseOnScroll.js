import { useEffect, useState } from 'react';

/**
 * Cho ô chọn (MUI Select / TextField select) tự đóng danh sách khi người dùng cuộn trang,
 * thay vì danh sách đứng yên một chỗ trong khi trang trượt đi (dùng kèm MenuProps.disableScrollLock).
 * Cuộn bên trong chính danh sách (danh sách dài) thì không đóng.
 *
 * Cách dùng: const menu = useCloseOnScroll(); <Select {...menu} ... />
 * (TextField select: slotProps={{ select: { ...menu } }})
 */
export default function useCloseOnScroll() {
  const [open, setOpen] = useState(false);

  useEffect(() => {
    if (!open) return undefined;
    const close = (e) => {
      // Cuộn trong khung danh sách đang mở: bỏ qua
      if (e.target instanceof Element && e.target.closest('.MuiPopover-paper')) return;
      setOpen(false);
    };
    // capture = true: bắt cả cuộn của khung cuộn bên trong trang (không chỉ cửa sổ)
    window.addEventListener('scroll', close, true);
    return () => window.removeEventListener('scroll', close, true);
  }, [open]);

  return { open, onOpen: () => setOpen(true), onClose: () => setOpen(false) };
}
