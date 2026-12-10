import { useCrumbs } from 'layouts/crumbs';
import AddressForm from '../components/AddressForm';
import { saveAddress } from '../hooks';

// Trang thêm địa chỉ
export default function AddAddressPage() {
  useCrumbs(['Tài khoản', 'Địa chỉ của tôi', 'Thêm địa chỉ']);
  return <AddressForm title="Thêm địa chỉ giao hàng" submitLabel="Thêm địa chỉ" onSubmit={saveAddress()} />;
}
