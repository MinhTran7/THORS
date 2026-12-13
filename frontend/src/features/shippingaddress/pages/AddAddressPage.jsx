import { useCrumbs } from 'layouts/crumbs';
import AddressForm from '../components/AddressForm';
import { PageStatus } from '../components/AddressDisplay';
import { saveAddress, useAddresses } from '../hooks';

// Trang thêm địa chỉ; chưa có địa chỉ nào thì địa chỉ này luôn là mặc định (bật sẵn, không tắt được)
export default function AddAddressPage() {
  useCrumbs(['Tài khoản', 'Địa chỉ của tôi', 'Thêm địa chỉ']);
  const { addresses, loading, error } = useAddresses();

  if (loading || error) return <PageStatus error={error} />;

  const first = addresses.length === 0;
  return (
    <AddressForm
      title="Thêm địa chỉ giao hàng"
      submitLabel="Thêm địa chỉ"
      initial={first ? { isDefault: true } : undefined}
      lockDefault={first}
      defaultHint={first ? 'Địa chỉ đầu tiên sẽ tự động là địa chỉ mặc định.' : undefined}
      onSubmit={saveAddress()}
    />
  );
}
