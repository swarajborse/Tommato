import { useState, type FormEvent } from 'react';
import { useNavigate } from 'react-router-dom';
import { Bike, ChefHat, Flame, ShieldCheck, ShoppingBag, ArrowRight } from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { useToast } from '../context/ToastContext';
import { API_BASE_URL } from '../services/apiClient';
import type { Role } from '../types/api';
import { getDashboardPath } from '../utils/orderRules';
import { cn } from '../utils/cn';
import { Alert } from '../components/Alert';
import { Button } from '../components/Button';
import { Field, Input, Select } from '../components/Input';

const DEMO_ROLES: Array<{ role: Role; label: string; desc: string; icon: typeof ShoppingBag }> = [
  { role: 'CUSTOMER', label: 'Customer', desc: 'Place orders, live map & AI chat', icon: ShoppingBag },
  { role: 'RESTAURANT', label: 'Restaurant', desc: 'Accept & mark orders ready', icon: ChefHat },
  { role: 'RIDER', label: 'Rider', desc: 'Offers, toggle & 5s GPS sim', icon: Bike },
  { role: 'ADMIN', label: 'Admin', desc: 'KPIs, fleet & dispatch panel', icon: ShieldCheck },
];

export function LoginPage() {
  const { login, register, enterDemoMode } = useAuth();
  const { showToast } = useToast();
  const navigate = useNavigate();

  const [tab, setTab] = useState<'login' | 'register'>('login');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  // Login form
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');

  // Register form (public roles exclude ADMIN per backend rule)
  const [regName, setRegName] = useState('');
  const [regEmail, setRegEmail] = useState('');
  const [regPassword, setRegPassword] = useState('');
  const [regPhone, setRegPhone] = useState('');
  const [regRole, setRegRole] = useState<Exclude<Role, 'ADMIN'>>('CUSTOMER');
  const [restaurantName, setRestaurantName] = useState('');
  const [restaurantAddress, setRestaurantAddress] = useState('');
  const [latitude, setLatitude] = useState('19.8762');
  const [longitude, setLongitude] = useState('75.3433');
  const [capacity, setCapacity] = useState('2');

  const handleLogin = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setLoading(true);
    try {
      const user = await login(email, password);
      showToast(`Signed in as ${user.name} (${user.role}).`, 'success');
      navigate(getDashboardPath(user.role), { replace: true });
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Unable to sign in');
    } finally {
      setLoading(false);
    }
  };

  const handleRegister = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setLoading(true);
    try {
      await register({
        name: regName.trim(),
        email: regEmail.trim(),
        password: regPassword,
        phone: regPhone.trim(),
        role: regRole,
        ...(regRole === 'RESTAURANT'
          ? {
              restaurantName: restaurantName.trim() || undefined,
              address: restaurantAddress.trim() || undefined,
              latitude: latitude.trim() !== '' && Number.isFinite(Number(latitude)) ? Number(latitude) : undefined,
              longitude: longitude.trim() !== '' && Number.isFinite(Number(longitude)) ? Number(longitude) : undefined,
            }
          : {}),
        ...(regRole === 'RIDER' && capacity.trim() !== '' ? { capacity: Number(capacity) } : {}),
      });
      showToast('Account created. Sign in with your new credentials.', 'success');
      setEmail(regEmail.trim());
      setPassword('');
      setTab('login');
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Registration failed');
    } finally {
      setLoading(false);
    }
  };

  const handleDemo = (role: Role) => {
    enterDemoMode(role);
    navigate(getDashboardPath(role), { replace: true });
  };

  return (
    <div className="min-h-screen bg-slate-50">
      <div className="mx-auto flex min-h-screen max-w-6xl flex-col justify-center px-4 py-10 sm:px-6 lg:flex-row lg:items-center lg:gap-16">
        {/* Left Brand Column */}
        <div className="mb-8 flex-1 lg:mb-0">
          <div className="inline-flex items-center gap-2.5 rounded-full border border-tomato-200 bg-tomato-50 px-3 py-1 text-xs font-medium text-tomato-700">
            <Flame className="h-3.5 w-3.5" />
            Tomato Live Operations Console
          </div>
          <h1 className="mt-5 text-3xl font-bold tracking-tight text-slate-900 sm:text-4xl">
            Real-time food delivery &amp; rider dispatch.
          </h1>
          <p className="mt-3 max-w-lg text-sm leading-relaxed text-slate-600">
            Connect directly to the Spring Boot backend with JWT role-based authentication, live
            Server-Sent Events tracking, Redis GEO rider telemetry, and grounded AI support — or
            explore every role instantly using clearly marked Demo Mode mock data.
          </p>

          <div className="mt-7 rounded-xl border border-slate-200 bg-white p-4">
            <div className="flex items-center justify-between gap-2">
              <div>
                <p className="text-xs font-semibold uppercase tracking-wider text-slate-500">
                  Interactive Demo Mode
                </p>
                <p className="mt-0.5 text-xs text-slate-500">
                  Explore all 4 role dashboards with simulated live map movement (no backend required).
                </p>
              </div>
              <span className="shrink-0 whitespace-nowrap rounded-full border border-amber-200 bg-amber-50 px-2.5 py-0.5 text-[10px] font-semibold uppercase tracking-wide text-amber-800">
                Mock Data
              </span>
            </div>
            <div className="mt-3.5 grid grid-cols-1 gap-2 sm:grid-cols-2">
              {DEMO_ROLES.map(({ role, label, desc, icon: Icon }) => (
                <button
                  key={role}
                  type="button"
                  onClick={() => handleDemo(role)}
                  className="group flex items-center gap-3 rounded-lg border border-slate-200 bg-slate-50/70 px-3 py-2.5 text-left transition-colors hover:border-tomato-200 hover:bg-tomato-50/60"
                >
                  <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-white text-tomato-600 shadow-sm ring-1 ring-slate-200/80">
                    <Icon className="h-4 w-4" />
                  </span>
                  <div className="min-w-0 flex-1">
                    <p className="text-xs font-semibold text-slate-900">{label} Demo</p>
                    <p className="truncate text-[11px] text-slate-500">{desc}</p>
                  </div>
                  <ArrowRight className="h-3.5 w-3.5 text-slate-300 transition-colors group-hover:text-tomato-600" />
                </button>
              ))}
            </div>
          </div>

          <p className="mt-4 text-[11px] text-slate-400">
            Live API target:{' '}
            <code className="rounded bg-slate-100 px-1.5 py-0.5 text-slate-600">
              {API_BASE_URL || '/api (Vite dev proxy)'}
            </code>
          </p>
        </div>

        {/* Right Auth Card */}
        <div className="w-full max-w-md">
          <div className="rounded-2xl border border-slate-200 bg-white p-6 shadow-sm sm:p-7">
            <div className="mb-5 grid grid-cols-2 gap-1 rounded-lg bg-slate-100 p-1">
              <button
                type="button"
                onClick={() => {
                  setTab('login');
                  setError(null);
                }}
                className={cn(
                  'rounded-md py-1.5 text-xs font-semibold transition-colors',
                  tab === 'login' ? 'bg-white text-slate-900 shadow-sm' : 'text-slate-500 hover:text-slate-700'
                )}
              >
                Sign In
              </button>
              <button
                type="button"
                onClick={() => {
                  setTab('register');
                  setError(null);
                }}
                className={cn(
                  'rounded-md py-1.5 text-xs font-semibold transition-colors',
                  tab === 'register' ? 'bg-white text-slate-900 shadow-sm' : 'text-slate-500 hover:text-slate-700'
                )}
              >
                Create Account
              </button>
            </div>

            {error && (
              <Alert tone="error" className="mb-4">
                {error}
              </Alert>
            )}

            {tab === 'login' ? (
              <form onSubmit={handleLogin} className="space-y-4">
                <Field label="Email address">
                  <Input
                    id="login-email"
                    name="email"
                    type="email"
                    autoComplete="email"
                    required
                    value={email}
                    onChange={(e) => setEmail(e.target.value)}
                    placeholder="you@example.com"
                  />
                </Field>
                <Field label="Password">
                  <Input
                    id="login-password"
                    name="password"
                    type="password"
                    autoComplete="current-password"
                    required
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                    placeholder="Enter your password"
                  />
                </Field>
                <Button type="submit" className="w-full" loading={loading}>
                  Sign in to Tomato Live
                </Button>
                <p className="text-center text-[11px] leading-relaxed text-slate-500">
                  Redirects automatically based on the role inside your verified JWT
                  (CUSTOMER, RESTAURANT, RIDER, or ADMIN). Tokens are kept in{' '}
                  <code>sessionStorage</code> only.
                </p>
              </form>
            ) : (
              <form onSubmit={handleRegister} className="space-y-3.5">
                <Field label="Full name">
                  <Input
                    required
                    minLength={2}
                    maxLength={120}
                    value={regName}
                    onChange={(e) => setRegName(e.target.value)}
                    placeholder="Aarav Kulkarni"
                  />
                </Field>
                <Field label="Email address">
                  <Input
                    type="email"
                    required
                    value={regEmail}
                    onChange={(e) => setRegEmail(e.target.value)}
                    placeholder="customer@example.com"
                  />
                </Field>
                <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
                  <Field label="Phone">
                    <Input
                      required
                      value={regPhone}
                      onChange={(e) => setRegPhone(e.target.value)}
                      placeholder="9876543210"
                    />
                  </Field>
                  <Field label="Account role">
                    <Select
                      value={regRole}
                      onChange={(e) => setRegRole(e.target.value as Exclude<Role, 'ADMIN'>)}
                    >
                      <option value="CUSTOMER">Customer</option>
                      <option value="RESTAURANT">Restaurant</option>
                      <option value="RIDER">Rider</option>
                    </Select>
                  </Field>
                </div>
                <Field
                  label="Password"
                  hint="Must satisfy backend strength policy (e.g. 8+ chars with upper, lower, digit)."
                >
                  <Input
                    type="password"
                    required
                    minLength={8}
                    value={regPassword}
                    onChange={(e) => setRegPassword(e.target.value)}
                    placeholder="StrongPassword123"
                  />
                </Field>

                {regRole === 'RESTAURANT' && (
                  <div className="space-y-3 rounded-lg border border-slate-100 bg-slate-50 p-3">
                    <Field label="Restaurant name">
                      <Input
                        value={restaurantName}
                        onChange={(e) => setRestaurantName(e.target.value)}
                        placeholder="Spice Craft Kitchen"
                      />
                    </Field>
                    <Field label="Address">
                      <Input
                        value={restaurantAddress}
                        onChange={(e) => setRestaurantAddress(e.target.value)}
                        placeholder="123 MG Road"
                      />
                    </Field>
                    <div className="grid grid-cols-2 gap-2.5">
                      <Field label="Latitude">
                        <Input
                          type="number"
                          step="any"
                          min={-90}
                          max={90}
                          value={latitude}
                          onChange={(e) => setLatitude(e.target.value)}
                        />
                      </Field>
                      <Field label="Longitude">
                        <Input
                          type="number"
                          step="any"
                          min={-180}
                          max={180}
                          value={longitude}
                          onChange={(e) => setLongitude(e.target.value)}
                        />
                      </Field>
                    </div>
                  </div>
                )}

                {regRole === 'RIDER' && (
                  <Field label="Order capacity" hint="Max concurrent orders (1–50)">
                    <Input
                      type="number"
                      min={1}
                      max={50}
                      value={capacity}
                      onChange={(e) => setCapacity(e.target.value)}
                    />
                  </Field>
                )}

                <Button type="submit" className="w-full" loading={loading}>
                  Create {regRole.toLowerCase()} account
                </Button>
                <p className="text-center text-[11px] text-slate-500">
                  ADMIN accounts cannot be created via public registration.
                </p>
              </form>
            )}
          </div>
        </div>
      </div>
    </div>
  );
}
