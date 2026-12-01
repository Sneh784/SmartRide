import { useCallback, useEffect, useState } from 'react';
import { useDriverTracking } from '../components/tracking/useTracking';
import useVisibleRefresh from '../hooks/useVisibleRefresh';
import { Bell, CalendarDays, CarFront, ClipboardList, History, LayoutDashboard, MapPin, Menu, Settings, UserRound, Users, Wallet, X } from 'lucide-react';
import { Link, NavLink, useParams } from 'react-router-dom';
import { useAuth } from '../context/AuthContext';
import { driverApi } from '../api/driverApi';

const navigation = [
  ['dashboard', 'Dashboard', LayoutDashboard], ['requests', 'Trip Requests', ClipboardList],
  ['trips', 'My Trips', CalendarDays], ['active', 'Active Trips', CarFront],
  ['completed', 'Completed Trips', History], ['customers', 'Customer Details', Users],
  ['navigation', 'Navigation', MapPin], ['earnings', 'Earnings', Wallet],
  ['profile', 'My Profile', UserRound], ['settings', 'Settings', Settings],
];
const filters = ['All Trips', 'Pending', 'Accepted', 'Active', 'Completed', 'Rejected'];
const card = 'rounded-2xl border border-slate-200 bg-white p-5';
const button = 'inline-flex items-center gap-2 rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm font-semibold hover:bg-slate-100 disabled:opacity-50';
const primary = 'rounded-xl bg-[#FF6B00] px-3 py-2 text-sm font-bold text-white hover:bg-orange-700 disabled:opacity-50';
const field = 'min-w-0 rounded-xl border border-slate-200 bg-white px-3 py-2 text-sm';
const date = (value) => value ? new Date(value).toLocaleString('en-IN') : '—';
const day = (value) => value?.slice(0, 10) || '';
const amount = (value) => value == null ? '—' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' }).format(value);
const errorMessage = (error, fallback) => error.response?.data?.detail || error.response?.data?.message || fallback;

function tripStatus(trip) {
  if (trip.assignment_status === 'REJECTED') return 'Rejected';
  if (['PENDING', 'PENDING_DRIVER_RESPONSE'].includes(trip.assignment_status)) return 'Pending';
  if (trip.trip_finished_at || ['COMPLETED', 'RETURNED'].includes(trip.status)) return 'Completed';
  if (trip.status === 'CANCELLED') return 'Cancelled';
  if (trip.trip_started_at) return 'Active';
  return 'Accepted';
}

function directions(address) {
  return `https://www.google.com/maps/dir/?${new URLSearchParams({ api: '1', destination: address })}`;
}

function Facts({ rows }) {
  return <dl className="grid gap-4 sm:grid-cols-2">{rows.map(([label, value]) => <div key={label}><dt className="text-xs font-semibold text-slate-500">{label}</dt><dd className="mt-1 break-words text-sm font-medium">{value ?? '—'}</dd></div>)}</dl>;
}

function TripTable({ trips, onSelect }) {
  if (!trips.length) return <p className="p-5 text-sm text-slate-500">No trips to display.</p>;
  return <div className="overflow-x-auto"><table className="w-full min-w-[700px] text-left text-sm">
    <thead className="bg-slate-50 text-slate-600"><tr>{['Booking / vehicle', 'Customer', 'Pickup', 'Return', 'Status', ''].map((label) => <th key={label} scope="col" className="px-4 py-3">{label || <span className="sr-only">Actions</span>}</th>)}</tr></thead>
    <tbody className="divide-y divide-slate-100">{trips.map((trip) => {
      const status = tripStatus(trip);
      return <tr key={trip.assignment_id}><td className="px-4 py-3"><p className="font-bold">#{trip.booking_id} · {trip.vehicle_name}</p><p className="text-xs text-slate-500">{trip.registration_number}</p></td><td className="px-4 py-3">{trip.customer_name}</td>
        <td className="px-4 py-3">{date(trip.pickup_date)}<p className="text-xs text-slate-500">{trip.pickup_location}</p></td>
        <td className="px-4 py-3">{date(trip.return_date)}<p className="text-xs text-slate-500">{trip.return_location}</p></td>
        <td className="px-4 py-3"><span className={`rounded-full px-2 py-1 text-xs font-bold ${status === 'Completed' ? 'bg-emerald-50 text-emerald-800' : status === 'Rejected' ? 'bg-red-50 text-red-800' : 'bg-orange-50 text-orange-800'}`}>{status}</span></td>
        <td className="px-4 py-3"><button className={button} onClick={() => onSelect(trip)}>Details</button></td></tr>;
    })}</tbody>
  </table></div>;
}

function TripList({ trips, onSelect, tabs = false }) {
  const [search, setSearch] = useState('');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const [filter, setFilter] = useState(filters[0]);
  const [page, setPage] = useState(1);
  const filtered = trips.filter((trip) => {
    const when = day(tabs ? trip.pickup_date : trip.trip_finished_at || trip.pickup_date);
    return (filter === filters[0] || tripStatus(trip) === filter) &&
      (!from || when >= from) && (!to || when <= to) &&
      [trip.booking_id, trip.vehicle_name, trip.customer_name, trip.registration_number].join(' ').toLowerCase().includes(search.trim().toLowerCase());
  });
  const size = 10;
  const pages = Math.max(1, Math.ceil(filtered.length / size));
  const current = Math.min(page, pages);
  function change(setter, value) { setter(value); setPage(1); }
  return <section className={card}>
    {tabs && <div className="mb-4 flex flex-wrap gap-2">{filters.map((label) => <button key={label} aria-pressed={filter === label} className={filter === label ? primary : button} onClick={() => change(setFilter, label)}>{label}</button>)}</div>}
    <div className="mb-4 flex flex-wrap items-end gap-3">
      <label className="flex flex-col gap-1 text-xs font-semibold">Search trips<input type="search" placeholder="Booking, vehicle, or customer" className={field} value={search} onChange={(event) => change(setSearch, event.target.value)} /></label>
      <label className="flex flex-col gap-1 text-xs font-semibold">From<input type="date" className={field} value={from} max={to || undefined} onChange={(event) => change(setFrom, event.target.value)} /></label>
      <label className="flex flex-col gap-1 text-xs font-semibold">To<input type="date" className={field} value={to} min={from || undefined} onChange={(event) => change(setTo, event.target.value)} /></label>
    </div>
    <TripTable trips={filtered.slice((current - 1) * size, current * size)} onSelect={onSelect} />
    {pages > 1 && <div className="mt-4 flex items-center justify-end gap-3 text-sm"><button className={button} disabled={current === 1} onClick={() => setPage(current - 1)}>Previous</button>Page {current} of {pages}<button className={button} disabled={current === pages} onClick={() => setPage(current + 1)}>Next</button></div>}
  </section>;
}

function Profile() {
  const [record, setRecord] = useState(null);
  const [photo, setPhoto] = useState('');
  const [error, setError] = useState('');
  useEffect(() => {
    let active = true;
    let url;
    driverApi.profile().then(async ({ data }) => {
      if (!active) return;
      setRecord(data);
      if (!data.photo_available) return;
      const { data: file } = await driverApi.photo();
      if (active) { url = URL.createObjectURL(file); setPhoto(url); }
    }).catch((requestError) => { if (active) setError(errorMessage(requestError, 'Could not load driver profile or photo.')); });
    return () => { active = false; if (url) URL.revokeObjectURL(url); };
  }, []);
  const fields = [['Full name', 'full_name'], ['Email', 'email'], ['Mobile number', 'phone'], ['Date of birth', 'date_of_birth'], ['Address', 'address'], ['City', 'city'], ['State', 'state'], ['Pincode', 'pincode'], ['Driving licence number', 'license_number'], ['Licence expiry', 'license_expiry_date'], ['Driving experience (years)', 'experience_years'], ['Driving categories', 'vehicle_categories']];
  return <section className={card}>
    {error && <p role="alert" className="mb-4 text-red-700">{error}</p>}
    {!record && !error && <p role="status">Loading profile…</p>}
    {record && <>{photo && <img className="mb-5 h-20 w-20 rounded-2xl object-cover" src={photo} alt="Driver profile" />}<Facts rows={fields.map(([label, key]) => [label, record[key]])} /></>}
  </section>;
}

function TripVehicleDetails({ bookingId }) {
  const [result, setResult] = useState({ loading: true });
  const [photo, setPhoto] = useState(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const request = new AbortController();
    let objectUrl;
    setResult({ loading: true });
    setPhoto(null);
    driverApi.tripDetails(bookingId, request.signal).then(({ data }) => {
      if (request.signal.aborted) return;
      setResult({ data });
      if (data.vendor_photo_url) {
        setPhoto(data.vendor_photo_url);
      } else if (data.vendor_photo_available) {
        driverApi.tripVendorPhoto(bookingId, request.signal).then(({ data: image }) => {
          if (request.signal.aborted) return;
          objectUrl = URL.createObjectURL(image);
          setPhoto(objectUrl);
        }).catch(() => { /* The profile image is optional. */ });
      }
    }).catch((error) => {
      if (!request.signal.aborted) setResult({ error: errorMessage(error, 'Could not load vehicle and vendor information.') });
    });
    return () => {
      request.abort();
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [bookingId, attempt]);

  if (result.loading) return <p role="status" className="my-4 text-sm text-slate-600">Loading vehicle and vendor information…</p>;
  if (result.error) return <div role="alert" className="my-4 flex flex-wrap items-center gap-2 text-sm text-red-700">
    <p>{result.error}</p><button type="button" className={button} onClick={() => setAttempt(attempt + 1)}>Retry</button>
  </div>;
  const details = result.data;
  const { vendor_name: name, vendor_phone: phone, vendor_email: email, vendor_address: address } = details;
  return <>
    <section className="my-5 border-t border-slate-200 pt-4">
      <h3 className="mb-3 font-bold">Vendor Information</h3>
      {name || phone || email || address || photo ? <>
        {photo && <img src={photo} alt="Vendor profile" onError={() => setPhoto(null)} className="mb-3 size-14 rounded-lg object-cover" />}
        <Facts rows={[
          ['Vendor name', name],
          ['Contact number', phone && <a className="text-orange-700 underline" href={`tel:${phone}`}>{phone}</a>],
          ['Email', email && <a className="text-orange-700 underline" href={`mailto:${email}`}>{email}</a>],
          ['Business address', address],
        ]} />
      </> : <p className="text-sm text-slate-600">Vendor information not available</p>}
    </section>
    <section className="my-5 border-y border-slate-200 py-4">
      <h3 className="mb-3 font-bold">Vehicle Information</h3>
      <Facts rows={[
        ['Vehicle name', details.vehicle_name], ['Brand', details.brand], ['Model', details.model],
        ['Registration number', details.registration_number], ['Vehicle category', details.vehicle_category],
        ['Current location (listed)', details.vehicle_location ?? 'Unavailable'],
        ['Parking / pickup location', details.vehicle_pickup_location ?? 'Unavailable'],
        ['City', details.vehicle_city ?? 'Unavailable'],
        ['Registered location', 'Unavailable'], ['State', 'Unavailable'], ['PIN code', 'Unavailable'],
      ]} />
    </section>
  </>;
}

function TripDetails({ trip, section, close, busy, error, onAction, onTripChange, trackingId, onShare }) {
  const [reject, setReject] = useState(false);
  const [reason, setReason] = useState('');
  const status = tripStatus(trip);
  const canViewVehicleDetails = ['Accepted', 'Active', 'Completed'].includes(status);
  const now = Date.now();
  const pickupOpen = new Date(trip.pickup_date).getTime() <= now && now < new Date(trip.return_date).getTime();
  const canStart = status === 'Accepted' && (['ACTIVE', 'IN_PROGRESS'].includes(trip.status)
    || trip.status === 'CONFIRMED' && trip.payment_status === 'PAID' && pickupOpen);
  return <div className="fixed inset-0 z-50 grid place-items-center bg-slate-950/55 p-4">
    <section role="dialog" aria-modal="true" aria-labelledby="trip-title" className={`${card} max-h-[90vh] w-full max-w-xl overflow-y-auto shadow-xl`}>
      <header className="mb-5 flex justify-between gap-3"><div><h2 id="trip-title" className="text-xl font-bold">Booking #{trip.booking_id}</h2><p className="text-sm text-slate-500">{status}</p></div><button aria-label="Close trip details" onClick={close} className={button}><X size={18} /></button></header>
      <Facts rows={[
        ...(!canViewVehicleDetails ? [['Vehicle', trip.vehicle_name], ['Category', trip.vehicle_category], ['Brand', trip.brand],
          ['Model', trip.model], ['Registration', trip.registration_number]] : []),
        ['Customer', trip.customer_name],
        ['Trip amount', amount(trip.amount)], ['Booking date', date(trip.booking_date)],
        ['Pickup schedule', date(trip.pickup_date)], ['Return schedule', date(trip.return_date)],
        ['Assignment request status', trip.assignment_status === 'PENDING_DRIVER_RESPONSE' ? 'REQUESTED' : trip.assignment_status],
        ['Pickup address', trip.pickup_location], ['Drop-off address', trip.return_location],
        ...(trip.customer_phone ? [['Customer phone', <a key="phone" className="text-orange-700 underline" href={`tel:${trip.customer_phone}`}>{trip.customer_phone}</a>]] : []),
        ...(trip.customer_email ? [['Customer email', <a key="email" className="text-orange-700 underline" href={`mailto:${trip.customer_email}`}>{trip.customer_email}</a>]] : []),
        ...(status === 'Completed' ? [['Trip started', date(trip.trip_started_at)], ['Trip completed', date(trip.trip_finished_at)], ['Driver earnings', 'Unavailable']] : []),
        ...(trip.rejection_reason ? [['Rejection reason', trip.rejection_reason]] : []),
      ]} />
      {canViewVehicleDetails && <TripVehicleDetails bookingId={trip.booking_id} />}
      {section === 'navigation' && ['Accepted', 'Active'].includes(status) && <div className="mt-4 flex flex-wrap gap-2">{[['Pickup directions', trip.pickup_location], ['Drop-off directions', trip.return_location]].filter(([, address]) => address?.trim()).map(([label, address]) => <a key={label} className={button} href={directions(address)} target="_blank" rel="noopener noreferrer"><MapPin size={16} />{label}</a>)}</div>}
      {status === 'Pending' && <div className="mt-5 flex flex-wrap gap-2">
        <button disabled={busy || reject} className={primary} onClick={() => onAction(() => driverApi.respondToAssignment(trip.assignment_id, 'ACCEPTED'))}>Accept trip</button>
        <button disabled={busy} className={button} onClick={() => setReject(!reject)}>{reject ? 'Cancel rejection' : 'Reject trip'}</button>
      </div>}
      {error && <p role="alert" className="mt-4 rounded-xl bg-red-50 p-3 text-sm text-red-800">{error}</p>}
      {reject && <form className="mt-4 space-y-3" onSubmit={(event) => { event.preventDefault(); onAction(() => driverApi.respondToAssignment(trip.assignment_id, 'REJECTED', reason.trim())); }}>
        <label className="block text-sm font-medium">Rejection reason<textarea required className={`${field} mt-1 block w-full`} maxLength={500} value={reason} onChange={(event) => setReason(event.target.value)} /></label>
        <button disabled={busy || !reason.trim()} className={button}>Confirm rejection</button>
      </form>}
      {(canStart || status === 'Active') && <p className="mt-4 text-sm text-slate-600">Starting the trip asks for browser GPS permission. Location sharing runs while this dashboard is open and stops when the trip ends.</p>}
      {status === 'Active' && <button type="button" className={button} onClick={() => onShare(trackingId === trip.booking_id ? null : trip.booking_id)}>
        {trackingId === trip.booking_id ? 'Stop sharing location' : 'Share my location'}
      </button>}
      {(canStart || status === 'Active') && <button disabled={busy} className={`${primary} mt-5`} onClick={() => {
        const finish = status === 'Active';
        if (!finish || window.confirm('Mark this driving trip complete?')) onAction(async () => {
          await driverApi.updateTrip(trip.booking_id, finish);
          onTripChange(finish ? null : trip.booking_id);
        });
      }}>{status === 'Active' ? 'Complete trip' : 'Start trip'}</button>}
      {status === 'Accepted' && !canStart && <p className="mt-4 text-sm text-slate-600">Trip start requires payment and an open pickup window.</p>}
    </section>
  </div>;
}

export default function DriverDashboard() {
  const { section } = useParams();
  const { user, logout } = useAuth();
  const title = navigation.find(([slug]) => slug === section)?.[1];
  const [data, setData] = useState(null);
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(true);
  const [attempt, setAttempt] = useState(0);
  const refresh = useCallback(() => setAttempt((current) => current + 1), []);
  useVisibleRefresh(refresh);
  const [today] = useState(() => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Kolkata' }).format(new Date()));
  const [busy, setBusy] = useState(false);
  const [drawer, setDrawer] = useState(false);
  const [menu, setMenu] = useState('');
  const [selected, setSelected] = useState(null);
  const [trackingId, setTrackingId] = useState(null);
  const trackedTrip = data?.bookings?.find((trip) => trip.booking_id === trackingId);
  const activeTrackingId = trackedTrip && tripStatus(trackedTrip) === 'Active' ? trackingId : null;
  const trackingMessage = useDriverTracking(activeTrackingId);

  useEffect(() => {
    let active = true;
    driverApi.bookings().then(({ data: response }) => { if (active) setData(response); })
      .catch((requestError) => { if (active) setError(errorMessage(requestError, 'Could not load assigned trips.')); })
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  }, [attempt, section]);

  async function act(action) {
    setBusy(true);
    setError('');
    try {
      await action();
      setSelected(null);
      setLoading(true);
      setAttempt((current) => current + 1);
    } catch (requestError) {
      setError(errorMessage(requestError, 'Could not update your trip.'));
    } finally {
      setBusy(false);
    }
  }

  const pending = data?.assignmentRequests ?? [];
  const rejected = data?.rejectedAssignments ?? [];
  const all = [...(data?.bookings ?? []), ...pending, ...rejected].sort((left, right) => String(right.pickup_date).localeCompare(String(left.pickup_date)));
  const byStatus = (status) => all.filter((trip) => tripStatus(trip) === status);
  const watch = [...byStatus('Accepted'), ...byStatus('Active')];
  const completed = byStatus('Completed').sort((left, right) => String(right.trip_finished_at ?? right.return_date).localeCompare(String(left.trip_finished_at ?? left.return_date)));

  const select = (trip) => { setError(''); setSelected(trip.assignment_id); };
  const selectedTrip = all.find((trip) => trip.assignment_id === selected);

  const overview = [
    ['Today’s trips', watch.filter((trip) => day(trip.pickup_date) <= today && day(trip.return_date) >= today), 'active'],
    ['Pending trip requests', pending, 'requests'], ['Upcoming trips', byStatus('Accepted'), 'trips'],
    ['Recent completed trips', completed, 'completed'],
  ];

  return <div className="min-h-screen bg-[#F5F7FA] text-[#172033]">
    {drawer && <button aria-label="Close navigation" className="fixed inset-0 z-30 bg-slate-950/40 lg:hidden" onClick={() => setDrawer(false)} />}
    <aside className={`fixed inset-y-0 left-0 z-40 w-60 overflow-y-auto border-r border-slate-200 bg-white p-4 transition-transform lg:translate-x-0 ${drawer ? 'translate-x-0' : '-translate-x-full'}`}>
      <Link to="/driver/dashboard" className="mb-6 flex items-center gap-2 px-2 py-2 text-xl font-extrabold"><CarFront className="text-orange-600" />SmartRide</Link>
      <nav aria-label="Driver navigation" className="space-y-1">{navigation.map(([slug, label, Icon]) => <NavLink key={slug} to={`/driver/${slug}`} onClick={() => { setDrawer(false); setSelected(null); setMenu(''); }} className={({ isActive }) => `flex items-center gap-3 rounded-xl px-3 py-2.5 text-sm font-semibold ${isActive ? 'bg-orange-50 text-orange-800' : 'text-slate-600 hover:bg-slate-100'}`}><Icon size={18} />{label}</NavLink>)}</nav>
    </aside>
    <div className="lg:ml-60">
      <header className="sticky top-0 z-20 flex items-center justify-between gap-3 border-b border-slate-200 bg-white px-4 py-3 sm:px-7">
        <div className="flex items-center gap-3"><button aria-label="Open driver navigation" className={`${button} lg:hidden`} onClick={() => setDrawer(true)}><Menu size={18} /></button><span className="text-sm font-semibold text-slate-600">Driver workspace</span></div>
        <div className="relative flex gap-2">
          <button aria-label="Notifications" aria-expanded={menu === 'notifications'} className={button} onClick={() => setMenu(menu === 'notifications' ? '' : 'notifications')}><Bell size={18} /></button>
          <button aria-label="Profile menu" aria-expanded={menu === 'profile'} className={button} onClick={() => setMenu(menu === 'profile' ? '' : 'profile')}><UserRound size={18} /><span className="hidden sm:inline">{user?.name || 'Driver'}</span></button>
          {menu && <div className={`${card} absolute right-0 top-12 max-h-80 w-72 overflow-y-auto shadow-lg`}>
            {menu === 'notifications' ? <><h2 className="mb-2 font-bold">Notifications</h2>{data?.notifications?.length ? data.notifications.map((item) => <article key={item.id} className="border-t border-slate-100 py-2 text-sm"><strong>{item.title}</strong><p>{item.message}</p><p className="text-xs text-slate-500">{date(item.created_at)}</p></article>) : <p className="text-sm text-slate-500">{error || (data ? 'No notifications.' : 'Loading notifications…')}</p>}</>
              : <div className="flex flex-col gap-3 text-sm"><Link to="/driver/profile" onClick={() => setMenu('')}>My profile</Link><Link to="/driver/login" onClick={logout}>Sign out</Link></div>}
          </div>}
        </div>
      </header>
      <main className="mx-auto max-w-7xl space-y-5 p-4 sm:p-7">
        <div className="flex flex-wrap items-center justify-between gap-3"><h1 className="text-3xl font-extrabold">{title || 'Driver workspace'}</h1>{title && <button disabled={loading} className={button} onClick={() => { setError(''); setLoading(true); setAttempt((value) => value + 1); }}>{loading ? 'Loading trips…' : 'Refresh trips'}</button>}</div>
        {error && !selected && <div role="alert" className="rounded-xl bg-red-50 p-3 text-sm text-red-800">{error} <button className="font-bold underline" onClick={() => { setError(''); setLoading(true); setAttempt(attempt + 1); }}>Refresh trips</button></div>}
        {!title && <Link className={button} to="/driver/dashboard">Go to dashboard</Link>}
        {section === 'profile' && <Profile />}
        {section === 'settings' && <section className={card}><h2 className="mb-3 font-bold">Account</h2><Link className={button} to="/driver/profile">View profile</Link> <Link className={button} to="/driver/login" onClick={logout}>Sign out</Link></section>}
        {section === 'earnings' && <section className={card}><h2 className="mb-2 font-bold">Earnings unavailable</h2><p className="text-sm text-slate-600">SmartRide does not currently have driver payout records.</p>{data && <p className="mt-3 text-sm font-semibold">{completed.length} completed trips</p>}</section>}
        {title && !['profile', 'settings', 'earnings'].includes(section) && loading && !data && <p role="status">Loading trips…</p>}
        {data && section === 'dashboard' && <>
          <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4">{[['Total assigned trips', all.length], ['Pending requests', pending.length], ['Accepted trips', byStatus('Accepted').length], ['Active trips', byStatus('Active').length], ['Completed trips', completed.length], ['Rejected trips', rejected.length], ['Total earnings', 'Unavailable']].map(([label, value]) => <article key={label} className={card}><p className="text-sm text-slate-600">{label}</p><p className="mt-2 text-xl font-extrabold">{value}</p></article>)}</div>
          {overview.map(([label, trips, slug]) => <section key={label} className={card}><header className="mb-3 flex justify-between gap-2"><h2 className="font-bold">{label}</h2><Link className="text-sm font-semibold text-orange-700" to={`/driver/${slug}`}>View all</Link></header><TripTable trips={trips.slice(0, 4)} onSelect={select} /></section>)}
          <section className={card}><h2 className="font-bold">Earnings summary</h2><Link to="/driver/earnings" className="mt-2 inline-block text-sm font-semibold text-orange-700">View earnings availability</Link></section>
        </>}
        {data && section === 'requests' && <p className="text-sm font-semibold text-slate-700">{pending.length} pending {pending.length === 1 ? 'request' : 'requests'}</p>}
        {data && ['trips', 'requests', 'active', 'completed', 'customers', 'navigation'].includes(section) && <TripList key={section} trips={section === 'trips' ? all : section === 'requests' ? pending : section === 'completed' ? completed : section === 'customers' ? [...watch, ...completed] : watch} onSelect={select} tabs={section === 'trips'} />}
      </main>
    </div>
    {activeTrackingId && <p role="status" className="fixed bottom-4 right-4 z-30 max-w-xs rounded-xl bg-slate-900 p-3 text-sm text-white shadow-lg">{trackingMessage}</p>}
    {selectedTrip && <TripDetails key={selectedTrip.assignment_id} trip={selectedTrip} section={section} close={() => setSelected(null)} busy={busy} error={error} onAction={act} onTripChange={setTrackingId} trackingId={trackingId} onShare={setTrackingId} />}
    {selected && error && <p role="alert" className="fixed bottom-5 left-1/2 z-[60] w-max max-w-[90vw] -translate-x-1/2 rounded-xl bg-red-100 p-3 text-sm text-red-800">{error}</p>}
  </div>;
}
