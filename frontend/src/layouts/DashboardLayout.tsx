import { useState, type ReactNode } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import {
  Bike,
  ChefHat,
  Flame,
  LogOut,
  Menu,
  ShieldCheck,
  ShoppingBag,
  X,
  RotateCcw,
} from 'lucide-react';
import { useAuth } from '../context/AuthContext';
import { resetDemoState } from '../services/demoStore';
import type { Role } from '../types/api';
import { cn } from '../utils/cn';
import { getDashboardPath } from '../utils/orderRules';
import { Badge } from '../components/Badge';
import { useToast } from '../context/ToastContext';

const ROLE_META: Record<Role, { label: string; icon: typeof ShoppingBag }> = {
  CUSTOMER: { label: 'Customer', icon: ShoppingBag },
  RESTAURANT: { label: 'Restaurant', icon: ChefHat },
  RIDER: { label: 'Rider', icon: Bike },
  ADMIN: { label: 'Admin', icon: ShieldCheck },
};

export interface NavItem {
  id: string;
  label: string;
  icon: ReactNode;
}

export function DashboardLayout({
  title,
  subtitle,
  navItems,
  activeSection,
  onSelectSection,
  headerAction,
  children,
}: {
  title: string;
  subtitle?: string;
  navItems: NavItem[];
  activeSection?: string;
  onSelectSection?: (id: string) => void;
  headerAction?: ReactNode;
  children: ReactNode;
}) {
  const { user, isDemo, logout, switchDemoRole } = useAuth();
  const navigate = useNavigate();
  const { showToast } = useToast();
  const [sidebarOpen, setSidebarOpen] = useState(false);

  const handleLogout = () => {
    logout();
    navigate('/login');
  };

  const handleSwitchDemoRole = (role: Role) => {
    switchDemoRole(role);
    navigate(getDashboardPath(role));
    setSidebarOpen(false);
  };

  const handleResetDemo = () => {
    resetDemoState();
    showToast('Demo data reset to initial snapshot.', 'info');
  };

  const roleMeta = user ? ROLE_META[user.role] : ROLE_META.CUSTOMER;
  const RoleIcon = roleMeta.icon;

  return (
    <div className="flex min-h-screen bg-slate-50 text-slate-900">
      {/* Mobile overlay */}
      {sidebarOpen && (
        <div
          className="fixed inset-0 z-30 bg-slate-900/30 lg:hidden"
          onClick={() => setSidebarOpen(false)}
          aria-hidden="true"
        />
      )}

      {/* Sidebar */}
      <aside
        className={cn(
          'fixed inset-y-0 left-0 z-40 flex w-64 flex-col border-r border-slate-200 bg-white transition-transform lg:static lg:translate-x-0',
          sidebarOpen ? 'translate-x-0' : '-translate-x-full'
        )}
      >
        <div className="flex h-16 items-center justify-between border-b border-slate-100 px-5">
          <Link to={user ? getDashboardPath(user.role) : '/login'} className="flex items-center gap-2.5">
            <span className="flex h-8 w-8 items-center justify-center rounded-lg bg-tomato-500 text-white">
              <Flame className="h-4.5 w-4.5" />
            </span>
            <div className="leading-tight">
              <p className="text-sm font-bold tracking-tight text-slate-900">Tomato Live</p>
              <p className="text-[10px] font-medium uppercase tracking-wider text-slate-400">
                Delivery Platform
              </p>
            </div>
          </Link>
          <button
            type="button"
            onClick={() => setSidebarOpen(false)}
            className="rounded-md p-1 text-slate-400 hover:bg-slate-100 hover:text-slate-600 lg:hidden"
            aria-label="Close sidebar"
          >
            <X className="h-5 w-5" />
          </button>
        </div>

        <nav className="flex-1 space-y-1 overflow-y-auto px-3 py-4">
          <p className="px-2.5 pb-1.5 text-[10px] font-semibold uppercase tracking-wider text-slate-400">
            {roleMeta.label} Workspace
          </p>
          {navItems.map((item) => {
            const active = activeSection === item.id;
            return (
              <button
                key={item.id}
                type="button"
                onClick={() => {
                  onSelectSection?.(item.id);
                  setSidebarOpen(false);
                }}
                className={cn(
                  'flex w-full items-center gap-2.5 rounded-lg px-2.5 py-2 text-left text-sm font-medium transition-colors',
                  active
                    ? 'bg-tomato-50 text-tomato-700'
                    : 'text-slate-600 hover:bg-slate-100 hover:text-slate-900'
                )}
              >
                <span className={cn('shrink-0', active ? 'text-tomato-600' : 'text-slate-400')}>
                  {item.icon}
                </span>
                {item.label}
              </button>
            );
          })}

          {isDemo && (
            <div className="pt-5">
              <p className="px-2.5 pb-1.5 text-[10px] font-semibold uppercase tracking-wider text-slate-400">
                Demo Role Switcher
              </p>
              <div className="space-y-1">
                {(['CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN'] as Role[]).map((r) => {
                  const Icon = ROLE_META[r].icon;
                  const active = user?.role === r;
                  return (
                    <button
                      key={r}
                      type="button"
                      onClick={() => handleSwitchDemoRole(r)}
                      className={cn(
                        'flex w-full items-center gap-2.5 rounded-lg px-2.5 py-1.5 text-left text-xs font-medium transition-colors',
                        active
                          ? 'bg-slate-900 text-white'
                          : 'text-slate-600 hover:bg-slate-100 hover:text-slate-900'
                      )}
                    >
                      <Icon className="h-3.5 w-3.5" />
                      {ROLE_META[r].label}
                    </button>
                  );
                })}
              </div>
              <button
                type="button"
                onClick={handleResetDemo}
                className="mt-2 flex w-full items-center gap-2 rounded-lg border border-slate-200 px-2.5 py-1.5 text-xs font-medium text-slate-600 hover:bg-slate-50"
              >
                <RotateCcw className="h-3.5 w-3.5" />
                Reset Demo Data
              </button>
            </div>
          )}
        </nav>

        <div className="border-t border-slate-100 p-3">
          <div className="mb-2 flex items-center gap-2.5 rounded-lg bg-slate-50 px-2.5 py-2">
            <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full bg-tomato-100 text-tomato-700">
              <RoleIcon className="h-4 w-4" />
            </span>
            <div className="min-w-0 flex-1">
              <p className="truncate text-xs font-semibold text-slate-900">{user?.name ?? 'User'}</p>
              <p className="truncate text-[11px] text-slate-500">{user?.email}</p>
            </div>
          </div>
          <button
            type="button"
            onClick={handleLogout}
            className="flex w-full items-center justify-center gap-2 rounded-lg border border-slate-200 bg-white px-3 py-1.5 text-xs font-medium text-slate-700 hover:bg-slate-50"
          >
            <LogOut className="h-3.5 w-3.5" />
            {isDemo ? 'Exit Demo' : 'Sign Out'}
          </button>
        </div>
      </aside>

      {/* Main Column */}
      <div className="flex min-w-0 flex-1 flex-col">
        {isDemo && (
          <div className="flex flex-wrap items-center justify-center gap-2 border-b border-amber-200 bg-amber-50 px-4 py-1.5 text-center text-[11px] font-medium text-amber-900">
            <span>
              <strong>DEMO MODE</strong> — displaying simulated mock data (no backend requests made).
            </span>
            <button
              type="button"
              onClick={handleLogout}
              className="underline decoration-amber-600/60 underline-offset-2 hover:text-amber-950"
            >
              Switch to Live API
            </button>
          </div>
        )}

        <header className="sticky top-0 z-20 flex min-h-16 flex-wrap items-center justify-between gap-2 border-b border-slate-200 bg-white/95 px-4 py-2 backdrop-blur sm:flex-nowrap sm:gap-4 sm:px-6 sm:py-0">
          <div className="flex min-w-0 items-center gap-2.5 sm:gap-3">
            <button
              type="button"
              onClick={() => setSidebarOpen(true)}
              className="rounded-lg border border-slate-200 p-1.5 text-slate-600 hover:bg-slate-50 lg:hidden"
              aria-label="Open menu"
            >
              <Menu className="h-5 w-5" />
            </button>
            <div className="min-w-0">
              <div className="flex items-center gap-2">
                <h1 className="truncate text-sm font-semibold text-slate-900 sm:text-base">{title}</h1>
                <Badge tone={isDemo ? 'amber' : 'emerald'} className="shrink-0">
                  {isDemo ? 'Mock Data' : 'Live API'}
                </Badge>
              </div>
              {subtitle && <p className="truncate text-[11px] text-slate-500 sm:text-xs">{subtitle}</p>}
            </div>
          </div>
          {headerAction && <div className="shrink-0">{headerAction}</div>}
        </header>

        <main className="mx-auto w-full max-w-7xl flex-1 p-4 sm:p-6">{children}</main>
      </div>
    </div>
  );
}
