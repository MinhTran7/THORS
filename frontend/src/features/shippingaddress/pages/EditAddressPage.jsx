import { useParams } from 'react-router-dom';
import { useCrumbs } from 'layouts/crumbs';
import AddressForm from '../components/AddressForm';
import { PageStatus } from '../components/AddressDisplay';
import { saveAddress, useAddress } from '../hooks';
import { toForm } from '../utils';

// Trang sửa địa chỉ; địa chỉ đang mặc định thì không bỏ mặc định được
export default function EditAddressPage() {
  useCrumbs(['Tài khoản', 'Địa chỉ của tôi', 'Sửa địa chỉ']);
  const { id } = useParams();
  const { address, error } = useAddress(id);

  if (!address) return <PageStatus error={error} />;

  return (
    <AddressForm
      title="Sửa địa chỉ giao hàng"
      submitLabel="Lưu thay đổi"
      initial={toForm(address)}
      lockDefault={address.isDefault}
      onSubmit={saveAddress(id)}
    />
  );
}
