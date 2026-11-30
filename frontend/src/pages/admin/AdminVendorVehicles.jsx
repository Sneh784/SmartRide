import { useEffect, useState } from 'react';
import { ArrowLeft, CarFront, ChevronLeft, ChevronRight, FileText, Search } from 'lucide-react';
import { Link, useParams } from 'react-router-dom';
import { adminApi } from '../../api/adminApi';
import { VehicleApprovalStatus, VehiclePhoto } from './AdminVehicles';

const field = 'min-w-0 rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm focus:outline-orange-500';
const button = 'inline-flex items-center justify-center gap-2 rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-50';
const statuses = ['APPROVED', 'PENDING', 'REJECTED', 'SUSPENDED'];
const currency = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });
const date = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium' });
const summary = [
  ['total', 'Total vehicles', 'text-orange-700'],
  ['approved', 'Approved vehicles', 'text-emerald-700'],
  ['pending', 'Pending vehicles', 'text-amber-700'],
  ['rejected', 'Rejected vehicles', 'text-red-700'],
];

function VehicleCard({ vehicle, applicationId }) {
  const rentalTypes = [
    vehicle.with_driver_available && 'With driver',
    vehicle.without_driver_available && 'Without driver',
  ].filter(Boolean).join(' / ');
  const dailyPrice = vehicle.daily_rate == null ? '—' : `${currency.format(vehicle.daily_rate)} / day`;
  const driverPrice = vehicle.with_driver_available && vehicle.with_driver_rate != null
    ? `${currency.format(vehicle.with_driver_rate)} / day` : null;
  const fields = [
    ['Category', vehicle.category],
    ['Registration', vehicle.registration_number],
    ['Rental type', rentalTypes],
    ['Rental price', vehicle.without_driver_available ? dailyPrice : driverPrice || dailyPrice],
    ...(vehicle.without_driver_available && driverPrice ? [['With-driver price', driverPrice]] : []),
    ['Uploaded', vehicle.created_at ? date.format(new Date(vehicle.created_at)) : null],
  ];

  return <article className="min-w-0 overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-sm">
    <VehiclePhoto id={vehicle.id} mediaId={vehicle.cover_id} photoUrl={vehicle.cover_url} name={vehicle.title}
      className="aspect-video w-full !rounded-none" />
    <div className="space-y-4 p-4">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <h3 className="min-w-0 break-words text-lg font-bold">{vehicle.title}</h3>
        <VehicleApprovalStatus value={vehicle.approval_status} />
      </div>
      <dl className="grid grid-cols-2 gap-3">
        {fields.map(([label, value]) => <div key={label} className="min-w-0">
          <dt className="text-xs text-slate-500">{label}</dt>
          <dd className="mt-0.5 break-words text-sm font-semibold">{value || '—'}</dd>
        </div>)}
      </dl>
      <Link to={`/admin/vehicles/${vehicle.id}`} state={{ vendorApplicationId: applicationId }}
        className="inline-flex items-center gap-2 rounded-lg bg-orange-50 px-3 py-2 text-sm font-bold text-[#B54700] hover:bg-orange-100">
        <FileText size={16} aria-hidden="true" />View details / documents
      </Link>
    </div>
  </article>;
}

function VendorVehicles({ applicationId }) {
  const [query, setQuery] = useState('');
  const [filters, setFilters] = useState({ search: '', category: '', status: '', page: 0 });
  const [attempt, setAttempt] = useState(0);
  const [result, setResult] = useState(null);
  const size = 12;
  const key = JSON.stringify([filters, attempt]);

  useEffect(() => {
    let active = true;
    adminApi.vendorVehicles(applicationId, { ...filters, size }).then(({ data }) => {
      if (active) setResult({ key, data });
    }).catch((error) => {
      if (active) setResult({ key, error: error?.response?.data?.detail || error?.response?.data?.message || 'Could not load vendor vehicles.' });
    });
    return () => { active = false; };
  }, [applicationId, filters, key]);

  const current = result?.key === key ? result : null;
  const data = current?.data;
  const vendor = result?.data?.vendor;
  const statistics = result?.data?.statistics;
  const categories = result?.data?.categories ?? [];

  function changeFilter(name, value) {
    setFilters((previous) => previous[name] === value ? previous : { ...previous, [name]: value, page: 0 });
  }

  return <div className="space-y-6">
    <Link to="/admin/vendors" className="inline-flex items-center gap-2 text-sm font-semibold text-slate-600 hover:text-orange-700">
      <ArrowLeft size={17} aria-hidden="true" />Back to Vendor Management
    </Link>
    <header>
      <h1 className="break-words text-3xl font-extrabold tracking-tight sm:text-4xl">{vendor ? `${vendor.name}’s vehicles` : 'Vendor vehicles'}</h1>
      {vendor?.businessName && <p className="mt-2 break-words text-sm text-slate-600">{vendor.businessName}</p>}
    </header>
    {statistics && <section aria-label="Vehicle statistics" className="grid grid-cols-2 gap-3 lg:grid-cols-4">
      {summary.map(([name, label, color]) => <div key={name} className="rounded-2xl border border-slate-200 bg-white p-4">
        <p className="text-sm font-medium text-slate-600">{label}</p>
        <p className={`mt-2 text-2xl font-extrabold tabular-nums ${color}`}>{statistics[name]}</p>
      </div>)}
    </section>}
    <section aria-labelledby="vendor-listings-title" className="space-y-4">
      <h2 id="vendor-listings-title" className="text-lg font-bold">Vehicle listings</h2>
      <form className="flex flex-wrap gap-2 rounded-2xl border border-slate-200 bg-white p-3"
        onSubmit={(event) => { event.preventDefault(); changeFilter('search', query.trim()); }}>
        <input type="search" aria-label="Search by name or registration number" placeholder="Vehicle name or registration"
          className={`${field} w-full sm:w-auto sm:flex-1`} value={query} onChange={(event) => {
            setQuery(event.target.value);
            if (!event.target.value) changeFilter('search', '');
          }} />
        <button className={button}><Search size={16} aria-hidden="true" />Search</button>
        <select className={`${field} max-w-full`} aria-label="Vehicle category" value={filters.category}
          onChange={(event) => changeFilter('category', event.target.value)}>
          <option value="">All categories</option>
          {categories.map((category) => <option key={category}>{category}</option>)}
        </select>
        <select className={field} aria-label="Approval status" value={filters.status}
          onChange={(event) => changeFilter('status', event.target.value)}>
          <option value="">All statuses</option>
          {statuses.map((status) => <option key={status}>{status}</option>)}
        </select>
      </form>
      {!current && <p role="status" className="rounded-2xl border border-slate-200 bg-white p-6 text-sm text-slate-600">Loading vehicles…</p>}
      {current?.error && <div role="alert" className="flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-red-200 bg-red-50 p-4 text-sm text-red-800">
        <p>{current.error}</p><button className={button} onClick={() => setAttempt((value) => value + 1)}>Retry</button>
      </div>}
      {data?.items.length === 0 && <div className="rounded-2xl border border-dashed border-slate-300 bg-white p-8 text-center">
        <CarFront size={28} className="mx-auto mb-3 text-orange-700" aria-hidden="true" />
        <p className="font-bold">{data.statistics.total === 0 ? 'This vendor hasn’t uploaded any vehicles yet.' : 'No vehicles match your filters.'}</p>
      </div>}
      {data?.items.length > 0 && <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-3">
        {data.items.map((vehicle) => <VehicleCard key={vehicle.id} vehicle={vehicle} applicationId={applicationId} />)}
      </div>}
      {data && (data.totalPages > 1 || filters.page > 0) && <nav aria-label="Vehicle pages" className="flex flex-wrap items-center justify-between gap-2">
        <p className="text-sm text-slate-600">{data.totalElements} matching vehicles · Page {filters.page + 1}</p>
        <div className="flex gap-2">
          <button className={button} disabled={filters.page === 0} onClick={() => setFilters((previous) => ({ ...previous, page: previous.page - 1 }))}><ChevronLeft size={16} aria-hidden="true" />Previous</button>
          <button className={button} disabled={filters.page + 1 >= data.totalPages} onClick={() => setFilters((previous) => ({ ...previous, page: previous.page + 1 }))}>Next<ChevronRight size={16} aria-hidden="true" /></button>
        </div>
      </nav>}
    </section>
  </div>;
}

export default function AdminVendorVehicles() {
  const { applicationId } = useParams();
  return <VendorVehicles key={applicationId} applicationId={applicationId} />;
}
