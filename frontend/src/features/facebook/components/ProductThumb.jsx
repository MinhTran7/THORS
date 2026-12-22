import { Box } from '@mui/material';
import { C } from '../../sales/theme';

/** Ảnh sản phẩm bo góc; chưa có ảnh thì hiện chữ cái đầu của tên. */
export default function ProductThumb({ src, name, size, height = size, selected = false }) {
  const sx = { display: 'grid', placeItems: 'center', width: size, height, borderRadius: '10px', flexShrink: 0, bgcolor: selected ? C.yellow : C.borderLight };
  if (src) return <Box component="img" src={src} alt="" loading="lazy" sx={{ ...sx, objectFit: 'cover' }} />;
  return (
    <Box aria-hidden sx={{ ...sx, color: selected ? C.yellowText : C.subtle, fontSize: 20, fontWeight: 800 }}>
      {(name || 'P').charAt(0).toUpperCase()}
    </Box>
  );
}
