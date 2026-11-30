import { useEffect, useState } from 'react';
import { ArrowLeft, CarFront, Download, FileText, Pencil, Plus, Search, Trash2 } from 'lucide-react';
import { Link, useLocation, useParams } from 'react-router-dom';
import { adminApi } from '../../api/adminApi';

const root = '/admin/vehicles';
const card = 'rounded-2xl border border-slate-200 bg-white';
const button = 'inline-flex items-center justify-center gap-2 rounded-xl border border-slate-200 bg-white px-4 py-2.5 text-sm font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-50';
const primary = 'inline-flex items-center justify-center gap-2 rounded-xl bg-[#FF6B00] px-4 py-2.5 text-sm font-bold text-white hover:bg-[#D95400] disabled:opacity-50';
const field = 'min-w-0 rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm focus:outline-orange-500';
const statuses = ['PENDING', 'APPROVED', 'REJECTED', 'SUSPENDED'];
const display = (value) => value === true ? 'Yes' : value === false ? 'No' : value ?? '—';
const money = (value) => value == null ? '—' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' }).format(value);
const errorText = (error, fallback) => error?.response?.data?.detail || error?.response?.data?.message || fallback;

function Status({ value }) {
  const status = (value || 'PENDING').toUpperCase();
  const tone = { APPROVED: 'bg-emerald-50 text-emerald-800', AVAILABLE: 'bg-emerald-50 text-emerald-800', PENDING: 'bg-amber-50 text-amber-800', REJECTED: 'bg-red-50 text-red-800' };
  return <span className={`inline-flex whitespace-nowrap rounded-full px-2.5 py-1 text-xs font-bold ${tone[status] || 'bg-slate-100 text-slate-700'}`}>{status.replaceAll('_', ' ')}</span>;
}

export { Status as VehicleApprovalStatus };

export function VehiclePhoto({ id, mediaId, photoUrl, name, className, decorative = false }) {
  const [image, setImage] = useState(null);
  const [failedUrl, setFailedUrl] = useState(null);
  const remoteUrl = photoUrl?.startsWith('https://') && photoUrl !== failedUrl ? photoUrl : null;
  useEffect(() => {
    if (!mediaId || remoteUrl) return undefined;
    let active = true;
    let url;
    adminApi.vehicleMediaFile(id, mediaId).then(({ data }) => {
      if (!active) return;
      url = URL.createObjectURL(data);
      setImage({ mediaId, url });
    }).catch(() => {});
    return () => {
      active = false;
      if (url) URL.revokeObjectURL(url);
    };
  }, [id, mediaId, remoteUrl]);

  return <div className={`flex items-center justify-center overflow-hidden rounded-xl bg-slate-100 text-slate-400 ${className}`}>
    {remoteUrl || (mediaId && image?.mediaId === mediaId)
      ? <img src={remoteUrl || image.url} onError={remoteUrl ? () => setFailedUrl(remoteUrl) : undefined} alt={decorative ? '' : name} className="h-full w-full object-cover" />
      : <CarFront size={23} aria-hidden="true" />}
  </div>;
}

export default function AdminVehicles() {
  const [query, setQuery] = useState('');
  const [search, setSearch] = useState('');
  const [status, setStatus] = useState('');
  const [attempt, setAttempt] = useState(0);
  const [result, setResult] = useState(null);
  const key = JSON.stringify([search, status, attempt]);

  useEffect(() => {
    let active = true;
    adminApi.vehicles({ status, search }).then(({ data }) => {
      if (active) setResult({ key, rows: data });
    }).catch((error) => {
      if (active) setResult({ key, error: errorText(error, 'Could not load vehicles.') });
    });
    return () => { active = false; };
  }, [key, search, status]);
  const current = result?.key === key ? result : null;

  return <div className="space-y-6">
    <header className="flex flex-wrap items-end justify-between gap-4">
      <div><h1 className="text-3xl font-extrabold tracking-tight sm:text-4xl">Vehicle Management</h1><p className="mt-2 text-sm text-slate-600">Manage fleet listings, pricing, photos, and vehicle documents.</p></div>
      <Link to={`${root}/new`} className={primary}><Plus size={19} />Add vehicle</Link>
    </header>
    <section className={card} aria-label="Vehicle listings">
      <div className="flex flex-wrap items-center justify-between gap-3 border-b border-slate-200 p-4">
        <h2 className="font-bold">Listings {current?.rows && <span className="ml-1 text-sm font-normal text-slate-500">({current.rows.length})</span>}</h2>
        <form className="flex flex-wrap items-center gap-2" onSubmit={(event) => { event.preventDefault(); setSearch(query.trim()); }}>
          <input className={field} value={query} onChange={(event) => { setQuery(event.target.value); if (!event.target.value) setSearch(''); }} type="search" aria-label="Search vehicles" placeholder="Vehicle, vendor, or registration" />
          <button className={button}><Search size={16} />Search</button>
          <select aria-label="Approval status" className={field} value={status} onChange={(event) => setStatus(event.target.value)}>
            <option value="">All statuses</option>
            {statuses.map((value) => <option key={value} value={value}>{value}</option>)}
          </select>
        </form>
      </div>
      {!current ? <p role="status" className="p-7 text-sm text-slate-600">Loading vehicles…</p>
        : current.error ? <div role="alert" className="p-7 text-sm text-red-700">{current.error} <button className="ml-2 font-semibold underline" onClick={() => setAttempt(attempt + 1)}>Retry</button></div>
        : current.rows.length === 0 ? <p className="p-9 text-center text-sm text-slate-600">No vehicles match your search.</p>
        : <div className="overflow-x-auto"><table className="w-full min-w-[720px] text-left text-sm">
          <thead className="bg-slate-50 text-xs font-bold uppercase tracking-wide text-slate-500"><tr>
            {['Vehicle', 'Vendor / location', 'Daily rate', 'Approval', 'Documents', 'Actions'].map((label) => <th key={label} scope="col" className="px-4 py-3">{label}</th>)}
          </tr></thead>
          <tbody className="divide-y divide-slate-100">
            {current.rows.map((vehicle) => <tr key={vehicle.id} className="hover:bg-slate-50/70">
              <td className="px-4 py-3"><div className="flex items-center gap-3">
                <VehiclePhoto id={vehicle.id} mediaId={vehicle.cover_id} photoUrl={vehicle.cover_url} name={vehicle.title} decorative className="h-12 w-16 shrink-0" />
                <div><Link className="font-bold hover:text-orange-700 hover:underline" to={`${root}/${vehicle.id}`}>{vehicle.title}</Link><p className="text-xs text-slate-500">{[vehicle.category, vehicle.registration_number || `#${vehicle.id}`].filter(Boolean).join(' · ')}</p></div>
              </div></td>
              <td className="px-4 py-3"><p>{display(vehicle.vendor_name)}</p><p className="text-xs text-slate-500">{vehicle.city}</p></td>
              <td className="whitespace-nowrap px-4 py-3 font-semibold">{money(vehicle.daily_rate)}</td>
              <td className="px-4 py-3"><Status value={vehicle.approval_status} /><p className="mt-1 text-xs text-slate-500">{display(vehicle.availability_status)}</p></td>
              <td className="px-4 py-3">{vehicle.document_count}</td>
              <td className="px-4 py-3"><Link to={`${root}/${vehicle.id}`} className={button}>Review</Link></td>
            </tr>)}
          </tbody>
        </table></div>}
    </section>
  </div>;
}

const groups = [
  ['Listing information', [['vendor_name', 'Vendor'], ['category', 'Category'], ['subcategory', 'Vehicle type'], ['city', 'City'], ['location', 'Pickup address'], ['description', 'Description']]],
  ['Specifications', [['brand', 'Brand'], ['model', 'Model'], ['year', 'Year'], ['registration_number', 'Registration'], ['color', 'Colour'], ['fuel_type', 'Fuel'], ['transmission', 'Transmission'], ['seating_capacity', 'Seats'], ['mileage', 'Mileage'], ['features', 'Features']]],
  ['Rental and availability', [['daily_rate', 'Price per day', money], ['hourly_rate', 'Price per hour', money], ['security_deposit', 'Deposit', money], ['km_limit_per_day', 'Daily km limit'], ['extra_km_charge', 'Extra km charge', money], ['with_driver_rate', 'With-driver rate', money], ['without_driver_available', 'Self-drive offered'], ['with_driver_available', 'With driver offered'], ['availability_status', 'Availability'], ['operational_status', 'Operational status'], ['rating', 'Rating']]],
];
const documents = { REGISTRATION: 'Registration certificate', INSURANCE: 'Insurance', PUC: 'PUC certificate' };

export function AdminVehicleDetails() {
  const { id } = useParams();
  const { state } = useLocation();
  const [result, setResult] = useState(null);
  const [attempt, setAttempt] = useState(0);
  const [filesResult, setFilesResult] = useState(null);
  const [busy, setBusy] = useState(false);
  const [reject, setReject] = useState(false);
  const [reason, setReason] = useState('');
  const [message, setMessage] = useState(state?.message || '');
  const [error, setError] = useState('');
  const key = `${id}/${attempt}`;

  useEffect(() => {
    let active = true;
    adminApi.vehicle(id).then(({ data }) => {
      if (active) setResult({ key, vehicle: data });
    }).catch((requestError) => {
      if (active) setResult({ key, error: errorText(requestError, 'Could not load vehicle details.') });
    });
    adminApi.vehicleMedia(id).then(({ data }) => {
      if (active) setFilesResult({ key, media: data });
    }).catch((requestError) => {
      if (active) setFilesResult({ key, error: errorText(requestError, 'Could not load vehicle photos and documents.') });
    });
    return () => { active = false; };
  }, [id, key]);

  async function mutate(action, success) {
    setBusy(true);
    setError('');
    setMessage('');
    try {
      const response = await action();
      setMessage(typeof success === 'function' ? success(response.data) : success);
      setReject(false);
      setReason('');
      setAttempt((value) => value + 1);
    } catch (requestError) {
      setError(errorText(requestError, 'Could not update this vehicle.'));
    } finally {
      setBusy(false);
    }
  }

  async function download(file) {
    setError('');
    try {
      const { data } = await adminApi.vehicleMediaFile(id, file.id);
      const url = URL.createObjectURL(data);
      const anchor = document.createElement('a');
      anchor.href = url;
      anchor.download = file.original_name;
      document.body.append(anchor);
      anchor.click();
      anchor.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch {
      setError('Could not download this file.');
    }
  }

  function applyStatus(status, rejectionReason) {
    return mutate(() => adminApi.setVehicleStatus(id, { status, reason: rejectionReason }), (data) =>
      status === 'APPROVED' && data.fleetAssignmentStatus === 'PENDING_FLEET_ASSIGNMENT'
        ? 'Vehicle approved. Fleet assignment is pending until a manager is configured for the vendor.'
        : 'Vehicle status updated.');
  }

  const fromVendor = /^\d+$/.test(String(state?.vendorApplicationId ?? ''));
  const back = <Link to={fromVendor ? `/admin/vendors/${state.vendorApplicationId}/vehicles` : root}
    className="inline-flex items-center gap-2 text-sm font-semibold text-slate-600 hover:text-orange-700"><ArrowLeft size={16} />{fromVendor ? 'Back to vendor vehicles' : 'Back to vehicles'}</Link>;
  if (result?.key !== key) return <div className="space-y-4">{back}<p role="status">Loading vehicle details…</p></div>;
  if (result.error) return <div className="space-y-4">{back}<p role="alert" className="text-red-700">{result.error}</p><button className={button} onClick={() => setAttempt(attempt + 1)}>Retry</button></div>;

  const { vehicle } = result;
  const files = filesResult?.key === key ? filesResult : null;
  const media = files?.media ?? [];
  const photos = media.filter((file) => file.media_type === 'PHOTO');
  const status = (vehicle.approval_status || 'PENDING').toUpperCase();
  function fileActions(file) {
    return <div className="flex items-center gap-1">
      <button type="button" className="rounded-lg p-2 text-slate-600 hover:bg-slate-100" aria-label={`Download ${file.original_name}`} onClick={() => download(file)}><Download size={17} /></button>
      <button type="button" className="rounded-lg p-2 text-red-700 hover:bg-red-50 disabled:opacity-50" disabled={busy} aria-label={`Remove ${file.original_name}`} onClick={() => {
        if (window.confirm(`Remove ${file.original_name} from this listing?`)) mutate(() => adminApi.deleteVehicleMedia(id, file.id), 'File removed.');
      }}><Trash2 size={17} /></button>
    </div>;
  }

  return <div className="mx-auto max-w-7xl space-y-5">
    {back}
    <header className="flex flex-wrap items-start justify-between gap-3">
      <div><p className="mb-1 text-sm text-slate-500">Vehicle #{vehicle.id}</p><h1 className="text-3xl font-extrabold tracking-tight">{vehicle.title}</h1></div>
      <Link to={`${root}/${id}/edit`} className={primary}><Pencil size={17} />Edit details and uploads</Link>
    </header>
    {error && <p role="alert" className="rounded-xl bg-red-50 p-3 text-sm text-red-800">{error}</p>}
    {message && <p role="status" className="rounded-xl bg-emerald-50 p-3 text-sm text-emerald-800">{message}</p>}
    <div className="grid items-start gap-5 xl:grid-cols-[minmax(0,1.6fr)_minmax(0,1fr)]">
      <div className="space-y-5">
        <section className={`${card} p-5`}>
          <h2 className="mb-4 text-lg font-bold">Vehicle photos</h2>
          {!files ? <p role="status" className="text-sm text-slate-500">Loading photos?</p> : files.error ? <div role="alert" className="text-sm text-red-700">{files.error} <button onClick={() => setAttempt(attempt + 1)} className="font-semibold underline">Retry</button></div> : photos.length ? <div className="grid gap-3 sm:grid-cols-2">{photos.map((file, index) => <div className="min-w-0 rounded-xl border border-slate-200 p-2" key={file.id}>
            <VehiclePhoto id={id} mediaId={file.id} photoUrl={file.secure_url} name={`${vehicle.title}, photo ${index + 1}`} className="aspect-video w-full" />
            <div className="flex items-center justify-between gap-2"><p title={file.original_name} className="truncate px-1 text-xs text-slate-600">{index === 0 ? 'Cover · ' : ''}{file.original_name}</p>{fileActions(file)}</div>
          </div>)}</div> : <p className="text-sm text-slate-500">No photos uploaded.</p>}
        </section>
        {groups.map(([title, fields]) => <section key={title} className={`${card} p-5`}>
          <h2 className="mb-4 text-lg font-bold">{title}</h2>
          <dl className="grid gap-4 sm:grid-cols-2">{fields.map(([fieldKey, label, format = display]) => <div key={fieldKey}>
            <dt className="text-xs font-medium text-slate-500">{label}</dt>
            <dd className="mt-1 whitespace-pre-wrap break-words text-sm font-semibold">{format(vehicle[fieldKey])}</dd>
          </div>)}</dl>
        </section>)}
      </div>
      <div className="space-y-5">
        <section className={`${card} p-5`}>
          <div className="mb-3 flex flex-wrap items-center justify-between gap-2"><h2 className="text-lg font-bold">Listing approval</h2><Status value={status} /></div>
          {vehicle.approval_reason && <p className="mb-3 text-sm text-slate-600">{vehicle.approval_reason}</p>}
          <div className="flex flex-wrap gap-2">
            {status === 'APPROVED'
              ? <button className={button} disabled={busy} onClick={() => applyStatus('SUSPENDED')}>Suspend</button>
              : <button className={primary} disabled={busy} onClick={() => applyStatus('APPROVED')}>{status === 'PENDING' ? 'Approve listing' : 'Activate listing'}</button>}
            {status === 'PENDING' && !reject && <button className={button} disabled={busy} onClick={() => setReject(true)}>Reject</button>}
          </div>
          {reject && <form className="mt-4" onSubmit={(event) => { event.preventDefault(); if (reason.trim().length >= 3) applyStatus('REJECTED', reason.trim()); }}>
            <label className="block text-sm font-semibold">Rejection reason<textarea className={`${field} mt-2 block w-full`} required minLength={3} maxLength={1000} rows={3} value={reason} onChange={(event) => setReason(event.target.value)} /></label>
            <div className="mt-3 flex flex-wrap gap-2"><button className={primary} disabled={busy || reason.trim().length < 3}>Confirm rejection</button><button type="button" className={button} disabled={busy} onClick={() => setReject(false)}>Cancel</button></div>
          </form>}
        </section>
        <section className={`${card} p-5`}>
          <h2 className="mb-4 text-lg font-bold">Vehicle documents</h2>
          <div className="space-y-3">{!files ? <p role="status" className="text-sm text-slate-500">Loading documents?</p> : files.error ? <p className="text-sm text-red-700">Document list unavailable.</p> : Object.entries(documents).map(([type, label]) => {
            const files = media.filter((file) => file.media_type === type);
            return <div className="rounded-xl border border-slate-200 p-3" key={type}>
              <h3 className="flex items-center gap-2 text-sm font-bold"><FileText size={16} className="text-orange-700" />{label}</h3>
              {files.length ? files.map((file) => <div className="mt-1 flex items-center justify-between gap-2" key={file.id}><span title={file.original_name} className="truncate text-xs text-slate-600">{file.original_name}</span>{fileActions(file)}</div>)
                : <p className="mt-2 text-xs text-slate-500">No file uploaded.</p>}
            </div>;
          })}</div>
        </section>
      </div>
    </div>
  </div>;
}
