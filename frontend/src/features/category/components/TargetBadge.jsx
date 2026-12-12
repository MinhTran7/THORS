import { Box, Typography } from '@mui/material';

import { targetGroupLabel } from 'services/categoryService';
import { CUSTOM_TARGET_TONE, TARGET_BADGE, badgeSx } from '../constants';

// Nhãn màu đối tượng (Nam / Nữ / Trẻ em / Nam & Nữ / đối tượng tự nhập)
export default function TargetBadge({ value }) {
  const label = targetGroupLabel(value);
  if (!label) {
    return <Typography sx={{ fontSize: 13, color: '#94A3B8' }}>—</Typography>;
  }
  const tone = TARGET_BADGE[value] || CUSTOM_TARGET_TONE;
  return <Box sx={badgeSx(tone.bg, tone.color, tone.border)}>{label}</Box>;
}
