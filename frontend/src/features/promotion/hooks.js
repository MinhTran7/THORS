import { useCallback, useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { getCategories, sortCategoriesAsTree } from 'services/categoryService';
import { getProducts } from 'services/productService';
import { promotionApi } from './api';
import { EMPTY_PRODUCT_REPORT, EMPTY_VOUCHER_REPORT, KIND } from './constants';
import { editBlockedMessage, isActive, kindOf, productIdOf, rowsOf, toggleBlockedMessage } from './utils';

function useLoad(load) {
  const [state, setState] = useState({ data: null, error: '' });
  const [version, setVersion] = useState(0);

  useEffect(() => {
    let alive = true;
    load()
      .then((data) => alive && setState({ data, error: '' }))
      .catch((err) => alive && setState((s) => ({ ...s, error: err.message || 'Không thể tải dữ liệu.' })));
    return () => {
      alive = false;
    };
  }, [load, version]);

  return {
    ...state,
    loading: state.data === null && !state.error,
    reload: useCallback(() => setVersion((v) => v + 1), []),
    clearError: () => setState((s) => ({ ...s, error: '' }))
  };
}

export function usePromotions(kind) {
  const { data, ...rest } = useLoad(promotionApi.list);
  return { promotions: (data || []).filter((p) => kindOf(p) === kind), ...rest };
}

export function usePromotion(promotionId, kind, suffix = '') {
  const navigate = useNavigate();
  const { data, error, reload } = useLoad(useCallback(() => promotionApi.detail(promotionId), [promotionId]));
  const wrongKind = data && kindOf(data) !== kind;

  useEffect(() => {
    if (wrongKind) navigate(`${KIND[kindOf(data)].base}/${promotionId}${suffix}`, { replace: true });
  }, [wrongKind, data, promotionId, suffix, navigate]);

  return { promotion: wrongKind ? null : data, error, reload };
}

const withCosts = (products) =>
  promotionApi.productCosts().then(
    (costs) => {
      const byId = new Map(costs.map((c) => [String(c.productId), c]));
      return products.map((p) => ({
        ...p,
        minCost: byId.get(String(productIdOf(p)))?.minCost,
        maxCost: byId.get(String(productIdOf(p)))?.maxCost
      }));
    },
    () => products
  );

export function useProducts(enabled, includeCost = false) {
  const load = useCallback(
    () =>
      enabled
        ? getProducts()
            .then(rowsOf, () => [])
            .then((rows) => (includeCost ? withCosts(rows) : rows))
        : Promise.resolve([]),
    [enabled, includeCost]
  );
  const { data, loading } = useLoad(load);
  return { products: data || [], loading };
}

const loadCategories = () =>
  getCategories().then(
    (res) => sortCategoriesAsTree(rowsOf(res).filter(isActive)),
    () => []
  );

export const useCategories = () => useLoad(loadCategories).data || [];

export function useOtherProductPromotions(promotionId, enabled) {
  const load = useCallback(
    () =>
      enabled
        ? promotionApi.list().then(
            (list) => list.filter((p) => String(p.promotionId) !== String(promotionId) && isActive(p) && kindOf(p) === 'PRODUCT'),
            () => []
          )
        : Promise.resolve([]),
    [promotionId, enabled]
  );
  return useLoad(load).data || [];
}

export function useVoucherReport(promotionId) {
  const load = useCallback(() => promotionApi.voucherReport(promotionId).catch(() => EMPTY_VOUCHER_REPORT), [promotionId]);
  return useLoad(load).data;
}

export function useProductDiscountReport(promotionId, channel) {
  const load = useCallback(
    () => promotionApi.productDiscountReport(promotionId, channel).catch(() => EMPTY_PRODUCT_REPORT),
    [promotionId, channel]
  );
  return useLoad(load).data;
}

export function usePromotionOrder(promotionId, orderId) {
  const { data, error } = useLoad(useCallback(() => promotionApi.order(promotionId, orderId), [promotionId, orderId]));
  return { order: data, error };
}

export function useVouchers() {
  const { data, loading, reload } = useLoad(promotionApi.vouchers);
  useEffect(() => {
    window.addEventListener('focus', reload);
    return () => window.removeEventListener('focus', reload);
  }, [reload]);
  return { vouchers: data || [], loading };
}

export function usePromotionActions(onDone) {
  const navigate = useNavigate();
  const [confirm, setConfirm] = useState(null);
  const [notice, setNotice] = useState('');
  const [working, setWorking] = useState(false);

  const toggle = (p) => {
    const turningOff = isActive(p);
    if (!(turningOff ? p.canDisable : p.canEnable)) return setNotice(toggleBlockedMessage(p));
    setConfirm({
      promotion: p,
      title: turningOff ? 'Tắt khuyến mãi?' : 'Bật khuyến mãi?',
      message: `Bạn có chắc muốn ${turningOff ? 'tắt' : 'bật'} chương trình`,
      run: () => promotionApi.changeStatus(p.promotionId, turningOff ? 'INACTIVE' : 'ACTIVE')
    });
  };

  const endEarly = (p) =>
    setConfirm({
      promotion: p,
      title: 'Kết thúc sớm?',
      message: 'Kết thúc ngay chương trình',
      warning:
        kindOf(p) === 'ORDER'
          ? `Khách đã thấy mã sẽ không dùng được nữa. Đã có ${p.usedCount || 0} đơn dùng mã, các đơn này vẫn giữ mức giảm. Chỉ dùng khi nhập sai.`
          : 'Giá sản phẩm trở về giá gốc ngay. Các đơn đã đặt vẫn giữ mức giảm. Chỉ dùng khi nhập sai.',
      run: () => promotionApi.endEarly(p.promotionId)
    });

  const remove = (p) =>
    setConfirm({
      promotion: p,
      title: 'Xóa khuyến mãi?',
      message: 'Xóa vĩnh viễn chương trình',
      deletes: true,
      run: () => promotionApi.remove(p.promotionId)
    });

  const edit = (p) => {
    if (p.canEdit || p.canAdjust) navigate(`${KIND[kindOf(p)].base}/${p.promotionId}/edit`);
    else setNotice(editBlockedMessage(p));
  };

  const run = async () => {
    setWorking(true);
    try {
      await confirm.run();
      await onDone(confirm);
    } catch (err) {
      setNotice(err.message || 'Không thể thực hiện thao tác.');
    } finally {
      setConfirm(null);
      setWorking(false);
    }
  };

  return {
    toggle,
    endEarly,
    remove,
    edit,
    dialogs: {
      confirm,
      working,
      notice,
      onCancel: () => setConfirm(null),
      onConfirm: run,
      onCloseNotice: () => setNotice('')
    }
  };
}
