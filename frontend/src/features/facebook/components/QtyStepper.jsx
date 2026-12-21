import { Box, IconButton, Typography } from '@mui/material';
import { MinusOutlined, PlusOutlined } from '@ant-design/icons';
import { C } from '../../sales/theme';

/** Cụm − số lượng +. */
export default function QtyStepper({ value, onMinus, onPlus, minusDisabled, plusDisabled, height = 32 }) {
  return (
    <Box sx={{ display: 'inline-flex', alignItems: 'center', height, flexShrink: 0, border: `1.5px solid ${C.border}`, borderRadius: '10px', bgcolor: C.surface }}>
      <IconButton size="small" aria-label="Bớt 1" disabled={minusDisabled} onClick={onMinus}>
        <MinusOutlined style={{ fontSize: 11 }} />
      </IconButton>
      <Typography sx={{ minWidth: 24, textAlign: 'center', fontSize: 13.5, fontWeight: 700, color: C.text }}>{value}</Typography>
      <IconButton size="small" aria-label="Thêm 1" disabled={plusDisabled} onClick={onPlus}>
        <PlusOutlined style={{ fontSize: 11 }} />
      </IconButton>
    </Box>
  );
}
