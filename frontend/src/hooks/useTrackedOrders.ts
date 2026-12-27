import { useCallback, useEffect, useState } from 'react';
import { getTrackedOrderIds, saveTrackedOrderIds } from '../utils/storage';

// Since the backend exposes GET /api/orders/:id (and no bulk order-list route),
// Live Mode tracks order UUIDs that the user creates or looks up in localStorage.
export function useTrackedOrders(scope: string) {
  const [orderIds, setOrderIds] = useState<string[]>(() => getTrackedOrderIds(scope));

  useEffect(() => {
    setOrderIds(getTrackedOrderIds(scope));
  }, [scope]);

  const addOrderId = useCallback(
    (id: string) => {
      const normalized = id.trim();
      if (!normalized) return;
      setOrderIds((prev) => {
        const next = [normalized, ...prev.filter((x) => x !== normalized)].slice(0, 50);
        saveTrackedOrderIds(scope, next);
        return next;
      });
    },
    [scope]
  );

  const removeOrderId = useCallback(
    (id: string) => {
      setOrderIds((prev) => {
        const next = prev.filter((x) => x !== id);
        saveTrackedOrderIds(scope, next);
        return next;
      });
    },
    [scope]
  );

  return { orderIds, addOrderId, removeOrderId };
}
