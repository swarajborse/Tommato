import { cn } from '../utils/cn';

type BadgeTone = 'neutral' | 'red' | 'emerald' | 'amber' | 'sky' | 'violet';

const toneClasses: Record<BadgeTone, string> = {
  neutral: 'bg-slate-100 text-slate-700 border-slate-200',
  red: 'bg-red-50 text-red-700 border-red-200',
  emerald: 'bg-emerald-50 text-emerald-700 border-emerald-200',
  amber: 'bg-amber-50 text-amber-800 border-amber-200',
  sky: 'bg-sky-50 text-sky-700 border-sky-200',
  violet: 'bg-violet-50 text-violet-700 border-violet-200',
};

export function Badge({
  children,
  tone = 'neutral',
  className,
}: {
  children: string;
  tone?: BadgeTone;
  className?: string;
}) {
  return (
    <span
      className={cn(
        'inline-flex items-center rounded-full border px-2.5 py-0.5 text-[11px] font-medium tracking-wide whitespace-nowrap',
        toneClasses[tone],
        className
      )}
    >
      {children}
    </span>
  );
}

export function statusTone(status: string | null | undefined): BadgeTone {
  switch (status) {
    case 'DELIVERED':
    case 'SUCCEEDED':
    case 'AVAILABLE':
    case 'ACTIVE':
    case 'ACCEPTED':
    case 'ASSIGNED':
      return 'emerald';
    case 'PLACED':
    case 'PENDING':
    case 'READY':
    case 'OFFERING':
    case 'BUSY':
    case 'UNKNOWN':
      return 'amber';
    case 'PICKED_UP':
    case 'CUSTOMER':
      return 'sky';
    case 'CANCELLED':
    case 'FAILED':
    case 'EXPIRED':
    case 'REJECTED':
    case 'EXHAUSTED':
    case 'DISPATCH_DELAY':
    case 'RESTAURANT_PREPARATION_DELAY':
    case 'RIDER_UNAVAILABLE':
    case 'RIDER_ACCEPTANCE_DELAY':
    case 'RIDER_LOCATION_STALE':
    case 'DELIVERY_TRAVEL_DELAY':
      return 'red';
    case 'ADMIN':
      return 'violet';
    default:
      return 'neutral';
  }
}

export function StatusBadge({ status, label }: { status: string | null | undefined; label?: string }) {
  if (!status) return <Badge tone="neutral">Unknown</Badge>;
  return <Badge tone={statusTone(status)}>{label ?? status.replaceAll('_', ' ')}</Badge>;
}
