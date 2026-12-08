import { useParams } from 'react-router-dom';
import { useCrumbs } from 'layouts/crumbs';
import { shippingAddressApi } from '../api';
import AddressForm from '../components/AddressForm';
import { PageStatus } from '../components/AddressDisplay';
import { useAddress } from '../hooks/useAddress';
import { toForm } from '../utils';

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
      onSubmit={(body) => shippingAddressApi.update(id, body)}
    />
  );
}
