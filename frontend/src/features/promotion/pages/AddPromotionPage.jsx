import { useNavigate } from 'react-router-dom';
import { useCrumbs } from 'layouts/crumbs';
import { promotionApi } from '../api';
import PromotionForm from '../components/PromotionForm';
import { useProducts } from '../hooks';
import { EMPTY_PROMOTION, KIND } from '../constants';
import { isActive } from '../utils';

export default function AddPromotionPage({ kind = 'PRODUCT' }) {
  const navigate = useNavigate();
  const { base, title, name } = KIND[kind];
  useCrumbs([title, `Thêm ${name}`]);
  const { products, loading } = useProducts(kind === 'PRODUCT', true);

  return (
    <PromotionForm
      kind={kind}
      title={`Thêm ${name}`}
      initial={EMPTY_PROMOTION}
      products={products.filter(isActive)}
      productsLoading={loading}
      submitLabel={`Tạo ${name}`}
      onCancel={() => navigate(base)}
      onSubmit={async (body) => {
        await promotionApi.create(body);
        navigate(base);
      }}
    />
  );
}
