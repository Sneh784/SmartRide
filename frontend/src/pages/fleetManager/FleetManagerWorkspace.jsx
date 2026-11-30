import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Activity, BadgeCheck, CalendarDays, CarFront, CheckCircle2, CircleAlert, ClipboardList, Clock3, CreditCard, Download, Eye, FileText, LoaderCircle, Mail, MapPin, Phone, Plus, RefreshCw, Search, UserRound, UserRoundCheck, UserRoundMinus, X, XCircle } from 'lucide-react';
import { Link, useLocation } from 'react-router-dom';
import { fleetManagerApi } from '../../api/fleetManagerApi';
import useVisibleRefresh from '../../hooks/useVisibleRefresh';
import { useAuth } from '../../context/AuthContext';
import './bookingRequests.css';

const read = (row, key) => row?.[key] ?? row?.[key.replace(/[A-Z]/g, (letter) => `_${letter.toLowerCase()}`)];
const bookingAssignmentStatus = (row) => {
  const status = read(row, 'driver_assignment_status') || 'NOT_ASSIGNED';
  return status === 'PENDING_DRIVER_RESPONSE' ? 'REQUESTED' : status;
};
const cash = (value) => new Intl.NumberFormat(undefined, { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(Number(value) || 0);
const when = (value) => value ? new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(value)) : '—';
const input = 'w-full rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm outline-none focus:border-[#FF6B00] focus:ring-2 focus:ring-orange-100';
const localInputTime = (offsetHours = 1) => {
  const date = new Date(Date.now() + offsetHours * 60 * 60 * 1000);
  return new Date(date.getTime() - date.getTimezoneOffset() * 60000).toISOString().slice(0, 16);
};
const requestErrorMessage = (error, fallback) => {
  const response = error?.response;
  const data = response?.data;
  const message = (typeof data === 'string' ? data : data?.detail || data?.message || data?.error)
    || error?.message || fallback;
  const method = error?.config?.method?.toUpperCase();
  const url = error?.config?.url;
  const request = [method, url].filter(Boolean).join(' ');
  const status = response ? `HTTP ${response.status}${response.statusText ? ` ${response.statusText}` : ''}` : 'Network error';
  return [status, request, message].filter(Boolean).join(' · ');
};

function useRemote(load, deps = []) {
  const [data, setData] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [version, setVersion] = useState(0);
  const reload = useCallback(() => setVersion((current) => current + 1), []);
  useEffect(() => {
    let active = true;
    setLoading(true);
    setError('');
    load().then((result) => { if (active) setData(result); })
      .catch((requestError) => {
        if (active) setError(requestErrorMessage(requestError, 'Could not load fleet records.'));
      }).finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  // The caller supplies dependency values matching the loader's captured state.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [...deps, version]);
  return { data, loading, error, reload, setError };
}

function Banner({ error, message, onRetry }) {
  return <>
    {error && <div role="alert" className="mb-4 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-red-200 bg-red-50 p-3 text-sm text-red-700"><span className="flex items-center gap-2"><CircleAlert size={17} />{error}</span>{onRetry && <button type="button" onClick={onRetry} className="font-bold underline">Retry</button>}</div>}
    {message && <p role="status" className="mb-4 rounded-xl bg-emerald-50 p-3 text-sm font-semibold text-emerald-800">{message}</p>}
  </>;
}

function Loading() {
  return <div className="flex min-h-40 items-center justify-center gap-2 text-sm text-slate-500"><LoaderCircle size={18} className="animate-spin" />Loading fleet data…</div>;
}

function Heading({ title, description, children }) {
  return <header className="mb-6 flex flex-col justify-between gap-3 sm:flex-row sm:items-end">
    <div><p className="text-xs font-bold uppercase tracking-[.16em] text-[#D95400]">Fleet operations</p><h1 className="mt-1 text-2xl font-extrabold text-slate-900">{title}</h1>{description && <p className="mt-2 text-sm text-slate-500">{description}</p>}</div>
    {children}
  </header>;
}

function Status({ value }) {
  const status = String(value || 'UNKNOWN').replaceAll('_', ' ');
  const tone = /AVAILABLE|APPROVED|COMPLETED|RESOLVED|DRIVER ACCEPTED/i.test(status) ? 'bg-emerald-50 text-emerald-700'
    : /INACTIVE|CANCELLED|REJECTED|CRITICAL/i.test(status) ? 'bg-red-50 text-red-700'
      : /PENDING|REQUIRED|SCHEDULED|OPEN|HIGH|ASSIGNED|ON RENT|UNDER MAINTENANCE|IN PROGRESS/i.test(status) ? 'bg-amber-50 text-amber-800'
        : 'bg-slate-100 text-slate-600';
  return <span className={`whitespace-nowrap rounded-full px-2.5 py-1 text-xs font-bold ${tone}`}>{status}</span>;
}

function DataTable({ rows, columns, actions, renderCell, empty = 'No approved records are currently available.' }) {
  if (!rows?.length) return <div className="rounded-2xl border border-dashed border-slate-300 bg-white p-12 text-center text-sm text-slate-500">{empty}</div>;
  return <div className="overflow-x-auto rounded-2xl border border-slate-200 bg-white shadow-sm">
    <table className="w-full min-w-[760px] text-left text-sm">
      <thead className="bg-slate-50 text-xs uppercase tracking-wide text-slate-500"><tr>{columns.map(([key, label]) => <th key={key} className="px-4 py-3 font-bold">{label}</th>)}{actions && <th className="px-4 py-3 font-bold">Actions</th>}</tr></thead>
      <tbody className="divide-y divide-slate-100">{rows.map((row, index) => <tr key={read(row, 'id') ?? read(row, 'bookingId') ?? index} className="align-top hover:bg-slate-50/70">
        {columns.map(([key]) => {
          const value = read(row, key);
          const customCell = renderCell?.(row, key, value);
          const cell = customCell ?? (key === 'status' || key === 'operational_status' || key === 'availability' || key.endsWith('status')
            ? <Status value={value} />
            : key.toLowerCase().includes('date') || key.endsWith('at') || key === 'created_at'
              ? when(value)
              : ['estimated_cost', 'actual_cost', 'amount', 'daily_rate', 'hourly_rate', 'security_deposit'].includes(key)
                ? (value == null ? '—' : cash(value))
                : String(value ?? '—'));
          return <td key={key} className="px-4 py-3 text-slate-700">{cell}</td>;
        })}
        {actions && <td className="px-4 py-3">{actions(row)}</td>}
      </tr>)}</tbody>
    </table>
  </div>;
}

function PagedTable({ rows, ...props }) {
  const [page, setPage] = useState(0);
  const pageCount = Math.max(1, Math.ceil(rows.length / 15));
  const current = Math.min(page, pageCount - 1);
  return <>
    <DataTable rows={rows.slice(current * 15, (current + 1) * 15)} {...props} />
    {pageCount > 1 && <nav aria-label="Table pagination" className="mt-3 flex items-center justify-end gap-4 text-sm">
      <button type="button" disabled={current === 0} onClick={() => setPage(current - 1)} className="disabled:opacity-50">Previous</button>
      <span>Page {current + 1} of {pageCount}</span>
      <button type="button" disabled={current === pageCount - 1} onClick={() => setPage(current + 1)} className="disabled:opacity-50">Next</button>
    </nav>}
  </>;
}

function BookingBadge({ value, kind = 'status' }) {
  const normalized = String(value || 'UNKNOWN').toUpperCase();
  const label = normalized.replaceAll('_', ' ');
  const colors = kind === 'payment'
    ? normalized === 'PAID' ? 'bg-emerald-50 text-emerald-700 ring-emerald-200'
      : normalized.includes('PENDING') ? 'bg-orange-50 text-orange-800 ring-orange-200'
        : 'bg-red-50 text-red-700 ring-red-200'
    : kind === 'upload'
      ? normalized === 'UPLOADED' ? 'bg-emerald-50 text-emerald-700 ring-emerald-200'
        : 'bg-slate-100 text-slate-600 ring-slate-200'
    : kind === 'type'
      ? normalized === 'WITH_DRIVER' ? 'bg-blue-50 text-blue-700 ring-blue-200'
        : 'bg-violet-50 text-violet-700 ring-violet-200'
      : normalized === 'PENDING' ? 'bg-orange-50 text-orange-800 ring-orange-200'
        : normalized === 'CONFIRMED' ? 'bg-blue-50 text-blue-700 ring-blue-200'
          : ['ACTIVE', 'IN_PROGRESS', 'COMPLETED'].includes(normalized) ? 'bg-emerald-50 text-emerald-700 ring-emerald-200'
            : normalized === 'REJECTED' ? 'bg-red-50 text-red-700 ring-red-200'
              : 'bg-slate-100 text-slate-700 ring-slate-200';
  return <span className={`inline-block max-w-full whitespace-normal rounded-xl px-2 py-1 text-[10px] font-bold leading-tight [overflow-wrap:anywhere] ring-1 ring-inset ${colors}`}>{label}</span>;
}

const bookingActionTones = {
  neutral: 'border-slate-200 bg-white text-[#172033] hover:border-slate-300 hover:bg-slate-50',
  document: 'border-transparent bg-blue-700 text-white hover:bg-blue-800',
  confirm: 'border-transparent bg-emerald-700 text-white hover:bg-emerald-800',
  reject: 'border-transparent bg-red-700 text-white hover:bg-red-800',
  assign: 'border-transparent bg-[#B54700] text-white hover:bg-[#963B00]',
  cancel: 'border-red-200 bg-red-50 text-red-800 hover:bg-red-100',
};

function BookingAction({ icon: Icon, tone = 'neutral', children, ...props }) {
  return <button type="button" {...props}
    className={`inline-flex min-h-9 min-w-0 items-center justify-start gap-1.5 rounded-lg border px-2.5 py-1.5 text-left text-xs font-semibold leading-tight transition-colors focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#FF6B00] disabled:cursor-not-allowed disabled:opacity-50 ${bookingActionTones[tone]}`}>
    {Icon && <Icon size={15} className="shrink-0" aria-hidden="true" />}
    <span>{children}</span>
  </button>;
}

function BookingDialog({ title, onClose, saving, wide, children }) {
  const dialogRef = useRef(null);
  useEffect(() => {
    const dialog = dialogRef.current;
    dialog.showModal();
    return () => dialog.close();
  }, []);
  return <dialog ref={dialogRef} aria-label={title} onCancel={(event) => {
    event.preventDefault();
    if (!saving) onClose();
  }} className={`booking-dialog rounded-2xl bg-white p-0 text-[#172033] shadow-2xl backdrop:bg-slate-950/60 ${wide ? 'max-w-5xl' : 'max-w-lg'}`}>
    <header className="flex items-start justify-between gap-3 border-b border-slate-200 px-4 py-4 sm:px-6">
      <h3 className="min-w-0 break-words text-lg font-extrabold">{title}</h3>
      <BookingAction icon={X} onClick={onClose} disabled={saving}>Close</BookingAction>
    </header>
    <div className="p-4 sm:p-6">{children}</div>
  </dialog>;
}

function BookingRequestsTable({ rows, renderCell, actions, empty }) {
  const [page, setPage] = useState(0);
  const pageSize = 10;
  const pageCount = Math.max(1, Math.ceil(rows.length / pageSize));
  const currentPage = Math.min(page, pageCount - 1);
  const visibleRows = rows.slice(currentPage * pageSize, (currentPage + 1) * pageSize);
  const columns = [
    ['id', 'Booking ID', '7%'],
    ['customer', 'Customer', '12%'],
    ['vehicle_name', 'Vehicle', '13%'],
    ['pickup_date', 'Rental Period', '15%'],
    ['amount', 'Amount', '8%'],
    ['payment_status', 'Payment', '9%'],
    ['booking_status', 'Booking Status', '9%'],
    ['booking_type', 'Booking Type', '9%'],
  ];
  return <div className="booking-results min-w-0 rounded-2xl border border-slate-200 bg-white shadow-sm">
      <table className="booking-table w-full table-fixed text-left text-sm">
        <colgroup>{columns.map(([key, , width]) => <col key={key} style={{ width }} />)}<col /></colgroup>
        <thead className="bg-slate-50 text-[10px] uppercase tracking-wide text-slate-600">
          <tr>{columns.map(([key, label]) => <th scope="col" key={key} className="px-2 py-3 font-bold">{label}</th>)}<th scope="col" className="px-2 py-3 font-bold">Actions</th></tr>
        </thead>
        <tbody className="divide-y divide-slate-100">
          {visibleRows.length ? visibleRows.map((row) => <tr key={read(row, 'id')} className="align-middle transition-colors hover:bg-orange-50/40">
            {columns.map(([key]) => <td key={key} className="px-2 py-3 text-slate-700 [overflow-wrap:anywhere]">{renderCell(row, key, read(row, key))}</td>)}
            <td className="px-2 py-3">{actions(row)}</td>
          </tr>) : <tr><td colSpan={columns.length + 1} className="px-4 py-14 text-center text-sm text-slate-500">{empty}</td></tr>}
        </tbody>
      </table>
    <div className="booking-cards space-y-3 p-3">
      {visibleRows.length ? visibleRows.map((row) => <article key={read(row, 'id')} className="rounded-xl border border-slate-200 p-3">
        <dl className="grid grid-cols-2 gap-x-4 gap-y-3">
          {columns.map(([key, label]) => <div key={key} className="min-w-0">
            <dt className="mb-1 text-[10px] font-bold uppercase tracking-wide text-slate-500">{label}</dt>
            <dd className="text-sm [overflow-wrap:anywhere]">{renderCell(row, key, read(row, key))}</dd>
          </div>)}
        </dl>
        <div className="mt-3 border-t border-slate-100 pt-3">{actions(row)}</div>
      </article>) : <p className="px-3 py-8 text-center text-sm text-slate-500">{empty}</p>}
    </div>
    <div className="flex flex-wrap items-center justify-between gap-3 border-t border-slate-100 px-4 py-3 text-xs text-slate-500">
      <span>{rows.length ? `Showing ${currentPage * pageSize + 1}–${Math.min((currentPage + 1) * pageSize, rows.length)} of ${rows.length} bookings` : 'No bookings to display'}</span>
      <nav aria-label="Booking table pages" className="flex flex-wrap items-center gap-2">
        <button type="button" disabled={currentPage === 0} onClick={() => setPage(currentPage - 1)} className="rounded-lg border border-slate-200 px-3 py-1.5 font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-40">Previous</button>
        <span className="px-2 font-semibold text-slate-700">Page {currentPage + 1} of {pageCount}</span>
        <button type="button" disabled={currentPage + 1 >= pageCount} onClick={() => setPage(currentPage + 1)} className="rounded-lg border border-slate-200 px-3 py-1.5 font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-40">Next</button>
      </nav>
    </div>
  </div>;
}

function BookingVehiclePhoto({ vehicleId, alt }) {
  const [loadedPhoto, setLoadedPhoto] = useState(null);
  useEffect(() => {
    let active = true;
    let objectUrl = '';
    if (vehicleId) {
      fleetManagerApi.vehicleMedia(vehicleId).then(({ data: media }) => {
        const image = Array.isArray(media) ? media.find((item) => read(item, 'media_type') === 'PHOTO') : null;
        if (!image) return null;
        return fleetManagerApi.vehicleMediaFile(vehicleId, read(image, 'id'));
      }).then((response) => {
        if (!active || !response?.data) return;
        objectUrl = URL.createObjectURL(response.data);
        setLoadedPhoto({ vehicleId, url: objectUrl });
      }).catch(() => {
        if (active) setLoadedPhoto(null);
      });
    }
    return () => {
      active = false;
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [vehicleId]);
  const photo = loadedPhoto && loadedPhoto.vehicleId === vehicleId ? loadedPhoto.url : '';
  return photo
    ? <img src={photo} alt={alt} className="h-36 w-full rounded-xl object-cover" />
    : <div className="grid h-36 w-full place-items-center rounded-xl bg-slate-100 text-slate-400" aria-label="Vehicle photo unavailable"><CarFront size={38} /></div>;
}

function DetailSection({ title, icon: Icon, children, className = '' }) {
  return <section className={`rounded-2xl border border-slate-200 bg-white p-4 sm:p-5 ${className}`}>
    <h4 className="mb-4 flex items-center gap-2 text-sm font-extrabold text-[#172033]"><span className="grid size-8 place-items-center rounded-lg bg-orange-50 text-[#D95400]"><Icon size={16} /></span>{title}</h4>
    {children}
  </section>;
}

function DetailField({ label, value, icon: Icon }) {
  return <div className="min-w-0">
    <dt className="flex items-center gap-1.5 text-[11px] font-bold uppercase tracking-wide text-slate-400">{Icon && <Icon size={13} />}{label}</dt>
    <dd className="mt-1 break-words text-sm font-semibold text-slate-800">{value ?? '—'}</dd>
  </div>;
}

function rentalDuration(start, end) {
  if (!start || !end) return '—';
  const startTime = new Date(start).getTime();
  const endTime = new Date(end).getTime();
  if (!Number.isFinite(startTime) || !Number.isFinite(endTime) || endTime <= startTime) return '—';
  const minutes = Math.ceil((endTime - startTime) / 60_000);
  const days = Math.floor(minutes / 1_440);
  const hours = Math.floor((minutes % 1_440) / 60);
  const remainingMinutes = minutes % 60;
  const parts = [];
  if (days) parts.push(`${days} ${days === 1 ? 'day' : 'days'}`);
  if (hours) parts.push(`${hours} ${hours === 1 ? 'hour' : 'hours'}`);
  if (remainingMinutes || parts.length === 0) parts.push(`${remainingMinutes} ${remainingMinutes === 1 ? 'minute' : 'minutes'}`);
  return parts.join(' ');
}

function ServerPagination({ page, totalPages, totalElements, size, onPageChange }) {
  if (!totalElements) return null;
  const pages = Math.max(totalPages, 1);
  return <nav aria-label="Vehicle pagination" className="mt-3 flex flex-wrap items-center justify-between gap-3 text-sm text-slate-600">
    <span>Showing {page * size + 1}–{Math.min((page + 1) * size, totalElements)} of {totalElements} vehicles</span>
    <div className="flex items-center gap-4">
      <button type="button" disabled={page === 0} onClick={() => onPageChange(page - 1)} className="font-semibold disabled:opacity-50">Previous</button>
      <span>Page {page + 1} of {pages}</span>
      <button type="button" disabled={page + 1 >= pages} onClick={() => onPageChange(page + 1)} className="font-semibold disabled:opacity-50">Next</button>
    </div>
  </nav>;
}

function useAction(reload) {
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const [message, setMessage] = useState('');
  const run = async (action, successMessage) => {
    setSaving(true);
    setError('');
    setMessage('');
    try {
      await action();
      setMessage(successMessage);
      reload?.();
      window.dispatchEvent(new Event('fleet-manager:dashboard-refresh'));
      return true;
    } catch (requestError) {
      setError(requestErrorMessage(requestError, 'Could not save this change.'));
      return false;
    } finally {
      setSaving(false);
    }
  };
  return { saving, error, message, setError, run };
}

function DriverPhoto({ driver, driverId: providedDriverId, photoUrl, name, className = '' }) {
  const [src, setSrc] = useState('');
  const driverId = providedDriverId ?? read(driver, 'id');
  const hasPhoto = Boolean(photoUrl ?? read(driver, 'profile_photo_url') ?? read(driver, 'profile_photo_available'));
  useEffect(() => {
    let active = true;
    let objectUrl = '';
    setSrc('');
    if (driverId && hasPhoto) {
      fleetManagerApi.driverDocument(driverId, 'PHOTO')
        .then(({ data }) => {
          if (!active) return;
          objectUrl = URL.createObjectURL(data);
          setSrc(objectUrl);
        })
        .catch(() => { if (active) setSrc(''); });
    }
    return () => {
      active = false;
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [driverId, hasPhoto]);
  return src
    ? <img src={src} alt={`${name || read(driver, 'full_name') || read(driver, 'name') || 'Driver'} profile`} className={className} />
    : <span aria-label="Profile photo unavailable" className={`flex items-center justify-center bg-slate-100 text-slate-400 ${className}`}><UserRound size={22} /></span>;
}

function Bars({ title, rows = [], labelKey, valueKey, format = (value) => value }) {
  const maximum = Math.max(1, ...rows.map((row) => Number(row[valueKey]) || 0));
  return <section className="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm">
    <h2 className="mb-4 font-bold">{title}</h2>
    {rows.length ? <ul className="space-y-3">{rows.map((row) => {
      const value = Number(row[valueKey]) || 0;
      return <li key={row[labelKey]}>
        <div className="flex justify-between gap-2 text-sm"><span>{String(row[labelKey]).replaceAll('_', ' ')}</span><strong>{format(value)}</strong></div>
        <div className="mt-1 h-2 rounded bg-orange-50"><div className="h-full rounded bg-[#FF6B00]" style={{ width: `${value / maximum * 100}%` }} /></div>
      </li>;
    })}</ul> : <p className="text-sm text-slate-500">No records for this period.</p>}
  </section>;
}

function Dashboard() {
  const { user } = useAuth();
  const { data, loading, error, reload } = useRemote(() => fleetManagerApi.dashboard().then((response) => response.data), []);
  useVisibleRefresh(reload);
  useEffect(() => {
    window.addEventListener('fleet-manager:dashboard-refresh', reload);
    return () => window.removeEventListener('fleet-manager:dashboard-refresh', reload);
  }, [reload]);
  if (loading && !data) return <Loading />;
  if (error || !data) return <>
    <Banner error={error || 'Dashboard data is unavailable.'} onRetry={reload} />
    <p className="rounded-xl border border-red-100 bg-red-50 p-4 text-sm text-red-800">Live dashboard data could not be loaded. Statistics and sections are hidden until the service responds.</p>
  </>;
  const stats = [
    ['Total fleet vehicles', 'total_vehicles', CarFront],
    ['Available vehicles', 'available_vehicles', CarFront],
    ['Confirmed bookings', 'confirmed_bookings', CalendarDays],
    ['Pending driver assignments', 'pending_driver_assignments', ClipboardList],
    ['Vehicles on rent', 'vehicles_on_rent', CalendarDays],
    ['Available drivers', 'available_drivers', Activity],
    ['Total drivers', 'total_drivers', ClipboardList],
  ];
  const monthly = data?.monthlyUtilization || [];
  const availability = data?.availabilityBreakdown || [];
  return <>
    <section className="mb-6 flex flex-col justify-between gap-4 rounded-2xl bg-[#172033] p-6 text-white sm:flex-row sm:items-center sm:p-8">
      <div><p className="text-xs font-bold uppercase tracking-[.18em] text-orange-300">Fleet Manager workspace</p><h1 className="mt-2 text-2xl font-black sm:text-3xl">Welcome back, {user?.name || 'Fleet Manager'}!</h1><p className="mt-2 max-w-2xl text-sm text-slate-300">Monitor rentals, manage vehicle assignments, and track fleet performance.</p></div>
      <div className="flex flex-wrap gap-2"><Link to="/fleet-manager/vehicle-assignments" className="rounded-xl bg-[#FF6B00] px-4 py-2.5 text-sm font-bold text-white hover:bg-[#E85D00]">Assign vehicle</Link><Link to="/fleet-manager/reports" className="rounded-xl border border-white/20 px-4 py-2.5 text-sm font-bold hover:bg-white/10">Generate report</Link></div>
    </section>
    <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">{stats.map(([label, key, Icon]) => {
      const value = read(data, key);
      const displayValue = value == null || !Number.isFinite(Number(value)) ? '—' : Number(value).toLocaleString();
      return <article key={key} className="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm"><span className="flex h-10 w-10 items-center justify-center rounded-xl bg-orange-50 text-[#B54700]"><Icon size={20} /></span><p className="mt-4 text-sm text-slate-500">{label}</p><p className="mt-1 text-2xl font-black text-slate-900">{displayValue}</p></article>;
    })}</div>
    <div className="mt-6 grid gap-5 xl:grid-cols-2">
      <section className="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm"><h2 className="font-bold">Monthly rental operations</h2>{monthly.length ? <div className="mt-5 flex h-44 items-end gap-3 overflow-x-auto border-b border-slate-100 pb-2">{monthly.map((item) => { const count = Number(read(item, 'rental_count')) || 0; const max = Math.max(...monthly.map((row) => Number(read(row, 'rental_count')) || 0), 1); return <div key={read(item, 'rental_month')} className="flex h-full min-w-12 flex-1 flex-col items-center justify-end"><span className="text-xs text-slate-500">{count}</span><div className="mt-1 w-full rounded-t bg-[#FF6B00]" style={{ height: `${Math.max(count ? 5 : 0, count / max * 75)}%` }} /><span className="mt-2 text-[10px] text-slate-400">{read(item, 'rental_month')}</span></div>; })}</div> : <p className="mt-5 rounded-xl bg-slate-50 p-8 text-center text-sm text-slate-500">No rental activity in the reporting period.</p>}</section>
      <section className="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm"><h2 className="font-bold">Vehicle availability</h2><div className="mt-4 space-y-3">{availability.length ? availability.map((row) => <div key={read(row, 'status')} className="flex items-center justify-between rounded-xl bg-slate-50 px-4 py-3"><Status value={read(row, 'status')} /><span className="font-extrabold">{Number(read(row, 'count')) || 0}</span></div>) : <p className="rounded-xl bg-slate-50 p-8 text-center text-sm text-slate-500">No vehicles are registered in the system.</p>}</div></section>
    </div>
    <div className="mt-6 grid gap-5 xl:grid-cols-2">
      <section className="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm"><h2 className="mb-3 font-bold">Recent assignments</h2><DataTable rows={data?.recentAssignments || []} columns={[[ 'booking_id', 'Booking' ], ['customer_name', 'Customer'], ['vehicle_name', 'Vehicle'], ['driver_name', 'Driver'], ['start_at', 'Start'], ['status', 'Status']]} empty="No assignments yet." /></section>
      <section className="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm"><h2 className="mb-3 font-bold">Active rentals</h2><DataTable rows={data?.activeRentals || []} columns={[[ 'booking_id', 'Booking' ], ['customer_name', 'Customer'], ['vehicle_name', 'Vehicle'], ['registration_number', 'Registration'], ['driver_name', 'Driver'], ['expected_return_date', 'Return']]} empty="No active rentals." /></section>
    </div>
    <div className="mt-6 grid gap-5 xl:grid-cols-2">
      <Bars title="Booking status" rows={data?.bookingStatus} labelKey="status" valueKey="count" />
      <section className="rounded-2xl border border-slate-200 bg-white p-5"><h2 className="mb-3 font-bold">Upcoming vehicle returns</h2>
        <DataTable rows={data?.upcomingVehicleReturns || []} columns={[[ 'booking_id', 'Booking' ], ['customer_name', 'Customer'], ['vehicle_name', 'Vehicle'], ['registration_number', 'Registration'], ['driver_name', 'Driver'], ['expected_return_date', 'Expected return']]} empty="No upcoming vehicle returns." />
      </section>
    </div>
    <section className="mt-6 rounded-2xl border border-slate-200 bg-white p-5 shadow-sm">
      <h2 className="mb-3 font-bold">Confirmed bookings</h2>
      <PagedTable rows={data?.confirmedBookings || []} columns={[
        ['booking_id', 'Booking'], ['customer_name', 'Customer'], ['customer_phone', 'Phone'],
        ['vehicle_name', 'Vehicle'], ['registration_number', 'Registration'], ['category', 'Category'],
        ['pickup_date', 'Pickup'], ['return_date', 'Return'], ['driver_name', 'Driver'], ['assignment_status', 'Assignment'],
      ]} empty="No confirmed bookings across the system." />
    </section>
    <p className="mt-5 rounded-xl border border-orange-100 bg-orange-50 p-4 text-sm text-orange-900">Approved, active vehicles and drivers are shared across authorized Fleet Managers. Admin approval remains required; Fleet Managers cannot change vendor pricing or approval decisions.</p>
  </>;
}

function BookingManagement() {
  const [tab, setTab] = useState('ALL');
  const [search, setSearch] = useState('');
  const [pickupFrom, setPickupFrom] = useState('');
  const [pickupTo, setPickupTo] = useState('');
  const [bookingTypeFilter, setBookingTypeFilter] = useState('');
  const [paymentStatusFilter, setPaymentStatusFilter] = useState('');
  const [selectedBookingId, setSelectedBookingId] = useState(null);
  const [documentsOnly, setDocumentsOnly] = useState(false);
  const [decisionTarget, setDecisionTarget] = useState(null);
  const [rejectionReason, setRejectionReason] = useState('');
  const [assignmentBookingId, setAssignmentBookingId] = useState(null);
  const [selectedDriverId, setSelectedDriverId] = useState('');
  const summaryBookings = useRemote(
    () => fleetManagerApi.bookingRequests({ status: 'ALL' }).then(({ data: bookings }) => bookings),
    [],
  );
  const { data, loading, error, reload } = useRemote(
    () => fleetManagerApi.bookingRequests({
      status: tab,
      search,
      pickupFrom: pickupFrom || undefined,
      pickupTo: pickupTo || undefined,
    }).then(({ data: bookings }) => bookings),
    [tab, search, pickupFrom, pickupTo],
  );
  const bookingDetails = useRemote(
    () => selectedBookingId == null ? Promise.resolve(null)
      : fleetManagerApi.bookingRequests({ bookingId: selectedBookingId }).then(({ data: bookings }) => ({
        bookingId: selectedBookingId,
        booking: bookings[0],
      })),
    [selectedBookingId],
  );
  const selectedBooking = bookingDetails.data?.bookingId === selectedBookingId ? bookingDetails.data.booking : null;
  const isWithoutDriverBooking = String(read(selectedBooking, 'booking_type') || '').toUpperCase() === 'WITHOUT_DRIVER';
  const customerDocuments = useRemote(
    () => selectedBookingId == null || !isWithoutDriverBooking
      ? Promise.resolve({ bookingId: selectedBookingId, items: [] })
      : fleetManagerApi.bookingCustomerDocuments(selectedBookingId).then(({ data: documents }) => {
        if (!Array.isArray(documents)) throw new Error('The server returned an invalid customer document list.');
        return { bookingId: selectedBookingId, items: documents };
      }),
    [selectedBookingId, isWithoutDriverBooking],
  );
  const [documentPreview, setDocumentPreview] = useState(null);
  const [documentActionError, setDocumentActionError] = useState('');
  const [documentAction, setDocumentAction] = useState(null);
  const documentRequest = useRef(null);
  const drivers = useRemote(
    () => assignmentBookingId == null
      ? Promise.resolve(null)
      : fleetManagerApi.eligibleDrivers(assignmentBookingId).then(({ data: eligible }) => {
        if (!Array.isArray(eligible)) throw new Error('The server returned an invalid eligible driver list.');
        return { bookingId: assignmentBookingId, eligible };
      }),
    [assignmentBookingId],
  );
  const loadingDrivers = drivers.loading || (!drivers.error && drivers.data?.bookingId !== assignmentBookingId);
  const eligibleDrivers = loadingDrivers || drivers.error ? [] : drivers.data.eligible;
  const selectedDriver = eligibleDrivers.find((driver) => String(read(driver, 'id')) === selectedDriverId);
  const { reload: reloadBookingDetails } = bookingDetails;
  const { reload: reloadCustomerDocuments } = customerDocuments;
  const { reload: reloadSummaryBookings } = summaryBookings;
  const refreshBookings = useCallback(() => {
    reload();
    reloadSummaryBookings();
    if (selectedBookingId != null) {
      reloadBookingDetails();
      reloadCustomerDocuments();
    }
  }, [reload, reloadSummaryBookings, reloadBookingDetails, reloadCustomerDocuments, selectedBookingId]);
  const action = useAction(refreshBookings);
  const currentCustomerDocuments = customerDocuments.data?.bookingId === selectedBookingId
    ? customerDocuments.data.items : [];
  useEffect(() => {
    if (!documentPreview?.url) return undefined;
    return () => URL.revokeObjectURL(documentPreview.url);
  }, [documentPreview?.url]);
  const viewCustomerDocument = async (document) => {
    const category = read(document, 'document_category');
    const request = {};
    documentRequest.current = request;
    setDocumentAction('view');
    setDocumentActionError('');
    try {
      const { data: file } = await fleetManagerApi.viewBookingCustomerDocument(selectedBookingId, category);
      if (documentRequest.current !== request) return;
      setDocumentPreview({
        url: URL.createObjectURL(file),
        contentType: file.type.split(';')[0],
        fileName: read(document, 'document_original_name') || read(document, 'document_name'),
        document,
      });
    } catch (requestError) {
      if (documentRequest.current === request) setDocumentActionError(requestErrorMessage(requestError, 'Could not open this customer document.'));
    } finally {
      if (documentRequest.current === request) setDocumentAction(null);
    }
  };
  const downloadCustomerDocument = async (document) => {
    const category = read(document, 'document_category');
    const request = {};
    documentRequest.current = request;
    setDocumentAction('download');
    setDocumentActionError('');
    try {
      const { data: file } = await fleetManagerApi.downloadBookingCustomerDocument(selectedBookingId, category);
      if (documentRequest.current !== request) return;
      const url = URL.createObjectURL(file);
      const link = window.document.createElement('a');
      link.href = url;
      link.download = read(document, 'document_original_name') || read(document, 'document_name');
      window.document.body.appendChild(link);
      link.click();
      link.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch (requestError) {
      if (documentRequest.current === request) setDocumentActionError(requestErrorMessage(requestError, 'Could not download this customer document.'));
    } finally {
      if (documentRequest.current === request) setDocumentAction(null);
    }
  };
  useVisibleRefresh(refreshBookings);
  const rows = Array.isArray(data)
    ? [...data].sort((first, second) => Number(read(second, 'id')) - Number(read(first, 'id')))
    : [];
  const visibleRows = rows.filter((booking) => {
    const matchesType = !bookingTypeFilter
      || String(read(booking, 'booking_type') || '').toUpperCase() === bookingTypeFilter;
    const matchesPayment = !paymentStatusFilter
      || String(read(booking, 'payment_status') || '').toUpperCase() === paymentStatusFilter;
    return matchesType && matchesPayment;
  });
  const summaryRows = Array.isArray(summaryBookings.data) ? summaryBookings.data : [];
  const summaryUnavailable = summaryBookings.loading || Boolean(summaryBookings.error);
  const countStatus = (status) => summaryRows.filter((booking) => {
    const bookingStatus = String(read(booking, 'booking_status') || '').toUpperCase();
    return status === 'ACTIVE' ? ['ACTIVE', 'IN_PROGRESS'].includes(bookingStatus) : bookingStatus === status;
  }).length;
  const tabs = [
    ['ALL', 'All Bookings'],
    ['PENDING', 'Pending'],
    ['CONFIRMED', 'Confirmed'],
    ['ACTIVE', 'Active Rentals'],
    ['COMPLETED', 'Completed'],
    ['REJECTED', 'Rejected'],
  ];
  const emptyMessage = {
    ALL: 'No bookings for the approved, active vehicle pool.',
    PENDING: 'No pending booking requests.',
    CONFIRMED: 'No confirmed bookings.',
    ACTIVE: 'No active rentals.',
    COMPLETED: 'No completed bookings.',
    REJECTED: 'No rejected bookings.',
  }[tab];
  const paymentStatuses = [...new Set(summaryRows
    .map((booking) => String(read(booking, 'payment_status') || '').toUpperCase())
    .filter(Boolean))].sort();
  const resetFilters = () => {
    setTab('ALL');
    setSearch('');
    setPickupFrom('');
    setPickupTo('');
    setBookingTypeFilter('');
    setPaymentStatusFilter('');
  };
  const openBooking = (row, showDocuments = false) => {
    setDocumentsOnly(showDocuments);
    setSelectedBookingId(read(row, 'id'));
  };
  const closeBooking = () => {
    documentRequest.current = null;
    setDocumentAction(null);
    setDocumentPreview(null);
    setDocumentActionError('');
    setSelectedBookingId(null);
  };
  const decisions = {
    CONFIRMED: ['Confirm Booking', CheckCircle2, 'confirm', 'Approve this rental request.', 'Booking confirmed.'],
    REJECTED: ['Reject Booking', XCircle, 'reject', 'Enter a reason to record with this rejection.', 'Booking rejected.'],
    CANCEL_ASSIGNMENT: ['Cancel Driver Assignment', UserRoundMinus, 'cancel', 'Remove the driver assignment from this booking.', 'Driver assignment cancelled.'],
  };
  const openDecision = (row, decision) => {
    action.setError('');
    setRejectionReason('');
    setDecisionTarget({ row, decision });
  };
  const submitDecision = async (event) => {
    event.preventDefault();
    const { row, decision } = decisionTarget;
    if (action.saving || (decision === 'REJECTED' && !rejectionReason.trim())) return;
    const request = decision === 'CANCEL_ASSIGNMENT'
      ? () => fleetManagerApi.cancelAssignment(read(row, 'assignment_id'))
      : () => fleetManagerApi.reviewBooking(read(row, 'id'), {
        decision,
        reason: decision === 'REJECTED' ? rejectionReason.trim() : undefined,
      });
    if (await action.run(request, decisions[decision][4])) setDecisionTarget(null);
  };
  const submitAssignment = async (event) => {
    event.preventDefault();
    if (!selectedDriver || action.saving) return;
    const saved = await action.run(
      () => fleetManagerApi.assignBookingDriver(assignmentBookingId, Number(selectedDriverId)),
      'Assignment request sent. Waiting for the driver to respond.',
    );
    if (saved) {
      setAssignmentBookingId(null);
      setSelectedDriverId('');
    }
  };

  return <section aria-labelledby="booking-requests-title" className="booking-requests min-w-0 space-y-6 pb-6">
    <header className="booking-hero relative isolate overflow-hidden rounded-[28px] px-5 py-6 text-white shadow-lg sm:px-8 sm:py-8">
      <div className="relative z-10 flex flex-col justify-between gap-6 sm:flex-row sm:items-end">
        <div className="max-w-2xl">
          <div className="inline-flex items-center gap-2 rounded-full border border-white/15 bg-white/10 px-3 py-1.5 text-[11px] font-bold uppercase tracking-[.14em] text-orange-100">
            <Activity size={14} aria-hidden="true" /> Fleet operations <span className="text-white/40">/</span> Reservations
          </div>
          <h1 id="booking-requests-title" className="mt-4 text-3xl font-black tracking-tight sm:text-4xl">Booking Requests</h1>
          <p className="mt-2 max-w-xl text-sm leading-6 text-slate-300 sm:text-base">
            Review customer reservations, coordinate drivers, and keep every rental moving.
          </p>
        </div>
        <button type="button" onClick={refreshBookings} disabled={loading || summaryBookings.loading}
          className="inline-flex min-h-11 shrink-0 items-center justify-center gap-2 rounded-xl border border-white/15 bg-white/10 px-4 py-2.5 text-sm font-bold text-white shadow-sm transition hover:border-white/30 hover:bg-white/15 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-white disabled:cursor-not-allowed disabled:opacity-50">
          <RefreshCw size={16} aria-hidden="true" className={loading || summaryBookings.loading ? 'animate-spin' : ''} />
          Refresh bookings
        </button>
      </div>
    </header>

    <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
      {[
        ['Total Bookings', summaryUnavailable ? '—' : summaryRows.length, 'Across your managed fleet', ClipboardList, 'bg-orange-50 text-[#D95400]', '#FF6B00'],
        ['Pending Bookings', summaryUnavailable ? '—' : countStatus('PENDING'), 'Awaiting your review', Clock3, 'bg-amber-50 text-amber-700', '#F59E0B'],
        ['Confirmed Bookings', summaryUnavailable ? '—' : countStatus('CONFIRMED'), 'Approved reservations', BadgeCheck, 'bg-blue-50 text-blue-700', '#3B82F6'],
        ['Completed Bookings', summaryUnavailable ? '—' : countStatus('COMPLETED'), 'Successfully completed', CheckCircle2, 'bg-emerald-50 text-emerald-700', '#10B981'],
      ].map(([label, count, description, Icon, iconColor, accent]) => <article key={label}
        className="booking-stat-card group relative overflow-hidden rounded-2xl border border-slate-200 bg-white p-5 shadow-sm transition duration-200 hover:-translate-y-0.5 hover:border-slate-300 hover:shadow-md"
        style={{ '--booking-accent': accent }}>
        <div className="flex items-start justify-between gap-3">
          <div><p className="text-xs font-bold uppercase tracking-wide text-slate-500">{label}</p><p className="mt-3 text-3xl font-black tracking-tight text-[#172033]">{count}</p></div>
          <span className={`grid size-11 place-items-center rounded-xl ${iconColor}`}><Icon size={21} aria-hidden="true" /></span>
        </div>
        <p className="mt-2 text-xs text-slate-500">{description}</p>
      </article>)}
    </div>

    <div className="overflow-hidden rounded-[24px] border border-slate-200 bg-white shadow-sm">
      <div className="flex flex-col justify-between gap-3 border-b border-slate-100 px-4 py-4 sm:flex-row sm:items-center sm:px-6">
        <div>
          <p className="text-[11px] font-bold uppercase tracking-[.14em] text-[#D95400]">Reservation desk</p>
          <h2 className="mt-1 text-lg font-extrabold text-[#172033]">Manage bookings</h2>
        </div>
        <p className="text-xs font-medium text-slate-500">
          {summaryUnavailable ? 'Booking totals are loading' : `${summaryRows.length} ${summaryRows.length === 1 ? 'reservation' : 'reservations'} in your fleet`}
        </p>
      </div>
      <nav aria-label="Booking status tabs" className="booking-status-tabs flex gap-2 overflow-x-auto border-b border-slate-200 px-4 pt-3 sm:px-6">
        {tabs.map(([value, label]) => {
          const count = value === 'ALL' ? summaryRows.length : countStatus(value);
          return <button key={value} type="button" aria-pressed={tab === value}
            onClick={() => setTab(value)}
            className={`inline-flex min-h-10 shrink-0 items-center gap-2 whitespace-nowrap rounded-t-xl border-b-[3px] px-3 py-2.5 text-sm font-bold transition-colors ${tab === value
              ? 'border-[#FF6B00] bg-orange-50/70 text-[#B54700]' : 'border-transparent text-slate-500 hover:bg-slate-50 hover:text-slate-900'}`}>
            {label}<span className={`rounded-full px-2 py-0.5 text-[10px] font-extrabold ${tab === value ? 'bg-orange-100 text-[#B54700]' : 'bg-slate-100 text-slate-500'}`}>
              {summaryUnavailable ? '—' : count}
            </span>
          </button>;
        })}
      </nav>
      <div role="group" aria-label="Booking filters" className="grid gap-4 bg-slate-50/70 p-4 sm:grid-cols-2 xl:grid-cols-6 xl:p-5">
        <label className="min-w-0 text-xs font-bold text-slate-600 sm:col-span-2 xl:col-span-2">
          Search bookings
          <span className="relative mt-1.5 block">
            <Search size={16} className="pointer-events-none absolute left-3 top-1/2 -translate-y-1/2 text-slate-400" aria-hidden="true" />
            <input type="search" value={search} onChange={(event) => setSearch(event.target.value)}
              placeholder="Booking ID or customer name" className={`${input} pl-9`} />
          </span>
        </label>
        <label className="min-w-0 text-xs font-bold text-slate-600">
          Status
          <select value={tab} onChange={(event) => setTab(event.target.value)} className={`${input} mt-1.5`}>
            {tabs.map(([value, label]) => <option key={value} value={value}>{value === 'ALL' ? 'All statuses' : label}</option>)}
          </select>
        </label>
        <label className="min-w-0 text-xs font-bold text-slate-600">
          Rental type
          <select value={bookingTypeFilter} onChange={(event) => setBookingTypeFilter(event.target.value)} className={`${input} mt-1.5`}>
            <option value="">All types</option><option value="WITH_DRIVER">With Driver</option><option value="WITHOUT_DRIVER">Without Driver</option>
          </select>
        </label>
        <label className="min-w-0 text-xs font-bold text-slate-600">
          Payment
          <select value={paymentStatusFilter} onChange={(event) => setPaymentStatusFilter(event.target.value)} className={`${input} mt-1.5`}>
            <option value="">All payments</option>
            {paymentStatuses.map((status) => <option key={status} value={status}>{status.replaceAll('_', ' ')}</option>)}
          </select>
        </label>
        <div className="grid grid-cols-2 gap-3 sm:col-span-2 xl:col-span-6 xl:grid-cols-[1fr_1fr_auto]">
          <label className="min-w-0 text-xs font-bold text-slate-600">
            Pickup from
            <input type="date" max={pickupTo || undefined} value={pickupFrom}
              onChange={(event) => setPickupFrom(event.target.value)} className={`${input} mt-1.5 min-w-0`} />
          </label>
          <label className="min-w-0 text-xs font-bold text-slate-600">
            Pickup to
            <input type="date" min={pickupFrom || undefined} value={pickupTo}
              onChange={(event) => setPickupTo(event.target.value)} className={`${input} mt-1.5 min-w-0`} />
          </label>
          <button type="button" onClick={resetFilters}
            className="col-span-2 inline-flex items-center justify-center gap-2 self-end rounded-xl border border-slate-200 bg-white px-4 py-2.5 text-sm font-bold text-slate-600 transition hover:border-orange-200 hover:bg-orange-50 hover:text-[#B54700] sm:col-span-1">
            <X size={15} aria-hidden="true" />Clear filters
          </button>
        </div>
      </div>
    </div>

    <Banner error={error || summaryBookings.error} message={action.message} onRetry={refreshBookings} />
    {!loading && !error && <div className="flex flex-wrap items-end justify-between gap-2 px-1">
      <div>
        <h2 className="text-lg font-extrabold text-[#172033]">Reservation results</h2>
        <p className="mt-1 text-xs text-slate-500">{visibleRows.length} {visibleRows.length === 1 ? 'booking matches' : 'bookings match'} your current filters.</p>
      </div>
      {(tab !== 'ALL' || bookingTypeFilter || paymentStatusFilter || search || pickupFrom || pickupTo) && <button type="button" onClick={resetFilters}
        className="text-xs font-bold text-[#B54700] underline decoration-orange-200 underline-offset-4 hover:text-[#963B00]">
        Clear active filters
      </button>}
    </div>}
    {loading && !data ? <Loading /> : !error && <BookingRequestsTable
      key={`${tab}:${search}:${pickupFrom}:${pickupTo}:${bookingTypeFilter}:${paymentStatusFilter}`}
      rows={visibleRows}
      empty={bookingTypeFilter && rows.length ? 'No bookings match the selected filters.' : emptyMessage}
      renderCell={(row, key, value) => {
        if (key === 'id') return <span className="font-extrabold text-[#172033]">#{value}</span>;
        if (key === 'customer') return <div className="min-w-0">
          <p className="line-clamp-2 font-bold text-slate-800" title={read(row, 'customer_name')}>{read(row, 'customer_name') || 'Customer'}</p>
          <p className="mt-1 truncate text-xs text-slate-500" title={read(row, 'customer_email')}>{read(row, 'customer_email') || '—'}</p>
        </div>;
        if (key === 'vehicle_name') return <div className="min-w-0">
          <p className="line-clamp-2 font-bold text-slate-800" title={value}>{value || 'Vehicle'}</p>
          <p className="mt-1 truncate text-xs text-slate-500" title={`${read(row, 'brand') || ''} ${read(row, 'model') || ''}`.trim()}>{[read(row, 'brand'), read(row, 'model')].filter(Boolean).join(' ') || '—'}</p>
          <p className="mt-1 truncate text-[11px] text-slate-500" title={read(row, 'registration_number')}>{read(row, 'registration_number') || 'Registration unavailable'}</p>
        </div>;
        if (key === 'pickup_date') return <div className="space-y-1.5 text-xs">
          <p><span className="font-bold text-slate-500">Pickup</span><br />{when(value)}</p>
          <p><span className="font-bold text-slate-500">Return</span><br />{when(read(row, 'return_date'))}</p>
        </div>;
        if (key === 'amount') return <span className="font-bold text-slate-800">{value == null ? '—' : cash(value)}</span>;
        if (key === 'payment_status') return <BookingBadge value={value} kind="payment" />;
        if (key === 'booking_status') return <BookingBadge value={value} />;
        if (key === 'booking_type') return <BookingBadge value={value} kind="type" />;
        return value ?? '—';
      }}
      actions={(row) => {
        const bookingStatus = String(read(row, 'booking_status') || '').toUpperCase();
        const bookingType = String(read(row, 'booking_type') || '').toUpperCase();
        const assignmentStatus = bookingAssignmentStatus(row);
        const needsAssignment = bookingStatus === 'CONFIRMED' && bookingType === 'WITH_DRIVER'
          && ['NOT_ASSIGNED', 'REJECTED', 'CANCELLED'].includes(assignmentStatus);
        const canAssign = needsAssignment && read(row, 'can_assign_driver');
        return <div className="booking-row-actions">
          <BookingAction icon={Eye} onClick={() => openBooking(row)}>View Details</BookingAction>
          {bookingType === 'WITHOUT_DRIVER' && <BookingAction icon={FileText} tone="document" onClick={() => openBooking(row, true)}>
            View Documents
          </BookingAction>}
          {bookingStatus === 'PENDING' && <>
            <div className="booking-review-actions">
              <BookingAction icon={CheckCircle2} tone="confirm" disabled={action.saving} onClick={() => openDecision(row, 'CONFIRMED')} aria-label="Confirm Booking">Confirm</BookingAction>
              <BookingAction icon={XCircle} tone="reject" disabled={action.saving} onClick={() => openDecision(row, 'REJECTED')} aria-label="Reject Booking">Reject</BookingAction>
            </div>
          </>}
          {canAssign && <BookingAction icon={UserRoundCheck} tone="assign" disabled={action.saving} onClick={() => {
            setSelectedDriverId('');
            action.setError('');
            setAssignmentBookingId(read(row, 'id'));
          }}>Assign Driver</BookingAction>}
          {needsAssignment && !canAssign && <span className="w-full self-center text-[10px] text-slate-500">Vehicle access required to assign.</span>}
          {bookingStatus === 'CONFIRMED' && read(row, 'can_cancel_assignment') && <BookingAction icon={UserRoundMinus} tone="cancel"
            disabled={action.saving} onClick={() => openDecision(row, 'CANCEL_ASSIGNMENT')} aria-label="Cancel Driver Assignment">
            Cancel Assignment
          </BookingAction>}
        </div>;
      }}
    />}

    {selectedBookingId != null && <BookingDialog title={documentsOnly ? `Documents for booking #${selectedBookingId}` : `Booking #${selectedBookingId}`}
      onClose={closeBooking} wide={!documentsOnly}>
        <Banner error={bookingDetails.error} onRetry={bookingDetails.reload} />
        {!selectedBooking && !bookingDetails.error && (bookingDetails.loading || bookingDetails.data?.bookingId !== selectedBookingId
          ? <Loading /> : <p className="mt-4 text-sm text-slate-500">This booking is no longer available.</p>)}
        {selectedBooking && <>
        {!documentsOnly && <div className="grid gap-4 lg:grid-cols-2">
          <DetailSection title="Customer Information" icon={UserRound}>
            <dl className="grid gap-4 sm:grid-cols-2">
              <DetailField label="Customer name" value={read(selectedBooking, 'customer_name')} icon={UserRound} />
              <DetailField label="Email" value={read(selectedBooking, 'customer_email')} icon={Mail} />
              <DetailField label="Phone number" value={read(selectedBooking, 'customer_phone')} icon={Phone} />
            </dl>
          </DetailSection>

          <DetailSection title="Booking Information" icon={ClipboardList}>
            <dl className="grid gap-4 sm:grid-cols-2">
              <DetailField label="Booking ID" value={`#${read(selectedBooking, 'id')}`} />
              <div><dt className="text-[11px] font-bold uppercase tracking-wide text-slate-400">Booking status</dt><dd className="mt-1"><BookingBadge value={read(selectedBooking, 'booking_status')} /></dd></div>
              <div><dt className="text-[11px] font-bold uppercase tracking-wide text-slate-400">Booking type</dt><dd className="mt-1"><BookingBadge value={read(selectedBooking, 'booking_type')} kind="type" /></dd></div>
              <DetailField label="Driver assignment" value={bookingAssignmentStatus(selectedBooking).replaceAll('_', ' ')} />
            </dl>
            {read(selectedBooking, 'rejection_reason') && <p className="mt-4 rounded-lg bg-red-50 p-3 text-xs text-red-700"><strong>Rejection reason:</strong> {read(selectedBooking, 'rejection_reason')}</p>}
          </DetailSection>

          <DetailSection title="Vehicle Information" icon={CarFront} className="lg:col-span-2">
            <div className="grid gap-4 md:grid-cols-[minmax(190px,.75fr)_minmax(0,1.5fr)]">
              <BookingVehiclePhoto vehicleId={read(selectedBooking, 'vehicle_id')} alt={read(selectedBooking, 'vehicle_name') || 'Booked vehicle'} />
              <dl className="grid content-start gap-4 sm:grid-cols-2">
                <DetailField label="Vehicle" value={read(selectedBooking, 'vehicle_name')} icon={CarFront} />
                <DetailField label="Brand and model" value={[read(selectedBooking, 'brand'), read(selectedBooking, 'model')].filter(Boolean).join(' ') || '—'} />
                <DetailField label="Registration number" value={read(selectedBooking, 'registration_number')} />
                <DetailField label="Vehicle category" value={read(selectedBooking, 'category')} />
                <DetailField label="Vendor" value={read(selectedBooking, 'vendor_name')} />
              </dl>
            </div>
          </DetailSection>

          <DetailSection title="Rental Information" icon={CalendarDays}>
            <dl className="grid gap-4 sm:grid-cols-2">
              <DetailField label="Pickup date and time" value={when(read(selectedBooking, 'pickup_date'))} icon={CalendarDays} />
              <DetailField label="Return date and time" value={when(read(selectedBooking, 'return_date'))} icon={CalendarDays} />
              <DetailField label="Pickup location" value={read(selectedBooking, 'pickup_location')} icon={MapPin} />
              <DetailField label="Drop location" value={read(selectedBooking, 'return_location')} icon={MapPin} />
              <DetailField label="Rental duration" value={rentalDuration(read(selectedBooking, 'pickup_date'), read(selectedBooking, 'return_date'))} />
            </dl>
          </DetailSection>

          <DetailSection title="Payment Information" icon={CreditCard}>
            {(() => {
              const amountValue = read(selectedBooking, 'amount');
              const amount = amountValue == null ? Number.NaN : Number(amountValue);
              const deposit = Number(read(selectedBooking, 'security_deposit')) || 0;
              return <dl className="grid gap-4 sm:grid-cols-2">
                <DetailField label="Rental amount" value={Number.isFinite(amount) ? cash(amount) : '—'} />
                <DetailField label="Security deposit" value={cash(deposit)} />
                <DetailField label="Total amount" value={Number.isFinite(amount) ? cash(amount + deposit) : '—'} />
                <div><dt className="text-[11px] font-bold uppercase tracking-wide text-slate-400">Payment status</dt><dd className="mt-1"><BookingBadge value={read(selectedBooking, 'payment_status')} kind="payment" /></dd></div>
              </dl>;
            })()}
          </DetailSection>

          {read(selectedBooking, 'driver_id') != null && <DetailSection title="Driver Information" icon={UserRound} className="lg:col-span-2">
            <div className="flex flex-col gap-4 sm:flex-row">
              <DriverPhoto driverId={read(selectedBooking, 'driver_id')} photoUrl={read(selectedBooking, 'driver_profile_photo_url')}
                name={read(selectedBooking, 'driver_name')} className="h-20 w-20 shrink-0 rounded-full object-cover" />
              <dl className="grid flex-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
                <DetailField label="Driver name" value={read(selectedBooking, 'driver_name')} icon={UserRound} />
                <DetailField label="Phone number" value={read(selectedBooking, 'driver_phone')} icon={Phone} />
                <DetailField label="Email" value={read(selectedBooking, 'driver_email')} icon={Mail} />
                <DetailField label="Experience" value={`${read(selectedBooking, 'driving_experience_years') ?? 0} years`} />
                <DetailField label="License number" value={read(selectedBooking, 'license_number')} />
                <DetailField label="License expiry" value={read(selectedBooking, 'license_expiry_date')} />
                <DetailField label="Vehicle categories" value={read(selectedBooking, 'vehicle_categories')} />
              </dl>
            </div>
            {read(selectedBooking, 'driver_rejection_reason') && <p className="mt-4 rounded-lg bg-red-50 p-3 text-xs text-red-700"><strong>Driver rejection reason:</strong> {read(selectedBooking, 'driver_rejection_reason')}</p>}
          </DetailSection>}
        </div>}
        {documentsOnly && !isWithoutDriverBooking && <p className="text-sm text-slate-600">Customer documents are available for self-drive bookings.</p>}
        {isWithoutDriverBooking && <DetailSection title="Customer Uploaded Documents" icon={FileText} className={documentsOnly ? '' : 'mt-4'}>
          <p className="mb-3 text-sm text-slate-500">Read-only documents uploaded by this booking’s customer.</p>
          {customerDocuments.error && <Banner error={customerDocuments.error} onRetry={customerDocuments.reload} />}
          {documentActionError && <p role="alert" className="mt-3 rounded-lg bg-red-50 p-3 text-sm text-red-700">{documentActionError}</p>}
          {documentAction && !documentPreview && <p role="status" className="mb-2 text-sm text-slate-600">
            {documentAction === 'view' ? 'Opening document…' : 'Downloading document…'}
          </p>}
          {customerDocuments.loading || customerDocuments.data?.bookingId !== selectedBookingId
            ? <p role="status" className="mt-3 text-sm text-slate-500">Loading customer documents…</p>
            : customerDocuments.error ? null
              : <div className="mt-3 space-y-3">
                {currentCustomerDocuments.map((document) => {
                  const category = read(document, 'document_category');
                  const hasDocument = read(document, 'has_document') === true;
                  const fileName = read(document, 'document_original_name');
                  return <article key={category} className="flex flex-col gap-3 rounded-xl border border-slate-200 bg-slate-50 p-4">
                    <div className="min-w-0 flex-1">
                      <div className="flex flex-wrap items-center gap-2">
                        <h5 className="font-semibold text-slate-900">{read(document, 'document_name')}</h5>
                        <BookingBadge value={read(document, 'upload_status')} kind="upload" />
                      </div>
                      <p className="mt-1 text-xs text-slate-600">Type: {String(read(document, 'document_type') || '—').replaceAll('_', ' ')}</p>
                      {fileName && <p title={fileName} className="mt-1 break-words text-xs text-slate-600">{fileName}</p>}
                    </div>
                    <div className="flex shrink-0 flex-wrap gap-2">
                      <BookingAction icon={FileText} tone="document" disabled={!hasDocument || Boolean(documentAction)}
                        onClick={() => viewCustomerDocument(document)}>View Document</BookingAction>
                      <BookingAction icon={Download} disabled={!hasDocument || Boolean(documentAction)}
                        onClick={() => downloadCustomerDocument(document)}>Download Document</BookingAction>
                    </div>
                  </article>;
                })}
              </div>}
        </DetailSection>}
        </>}
    </BookingDialog>}

    {documentPreview && <BookingDialog title={read(documentPreview.document, 'document_name')} wide
      onClose={() => { setDocumentPreview(null); setDocumentActionError(''); }} saving={Boolean(documentAction)}>
      <div className='mb-3 flex flex-wrap items-center justify-between gap-3'>
        <div className='min-w-0'>
          <p className='mb-1 break-words text-sm font-semibold' title={documentPreview.fileName}>{documentPreview.fileName}</p>
          <BookingBadge value={read(documentPreview.document, 'upload_status')} kind='upload' />
        </div>
        <BookingAction icon={Download} tone='document' disabled={Boolean(documentAction)}
          onClick={() => downloadCustomerDocument(documentPreview.document)}>
          {documentAction === 'download' ? 'Downloading?' : 'Download Document'}
        </BookingAction>
      </div>
      <Banner error={documentActionError} />
      <div className='rounded-xl border border-slate-200 bg-slate-50'>
        {documentPreview.contentType === 'application/pdf'
          ? <iframe title={documentPreview.fileName || 'Customer document preview'} src={documentPreview.url}
              className='block h-[65dvh] w-full rounded-xl border-0' />
          : documentPreview.contentType?.startsWith('image/')
            ? <img src={documentPreview.url} alt={documentPreview.fileName || 'Customer document preview'}
                className='mx-auto max-h-[65dvh] max-w-full object-contain' />
            : <p className='p-6 text-sm text-slate-600'>Download this file to open it.</p>}
      </div>
    </BookingDialog>}

    {decisionTarget && (() => {
      const { row, decision } = decisionTarget;
      const [label, Icon, tone, description] = decisions[decision];
      const rejecting = decision === 'REJECTED';
      const close = () => setDecisionTarget(null);
      return <BookingDialog title={label + ' ? Booking #' + read(row, 'id')} onClose={close} saving={action.saving}>
        <form onSubmit={submitDecision}>
          <Banner error={action.error} />
          <p className='text-sm text-slate-600'>{description}</p>
          {rejecting && <label className='mt-4 block text-sm font-semibold'>Rejection reason
            <textarea required maxLength={1000} disabled={action.saving} value={rejectionReason}
              onChange={(event) => setRejectionReason(event.target.value)} className={input + ' mt-1 min-h-28'} />
          </label>}
          <div className='mt-5 flex flex-wrap justify-end gap-2'>
            <BookingAction onClick={close} disabled={action.saving}>Go back</BookingAction>
            <BookingAction type='submit' icon={Icon} tone={tone} disabled={action.saving || (rejecting && !rejectionReason.trim())}>
              {action.saving ? 'Saving?' : label}
            </BookingAction>
          </div>
        </form>
      </BookingDialog>;
    })()}

    {assignmentBookingId != null && <BookingDialog title={'Assign Driver ? Booking #' + assignmentBookingId}
      onClose={() => setAssignmentBookingId(null)} saving={action.saving}>
      <form onSubmit={submitAssignment}>
        <Banner error={drivers.error} onRetry={drivers.reload} />
        <Banner error={action.error} onRetry={() => {
          action.setError('');
          setSelectedDriverId('');
          drivers.reload();
        }} />
        {loadingDrivers ? <Loading /> : eligibleDrivers.length > 0
          ? <fieldset className='space-y-2' disabled={action.saving}>
              <legend className='mb-2 text-sm font-semibold'>Available drivers for this rental</legend>
              {eligibleDrivers.map((driver) => {
                const id = String(read(driver, 'id'));
                return <label key={id} className='flex cursor-pointer items-center gap-3 rounded-xl border border-slate-200 p-3 transition-colors hover:bg-orange-50 has-[:checked]:border-[#FF6B00] has-[:checked]:bg-orange-50'>
                  <input type='radio' name='eligible-driver' value={id} checked={id === selectedDriverId}
                    onChange={() => setSelectedDriverId(id)} className='shrink-0 accent-[#B54700]' />
                  <span className='min-w-0 flex-1 break-words text-sm'>
                    <span className='block font-bold'>{read(driver, 'name')}</span>
                    <span className='block text-slate-600'>{read(driver, 'phone') || 'Phone unavailable'}</span>
                  </span>
                  <Status value={read(driver, 'availability_status')} />
                </label>;
              })}
            </fieldset>
          : !drivers.error && <p className='text-sm text-slate-600'>No approved, active and available drivers match this vehicle and booking period.</p>}
        <div className='mt-5 flex flex-wrap justify-end gap-2'>
          <BookingAction onClick={() => setAssignmentBookingId(null)} disabled={action.saving}>Go back</BookingAction>
          <BookingAction type='submit' icon={UserRoundCheck} tone='assign' disabled={!selectedDriver || action.saving}>
            {action.saving ? 'Sending?' : 'Assign Driver'}
          </BookingAction>
        </div>
      </form>
    </BookingDialog>}
  </section>;
}

function VehiclePage() {
  const [search, setSearch] = useState('');
  const [status, setStatus] = useState('');
  const [category, setCategory] = useState('');
  const [page, setPage] = useState(0);
  const pageSize = 15;
  const [selected, setSelected] = useState(null);
  const [detailLoading, setDetailLoading] = useState(false);
  const [detailError, setDetailError] = useState('');
  const { data, loading, error, reload } = useRemote(
    () => fleetManagerApi.vehicleCatalog({ search, status, category, page, size: pageSize }).then(({ data }) => data),
    [search, status, category, page],
  );
  const rows = data?.items || [];
  useVisibleRefresh(reload);

  const downloadMedia = async (file) => {
    setDetailError('');
    try {
      const { data: blob } = await fleetManagerApi.vehicleMediaFile(selected.id, file.id);
      const url = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = url;
      link.download = file.original_name;
      link.click();
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch (error) {
      setDetailError(requestErrorMessage(error, 'Could not download this vehicle file.'));
    }
  };

  const openDetails = async (row) => {
    setSelected(row);
    setDetailLoading(true);
    setDetailError('');
    try {
      const id = read(row, 'id');
      const [{ data: vehicle }, { data: media }] = await Promise.all([
        fleetManagerApi.vehicleDetails(id), fleetManagerApi.vehicleMedia(id),
      ]);
      setSelected((current) => current?.id === id ? { ...vehicle, media } : current);
    } catch (requestError) {
      setDetailError(requestErrorMessage(requestError, 'Could not load vehicle details.'));
    } finally {
      setDetailLoading(false);
    }
  };
  return <>
    <header className="mb-5 flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 className="text-2xl font-extrabold text-slate-900">Vehicle management</h1>
        <p className="mt-1 text-sm text-slate-500">Browse approved vehicles, check their current status, and view rental details.</p>
      </div>
      <button type="button" onClick={reload} disabled={loading} className="inline-flex items-center gap-2 rounded-xl border border-slate-200 bg-white px-4 py-2.5 text-sm font-bold text-slate-700 hover:bg-slate-50 disabled:opacity-50">
        <RefreshCw size={15} aria-hidden="true" /> Refresh
      </button>
    </header>
    <div role="group" aria-label="Vehicle filters" className="mb-5 grid gap-3 rounded-2xl border border-slate-200 bg-white p-4 shadow-sm sm:grid-cols-2 lg:grid-cols-[minmax(0,2fr)_repeat(2,minmax(0,1fr))]">
      <label className="min-w-0 text-xs font-semibold text-slate-600 sm:col-span-2 lg:col-span-1">
        Search vehicles
        <input type="search" value={search} onChange={(event) => { setSearch(event.target.value); setPage(0); }} placeholder="Vehicle name or registration" className={input + ' mt-1'} />
      </label>
      <label className="min-w-0 text-xs font-semibold text-slate-600">
        Category
        <select value={category} onChange={(event) => { setCategory(event.target.value); setPage(0); }} className={input + ' mt-1'}>
          <option value="">All categories</option>
          {(data?.categories || []).map((item) => <option key={item} value={item}>{item}</option>)}
        </select>
      </label>
      <label className="min-w-0 text-xs font-semibold text-slate-600">
        Operational status
        <select value={status} onChange={(event) => { setStatus(event.target.value); setPage(0); }} className={input + ' mt-1'}>
          <option value="">All statuses</option>
          {[['AVAILABLE', 'Available'], ['ASSIGNED', 'Assigned'], ['BOOKED', 'Booked'], ['ON_RENT', 'On rent'], ['UNDER_MAINTENANCE', 'Under maintenance'], ['INACTIVE', 'Inactive']].map(([value, label]) => <option key={value} value={value}>{label}</option>)}
        </select>
      </label>
    </div>
    <Banner error={error} onRetry={reload} />
    {loading ? <Loading /> : error ? <p role="status" className="rounded-xl border border-red-100 bg-red-50 p-8 text-center text-sm text-red-700">Vehicle records are unavailable; the API error is shown above.</p> : <>
      <DataTable rows={rows} columns={[[ 'vehicle_name', 'Vehicle' ], ['registration_number', 'Registration'], ['category', 'Category'], ['vendor_name', 'Vendor'], ['daily_rate', 'Daily rate'], ['operational_status', 'Status']]}
          renderCell={(row, key, value) => key === 'vehicle_name' ? <div className="flex min-w-48 items-center gap-3">
            {row.image_url ? <img src={new URL(row.image_url, import.meta.env.VITE_API_BASE_URL || 'http://localhost:8080').href} alt="" className="h-12 w-16 rounded-lg object-cover" /> : <span className="flex h-12 w-16 items-center justify-center rounded-lg bg-orange-50 text-[#B54700]"><CarFront size={20} /></span>}
            <div>
              <p className="font-semibold text-slate-900">{value || 'Vehicle'}</p>
              {(row.brand || row.model) && <p className="mt-1 text-xs text-slate-500">{[row.brand, row.model].filter(Boolean).join(' ')}</p>}
            </div>
          </div> : undefined}
          actions={(row) => <button type="button" onClick={() => openDetails(row)} className="inline-flex items-center gap-1.5 whitespace-nowrap rounded-lg border border-slate-200 px-3 py-2 text-xs font-bold hover:bg-slate-50"><Eye size={14} aria-hidden="true" /> View details</button>}
          empty="No vehicles match these filters." />
      <ServerPagination page={page} totalPages={data?.totalPages || 0} totalElements={data?.totalElements || 0} size={pageSize} onPageChange={setPage} />
    </>}
    {selected && <div className="fixed inset-0 z-[80] flex items-center justify-center bg-slate-950/50 p-4">
      <section role="dialog" aria-modal="true" aria-labelledby="fleet-vehicle-details-title" className="max-h-[90vh] w-full max-w-2xl overflow-y-auto rounded-2xl bg-white p-5 sm:p-6">
        <div className="flex items-start justify-between gap-3 border-b border-slate-200 pb-4">
          <h2 id="fleet-vehicle-details-title" className="text-lg font-extrabold text-slate-900">{selected.vehicle_name}</h2>
          <button type="button" onClick={() => setSelected(null)} className="rounded-lg border border-slate-200 px-3 py-1.5 text-sm font-semibold hover:bg-slate-50">Close</button>
        </div>
        {detailError && <p role="alert" className="mt-3 rounded-lg bg-red-50 p-3 text-sm text-red-700">{detailError}</p>}
        {detailLoading ? <Loading /> : <>
          {selected.media?.length > 0 && <section className="mt-4">
            <h3 className="text-sm font-semibold">Photos and documents</h3>
            <ul className="mt-2 space-y-1">{selected.media.map((file) => <li key={file.id}>
              <button type="button" onClick={() => downloadMedia(file)} className="text-sm font-semibold text-orange-700 underline">
                {file.original_name} ({file.media_type})
              </button>
            </li>)}</ul>
          </section>}
          {selected.image_url && <img src={new URL(selected.image_url, import.meta.env.VITE_API_BASE_URL || 'http://localhost:8080').href} alt={selected.vehicle_name} className="mt-3 max-h-64 w-full rounded-lg object-cover" />}
          <dl className="mt-4 grid gap-3 text-sm sm:grid-cols-2">
            {[
              ['Category', selected.category], ['Vendor', selected.vendor_name], ['Brand', selected.brand], ['Model', selected.model],
              ['Year', selected.model_year], ['Registration number', selected.registration_number], ['Price per day', selected.daily_rate == null ? '—' : cash(selected.daily_rate)],
              ['Availability', selected.availability_status], ['Current status', selected.operational_status], ['Approval status', selected.approval_status],
              ['Insurance', selected.insurance_on_file ? 'Document on file' : 'No document on file'], ['Color', selected.color],
              ['Fuel type', selected.fuel_type], ['Transmission', selected.transmission], ['Seating capacity', selected.seating_capacity],
              ['Mileage', selected.mileage], ['City', selected.city], ['Location', selected.location],
              ['Hourly rate', selected.hourly_rate == null ? '—' : cash(selected.hourly_rate)], ['With-driver rate', selected.with_driver_rate == null ? '—' : cash(selected.with_driver_rate)],
              ['Security deposit', selected.security_deposit == null ? '—' : cash(selected.security_deposit)], ['Features', selected.features],
              ['Description', selected.description],
            ].map(([label, value]) => <div key={label}><dt className="font-semibold text-slate-500">{label}</dt><dd className="mt-0.5 whitespace-pre-wrap text-slate-800">{value ?? '—'}</dd></div>)}
          </dl>
        </>}
      </section>
    </div>}
  </>;
}

function AssignmentPage() {
  const { data: vehiclesData } = useRemote(() => fleetManagerApi.vehicles().then((response) => response.data), []);
  const { data: driversData } = useRemote(() => fleetManagerApi.drivers().then((response) => response.data), []);
  const { data, loading, error, reload } = useRemote(() => fleetManagerApi.assignments().then((response) => response.data), []);
  const action = useAction(reload);
  const [form, setForm] = useState({ vehicleId: '', driverId: '', startAt: localInputTime(1), endAt: localInputTime(25), location: '', purpose: 'Fleet operations', notes: '' });
  const vehicles = (Array.isArray(vehiclesData) ? vehiclesData : []).filter((vehicle) => read(vehicle, 'approval_status') === 'APPROVED' && read(vehicle, 'availability_status') === 'AVAILABLE' && !['INACTIVE', 'UNDER_MAINTENANCE'].includes(read(vehicle, 'operational_status')));
  const drivers = (Array.isArray(driversData) ? driversData : []).filter((driver) => read(driver, 'approval_status') === 'APPROVED' && read(driver, 'availability') === 'AVAILABLE');
  const submit = async (event) => {
    event.preventDefault();
    const saved = await action.run(() => fleetManagerApi.createAssignment({
      ...form, vehicleId: Number(form.vehicleId), driverId: Number(form.driverId),
      startAt: form.startAt, endAt: form.endAt || null,
    }), 'Vehicle and driver assigned.');
    if (saved) setForm((value) => ({ ...value, vehicleId: '', driverId: '', notes: '' }));
  };
  const statusAction = (row, status) => action.run(() => fleetManagerApi.updateAssignmentStatus(read(row, 'id'), status), `Assignment ${status.toLowerCase()}.`);
  return <>
    <Heading title="Vehicle assignments" description="Assign active, Admin-approved vehicles and drivers from the shared operational pool." />
    <Banner error={error || action.error} message={action.message} onRetry={reload} />
    <form onSubmit={submit} className="mb-5 grid gap-4 rounded-2xl border border-slate-200 bg-white p-5 shadow-sm md:grid-cols-2 xl:grid-cols-4">
      <label className="text-sm font-semibold">Vehicle<select required value={form.vehicleId} onChange={(event) => setForm((v) => ({ ...v, vehicleId: event.target.value }))} className={`${input} mt-1.5`}><option value="">Choose vehicle</option>{vehicles.map((row) => <option key={read(row, 'id')} value={read(row, 'id')}>{read(row, 'vehicle_name')} · {read(row, 'registration_number')}</option>)}</select></label>
      <label className="text-sm font-semibold">Approved driver<select required value={form.driverId} onChange={(event) => setForm((v) => ({ ...v, driverId: event.target.value }))} className={`${input} mt-1.5`}><option value="">Choose driver</option>{drivers.map((row) => <option key={read(row, 'id')} value={read(row, 'id')}>{read(row, 'name')}</option>)}</select></label>
      <label className="text-sm font-semibold">Start time<input required type="datetime-local" value={form.startAt} onChange={(event) => setForm((v) => ({ ...v, startAt: event.target.value }))} className={`${input} mt-1.5`} /></label>
      <label className="text-sm font-semibold">End time (optional)<input type="datetime-local" min={form.startAt} value={form.endAt} onChange={(event) => setForm((v) => ({ ...v, endAt: event.target.value }))} className={`${input} mt-1.5`} /></label>
      <label className="text-sm font-semibold">Operating location<input required maxLength={200} value={form.location} onChange={(event) => setForm((v) => ({ ...v, location: event.target.value }))} className={`${input} mt-1.5`} /></label>
      <label className="text-sm font-semibold">Purpose<input required maxLength={300} value={form.purpose} onChange={(event) => setForm((v) => ({ ...v, purpose: event.target.value }))} className={`${input} mt-1.5`} /></label>
      <label className="text-sm font-semibold md:col-span-2">Notes<input maxLength={2000} value={form.notes} onChange={(event) => setForm((v) => ({ ...v, notes: event.target.value }))} className={`${input} mt-1.5`} /></label>
      <div className="md:col-span-2 xl:col-span-4"><button disabled={action.saving || !vehicles.length || !drivers.length} className="inline-flex items-center gap-2 rounded-xl bg-[#FF6B00] px-4 py-2.5 text-sm font-bold text-white hover:bg-[#E85D00] disabled:opacity-50"><Plus size={16} />{action.saving ? 'Saving…' : 'Create assignment'}</button></div>
    </form>
    {loading ? <Loading /> : <DataTable rows={Array.isArray(data) ? data : []} columns={[[ 'id', 'Assignment' ], ['vehicle_name', 'Vehicle'], ['driver_name', 'Driver'], ['start_at', 'Start'], ['end_at', 'End'], ['location', 'Location'], ['purpose', 'Purpose'], ['status', 'Status']]}
      actions={(row) => !row.booking_id && <div className="flex gap-2">{read(row, 'status') === 'ASSIGNED' && <button onClick={() => statusAction(row, 'IN_PROGRESS')} className="rounded-lg bg-orange-50 px-2.5 py-1.5 text-xs font-bold text-[#B54700]">Start</button>}{['ASSIGNED', 'IN_PROGRESS'].includes(read(row, 'status')) && <button onClick={() => statusAction(row, 'COMPLETED')} className="rounded-lg bg-emerald-50 px-2.5 py-1.5 text-xs font-bold text-emerald-700">Complete</button>}{['ASSIGNED', 'IN_PROGRESS'].includes(read(row, 'status')) && <button onClick={() => statusAction(row, 'CANCELLED')} className="rounded-lg bg-red-50 px-2.5 py-1.5 text-xs font-bold text-red-700">Cancel</button>}</div>} />}
  </>;
}

function DriversPage() {
  const [search, setSearch] = useState('');
  const [category, setCategory] = useState('');
  const [city, setCity] = useState('');
  const [state, setState] = useState('');
  const [page, setPage] = useState(0);
  const pageSize = 15;
  const [selectedDriverId, setSelectedDriverId] = useState(null);
  const [documentLoading, setDocumentLoading] = useState('');
  const [documentError, setDocumentError] = useState('');
  const [documentPreview, setDocumentPreview] = useState(null);
  const { data, loading, error, reload } = useRemote(
    () => fleetManagerApi.driverCatalog({ search, category, city, state, page, size: pageSize })
      .then(({ data: result }) => result),
    [search, category, city, state, page],
  );
  const details = useRemote(
    () => selectedDriverId == null ? Promise.resolve(null)
      : Promise.all([fleetManagerApi.driverDetails(selectedDriverId), fleetManagerApi.driverAssignments(selectedDriverId)])
        .then(([{ data: profile }, { data: assignments }]) => ({ profile, assignments })),
    [selectedDriverId],
  );
  const selected = details.data?.profile.id === selectedDriverId ? details.data.profile : null;
  const rows = data?.items || [];
  const { reload: reloadDriverDetails } = details;
  const refreshDrivers = useCallback(() => {
    reload();
    if (selectedDriverId != null) reloadDriverDetails();
  }, [reload, reloadDriverDetails, selectedDriverId]);
  useVisibleRefresh(refreshDrivers);
  useEffect(() => {
    window.addEventListener('fleet-manager:dashboard-refresh', refreshDrivers);
    return () => window.removeEventListener('fleet-manager:dashboard-refresh', refreshDrivers);
  }, [refreshDrivers]);

  useEffect(() => {
    if (!documentPreview) return undefined;
    return () => URL.revokeObjectURL(documentPreview.url);
  }, [documentPreview]);

  const showDetails = (driver) => {
    setSelectedDriverId(read(driver, 'id'));
    setDocumentError('');
  };

  const showDocument = async (type) => {
    setDocumentLoading(type);
    setDocumentError('');
    try {
      const { data: file } = await fleetManagerApi.driverDocument(read(selected, 'id'), type);
      setDocumentPreview({ type, url: URL.createObjectURL(file), contentType: file.type });
    } catch (requestError) {
      setDocumentError(requestError?.response?.data?.detail || requestError?.response?.data?.message || 'Could not load this driver document.');
    } finally {
      setDocumentLoading('');
    }
  };

  const closeDetails = () => {
    setSelectedDriverId(null);
    setDocumentPreview(null);
    setDocumentError('');
  };

  return <>
    <header className="mb-5 flex flex-wrap items-center justify-between gap-3">
      <div>
        <h1 className="text-2xl font-extrabold text-slate-900">Driver management</h1>
        <p className="mt-1 text-sm text-slate-500">View your fleet's drivers, availability, and booking assignments.</p>
      </div>
      <button type="button" onClick={reload} disabled={loading} className="inline-flex items-center gap-2 rounded-xl border border-slate-200 bg-white px-4 py-2.5 text-sm font-bold text-slate-700 hover:bg-slate-50 disabled:opacity-50">
        <RefreshCw size={15} aria-hidden="true" /> Refresh
      </button>
    </header>
    <div role="group" aria-label="Driver filters" className="mb-5 grid gap-3 rounded-2xl border border-slate-200 bg-white p-4 shadow-sm sm:grid-cols-2 xl:grid-cols-[minmax(0,2fr)_repeat(3,minmax(0,1fr))]">
      <label className="min-w-0 text-xs font-semibold text-slate-600">
        Search drivers
        <input type="search" value={search} onChange={(event) => { setSearch(event.target.value); setPage(0); }}
          placeholder="Name, email, mobile, or license" className={input + ' mt-1'} />
      </label>
      <label className="min-w-0 text-xs font-semibold text-slate-600">
        Vehicle category
        <select value={category} onChange={(event) => { setCategory(event.target.value); setPage(0); }} className={input + ' mt-1'}>
          <option value="">All vehicle categories</option>{(data?.categories || []).map((value) => <option key={value} value={value}>{value}</option>)}
        </select>
      </label>
      <label className="min-w-0 text-xs font-semibold text-slate-600">
        City
        <select value={city} onChange={(event) => { setCity(event.target.value); setPage(0); }} className={input + ' mt-1'}>
          <option value="">All cities</option>{(data?.cities || []).map((value) => <option key={value} value={value}>{value}</option>)}
        </select>
      </label>
      <label className="min-w-0 text-xs font-semibold text-slate-600">
        State
        <select value={state} onChange={(event) => { setState(event.target.value); setPage(0); }} className={input + ' mt-1'}>
          <option value="">All states</option>{(data?.states || []).map((value) => <option key={value} value={value}>{value}</option>)}
        </select>
      </label>
    </div>
    <Banner error={error} onRetry={reload} />
    {loading && !data ? <Loading /> : !error && <>
      <DataTable rows={rows} columns={[
        ['full_name', 'Driver'], ['city', 'Location'], ['license_number', 'Driving license'],
        ['driving_experience_years', 'Experience'], ['vehicle_categories', 'Vehicle categories'],
        ['availability', 'Availability'], ['booking_id', 'Assignment'],
      ]} renderCell={(row, key, value) => {
        if (key === 'full_name') return <div className="flex min-w-48 items-center gap-2">
          <DriverPhoto driver={row} className="h-10 w-10 shrink-0 rounded-full object-cover" />
          <div className="space-y-1">
          <p className="font-semibold text-slate-900">{value || '—'}</p>
          <p className="break-all text-xs text-slate-500">{read(row, 'email')}</p>
          <p className="text-xs text-slate-500">{read(row, 'mobile_number')}</p>
          </div>
        </div>;
        if (key === 'availability') return <div className="space-y-1">
          <Status value={value} />
          <p className="text-xs text-slate-500">{read(row, 'approval_status')}</p>
        </div>;
        if (key === 'booking_id' && read(row, 'assignment_id')) return <div className="space-y-1">
          {value != null && <p className="font-semibold">Booking #{value}</p>}
          <p>{read(row, 'current_vehicle')}</p>
          <Status value={read(row, 'assignment_status') === 'PENDING' ? 'REQUESTED' : read(row, 'assignment_status')} />
        </div>;
        if (key === 'city') return [value, read(row, 'state')].filter(Boolean).join(', ') || '—';
        if (key === 'license_number') return <div>
          <p className="font-semibold">{value || '—'}</p>
          {read(row, 'license_expiry_date') && <p className="mt-1 text-xs text-slate-500">Expires {read(row, 'license_expiry_date')}</p>}
        </div>;
        if (key === 'driving_experience_years') return value == null ? '—' : String(value) + (Number(value) === 1 ? ' year' : ' years');
        return undefined;
      }}
        actions={(row) => <button type="button" onClick={() => showDetails(row)}
          className="inline-flex items-center gap-1.5 whitespace-nowrap rounded-lg border border-slate-200 px-3 py-2 text-xs font-bold hover:bg-slate-50">
          <Eye size={14} aria-hidden="true" /> View details
        </button>}
        empty="No registered drivers match these filters." />
      <ServerPagination page={page} totalPages={data?.totalPages || 0}
        totalElements={data?.totalElements || 0} size={pageSize} onPageChange={setPage} />
    </>}
    {selectedDriverId != null && <div className="fixed inset-0 z-[80] flex items-center justify-center bg-slate-950/50 p-4">
      <section role="dialog" aria-modal="true" aria-labelledby="fleet-driver-details-title"
        className="max-h-[90vh] w-full max-w-3xl overflow-y-auto rounded-2xl bg-white p-5 sm:p-6">
        <div className="mb-4 flex items-start justify-between gap-3 border-b border-slate-200 pb-4">
          <div className="flex items-center gap-3">
            {selected && <DriverPhoto driver={selected} className="h-12 w-12 rounded-full object-cover" />}
            <h2 id="fleet-driver-details-title" className="text-lg font-extrabold text-slate-900">{read(selected, 'full_name') || 'Driver details'}</h2>
          </div>
          <button type="button" onClick={closeDetails} className="rounded-lg border border-slate-200 px-3 py-1.5 text-sm font-semibold hover:bg-slate-50">Close</button>
        </div>
        <Banner error={details.error} onRetry={details.reload} />
        <Banner error={documentError} />
        {!selected && !details.error && <Loading />}
        {selected && <>
          <dl className="grid gap-4 text-sm sm:grid-cols-2">
            {[
              ['Full name', selected.full_name], ['Email', selected.email], ['Mobile number', selected.mobile_number],
              ['Date of birth', selected.date_of_birth], ['Residential address', selected.address],
              ['City', selected.city], ['State', selected.state], ['Pincode', selected.pincode],
              ['Driving license number', selected.license_number], ['License expiry date', selected.license_expiry_date],
              ['Driving experience', selected.driving_experience_years == null ? '—' : `${selected.driving_experience_years} years`],
              ['Vehicle categories', selected.vehicle_categories],
              ['Approval status', selected.approval_status], ['Availability', selected.availability],
            ].map(([label, value]) => <div key={label}>
              <dt className="font-semibold text-slate-500">{label}</dt>
              <dd className="mt-0.5 whitespace-pre-wrap text-slate-800">{value ?? '—'}</dd>
            </div>)}
          </dl>
          <section className="mt-5 border-t border-slate-100 pt-4">
            <h3 className="mb-3 font-semibold text-slate-800">Assignments</h3>
            <DataTable rows={details.data.assignments} columns={[
              ['booking_id', 'Booking'], ['vehicle_name', 'Vehicle'], ['start_at', 'Start'], ['end_at', 'End'], ['status', 'Status'],
            ]} empty="No fleet assignments for this driver." renderCell={(row, key, value) => {
              if (key === 'status') return <Status value={value === 'PENDING' ? 'REQUESTED' : value} />;
              if (key === 'booking_id' && value != null) return '#' + value;
              if (key === 'start_at' || key === 'end_at') return when(value);
              return undefined;
            }} />
          </section>
          <section className="mt-5 border-t border-slate-100 pt-4">
            <h3 className="mb-3 font-semibold text-slate-800">Profile photo and documents</h3>
            <div className="flex flex-wrap gap-2">
              {[
                ['PHOTO', 'Profile photo', Boolean(selected.profile_photo_available)],
                ['LICENSE', 'Driving license document', true],
                ['IDENTITY', 'Government identity proof', true],
              ].filter(([, , available]) => available).map(([type, label]) => (
                <button key={type} type="button" disabled={Boolean(documentLoading)}
                  onClick={() => showDocument(type)}
                  className="inline-flex items-center gap-2 rounded-lg border border-slate-200 px-3 py-2 text-sm font-semibold hover:bg-slate-50 disabled:opacity-50">
                  {documentLoading === type ? <LoaderCircle size={15} className="animate-spin" /> : <FileText size={15} />}
                  {label}
                </button>
              ))}
              {!selected.profile_photo_available && <p className="self-center text-sm text-slate-500">Profile photo not provided.</p>}
            </div>
            {documentPreview && <div className="mt-4 rounded-xl border border-slate-200 p-3">
              <p className="mb-2 text-sm font-semibold">{documentPreview.type === 'PHOTO' ? 'Profile photo'
                : documentPreview.type === 'LICENSE' ? 'Driving license document' : 'Government identity proof'}</p>
              {documentPreview.contentType.startsWith('image/')
                ? <img src={documentPreview.url} alt={documentPreview.type === 'PHOTO' ? 'Driver profile' : 'Driver document'}
                  className="max-h-96 max-w-full rounded-lg object-contain" />
                : <iframe title="Driver document" src={documentPreview.url} className="h-[60vh] w-full rounded-lg" />}
            </div>}
          </section>
        </>}
      </section>
    </div>}
  </>;
}

function ActiveRentals() {
  const [history, setHistory] = useState(false);
  const [detail, setDetail] = useState(null);
  const { data, loading, error, reload } = useRemote(
    () => (history ? fleetManagerApi.rentalHistory() : fleetManagerApi.activeRentals()).then(({ data }) => data),
    [history],
  );
  const [issueRental, setIssueRental] = useState(null);
  const [description, setDescription] = useState('');
  const [priority, setPriority] = useState('MEDIUM');
  const action = useAction(reload);
  const submitIssue = async (event) => {
    event.preventDefault();
    const result = await action.run(() => fleetManagerApi.reportRentalIssue(read(issueRental, 'booking_id'), {
      vehicleId: read(issueRental, 'vehicle_id'), description, priority,
    }), 'Issue reported to maintenance.');
    if (result) { setIssueRental(null); setDescription(''); }
  };
  return <>
    <Heading title={history ? 'Rental history' : 'Active rentals'}>
      <button type="button" className="rounded-xl border px-4 py-2 text-sm font-bold" onClick={() => { setHistory(!history); setDetail(null); }}>
        {history ? 'Show active rentals' : 'Show rental history'}
      </button>
    </Heading>
    {!history && data?.some((row) => row.overdue) && <p role="alert" className="mb-3 rounded-xl bg-red-50 p-3 text-sm font-semibold text-red-700">
      {data.filter((row) => row.overdue).length} overdue vehicle return(s)
    </p>}
    <Banner error={error || action.error} message={action.message} onRetry={reload} />
    {loading ? <Loading /> : <DataTable rows={Array.isArray(data) ? data : []} columns={[[ 'booking_id', 'Booking' ], ['vehicle_name', 'Vehicle'], ['driver_name', 'Driver'], ['customer_name', 'Customer'], ['customer_phone', 'Phone'], ['registration_number', 'Registration'], ['rental_start_date', 'Start'], ['expected_return_date', 'Expected return'], ['pickup_location', 'Pickup'], ['return_location', 'Return'], ['rental_status', 'Status']]}
      actions={(row) => <div className="flex gap-2">
        <button type="button" onClick={() => setDetail(row)} className="rounded-lg border px-3 py-1.5 text-xs font-bold">Details</button>
        {!history && <button onClick={() => setIssueRental(row)} className="rounded-lg bg-orange-50 px-3 py-1.5 text-xs font-bold text-[#B54700]">Report issue</button>}
      </div>} />}
    {detail && <section className="mt-4 rounded-2xl border bg-white p-5">
      <div className="flex justify-between"><h2 className="font-bold">Booking #{detail.booking_id}</h2><button onClick={() => setDetail(null)}>Close</button></div>
      <p>{detail.vehicle_name} · {detail.registration_number}</p>
      <p>Customer {detail.customer_name} · {detail.customer_phone || 'Phone unavailable'}</p>
      <p>Driver {detail.driver_name || 'Unassigned'}</p>
      <p>Pickup {when(detail.rental_start_date)} · {detail.pickup_location}</p>
      <p>Expected return {when(detail.expected_return_date)} · {detail.return_location}</p>
      {detail.returned_at && <p>Returned {when(detail.returned_at)}</p>}
      <Status value={detail.overdue ? 'OVERDUE' : detail.rental_status} />
    </section>}
    {issueRental && <div className="fixed inset-0 z-[80] flex items-center justify-center bg-slate-950/50 p-4"><form onSubmit={submitIssue} className="w-full max-w-md rounded-2xl bg-white p-6"><h2 className="text-lg font-bold">Report issue · Booking #{read(issueRental, 'booking_id')}</h2><label className="mt-4 block text-sm font-semibold">Priority<select value={priority} onChange={(event) => setPriority(event.target.value)} className={`${input} mt-1`}><option>LOW</option><option>MEDIUM</option><option>HIGH</option><option>CRITICAL</option></select></label><label className="mt-4 block text-sm font-semibold">Issue description<textarea required maxLength={2000} value={description} onChange={(event) => setDescription(event.target.value)} rows={4} className={`${input} mt-1`} /></label><div className="mt-5 flex justify-end gap-2"><button type="button" onClick={() => setIssueRental(null)} className="rounded-lg border px-4 py-2 text-sm">Cancel</button><button disabled={action.saving} className="rounded-lg bg-[#FF6B00] px-4 py-2 text-sm font-bold text-white">Submit issue</button></div></form></div>}
  </>;
}

function MaintenancePage({ mode }) {
  const [status, setStatus] = useState(mode === 'requests' ? 'OPEN' : '');
  const [registration, setRegistration] = useState('');
  const [serviceDate, setServiceDate] = useState('');
  const endpoint = mode === 'requests'
    ? () => fleetManagerApi.maintenanceRequests({ status }).then((response) => response.data)
    : () => fleetManagerApi.maintenance({ status }).then((response) => response.data);
  const { data, loading, error, reload } = useRemote(endpoint, [status, mode]);
  const { data: vehicleData } = useRemote(() => fleetManagerApi.vehicles().then((response) => response.data), []);
  const action = useAction(reload);
  const [form, setForm] = useState({ vehicleId: '', maintenanceType: 'REGULAR_SERVICE', description: '', scheduledAt: localInputTime(24), serviceProvider: '', estimatedCost: '', notes: '' });
  const [requestForm, setRequestForm] = useState({ vehicleId: '', description: '', priority: 'MEDIUM' });
  const vehicles = Array.isArray(vehicleData) ? vehicleData : [];
  const submitSchedule = async (event) => {
    event.preventDefault();
    const saved = await action.run(() => fleetManagerApi.createMaintenance({
      ...form, vehicleId: Number(form.vehicleId), estimatedCost: form.estimatedCost ? Number(form.estimatedCost) : null,
    }), 'Maintenance scheduled; vehicle is unavailable until resolved.');
    if (saved) setForm((value) => ({ ...value, vehicleId: '', description: '', notes: '' }));
  };
  const submitRequest = async (event) => {
    event.preventDefault();
    const saved = await action.run(() => fleetManagerApi.createMaintenanceRequest({
      ...requestForm, vehicleId: Number(requestForm.vehicleId),
    }), 'Maintenance request created.');
    if (saved) setRequestForm({ vehicleId: '', description: '', priority: 'MEDIUM' });
  };
  const updateRecord = (row, next) => action.run(() => mode === 'requests'
    ? fleetManagerApi.updateMaintenanceRequest(read(row, 'id'), { status: next })
    : fleetManagerApi.updateMaintenanceStatus(read(row, 'id'), { status: next }), `Status updated to ${next.toLowerCase()}.`);
  const title = mode === 'schedule' ? 'Maintenance schedule' : mode === 'requests' ? 'Maintenance requests' : 'Maintenance history';
  const rows = (Array.isArray(data) ? data : []).filter((row) =>
    (row.registration_number || '').toLowerCase().includes(registration.trim().toLowerCase())
      && (!serviceDate || String(row.scheduled_at || '').startsWith(serviceDate)));
  return <>
    <Heading title={title} description="Maintenance records belong to your Fleet Manager account. Scheduled and in-progress service blocks new assignments and rentals.">
      <select value={status} onChange={(event) => setStatus(event.target.value)} className={`${input} sm:w-52`}><option value="">All statuses</option>{(mode === 'requests' ? ['OPEN', 'IN_PROGRESS', 'RESOLVED', 'CANCELLED'] : ['SCHEDULED', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED']).map((item) => <option key={item}>{item}</option>)}</select>
    </Heading>
    <Banner error={error || action.error} message={action.message} onRetry={reload} />
    {mode === 'history' && <div className="mb-4 flex flex-wrap items-end gap-3">
      <input aria-label="Search registration" placeholder="Search registration" value={registration} onChange={(event) => setRegistration(event.target.value)} className={`${input} sm:w-56`} />
      <label className="text-sm">Service date<input type="date" value={serviceDate} onChange={(event) => setServiceDate(event.target.value)} className={input} /></label>
      <Link to="/fleet-manager/maintenance/schedule" className="rounded-xl bg-[#FF6B00] px-4 py-2 font-bold text-white">Schedule maintenance</Link>
    </div>}
    {mode === 'schedule' && <form onSubmit={submitSchedule} className="mb-5 grid gap-4 rounded-2xl border border-slate-200 bg-white p-5 shadow-sm md:grid-cols-2 xl:grid-cols-4">
      <label className="text-sm font-semibold">Vehicle<select required value={form.vehicleId} onChange={(event) => setForm((v) => ({ ...v, vehicleId: event.target.value }))} className={`${input} mt-1.5`}><option value="">Choose vehicle</option>{vehicles.map((row) => <option key={read(row, 'id')} value={read(row, 'id')}>{read(row, 'vehicle_name')} · {read(row, 'registration_number')}</option>)}</select></label>
      <label className="text-sm font-semibold">Maintenance type<select value={form.maintenanceType} onChange={(event) => setForm((v) => ({ ...v, maintenanceType: event.target.value }))} className={`${input} mt-1.5`}>{[['REGULAR_SERVICE','Regular Service'],['OIL_CHANGE','Oil Change'],['BRAKE_INSPECTION','Brake Inspection'],['TIRE_REPLACEMENT','Tire Replacement'],['ENGINE_REPAIR','Engine Repair'],['ELECTRICAL_REPAIR','Electrical Repair'],['INSURANCE_RENEWAL','Insurance Renewal'],['FITNESS_CERTIFICATE_RENEWAL','Fitness Certificate Renewal'],['OTHER','Other']].map(([value,label]) => <option key={value} value={value}>{label}</option>)}</select></label>
      <label className="text-sm font-semibold">Scheduled date/time<input required type="datetime-local" value={form.scheduledAt} onChange={(event) => setForm((v) => ({ ...v, scheduledAt: event.target.value }))} className={`${input} mt-1.5`} /></label>
      <label className="text-sm font-semibold">Service provider<input maxLength={255} value={form.serviceProvider} onChange={(event) => setForm((v) => ({ ...v, serviceProvider: event.target.value }))} className={`${input} mt-1.5`} /></label>
      <label className="text-sm font-semibold md:col-span-2">Description<input required maxLength={2000} value={form.description} onChange={(event) => setForm((v) => ({ ...v, description: event.target.value }))} className={`${input} mt-1.5`} /></label>
      <label className="text-sm font-semibold">Estimated cost<input type="number" min="0" step="0.01" value={form.estimatedCost} onChange={(event) => setForm((v) => ({ ...v, estimatedCost: event.target.value }))} className={`${input} mt-1.5`} /></label>
      <label className="text-sm font-semibold">Notes<input maxLength={2000} value={form.notes} onChange={(event) => setForm((v) => ({ ...v, notes: event.target.value }))} className={`${input} mt-1.5`} /></label>
      <div className="md:col-span-2 xl:col-span-4"><button disabled={action.saving || !vehicles.length} className="inline-flex items-center gap-2 rounded-xl bg-[#FF6B00] px-4 py-2.5 text-sm font-bold text-white disabled:opacity-50"><Plus size={16} />Schedule maintenance</button></div>
    </form>}
    {mode === 'requests' && <form onSubmit={submitRequest} className="mb-5 grid gap-4 rounded-2xl border border-slate-200 bg-white p-5 shadow-sm md:grid-cols-4">
      <label className="text-sm font-semibold">Vehicle<select required value={requestForm.vehicleId} onChange={(event) => setRequestForm((v) => ({ ...v, vehicleId: event.target.value }))} className={`${input} mt-1.5`}><option value="">Choose vehicle</option>{vehicles.map((row) => <option key={read(row, 'id')} value={read(row, 'id')}>{read(row, 'vehicle_name')}</option>)}</select></label>
      <label className="text-sm font-semibold">Priority<select value={requestForm.priority} onChange={(event) => setRequestForm((v) => ({ ...v, priority: event.target.value }))} className={`${input} mt-1.5`}>{['LOW','MEDIUM','HIGH','CRITICAL'].map((item) => <option key={item}>{item}</option>)}</select></label>
      <label className="text-sm font-semibold md:col-span-2">Issue description<input required maxLength={2000} value={requestForm.description} onChange={(event) => setRequestForm((v) => ({ ...v, description: event.target.value }))} className={`${input} mt-1.5`} /></label>
      <div className="md:col-span-4"><button disabled={action.saving || !vehicles.length} className="rounded-xl bg-[#FF6B00] px-4 py-2.5 text-sm font-bold text-white disabled:opacity-50">Create request</button></div>
    </form>}
    {loading ? <Loading /> : <DataTable rows={rows} columns={mode === 'requests'
      ? [[ 'id', 'Request' ], ['vehicle_name', 'Vehicle'], ['reported_by', 'Reported by'], ['description', 'Issue'], ['priority', 'Priority'], ['created_at', 'Requested'], ['status', 'Status']]
      : [[  'vehicle_name', 'Vehicle' ], ['registration_number', 'Registration'], ['maintenance_type', 'Service type'], ['description', 'Description'], ['scheduled_at', 'Scheduled'], ['service_provider', 'Provider'], ['estimated_cost', 'Estimate'], ['actual_cost', 'Actual cost'], ['status', 'Status']]}
      actions={(row) => mode === 'requests'
        ? <div className="flex gap-2">{read(row, 'status') === 'OPEN' && <button onClick={() => updateRecord(row, 'IN_PROGRESS')} className="rounded-lg bg-orange-50 px-2.5 py-1.5 text-xs font-bold text-[#B54700]">Start</button>}{['OPEN','IN_PROGRESS'].includes(read(row, 'status')) && <button onClick={() => updateRecord(row, 'RESOLVED')} className="rounded-lg bg-emerald-50 px-2.5 py-1.5 text-xs font-bold text-emerald-700">Resolve</button>}</div>
        : <div className="flex gap-2">{read(row, 'status') === 'SCHEDULED' && <button onClick={() => updateRecord(row, 'IN_PROGRESS')} className="rounded-lg bg-orange-50 px-2.5 py-1.5 text-xs font-bold text-[#B54700]">Start</button>}{['SCHEDULED','IN_PROGRESS'].includes(read(row, 'status')) && <button onClick={() => updateRecord(row, 'COMPLETED')} className="rounded-lg bg-emerald-50 px-2.5 py-1.5 text-xs font-bold text-emerald-700">Complete</button>}{['SCHEDULED','IN_PROGRESS'].includes(read(row, 'status')) && <button onClick={() => updateRecord(row, 'CANCELLED')} className="rounded-lg bg-red-50 px-2.5 py-1.5 text-xs font-bold text-red-700">Cancel</button>}</div>} empty={mode === 'requests' ? 'No maintenance requests match this filter.' : 'No maintenance records match this filter.'} />}
  </>;
}

function UtilizationPage() {
  const [from, setFrom] = useState(() => new Date(Date.now() - 29 * 86400000).toISOString().slice(0, 10));
  const [to, setTo] = useState(() => new Date().toISOString().slice(0, 10));
  const { data, loading, error, reload } = useRemote(() => fleetManagerApi.utilization({ from, to }).then((response) => response.data), [from, to]);
  const measures = [['Fleet vehicles', 'total_vehicles', ''], ['Available now', 'available_vehicles', ''], ['Vehicles on rent', 'vehicles_on_rent', ''], ['Under maintenance', 'vehicles_under_maintenance', ''], ['Rental days', 'total_rental_days', ''], ['Operational vehicle-days', 'total_available_days', ''], ['Utilization', 'utilization_percent', '%']];
  return <>
    <Heading title="Vehicle utilization" description="Rental days overlapping the selected dates divided by operational vehicle-days, less scheduled maintenance downtime.">
      <div className="flex gap-2"><label className="text-xs font-semibold">From<input type="date" value={from} max={to} onChange={(event) => setFrom(event.target.value)} className={`${input} mt-1`} /></label><label className="text-xs font-semibold">To<input type="date" value={to} min={from} onChange={(event) => setTo(event.target.value)} className={`${input} mt-1`} /></label></div>
    </Heading>
    <Banner error={error} onRetry={reload} />
    {loading ? <Loading /> : <>
      <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">{measures.map(([label, key, suffix]) => <article key={key} className="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm"><p className="text-sm text-slate-500">{label}</p><p className="mt-2 text-2xl font-black">{Number(read(data, key) || 0).toFixed(suffix === '%' ? 2 : 0)}{suffix}</p></article>)}</div>
      <section className="mt-5 rounded-2xl border border-slate-200 bg-white p-5 shadow-sm"><h2 className="mb-4 font-bold">Vehicle utilization detail</h2><DataTable rows={data?.vehicles || []} columns={[[ 'vehicle_name', 'Vehicle' ], ['category', 'Category'], ['rental_days', 'Rental days'], ['available_days', 'Operational days']]} /></section>
      <section className="mt-5 rounded-2xl border border-slate-200 bg-white p-5 shadow-sm"><h2 className="mb-4 font-bold">Category utilization</h2><DataTable rows={data?.categories || []} columns={[[ 'category', 'Category' ], ['rental_days', 'Rental days'], ['available_days', 'Operational days'], ['utilization_percent', 'Utilization %']]} /></section>
      <p className="mt-3 text-xs text-slate-500">{data?.calculation}</p>
    </>}
  </>;
}

function ReportsPage() {
  const [type, setType] = useState('fleet-summary');
  const [from, setFrom] = useState(() => new Date(Date.now() - 30 * 86400000).toISOString().slice(0, 10));
  const [to, setTo] = useState(() => new Date().toISOString().slice(0, 10));
  const { data, loading, error, reload } = useRemote(() => fleetManagerApi.report(type, { from, to }).then((response) => response.data), [type, from, to]);
  const rows = useMemo(() => Array.isArray(data) ? data : [], [data]);
  const downloadCsv = () => {
    if (!rows.length) return;
    const headers = [...new Set(rows.flatMap((row) => Object.keys(row)))];
    const escape = (value) => `"${String(value ?? '').replaceAll('"', '""')}"`;
    const contents = [headers.map(escape).join(','), ...rows.map((row) => headers.map((header) => escape(row[header])).join(','))].join('\r\n');
    const url = URL.createObjectURL(new Blob([contents], { type: 'text/csv;charset=utf-8' }));
    const anchor = window.document.createElement('a');
    anchor.href = url;
    anchor.download = `fleet-${type}-${from}-${to}.csv`;
    anchor.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  };
  return <>
    <Heading title="Operational reports" description="Reports use the shared, Admin-approved operational pool and do not include payment records.">
      <button onClick={downloadCsv} disabled={!rows.length} className="inline-flex items-center gap-2 rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm font-bold disabled:opacity-50"><Download size={16} />Export CSV</button>
    </Heading>
    <div className="mb-4 grid gap-3 rounded-2xl border border-slate-200 bg-white p-4 sm:grid-cols-3">
      <label className="text-xs font-semibold">Report<select value={type} onChange={(event) => setType(event.target.value)} className={`${input} mt-1`}><option value="fleet-summary">Fleet summary</option><option value="assignments">Vehicle assignments</option><option value="driver-assignments">Driver assignments</option><option value="maintenance">Maintenance</option><option value="utilization">Vehicle utilization</option><option value="active-rentals">Active rentals</option><option value="operational-cost">Operational costs</option></select></label>
      <label className="text-xs font-semibold">Start date<input type="date" value={from} max={to} onChange={(event) => setFrom(event.target.value)} className={`${input} mt-1`} /></label>
      <label className="text-xs font-semibold">End date<input type="date" value={to} min={from} onChange={(event) => setTo(event.target.value)} className={`${input} mt-1`} /></label>
    </div>
    <Banner error={error} onRetry={reload} />
    {loading ? <Loading /> : <DataTable rows={rows} columns={rows.length ? Object.keys(rows[0]).map((key) => [key, key.replaceAll('_', ' ')]) : [[ 'empty', 'Records' ]]} empty="No report data found for this period." />}
  </>;
}

function NotificationsPage() {
  const { data, loading, error, reload } = useRemote(() => fleetManagerApi.notifications().then((response) => response.data), []);
  const action = useAction(reload);
  const items = data?.items || [];
  return <>
    <Heading title="Notifications" description={`${Number(data?.unread) || 0} unread operations notifications.`}>
      <button onClick={() => action.run(() => fleetManagerApi.markAllNotificationsRead(), 'All notifications marked as read.')} disabled={!Number(data?.unread)} className="rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm font-bold disabled:opacity-50">Mark all read</button>
    </Heading>
    <Banner error={error || action.error} message={action.message} onRetry={reload} />
    {loading ? <Loading /> : items.length ? <div className="space-y-3">{items.map((item) => <article key={item.id} className="flex flex-col justify-between gap-3 rounded-2xl border border-slate-200 bg-white p-4 sm:flex-row sm:items-center"><div><div className="flex items-center gap-2"><h2 className="font-bold">{item.title}</h2><Status value={item.notification_type} /></div><p className="mt-1 text-sm text-slate-600">{item.message}</p><p className="mt-2 text-xs text-slate-400">{when(item.created_at)}</p></div>{!item.is_read && <button onClick={() => action.run(() => fleetManagerApi.markNotificationRead(item.id), 'Notification marked as read.')} className="self-start rounded-lg px-3 py-2 text-xs font-bold text-[#B54700] hover:bg-orange-50">Mark read</button>}</article>)}</div> : <p className="rounded-2xl border border-dashed border-slate-300 bg-white p-12 text-center text-sm text-slate-500">No notifications.</p>}
  </>;
}

function ProfilePage({ settings = false }) {
  const { data, loading, error, reload } = useRemote(() => fleetManagerApi.profile().then((response) => response.data), []);
  const action = useAction(reload);
  const [name, setName] = useState('');
  const [phone, setPhone] = useState('');
  const [prefs, setPrefs] = useState({ email_notifications: true, compact_tables: false });
  const [password, setPassword] = useState({ currentPassword: '', newPassword: '' });
  useEffect(() => {
    if (data) { setName(data.fullName || ''); setPhone(data.phone || ''); }
  }, [data]);
  useEffect(() => {
    if (settings) fleetManagerApi.preferences().then(({ data: value }) => setPrefs(value))
      .catch((requestError) => action.setError(requestError?.response?.data?.detail || 'Could not load preferences.'));
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [settings]);
  if (loading) return <Loading />;
  const saveProfile = (event) => {
    event.preventDefault();
    action.run(() => fleetManagerApi.updateProfile({ fullName: name, phone }), 'Profile updated.');
  };
  const savePreferences = (event) => {
    event.preventDefault();
    action.run(() => fleetManagerApi.updatePreferences({
      emailNotifications: Boolean(prefs.email_notifications),
      compactTables: Boolean(prefs.compact_tables),
    }), 'Preferences saved.');
  };
  const savePassword = async (event) => {
    event.preventDefault();
    const saved = await action.run(() => fleetManagerApi.changePassword(password), 'Password changed.');
    if (saved) setPassword({ currentPassword: '', newPassword: '' });
  };
  return <>
    <Heading title={settings ? 'Settings' : 'My profile'} description={settings ? 'Manage preferences and securely change your account password.' : 'Email, role, and account status are managed by the configured account process.'} />
    <Banner error={error || action.error} message={action.message} onRetry={reload} />
    {!settings ? <div className="grid gap-5 xl:grid-cols-2">
      <form onSubmit={saveProfile} className="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm">
        <h2 className="mb-4 font-bold">Profile information</h2>
        <label className="block text-sm font-semibold">Full name<input required maxLength={255} value={name} onChange={(event) => setName(event.target.value)} className={`${input} mt-1.5`} /></label>
        <label className="mt-4 block text-sm font-semibold">Email address<input readOnly value={data?.email || ''} className={`${input} mt-1.5 bg-slate-50 text-slate-500`} /></label>
        <label className="mt-4 block text-sm font-semibold">Phone number<input maxLength={30} value={phone} onChange={(event) => setPhone(event.target.value)} className={`${input} mt-1.5`} /></label>
        <div className="mt-4 grid grid-cols-2 gap-3 text-sm"><p><span className="block text-xs text-slate-500">Role</span><Status value={data?.role} /></p><p><span className="block text-xs text-slate-500">Account status</span><Status value={data?.status} /></p></div>
        <button disabled={action.saving} className="mt-5 rounded-xl bg-[#FF6B00] px-4 py-2.5 text-sm font-bold text-white disabled:opacity-50">Save profile</button>
      </form>
      <section className="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm"><span className="flex h-14 w-14 items-center justify-center rounded-full bg-orange-100 text-lg font-bold text-[#B54700]">{(data?.fullName || 'FM').split(/\s+/).slice(0, 2).map((part) => part[0]).join('').toUpperCase()}</span><h2 className="mt-4 text-lg font-bold">{data?.fullName}</h2><p className="text-sm text-slate-500">{data?.email}</p>{data?.createdAt && <p className="mt-4 text-sm text-slate-600">Account created {when(data.createdAt)}</p>}</section>
    </div> : <div className="grid gap-5 xl:grid-cols-2">
      <form onSubmit={savePreferences} className="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm"><h2 className="font-bold">Preferences</h2>{[['email_notifications','Email notifications'],['compact_tables','Compact tables']].map(([key,label]) => <label key={key} className="mt-4 flex items-center justify-between gap-3 text-sm"><span>{label}</span><input type="checkbox" checked={Boolean(prefs[key])} onChange={(event) => setPrefs((value) => ({ ...value, [key]: event.target.checked }))} className="h-4 w-4 accent-[#FF6B00]" /></label>)}<button disabled={action.saving} className="mt-5 rounded-xl bg-[#FF6B00] px-4 py-2.5 text-sm font-bold text-white disabled:opacity-50">Save preferences</button></form>
      <form onSubmit={savePassword} className="rounded-2xl border border-slate-200 bg-white p-5 shadow-sm"><h2 className="font-bold">Change password</h2><p className="mt-1 text-xs text-slate-500">This updates the database password hash. Startup configuration will not reset it on restart.</p><label className="mt-4 block text-sm font-semibold">Current password<input required type="password" autoComplete="current-password" value={password.currentPassword} onChange={(event) => setPassword((value) => ({ ...value, currentPassword: event.target.value }))} className={`${input} mt-1.5`} /></label><label className="mt-4 block text-sm font-semibold">New password<input required minLength={12} maxLength={100} type="password" autoComplete="new-password" value={password.newPassword} onChange={(event) => setPassword((value) => ({ ...value, newPassword: event.target.value }))} className={`${input} mt-1.5`} /></label><button disabled={action.saving} className="mt-5 rounded-xl bg-[#FF6B00] px-4 py-2.5 text-sm font-bold text-white disabled:opacity-50">Update password</button></form>
    </div>}
  </>;
}

function AnalyticsPage() {
  const localDate = (date) => new Date(date.getTime() - date.getTimezoneOffset() * 60000).toISOString().slice(0, 10);
  const now = new Date();
  const today = localDate(now);
  const [from, setFrom] = useState(() => localDate(new Date(now.getFullYear(), now.getMonth(), now.getDate() - 29)));
  const [to, setTo] = useState(today);
  const { data, loading, error, reload } = useRemote(
    () => fleetManagerApi.utilization({ from, to }).then(({ data }) => data), [from, to],
  );
  const applyPreset = (days) => {
    setFrom(localDate(new Date(now.getFullYear(), now.getMonth(), days ? now.getDate() - days + 1 : 1)));
    setTo(today);
  };
  const values = [
    ['Total assigned vehicles', data?.total_assigned], ['Vehicle utilization', (data?.utilization_percent || 0) + '%'],
    ['Available now', (data?.available_percent || 0) + '%'], ['Active rentals', data?.vehicles_on_rent],
    ['Completed rentals', data?.completed_rentals], ['Maintenance expenses', cash(data?.maintenance_expenses)],
    ['Average downtime per vehicle', (data?.average_downtime || 0) + ' days'], ['Driver assignments', data?.driver_assignments],
  ];
  return <>
    <Heading title="Performance analytics" />
    <div className="mb-4 flex flex-wrap items-end gap-3">
      {[[1, 'Today'], [7, 'Last 7 days'], [30, 'Last 30 days'], [0, 'This month']].map(([days, label]) =>
        <button key={label} onClick={() => applyPreset(days)} className="rounded-lg border bg-white px-3 py-2 text-sm font-semibold">{label}</button>)}
      <label className="text-sm">From<input required type="date" value={from} max={to} onChange={(event) => event.target.value && setFrom(event.target.value)} className={input} /></label>
      <label className="text-sm">To<input required type="date" value={to} min={from} onChange={(event) => event.target.value && setTo(event.target.value)} className={input} /></label>
    </div>
    <Banner error={error} onRetry={reload} />
    {loading ? <Loading /> : !error && <>
      <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">{values.map(([label, value]) => <article key={label} className="rounded-2xl border border-slate-200 bg-white p-5">
        <p className="text-sm text-slate-500">{label}</p><p className="mt-2 text-2xl font-black">{value ?? 0}</p>
      </article>)}</div>
      <div className="mt-5 grid gap-4 xl:grid-cols-2">
        <Bars title="Booking trends" rows={data?.bookingTrend} labelKey="month" valueKey="count" />
        <Bars title="Maintenance expenses" rows={data?.maintenanceTrend} labelKey="month" valueKey="count" format={cash} />
        <Bars title="Utilization by vehicle category" rows={data?.categories} labelKey="category" valueKey="utilization_percent" format={(value) => value + '%'} />
      </div>
      <p className="mt-3 text-xs text-slate-500">{data?.calculation}</p>
    </>}
  </>;
}

export default function FleetManagerWorkspace() {
  const { pathname } = useLocation();
  if (pathname.endsWith('/dashboard')) return <Dashboard />;
  if (pathname.endsWith('/vehicles')) return <VehiclePage />;
  if (pathname.endsWith('/availability')) return <BookingManagement />;
  if (pathname.endsWith('/vehicle-assignments')) return <AssignmentPage />;
  if (pathname.endsWith('/drivers')) return <DriversPage />;
  if (pathname.endsWith('/active-rentals')) return <ActiveRentals />;
  if (pathname.endsWith('/maintenance/schedule')) return <MaintenancePage mode="schedule" />;
  if (pathname.endsWith('/maintenance/requests')) return <MaintenancePage mode="requests" />;
  if (pathname.endsWith('/maintenance/history')) return <MaintenancePage mode="history" />;
  if (pathname.endsWith('/utilization')) return <UtilizationPage />;
  if (pathname.endsWith('/reports')) return <ReportsPage />;
  if (pathname.endsWith('/analytics')) return <AnalyticsPage />;
  if (pathname.endsWith('/notifications')) return <NotificationsPage />;
  if (pathname.endsWith('/profile')) return <ProfilePage />;
  if (pathname.endsWith('/settings')) return <ProfilePage settings />;
  return <Dashboard />;
}
