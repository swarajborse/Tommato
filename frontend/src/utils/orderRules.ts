import type { OrderStatus, PaymentStatus, Role } from '../types/api';

export const ORDER_STEPS: OrderStatus[] = [
  'PLACED',
  'ACCEPTED',
  'READY',
  'PICKED_UP',
  'DELIVERED',
];

export const ORDER_STATUS_LABEL: Record<OrderStatus, string> = {
  PLACED: 'Placed',
  ACCEPTED: 'Accepted',
  READY: 'Ready',
  PICKED_UP: 'Picked Up',
  DELIVERED: 'Delivered',
  CANCELLED: 'Cancelled',
};

export function getAllowedNextStatuses(
  current: OrderStatus,
  role: Role,
  options?: { paymentStatus?: PaymentStatus | null; hasAssignedRider?: boolean }
): Array<{ status: OrderStatus; label: string; disabledReason?: string }> {
  if (current === 'DELIVERED' || current === 'CANCELLED') {
    return [];
  }

  const actions: Array<{ status: OrderStatus; label: string; disabledReason?: string }> = [];

  if (role === 'RESTAURANT') {
    if (current === 'PLACED') {
      const unpaid = options?.paymentStatus && options.paymentStatus !== 'SUCCEEDED';
      actions.push({
        status: 'ACCEPTED',
        label: 'Accept Order',
        disabledReason: unpaid
          ? 'Payment must succeed via verified webhook before accepting.'
          : undefined,
      });
    } else if (current === 'ACCEPTED') {
      actions.push({ status: 'READY', label: 'Mark Ready' });
    }
  }

  if (role === 'CUSTOMER') {
    if (current === 'PLACED' || current === 'ACCEPTED') {
      actions.push({ status: 'CANCELLED', label: 'Cancel Order' });
    }
  }

  if (role === 'RIDER') {
    if (current === 'READY' && options?.hasAssignedRider !== false) {
      actions.push({ status: 'PICKED_UP', label: 'Confirm Pickup' });
    } else if (current === 'PICKED_UP' && options?.hasAssignedRider !== false) {
      actions.push({ status: 'DELIVERED', label: 'Mark Delivered' });
    }
  }

  if (role === 'ADMIN') {
    if (current === 'PLACED') actions.push({ status: 'ACCEPTED', label: 'Accept Order' });
    if (current === 'ACCEPTED') actions.push({ status: 'READY', label: 'Mark Ready' });
    if (current === 'READY') actions.push({ status: 'PICKED_UP', label: 'Mark Picked Up' });
    if (current === 'PICKED_UP') actions.push({ status: 'DELIVERED', label: 'Mark Delivered' });
    if (current === 'PLACED' || current === 'ACCEPTED' || (current === 'READY' && !options?.hasAssignedRider)) {
      actions.push({ status: 'CANCELLED', label: 'Cancel Order' });
    }
  }

  return actions;
}

export function getDashboardPath(role: Role): string {
  switch (role) {
    case 'CUSTOMER':
      return '/customer';
    case 'RESTAURANT':
      return '/restaurant';
    case 'RIDER':
      return '/rider';
    case 'ADMIN':
      return '/admin';
  }
}
