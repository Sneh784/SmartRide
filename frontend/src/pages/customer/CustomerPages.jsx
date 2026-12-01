import { useCallback, useEffect, useState } from 'react';
import { ArrowDownToLine, ArrowRight, Bell, CalendarDays, CarFront, CheckCircle2, ChevronDown, CircleAlert, Clock3, CreditCard, Eye, FileText, Heart, LoaderCircle, MapPin, Phone, Star, Upload, UserRound, X } from 'lucide-react';
import { Link, useNavigate } from 'react-router-dom';
import { bookingApi } from '../../api/bookingApi';
import { customerApi } from '../../api/customerApi';
import { paymentApi } from '../../api/paymentApi';
import { BookingLiveTracking } from '../../components/tracking/LiveTracking';
import BrowseVehicles from '../BrowseVehicles';
import { useAuth } from '../../context/AuthContext';
import { useToast } from '../../hooks/useToast';
import useVisibleRefresh from '../../hooks/useVisibleRefresh';
import { openRazorpayCheckout } from '../../utils/razorpay';

function useRequest(request, deps = []) {
  const [state, setState] = useState({ data: null, loading: true, error: '' });
  const reload = useCallback(async () => {
    setState((current) => ({ ...current, loading: current.data == null, error: '' }));
    try {
      const response = await request();
      setState({ data: response.data, loading: false, error: '' });
    } catch (error) {
      setState({ data: null, loading: false, error: error?.response?.data?.message || 'Could not load this information.' });
    }
  // The caller controls when the request changes.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, deps);
  useEffect(() => { reload(); }, [reload]);
  return { ...state, reload };
}

function PageTitle({ eyebrow, title, text, action }) {
  return <div className="mb-6 flex flex-col gap-4 sm:flex-row sm:items-end sm:justify-between"><div><p className="text-xs font-bold uppercase tracking-[.16em] text-[#E85D00]">{eyebrow}</p><h1 className="mt-1 text-2xl font-extrabold text-[#172033] sm:text-3xl">{title}</h1>{text && <p className="mt-2 max-w-2xl text-sm text-slate-500">{text}</p>}</div>{action}</div>;
}

function Loading() { return <div className="flex min-h-40 items-center justify-center gap-2 text-sm text-slate-500"><LoaderCircle className="animate-spin" size={19} /> Loading customer data…</div>; }
function ErrorState({ message, retry }) { return <div className="rounded-2xl border border-red-200 bg-red-50 p-5 text-sm text-red-700"><p className="flex items-center gap-2 font-semibold"><CircleAlert size={18} /> {message}</p>{retry && <button onClick={retry} className="mt-3 font-semibold underline">Try again</button>}</div>; }
function EmptyState({ icon: Icon = CarFront, title, text, action }) { return <div className="rounded-2xl border border-dashed border-slate-300 bg-white px-6 py-12 text-center"><Icon size={30} className="mx-auto text-slate-400" /><h3 className="mt-3 font-bold text-slate-800">{title}</h3><p className="mx-auto mt-1 max-w-md text-sm text-slate-500">{text}</p>{action}</div>; }
function StatusPill({ status = 'PENDING' }) {
  const value = String(status).replaceAll('_', ' ');
  const tone = /verified|uploaded|complete|return/i.test(value) ? 'bg-emerald-50 text-emerald-700' : /cancel|reject/i.test(value) ? 'bg-red-50 text-red-700' : /active|progress/i.test(value) ? 'bg-blue-50 text-blue-700' : /not uploaded/i.test(value) ? 'bg-slate-100 text-slate-600' : 'bg-orange-50 text-orange-700';
  return <span className={`inline-flex rounded-full px-2.5 py-1 text-xs font-bold ${tone}`}>{value}</span>;
}
const dateText = (date) => date ? new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(date)) : '—';
const money = (amount, currency = 'INR') => amount == null ? '—' : new Intl.NumberFormat(undefined, { style: 'currency', currency, maximumFractionDigits: 0 }).format(amount);

function AssignedDriver({ booking }) {
  const [photo, setPhoto] = useState(null);
  useEffect(() => {
    if (!booking.driverPhotoAvailable) return undefined;
    let active = true;
    let url;
    customerApi.driverPhoto(booking.id).then(({ data }) => {
      if (!active) return;
      url = URL.createObjectURL(data);
      setPhoto(url);
    }).catch(() => {});
    return () => {
      active = false;
      if (url) URL.revokeObjectURL(url);
    };
  }, [booking.id, booking.driverName, booking.driverPhotoAvailable]);
  if (!booking.driverName) return booking.bookingType === 'WITH_DRIVER' && booking.driverAssignmentStatus
    ? <div className="mt-3 flex flex-wrap items-center gap-2 text-xs font-medium text-slate-600">
        <UserRound size={15} aria-hidden="true" /> Driver assignment <StatusPill status={booking.driverAssignmentStatus} />
      </div>
    : null;

  return <div className="mt-3 flex flex-wrap items-center gap-3 rounded-xl border border-orange-100 bg-orange-50/65 px-3 py-2.5">
    <div className="grid size-9 shrink-0 place-items-center overflow-hidden rounded-full bg-white text-orange-700">
      {booking.driverPhotoAvailable && photo
        ? <img src={photo} alt="" className="size-full object-cover" />
        : <UserRound size={16} aria-hidden="true" />}
    </div>
    <div className="min-w-0 flex-1">
      <p className="text-xs font-medium text-slate-600">Assigned driver</p>
      <p className="break-words text-sm font-semibold text-slate-900">{booking.driverName}</p>
    </div>
    <StatusPill status={booking.driverAssignmentStatus} />
    {booking.driverPhone && <a className="inline-flex items-center gap-1.5 rounded-lg bg-white px-2.5 py-1.5 text-xs font-bold text-orange-800 ring-1 ring-orange-200 hover:bg-orange-100" href={`tel:${booking.driverPhone}`}>
      <Phone size={13} aria-hidden="true" /> {booking.driverPhone}
    </a>}
  </div>;
}

function BookingRows({ bookings, emptyTitle = 'No bookings yet' }) {
  if (!bookings?.length) return <EmptyState title={emptyTitle} text="When you make a reservation, its details and status will appear here." action={<Link to="/customer/vehicles" className="mt-4 inline-flex items-center gap-2 rounded-xl bg-[#FF6B00] px-4 py-2.5 text-sm font-bold text-white hover:bg-[#E85D00]">Browse vehicles <ArrowRight size={16} /></Link>} />;
  return <div className="divide-y divide-slate-100 overflow-hidden rounded-2xl border border-slate-200 bg-white shadow-sm">
    {bookings.map((booking) => <article key={booking.id} className="p-4 sm:p-5">
      <div className="flex flex-wrap items-start gap-3">
        <span className="grid size-10 shrink-0 place-items-center rounded-xl bg-slate-100 text-slate-700"><CarFront size={19} aria-hidden="true" /></span>
        <div className="min-w-0 flex-1">
          <h3 className="break-words text-sm font-bold text-slate-900 sm:text-base">{booking.vehicleName || 'Vehicle'}</h3>
          <p className="mt-1 text-xs text-slate-500">Booking #{booking.id}{booking.registrationNumber && ` · ${booking.registrationNumber}`}</p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <StatusPill status={booking.status} /><span className="text-sm font-bold text-slate-900">{money(booking.amount)}</span>
        </div>
      </div>
      <div className="sm:pl-[3.25rem]">
        <p className="mt-3 flex items-start gap-2 text-xs leading-5 text-slate-600">
          <CalendarDays size={15} className="mt-0.5 shrink-0 text-orange-700" aria-hidden="true" />
          <span>{dateText(booking.pickupDate)} to {dateText(booking.returnDate)}</span>
        </p>
        <AssignedDriver booking={booking} />
        <details className="group mt-3 text-xs text-slate-600">
          <summary className="flex w-fit cursor-pointer list-none items-center gap-1 font-bold text-orange-800 [&::-webkit-details-marker]:hidden">
            View details <ChevronDown size={14} className="group-open:rotate-180" aria-hidden="true" />
          </summary>
          <dl className="mt-3 grid gap-3 rounded-xl bg-slate-50 p-3 sm:grid-cols-2">
            <div><dt className="font-semibold">Pickup</dt><dd>{booking.pickupLocation || 'Not set'}</dd></div>
            <div><dt className="font-semibold">Return</dt><dd>{booking.returnLocation || 'Not set'}</dd></div>
            <div><dt className="font-semibold">Booking type</dt><dd>{booking.bookingType?.replaceAll('_', ' ') || '—'}</dd></div>
            <div><dt className="font-semibold">Booked on</dt><dd>{dateText(booking.bookingDate)}</dd></div>
          </dl>
        </details>
      </div>
    </article>)}
  </div>;
}

export function CustomerDashboard() {
  const { data, loading, error, reload } = useRequest(customerApi.dashboard);
  useVisibleRefresh(reload);
  if (loading) return <Loading />;
  if (error) return <ErrorState message={error} retry={reload} />;
  const stats = [
    ['Total bookings', data?.totalBookings, CalendarDays, 'bg-orange-50 text-orange-800', '/customer/bookings'],
    ['Upcoming bookings', data?.upcomingBookings, Clock3, 'bg-blue-50 text-blue-700', '#upcoming-rentals'],
    ['Active rentals', data?.activeRentals, CarFront, 'bg-violet-50 text-violet-700', '/customer/active-rentals'],
    ['Completed bookings', data?.completedBookings, CheckCircle2, 'bg-emerald-50 text-emerald-700', '/customer/booking-history'],
  ];
  const upcoming = [...(data?.upcomingRentals ?? [])].sort((a, b) => new Date(a.pickupDate) - new Date(b.pickupDate));
  const statClass = 'flex min-w-0 flex-col gap-3 rounded-2xl border border-slate-200 bg-white p-3.5 shadow-sm transition hover:border-orange-300 sm:flex-row sm:items-center sm:p-4';
  return <div className="mx-auto max-w-[90rem] space-y-6 sm:space-y-8">
    <section className="relative isolate overflow-hidden rounded-[1.75rem] bg-[#111c30] px-6 py-7 text-white shadow-sm sm:px-9 sm:py-10">
      <div aria-hidden="true" className="pointer-events-none absolute inset-0 -z-10 bg-[radial-gradient(ellipse_at_top_right,_#35496c,_transparent_65%)]" />
      <div aria-hidden="true" className="pointer-events-none absolute -right-20 -top-28 -z-10 size-96 rounded-full border-[42px] border-white/5" />
      <div className="flex flex-col items-start gap-5 sm:flex-row sm:items-end sm:justify-between">
        <div className="min-w-0">
          <h1 className="break-words text-3xl font-extrabold tracking-tight sm:text-4xl">Welcome back, {data?.customerName || 'Customer'}!</h1>
          <p className="mt-2 text-sm text-slate-200">Track your bookings and see what’s coming up.</p>
        </div>
        <Link to="/customer/vehicles" className="inline-flex shrink-0 items-center justify-center gap-2 rounded-xl bg-[#ff7415] px-4 py-3 text-sm font-bold text-slate-950 transition hover:bg-orange-400">Find a vehicle <ArrowRight size={17} aria-hidden="true" /></Link>
      </div>
    </section>

    <section aria-label="Booking overview" className="grid grid-cols-2 gap-3 lg:grid-cols-4">
      {stats.map(([label, value, Icon, tone, target]) => {
        const content = <>
          <span className={`grid size-9 shrink-0 place-items-center rounded-xl ${tone}`}><Icon size={18} aria-hidden="true" /></span>
          <span className="min-w-0"><span className="block text-xs font-semibold text-slate-600">{label}</span><span className="mt-1 block text-2xl font-extrabold leading-none text-slate-900">{value ?? 0}</span></span>
        </>;
        return target.startsWith('#')
          ? <a key={label} href={target} className={statClass}>{content}</a>
          : <Link key={label} to={target} className={statClass}>{content}</Link>;
      })}
    </section>

    <div className="grid items-start gap-7 xl:grid-cols-[minmax(0,1.5fr)_minmax(0,1fr)]">
      <section id="upcoming-rentals" className="min-w-0 scroll-mt-28 xl:col-start-2 xl:row-start-1">
        <div className="mb-3 flex items-center justify-between gap-3">
          <h2 className="text-lg font-bold tracking-tight text-slate-900">Upcoming rentals</h2>
        </div>
        {upcoming.length ? <div className="grid gap-3 md:grid-cols-2 xl:grid-cols-1">
          {upcoming.map((booking) => <article key={booking.id} className="rounded-2xl border border-slate-200 border-t-2 border-t-orange-400 bg-white p-4 shadow-sm sm:p-5">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <p className="text-xs font-semibold text-slate-600">Booking #{booking.id}</p><StatusPill status={booking.status} />
            </div>
            <h3 className="mt-2 break-words font-bold text-slate-900">{booking.vehicleName || 'Vehicle'}</h3>
            <dl className="mt-4 grid gap-3 rounded-xl bg-slate-50 p-3 text-xs text-slate-700 sm:grid-cols-2">
              <div><dt className="mb-1 font-semibold text-slate-600">Pickup</dt><dd className="leading-5">{dateText(booking.pickupDate)}</dd></div>
              <div><dt className="mb-1 font-semibold text-slate-600">Return</dt><dd className="leading-5">{dateText(booking.returnDate)}</dd></div>
            </dl>
            <p className="mt-3 flex items-start gap-2 text-xs leading-5 text-slate-700"><MapPin size={15} className="mt-0.5 shrink-0 text-orange-700" aria-hidden="true" />{booking.pickupLocation || 'Pickup location not set'}</p>
          </article>)}
        </div> : <EmptyState icon={CalendarDays} title="Nothing scheduled" text="Upcoming confirmed reservations will show here." />}
      </section>
      <section className="min-w-0 xl:col-start-1 xl:row-start-1">
        <div className="mb-3 flex items-center justify-between gap-3">
          <h2 className="text-lg font-bold tracking-tight text-slate-900">Recent bookings</h2>
          <Link to="/customer/bookings" className="inline-flex shrink-0 items-center gap-1.5 text-xs font-bold text-orange-800 hover:underline sm:text-sm">View all <ArrowRight size={15} aria-hidden="true" /></Link>
        </div>
        <BookingRows bookings={data?.recentBookings || []} />
      </section>
    </div>
  </div>;
}

export function CustomerBookings({ mode = 'all' }) {
  const request = mode === 'active' ? customerApi.activeRentals : mode === 'history' ? customerApi.bookingHistory : customerApi.bookings;
  const { data, loading, error, reload } = useRequest(request, [mode]);
  useVisibleRefresh(reload);
  const { user } = useAuth();
  const toast = useToast();
  const navigate = useNavigate();
  const [actionId, setActionId] = useState(null);
  const [reviewTarget, setReviewTarget] = useState(null);
  const [reviewSaving, setReviewSaving] = useState(false);
  const [openTracking, setOpenTracking] = useState(null);
  const title = mode === 'active' ? 'Active Rentals' : mode === 'history' ? 'Booking History' : 'My Bookings';

  const payBooking = async (booking) => {
    setActionId(booking.id);
    try {
      if (booking.bookingType === 'WITHOUT_DRIVER') {
        const { data: records } = await customerApi.kyc();
        if (!hasRequiredKycDocuments(records)) {
          toast.error('Upload both Government ID and Driving Licence documents before paying for a booking without a driver.');
          setActionId(null);
          return;
        }
      }
      const { data: order } = await paymentApi.createOrder({ bookingId: booking.id });
      await openRazorpayCheckout(order, {
        name: user?.name,
        email: user?.email,
        onSuccess: async (payment) => {
          try {
            await paymentApi.verify({
              bookingId: booking.id,
              razorpayOrderId: payment.razorpay_order_id,
              razorpayPaymentId: payment.razorpay_payment_id,
              razorpaySignature: payment.razorpay_signature,
            });
            toast.success(`Payment received for booking #${booking.id}.`);
            await reload();
          } catch (paymentError) {
            toast.error(paymentError?.response?.data?.message || 'Payment verification failed. Contact support before retrying.');
          } finally {
            setActionId(null);
          }
        },
        onFailure: (message) => {
          toast.error(message);
          setActionId(null);
        },
        onDismiss: () => setActionId(null),
      });
    } catch (paymentError) {
      toast.error(paymentError?.response?.data?.message || paymentError?.message || 'Could not start payment.');
      setActionId(null);
    }
  };

  const cancelBooking = async (booking) => {
    if (!window.confirm(`Cancel booking #${booking.id}?`)) return;
    setActionId(booking.id);
    try {
      await bookingApi.updateStatus(booking.id, 'CANCELLED');
      toast.success(`Booking #${booking.id} was cancelled.`);
      await reload();
    } catch (requestError) {
      toast.error(requestError?.response?.data?.message || 'Could not cancel this booking.');
    } finally {
      setActionId(null);
    }
  };

  const requestSupport = async (booking, requestType) => {
    setActionId(booking.id);
    try {
      await customerApi.createSupportTicket({
        subject: `${requestType} for booking #${booking.id}`,
        message: `Please review my ${requestType.toLowerCase()} for booking #${booking.id}.`,
      });
      toast.success('Your request was sent. SmartRide Support will follow up.');
      navigate('/customer/support');
    } catch (requestError) {
      toast.error(requestError?.response?.data?.message || 'Could not submit the refund request.');
    } finally {
      setActionId(null);
    }
  };

  const submitReview = async (event) => {
    event.preventDefault();
    setReviewSaving(true);
    try {
      await customerApi.reviewBooking(reviewTarget.id, {
        rating: reviewTarget.rating,
        comment: reviewTarget.comment,
      });
      toast.success('Thanks for sharing your experience.');
      setReviewTarget(null);
      await reload();
    } catch (requestError) {
      toast.error(requestError?.response?.data?.message || 'Could not save your review.');
    } finally {
      setReviewSaving(false);
    }
  };

  if (loading) return <Loading />;
  return <>
    <header className="mb-6 flex flex-wrap items-end justify-between gap-4 overflow-hidden rounded-[1.75rem] bg-[#111c30] bg-[radial-gradient(ellipse_at_top_right,_#35496c,_transparent_70%)] px-5 py-6 text-white sm:px-8 sm:py-8">
      <div>
        <h1 className="text-3xl font-extrabold tracking-tight sm:text-4xl">{title}</h1>
        <p className="mt-2 text-sm leading-6 text-slate-200">Check trip schedules, driver assignments, and payment status.</p>
      </div>
      {data && <span className="inline-flex items-center gap-2 rounded-xl bg-white/10 px-3 py-2 text-sm font-semibold ring-1 ring-white/20">
        <CalendarDays size={16} aria-hidden="true" /> {data.length} {data.length === 1 ? 'booking' : 'bookings'}
      </span>}
    </header>
    {error ? <ErrorState message={error} retry={reload} /> : !data?.length ? <BookingRows bookings={[]} /> : (
      <div className="space-y-4">
        {data.map((booking) => {
          const status = String(booking.status || '').toUpperCase();
          const paid = ['PAID', 'SUCCESS', 'SUCCEEDED', 'COMPLETED'].includes(String(booking.paymentStatus || '').toUpperCase());
          const canCancel = ['PENDING', 'CONFIRMED'].includes(status) && !paid && !booking.paymentOrderOpen;
          const canReview = ['COMPLETED', 'RETURNED'].includes(status) && !booking.reviewed;
          return (
            <article key={booking.id} className="overflow-hidden rounded-[1.5rem] border border-slate-200 bg-white shadow-sm">
              <header className="flex flex-wrap items-start gap-3 border-b border-slate-100 px-4 py-4 sm:px-6 sm:py-5">
                <span className="grid size-11 shrink-0 place-items-center rounded-xl bg-orange-50 text-orange-800">
                  <CarFront size={21} aria-hidden="true" />
                </span>
                <div className="min-w-0 flex-1">
                  <h2 className="break-words text-base font-extrabold leading-snug text-slate-900 sm:text-lg">{booking.vehicleName || 'Vehicle rental'}</h2>
                  <p className="mt-1 text-xs font-medium text-slate-600">Booking #{booking.id} · {booking.bookingType?.replaceAll('_', ' ') || 'Rental'}{booking.registrationNumber && ` · ${booking.registrationNumber}`}</p>
                </div>
                <div className="flex flex-wrap items-center gap-2">
                  <StatusPill status={status} />
                  {paid && <StatusPill status="PAID" />}
                </div>
              </header>
              <div className="grid lg:grid-cols-[minmax(0,1fr)_15rem]">
                <div className="min-w-0 px-4 py-4 sm:px-6 sm:py-5">
                  <dl className="grid gap-3 sm:grid-cols-2">
                    {[
                      ['Pickup', booking.pickupDate, booking.pickupLocation],
                      ['Return', booking.returnDate, booking.returnLocation],
                    ].map(([label, date, location]) => (
                      <div key={label} className="min-w-0 rounded-xl border border-slate-100 bg-slate-50 px-3.5 py-3">
                        <dt className="flex items-center gap-2 text-xs font-bold text-orange-800"><MapPin size={15} aria-hidden="true" />{label}</dt>
                        <dd className="mt-1.5 text-sm font-bold leading-5 text-slate-900">{dateText(date)}</dd>
                        <dd className="mt-1 break-words text-xs leading-5 text-slate-600">{location || 'Location not set'}</dd>
                      </div>
                    ))}
                  </dl>
                  <AssignedDriver booking={booking} />
                  {booking.bookingType === 'WITH_DRIVER' && ['ACTIVE', 'IN_PROGRESS'].includes(status) && (
                    <details className="mt-3 rounded-xl border border-slate-200 p-3" onToggle={(event) => setOpenTracking(event.currentTarget.open ? booking.id : (openTracking === booking.id ? null : openTracking))} open={openTracking === booking.id}>
                      <summary className="cursor-pointer text-sm font-bold">Live tracking</summary>
                      {openTracking === booking.id && <BookingLiveTracking bookingId={booking.id} />}
                    </details>
                  )}
                  {status === 'PENDING' && <p className="mt-3 text-xs leading-5 text-amber-800">Waiting for the vendor to confirm. Payment opens after confirmation.</p>}
                </div>
                <div className="border-t border-slate-100 bg-slate-50/75 px-4 py-4 sm:px-6 sm:py-5 lg:border-t-0 lg:border-l">
                  <p className="text-xs font-semibold text-slate-600">Booking total</p>
                  <p className="mt-1 break-words text-2xl font-extrabold tracking-tight text-slate-900">{money(booking.amount)}</p>
                  <div className="mt-3 flex flex-wrap gap-2 empty:hidden lg:flex-col">
                    {status === 'CONFIRMED' && !paid && (
                      <button disabled={actionId === booking.id} onClick={() => payBooking(booking)} className="rounded-xl bg-[#FF7415] px-4 py-2.5 text-sm font-bold text-slate-950 hover:bg-orange-400 disabled:opacity-60">
                        {actionId === booking.id ? 'Opening payment…' : 'Pay securely'}
                      </button>
                    )}
                    {canCancel && (
                      <button disabled={actionId === booking.id} onClick={() => cancelBooking(booking)} className="rounded-xl border border-red-200 bg-white px-4 py-2.5 text-sm font-semibold text-red-700 hover:bg-red-50 disabled:opacity-60">
                        Cancel booking
                      </button>
                    )}
                    {paid && status === 'CONFIRMED' && (
                      <button disabled={actionId === booking.id} onClick={() => requestSupport(booking, 'Refund review')} className="rounded-xl border border-slate-200 bg-white px-4 py-2.5 text-sm font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-60">
                        Request refund review
                      </button>
                    )}
                    {booking.paymentOrderOpen && (
                      <button disabled={actionId === booking.id} onClick={() => requestSupport(booking, 'Cancellation review')} className="rounded-xl border border-slate-200 bg-white px-4 py-2.5 text-sm font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-60">
                        Contact support
                      </button>
                    )}
                    {canReview && (
                      <button onClick={() => setReviewTarget({ id: booking.id, rating: 5, comment: '' })} className="inline-flex items-center gap-2 rounded-xl border border-orange-200 px-4 py-2.5 text-sm font-semibold text-[#B54700] hover:bg-orange-50">
                        <Star size={16} /> Leave a review
                      </button>
                    )}
                    {booking.reviewed && <span className="rounded-xl bg-emerald-50 px-4 py-2.5 text-sm font-semibold text-emerald-700">Review submitted</span>}
                  </div>
                </div>
              </div>
            </article>
          );
        })}
      </div>
    )}
    {reviewTarget && (
      <div className="fixed inset-0 z-[80] flex items-center justify-center bg-slate-950/50 p-4">
        <form onSubmit={submitReview} className="w-full max-w-lg rounded-3xl bg-white p-6 shadow-2xl sm:p-8">
          <div className="flex items-start justify-between gap-4">
            <div><p className="text-xs font-bold uppercase tracking-wider text-[#D95400]">Booking #{reviewTarget.id}</p><h2 className="mt-1 text-xl font-extrabold">How was your trip?</h2></div>
            <button type="button" onClick={() => setReviewTarget(null)} aria-label="Close review form" className="rounded-lg p-2 text-slate-500 hover:bg-slate-100"><X size={19} /></button>
          </div>
          <div className="mt-5 flex gap-1" role="group" aria-label="Rating">
            {[1, 2, 3, 4, 5].map((rating) => (
              <button key={rating} type="button" aria-label={`${rating} star${rating > 1 ? 's' : ''}`} onClick={() => setReviewTarget((current) => ({ ...current, rating }))} className="rounded-lg p-1 text-amber-400">
                <Star size={28} fill={rating <= reviewTarget.rating ? 'currentColor' : 'none'} />
              </button>
            ))}
          </div>
          <label className="mt-4 block text-sm font-semibold text-slate-700">Tell us more (optional)
            <textarea maxLength={2000} rows={4} value={reviewTarget.comment} onChange={(event) => setReviewTarget((current) => ({ ...current, comment: event.target.value }))} className="mt-2 w-full rounded-xl border border-slate-200 p-3 font-normal outline-none focus:border-[#FF6B00]" />
          </label>
          <button disabled={reviewSaving} className="mt-5 w-full rounded-xl bg-[#FF6B00] px-4 py-3 text-sm font-bold text-white disabled:opacity-60">{reviewSaving ? 'Submitting…' : 'Submit review'}</button>
        </form>
      </div>
    )}
  </>;
}

export function CustomerVehicles() {
  return <BrowseVehicles customerMode />;
}

export function CustomerWishlist() {
  const { data, loading, error, reload } = useRequest(customerApi.wishlist);
  const remove = async (id) => { await customerApi.removeWishlist(id); reload(); };
  if (loading) return <Loading />;
  return <><PageTitle eyebrow="Saved vehicles" title="Wishlist" text="Vehicles you have saved for later." />{error ? <ErrorState message={error} retry={reload} /> : !data?.length ? <EmptyState icon={Heart} title="Your wishlist is empty" text="Save vehicles from Browse Vehicles and they will appear here." action={<Link to="/customer/vehicles" className="mt-4 inline-flex rounded-xl bg-[#FF6B00] px-4 py-2.5 text-sm font-bold text-white">Browse vehicles</Link>} /> : <div className="space-y-3">{data.map((item) => <div key={item.id} className="flex items-center justify-between rounded-2xl border border-slate-200 bg-white p-4"><div><p className="font-bold">{item.title}</p><p className="mt-1 text-sm text-slate-500">{item.city || item.category || 'SmartRide fleet'} · {money(item.dailyrate || item.dailyRate)} / day</p></div><button onClick={() => remove(item.id)} className="rounded-lg px-3 py-2 text-sm font-semibold text-red-600 hover:bg-red-50">Remove</button></div>)}</div>}</>;
}

export function CustomerPayments() {
  const { data, loading, error, reload } = useRequest(customerApi.payments);
  if (loading) return <Loading />;
  return <><PageTitle eyebrow="Transactions" title="Payments" text="Payment records linked to your bookings." />{error ? <ErrorState message={error} retry={reload} /> : !data?.length ? <EmptyState icon={CreditCard} title="No payment records" text="Payments will appear here after they are recorded against your bookings." /> : <div className="overflow-hidden rounded-2xl border border-slate-200 bg-white"><div className="divide-y divide-slate-100">{data.map((payment) => <div key={payment.id} className="flex flex-wrap items-center justify-between gap-3 p-4"><div><p className="font-bold">Payment #{payment.id}</p><p className="mt-1 text-sm text-slate-500">Booking #{payment.bookingid} · {dateText(payment.paymentdate)}</p></div><div className="flex items-center gap-3"><span className="font-bold">{money(payment.amount, payment.currency || 'INR')}</span><StatusPill status={payment.status} /></div></div>)}</div></div>}</>;
}

export function CustomerProfile() {
  const { data, loading, error, reload } = useRequest(customerApi.profile);
  const { setUser } = useAuth();
  const toast = useToast();
  const [form, setForm] = useState(null);
  const [message, setMessage] = useState('');
  const [saving, setSaving] = useState(false);
  const values = form || { firstName: data?.firstName || '', lastName: data?.lastName || '', phone: data?.phone || '' };
  const save = async (event) => { event.preventDefault(); setSaving(true); setMessage(''); try { const response = await customerApi.updateProfile(values); setUser({ name: response.data.fullName, role: response.data.role, email: response.data.email }); setMessage('Profile updated.'); toast.success('Your profile was updated.'); await reload(); } catch (e) { const text = e?.response?.data?.message || 'Could not update profile.'; setMessage(text); toast.error(text); } finally { setSaving(false); } };
  if (loading) return <Loading />;
  return <><PageTitle eyebrow="Account" title="My Profile" text="Manage the contact details on your customer account." />{error ? <ErrorState message={error} retry={reload} /> : <form onSubmit={save} className="max-w-2xl space-y-5 rounded-2xl border border-slate-200 bg-white p-5 sm:p-7"><div className="flex items-center gap-4 border-b border-slate-100 pb-5"><span className="flex h-14 w-14 items-center justify-center rounded-full bg-orange-100 text-[#D95400]"><UserRound size={24} /></span><div><h2 className="font-bold">{data.fullName}</h2><p className="text-sm text-slate-500">{data.email}</p></div></div>{[['firstName','First name'],['lastName','Last name'],['phone','Phone']].map(([key,label])=><label key={key} className="block text-sm font-semibold text-slate-700">{label}<input required={key!=='phone'} value={values[key]} onChange={(e)=>setForm((v)=>({...((v) || values),[key]:e.target.value}))} className="mt-2 w-full rounded-xl border border-slate-200 px-3 py-2.5 font-normal outline-none focus:border-[#FF6B00]" /></label>)}<p className="text-sm text-slate-500">Email address cannot be changed here.</p>{message && <p className="text-sm font-medium text-emerald-700">{message}</p>}<button disabled={saving} className="rounded-xl bg-[#FF6B00] px-5 py-2.5 text-sm font-bold text-white disabled:opacity-60">{saving?'Saving…':'Save changes'}</button></form>}</>;
}

const kycDocuments = [
  { category: 'GOVERNMENT_ID', label: 'Aadhaar / Government ID', type: 'NATIONAL_ID' },
  { category: 'DRIVING_LICENSE', label: 'Driving Licence', type: 'DRIVING_LICENSE' },
];

const kycValue = (record, key) => record?.[key]
  ?? record?.[key.replace(/[A-Z]/g, (letter) => `_${letter.toLowerCase()}`)]
  ?? record?.[key.replace(/[A-Z]/g, (letter) => letter.toLowerCase())];

const hasRequiredKycDocuments = (records, storedDocuments) => Array.isArray(records)
  && kycDocuments.every(({ category }) => records.some((record) => (
    kycValue(record, 'documentCategory') === category
    && String(kycValue(record, 'status') || '').toUpperCase() === 'UPLOADED'
    && kycValue(record, 'hasDocument') !== false
  ))) && kycDocuments.every(({ category }) => {
    const record = records.find((entry) => kycValue(entry, 'documentCategory') === category);
    return storedDocuments[category]?.record === record
      && storedDocuments[category]?.status === 'available';
  });

export function CustomerKyc({ embedded = false, onCompletionChange } = {}) {
  const { data, loading, error, reload } = useRequest(customerApi.kyc);
  const toast = useToast();
  const [storedDocuments, setStoredDocuments] = useState({});
  const [documentPreview, setDocumentPreview] = useState(null);
  const [message, setMessage] = useState('');
  const [messageError, setMessageError] = useState(false);
  const complete = !loading && !error && hasRequiredKycDocuments(data, storedDocuments);
  useEffect(() => {
    onCompletionChange?.(complete);
  }, [onCompletionChange, complete]);
  useEffect(() => {
    let active = true;
    const objectUrls = [];
    const uploaded = kycDocuments.filter(({ category }) => {
      const record = data?.find((entry) => kycValue(entry, 'documentCategory') === category);
      return String(kycValue(record, 'status') || '').toUpperCase() === 'UPLOADED'
        && kycValue(record, 'hasDocument') !== false;
    });

    uploaded.forEach(({ category }) => {
      const record = data.find((entry) => kycValue(entry, 'documentCategory') === category);
      customerApi.kycDocument(category).then(({ data: file }) => {
        if (!active) return;
        if (!(file instanceof Blob) || file.size === 0) {
          setStoredDocuments((current) => ({ ...current, [category]: { record, status: 'missing' } }));
          return;
        }
        const url = URL.createObjectURL(file);
        objectUrls.push(url);
        setStoredDocuments((current) => ({
          ...current,
          [category]: { record, status: 'available', url, contentType: file.type },
        }));
      }).catch((requestError) => {
        if (!active) return;
        const missing = requestError?.response?.status === 404;
        setStoredDocuments((current) => ({
          ...current,
          [category]: { record, status: missing ? 'missing' : 'error' },
        }));
        if (!missing) {
          setMessage('Could not retrieve a saved document. Refresh the page and try again.');
          setMessageError(true);
        }
      });
    });

    return () => {
      active = false;
      objectUrls.forEach((url) => URL.revokeObjectURL(url));
    };
  }, [data]);
  const [saving, setSaving] = useState(false);
  const [savingCategory, setSavingCategory] = useState(null);
  const submit = async (item, file) => {
    if (!file) return;
    setSaving(true);
    setSavingCategory(item.category);
    setMessage('');
    setMessageError(false);
    setDocumentPreview(null);
    try {
      const payload = new FormData();
      payload.append('application', new Blob([JSON.stringify({
        documentCategory: item.category,
        documentType: item.type,
      })], { type: 'application/json' }));
      payload.append('document', file);
      await customerApi.submitKyc(payload);
      setMessage(`${item.label} uploaded successfully.`);
      toast.success(`${item.label} uploaded successfully.`);
      await reload();
    } catch (e) {
      const text = e?.response?.data?.detail || e?.response?.data?.message || 'Could not upload this document.';
      setMessage(text);
      setMessageError(true);
      toast.error(text);
    } finally {
      setSaving(false);
      setSavingCategory(null);
    }
  };
  const uploadOnSelect = (event, item) => {
    const file = event.target.files?.[0];
    event.target.value = '';
    if (!file) return;
    if (!['application/pdf', 'image/png', 'image/jpeg'].includes(file.type) || file.size > 5 * 1024 * 1024) {
      const text = 'Upload a PDF, PNG, or JPG file no larger than 5 MB.';
      setMessage(text);
      setMessageError(true);
      toast.error(text);
      return;
    }
    void submit(item, file);
  };
  const downloadDocument = (item, record) => {
    const file = storedDocuments[item.category];
    if (file?.status !== 'available') return;
    const link = document.createElement('a');
    link.href = file.url;
    link.download = kycValue(record, 'documentOriginalName') || `${item.category.toLowerCase()}-document`;
    document.body.appendChild(link);
    link.click();
    link.remove();
  };
  const openDocumentPreview = (item, record) => {
    const file = storedDocuments[item.category];
    if (file?.status === 'available') {
      setDocumentPreview({
        label: item.label,
        name: kycValue(record, 'documentOriginalName') || `${item.category.toLowerCase()}-document`,
        url: file.url,
        contentType: file.contentType,
      });
    }
  };
  if (loading) return <Loading />;
  return <>
    {embedded
      ? <div className="mb-4 flex flex-wrap items-start justify-between gap-3">
          <div><h2 className="text-lg font-bold">Upload required documents</h2><p className="mt-1 text-sm text-slate-600">Upload both documents to continue with a booking without a driver.</p></div>
        </div>
      : <PageTitle eyebrow="Account documents" title="KYC Documents" text="Upload both documents required for a booking without a driver. You can access your uploaded files here." />}
    {error ? <ErrorState message={error} retry={reload} /> : <div className={`space-y-4 ${embedded ? '' : 'max-w-3xl'}`}>
      {kycDocuments.map((item) => {
        const record = data?.find((entry) => kycValue(entry, 'documentCategory') === item.category);
        const savedFile = storedDocuments[item.category];
        const storedFile = savedFile?.record === record ? savedFile : null;
        const recordUploaded = String(kycValue(record, 'status') || '').toUpperCase() === 'UPLOADED'
          && kycValue(record, 'hasDocument') !== false;
        const status = storedFile?.status === 'available'
          ? 'Uploaded'
          : storedFile?.status === 'error' ? 'Could not load file'
          : recordUploaded && storedFile?.status !== 'missing' ? 'Checking file' : 'Not uploaded';
        const originalName = status === 'Uploaded' ? kycValue(record, 'documentOriginalName') : null;
        const isImage = storedFile?.contentType?.startsWith('image/');
        const isPdf = storedFile?.contentType === 'application/pdf'
          || String(originalName || '').toLowerCase().endsWith('.pdf');
        const submittedAt = kycValue(record, 'submittedAt');
        return <article key={item.category} className="flex flex-col gap-3 rounded-2xl border border-slate-200 bg-white p-4 sm:flex-row sm:items-center sm:p-5">
          <div className="min-w-0 flex-1">
            <div className="flex flex-wrap items-center gap-2"><h3 className="font-semibold text-slate-900">{item.label}</h3><StatusPill status={saving && savingCategory === item.category ? 'Uploading' : status} /></div>
            <div className="mt-2 flex min-w-0 items-center gap-2">
              {status === 'Uploaded' && isImage && <img src={storedFile.url} alt="" className="size-12 shrink-0 rounded-lg border border-slate-200 object-cover" />}
              {status === 'Uploaded' && isPdf && <span className="grid size-12 shrink-0 place-items-center rounded-lg border border-orange-100 bg-orange-50 text-[#D95400]" aria-label="PDF document"><FileText size={23} /><span className="text-[9px] font-extrabold leading-none">PDF</span></span>}
              <p className="min-w-0 truncate text-sm text-slate-500">{originalName || (status === 'Checking file' ? 'Checking saved document…' : status === 'Could not load file' ? 'Could not load saved document' : 'No document uploaded')}</p>
            </div>
            {!embedded && submittedAt && status === 'Uploaded' && <p className="mt-1 text-xs text-slate-500">Uploaded {dateText(submittedAt)}</p>}
          </div>
          {status === 'Uploaded' && <>
            <button type="button" onClick={() => openDocumentPreview(item, record)} className="inline-flex shrink-0 items-center justify-center gap-2 rounded-xl border border-slate-200 px-3 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50"><Eye size={15} />View Document</button>
            {!embedded && <button type="button" onClick={() => downloadDocument(item, record)} className="inline-flex shrink-0 items-center justify-center gap-2 rounded-xl border border-slate-200 px-3 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50"><ArrowDownToLine size={15} />Download</button>}
          </>}
          <label className={`inline-flex shrink-0 cursor-pointer items-center justify-center gap-2 rounded-xl border border-slate-200 px-3 py-2 text-sm font-semibold text-slate-700 hover:bg-slate-50 focus-within:ring-2 focus-within:ring-orange-500 ${saving ? 'cursor-wait opacity-60' : ''}`}>
            <Upload size={15} />{saving && savingCategory === item.category ? 'Uploading…' : status === 'Uploaded' ? 'Replace' : 'Upload'}
            <input type="file" accept="application/pdf,image/png,image/jpeg" disabled={saving} onChange={(event) => uploadOnSelect(event, item)} className="sr-only" />
          </label>
        </article>;
      })}
      {message && <p role={messageError ? 'alert' : 'status'} className={`text-sm font-medium ${messageError ? 'text-red-700' : 'text-emerald-700'}`}>{message}</p>}
    </div>}
    {documentPreview && <div className="fixed inset-0 z-[90] flex items-center justify-center bg-slate-950/70 p-4" onMouseDown={(event) => { if (event.target === event.currentTarget) setDocumentPreview(null); }}>
      <section role="dialog" aria-modal="true" aria-labelledby="customer-kyc-preview-title" className="flex max-h-[90vh] w-full max-w-4xl flex-col overflow-hidden rounded-2xl bg-white shadow-2xl">
        <header className="flex items-center justify-between gap-3 border-b border-slate-100 px-4 py-3 sm:px-5">
          <div className="min-w-0"><h2 id="customer-kyc-preview-title" className="font-bold text-slate-900">{documentPreview.label}</h2><p className="truncate text-sm text-slate-500">{documentPreview.name}</p></div>
          <button type="button" aria-label="Close document preview" onClick={() => setDocumentPreview(null)} className="rounded-lg p-2 text-slate-500 hover:bg-slate-100"><X size={19} /></button>
        </header>
        <div className="min-h-0 flex-1 overflow-auto bg-slate-100 p-3 sm:p-5">
          {documentPreview.contentType?.startsWith('image/')
            ? <img src={documentPreview.url} alt={documentPreview.name} className="mx-auto max-h-[72vh] max-w-full rounded-lg object-contain" />
            : <iframe title={documentPreview.name} src={documentPreview.url} className="h-[72vh] w-full rounded-lg bg-white" />}
        </div>
      </section>
    </div>}
  </>;
}

export function CustomerNotifications() {
  const { data, loading, error, reload } = useRequest(customerApi.notifications);
  useVisibleRefresh(reload);
  const toast = useToast();
  const markRead = async (id) => { try { await customerApi.markNotificationRead(id); await reload(); } catch (requestError) { toast.error(requestError?.response?.data?.message || 'Could not update the notification.'); } };
  if (loading) return <Loading />;
  return <><PageTitle eyebrow="Updates" title="Notifications" text="Booking and account updates for your customer profile." />{error ? <ErrorState message={error} retry={reload} /> : !data?.length ? <EmptyState icon={Bell} title="You’re all caught up" text="New customer notifications will appear here." /> : <div className="space-y-3">{data.map((item) => <article key={item.id} className="rounded-2xl border border-slate-200 bg-white p-4"><div className="flex items-start justify-between gap-3"><div><h2 className="font-bold">{item.title}</h2><p className="mt-1 text-sm text-slate-600">{item.message}</p><p className="mt-2 text-xs text-slate-400">{dateText(item.createdat || item.createdAt)}</p></div>{!(item.read ?? item.is_read) && <button onClick={()=>markRead(item.id)} className="shrink-0 text-xs font-bold text-[#D95400]">Mark read</button>}</div></article>)}</div>}</>;
}

export function CustomerSupport() {
  const { data, loading, error, reload } = useRequest(customerApi.supportTickets);
  const toast = useToast();
  const [subject, setSubject] = useState('');
  const [message, setMessage] = useState('');
  const [notice, setNotice] = useState('');
  const [saving, setSaving] = useState(false);
  const submit = async (event) => { event.preventDefault(); setSaving(true); setNotice(''); try { await customerApi.createSupportTicket({ subject, message }); setSubject(''); setMessage(''); setNotice('Your support request was submitted.'); toast.success('Your support request was submitted.'); await reload(); } catch (e) { const text = e?.response?.data?.message || 'Could not submit your request.'; setNotice(text); toast.error(text); } finally { setSaving(false); } };
  if (loading) return <Loading />;
  return <><PageTitle eyebrow="Help center" title="Support" text="Send a support request and review your previous tickets." /><div className="grid gap-6 xl:grid-cols-[.9fr_1.1fr]"><form onSubmit={submit} className="space-y-4 rounded-2xl border border-slate-200 bg-white p-5"><h2 className="font-bold">Create a support request</h2><label className="block text-sm font-semibold">Subject<input required maxLength={160} value={subject} onChange={(e)=>setSubject(e.target.value)} className="mt-2 w-full rounded-xl border border-slate-200 px-3 py-2.5 font-normal" /></label><label className="block text-sm font-semibold">How can we help?<textarea required maxLength={3000} rows={5} value={message} onChange={(e)=>setMessage(e.target.value)} className="mt-2 w-full rounded-xl border border-slate-200 px-3 py-2.5 font-normal" /></label>{notice && <p className="text-sm text-emerald-700">{notice}</p>}<button disabled={saving} className="rounded-xl bg-[#FF6B00] px-4 py-2.5 text-sm font-bold text-white disabled:opacity-60">{saving?'Sending…':'Submit request'}</button></form><section><h2 className="mb-3 font-bold">Previous requests</h2>{error ? <ErrorState message={error} retry={reload} /> : !data?.length ? <EmptyState icon={CircleAlert} title="No support requests" text="Your submitted requests will be listed here." /> : <div className="space-y-3">{data.map((ticket)=><article key={ticket.id} className="rounded-2xl border border-slate-200 bg-white p-4"><div className="flex items-center justify-between gap-3"><h3 className="font-bold">{ticket.subject}</h3><StatusPill status={ticket.status} /></div><p className="mt-2 text-sm text-slate-600">{ticket.message}</p><p className="mt-2 text-xs text-slate-400">#{ticket.id} · {dateText(ticket.createdat || ticket.createdAt)}</p></article>)}</div>}</section></div></>;
}
