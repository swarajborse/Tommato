import { Check, X } from 'lucide-react';
import type { OrderStatus } from '../types/api';
import { cn } from '../utils/cn';
import { ORDER_STEPS, ORDER_STATUS_LABEL } from '../utils/orderRules';

export function OrderTimeline({ status }: { status: OrderStatus }) {
  if (status === 'CANCELLED') {
    return (
      <div className="flex items-center gap-2 rounded-lg border border-red-200 bg-red-50 px-3.5 py-2.5 text-xs font-medium text-red-800">
        <X className="h-4 w-4 text-red-600" />
        This order was cancelled and cannot transition further.
      </div>
    );
  }

  const activeIdx = ORDER_STEPS.indexOf(status);

  return (
    <div className="flex items-center justify-between gap-1 overflow-x-auto pb-1">
      {ORDER_STEPS.map((step, idx) => {
        const done = idx < activeIdx || status === 'DELIVERED';
        const current = idx === activeIdx && status !== 'DELIVERED';
        return (
          <div key={step} className="flex min-w-[78px] flex-1 items-center">
            <div className="flex flex-col items-center gap-1.5">
              <div
                className={cn(
                  'flex h-7 w-7 items-center justify-center rounded-full border text-xs font-semibold transition-colors',
                  done && 'border-tomato-500 bg-tomato-500 text-white',
                  current && 'border-tomato-500 bg-tomato-50 text-tomato-700 ring-2 ring-tomato-100',
                  !done && !current && 'border-slate-200 bg-white text-slate-400'
                )}
              >
                {done ? <Check className="h-3.5 w-3.5" /> : idx + 1}
              </div>
              <span
                className={cn(
                  'text-[11px] font-medium whitespace-nowrap',
                  done || current ? 'text-slate-900' : 'text-slate-400'
                )}
              >
                {ORDER_STATUS_LABEL[step]}
              </span>
            </div>
            {idx < ORDER_STEPS.length - 1 && (
              <div
                className={cn(
                  'mx-1.5 mb-5 h-0.5 flex-1 rounded',
                  idx < activeIdx ? 'bg-tomato-500' : 'bg-slate-200'
                )}
              />
            )}
          </div>
        );
      })}
    </div>
  );
}
