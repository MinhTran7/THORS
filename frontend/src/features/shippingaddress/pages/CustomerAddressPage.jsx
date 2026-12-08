import { useRef, useState } from 'react';
import { Box, Typography } from '@mui/material';
import { PlusOutlined } from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useCrumbs } from 'layouts/crumbs';
import { StoreAccountShell } from 'features/account/components/StoreAccount';
import { AddressCard, EmptyAddresses, ErrorBanner } from '../components/AddressList';
import { ConfirmDialog, NoticeDialog } from '../components/AddressDialogs';
import { PageStatus } from '../components/AddressDisplay';
import { CONFIRMS, DEFAULT_NOTICE, LIMIT_NOTICE, MAX_ADDRESSES } from '../constants';
import { useAddresses } from '../hooks/useAddresses';
import { C, addButtonSx } from '../theme';

export default function CustomerAddressPage() {
  useCrumbs(['Tài khoản', 'Địa chỉ của tôi']);
  const navigate = useNavigate();
  const { addresses, loading, error, clearError, makeDefault, remove } = useAddresses();
  const [notice, setNotice] = useState(null);
  const [pending, setPending] = useState(null);
  const [busy, setBusy] = useState(false);
  const [pendingError, setPendingError] = useState('');

  function handleAdd() {
    if (addresses.length >= MAX_ADDRESSES) setNotice(LIMIT_NOTICE);
    else navigate('/addresses/new');
  }

  function handleDelete(address) {
    if (address.isDefault) setNotice(DEFAULT_NOTICE);
    else setPending({ action: 'delete', address });
  }

  function closeConfirm() {
    if (busy) return;
    setPending(null);
    setPendingError('');
  }

  async function confirm() {
    setBusy(true);
    setPendingError('');
    try {
      await (pending.action === 'delete' ? remove : makeDefault)(pending.address);
      setPending(null);
    } catch (err) {
      setPendingError(err.message || CONFIRMS[pending.action].failText);
    } finally {
      setBusy(false);
    }
  }

  const lastPending = useRef(null);
  if (pending) lastPending.current = pending;
  const shown = lastPending.current;
  const dialog = shown ? CONFIRMS[shown.action] : CONFIRMS.default;

  return (
    <StoreAccountShell
      title="Địa chỉ giao hàng"
      subtitle="Lưu địa chỉ giao hàng để thanh toán nhanh hơn."
      action={
        addresses.length > 0 && (
          <Box component="button" type="button" onClick={handleAdd} sx={addButtonSx}>
            <PlusOutlined />
            Thêm địa chỉ mới
          </Box>
        )
      }
    >
      <ErrorBanner message={error} onClose={clearError} />

      {loading ? (
        <PageStatus />
      ) : addresses.length === 0 ? (
        <EmptyAddresses onAdd={handleAdd} />
      ) : (
        <>
          <Typography sx={{ fontSize: 13, color: C.muted, mb: 1.5 }}>
            Đã lưu <strong style={{ color: C.strong }}>{addresses.length}</strong>/{MAX_ADDRESSES} địa chỉ
          </Typography>
          <Box sx={{ display: 'flex', flexDirection: 'column', gap: 2 }}>
            {addresses.map((a) => (
              <AddressCard
                key={a.addressId}
                address={a}
                onOpen={() => navigate(`/addresses/${a.addressId}`)}
                onDefault={() => setPending({ action: 'default', address: a })}
                onEdit={() => navigate(`/addresses/${a.addressId}/edit`)}
                onDelete={() => handleDelete(a)}
              />
            ))}
          </Box>
        </>
      )}

      <NoticeDialog notice={notice} onClose={() => setNotice(null)} />
      <ConfirmDialog
        open={Boolean(pending)}
        title={dialog.title}
        message={
          shown && (
            <>
              {dialog.messageBefore}
              <strong>{shown.address.addressDetail}</strong>
              {dialog.messageAfter}
            </>
          )
        }
        confirmLabel={dialog.confirmLabel}
        busyLabel={dialog.busyLabel}
        danger={dialog.danger}
        busy={busy}
        error={pendingError}
        onCancel={closeConfirm}
        onConfirm={confirm}
      />
    </StoreAccountShell>
  );
}
