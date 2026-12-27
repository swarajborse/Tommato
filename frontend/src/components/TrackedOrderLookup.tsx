import { useState, type FormEvent } from 'react';
import { Search } from 'lucide-react';
import { isValidUuid } from '../utils/format';
import { Button } from './Button';

export function TrackedOrderLookup({
  onLookup,
  placeholder = 'Paste order UUID (GET /api/orders/:id)',
  loading = false,
  buttonLabel = 'Load Order',
}: {
  onLookup: (orderId: string) => void | Promise<void>;
  placeholder?: string;
  loading?: boolean;
  buttonLabel?: string;
}) {
  const [value, setValue] = useState('');
  const [validationError, setValidationError] = useState<string | null>(null);

  const handleSubmit = (e: FormEvent) => {
    e.preventDefault();
    const trimmed = value.trim();
    if (!isValidUuid(trimmed)) {
      setValidationError('Enter a valid UUID (e.g. 550e8400-e29b-41d4-a716-446655440000).');
      return;
    }
    setValidationError(null);
    void onLookup(trimmed);
    setValue('');
  };

  return (
    <form onSubmit={handleSubmit} className="space-y-1.5">
      <div className="flex flex-col gap-2 sm:flex-row">
        <div className="relative flex-1">
          <Search className="pointer-events-none absolute top-1/2 left-3 h-4 w-4 -translate-y-1/2 text-slate-400" />
          <input
            type="text"
            value={value}
            onChange={(e) => {
              setValue(e.target.value);
              if (validationError) setValidationError(null);
            }}
            placeholder={placeholder}
            className="w-full rounded-lg border border-slate-200 bg-white py-2 pr-3 pl-9 font-mono text-xs text-slate-900 placeholder:font-sans placeholder:text-slate-400 focus:border-tomato-500 focus:outline-none focus:ring-2 focus:ring-tomato-100"
          />
        </div>
        <Button type="submit" variant="outline" size="md" loading={loading}>
          {buttonLabel}
        </Button>
      </div>
      {validationError && <p className="text-xs text-red-600">{validationError}</p>}
    </form>
  );
}
