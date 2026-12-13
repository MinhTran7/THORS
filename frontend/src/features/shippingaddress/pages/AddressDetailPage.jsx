import { Box } from '@mui/material';
import { EditOutlined, EnvironmentOutlined } from '@ant-design/icons';
import { useNavigate, useParams } from 'react-router-dom';
import { useCrumbs } from 'layouts/crumbs';
import { StoreAccountShell } from 'features/account/components/StoreAccount';
import { AddressDetailCard, PageStatus } from '../components/AddressDisplay';
import { useAddress } from '../hooks';
import { addButtonSx } from '../theme';

// Trang chi tiết địa chỉ
export default function AddressDetailPage() {
  useCrumbs(['Tài khoản', 'Địa chỉ của tôi', 'Chi tiết địa chỉ']);
  const { id } = useParams();
  const navigate = useNavigate();
  const { address, error } = useAddress(id);

  return (
    <StoreAccountShell
      back={{ to: '/addresses', label: 'Địa chỉ giao hàng', icon: <EnvironmentOutlined /> }}
      title="Chi tiết địa chỉ"
      action={
        address && (
          <Box component="button" type="button" onClick={() => navigate(`/addresses/${id}/edit`)} sx={addButtonSx}>
            <EditOutlined />
            Chỉnh sửa
          </Box>
        )
      }
    >
      {address ? <AddressDetailCard address={address} /> : <PageStatus error={error} />}
    </StoreAccountShell>
  );
}
