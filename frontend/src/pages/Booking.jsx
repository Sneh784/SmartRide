import { useEffect, useState } from 'react';
import { ArrowLeft, Check } from 'lucide-react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { bookingApi } from '../api/bookingApi';
import { customerApi } from '../api/customerApi';
import { CustomerKyc } from './customer/CustomerPages';
import RentalVehiclePhoto from './customer/RentalVehiclePhoto';
import { canRequestRental, modes, rentalButton, rentalCard, rentalModes, rentalMoney, rentalRate, SELF_DRIVE, vehicleLocation, vehicleName } from './customer/rental';

const kycStep = 'Documents';
const termsStep = 'Review & terms';
const paymentStep = 'Payment';
const dayMs = 86_400_000;
const field = 'mt-2 block w-full min-w-0 rounded-xl border border-slate-200 bg-white px-3 py-2.5 font-normal focus:outline-orange-500';
const backButton = 'rounded-xl border border-slate-200 bg-slate-50 px-5 py-3 text-sm font-semibold disabled:opacity-50';

function localDateTime(date) {
  return new Date(date.getTime() - date.getTimezoneOffset() * 60_000).toISOString().slice(0, 16);
}

function Checkout({ vehicleId, initialMode, initialPickup, initialReturn }) {
  const navigate = useNavigate();
  const [vehicle, setVehicle] = useState(null);
  const [profile, setProfile] = useState(null);
  const [loadError, setLoadError] = useState('');
  const [step, setStep] = useState(0);
  const [mode, setMode] = useState(initialMode);
  const [pickupDate, setPickupDate] = useState(() => initialPickup || localDateTime(new Date(Date.now() + dayMs)));
  const [returnDate, setReturnDate] = useState(() => initialReturn || localDateTime(new Date(Date.now() + 3 * dayMs)));
  const [pickupLocation, setPickupLocation] = useState('');
  const [returnLocation, setReturnLocation] = useState('');
  const [accepted, setAccepted] = useState(false);
  const [kycComplete, setKycComplete] = useState(false);
  const [error, setError] = useState('');
  const [submitting, setSubmitting] = useState(false);

  useEffect(() => {
    let active = true;
    Promise.all([customerApi.vehicle(vehicleId), customerApi.profile()])
      .then(([vehicleResponse, profileResponse]) => {
        if (!active) return;
        const listing = vehicleResponse.data;
        const available = rentalModes(listing);
        setVehicle(listing);
        setProfile(profileResponse.data);
        setMode(available.includes(initialMode) ? initialMode : available[0]);
        setPickupLocation(vehicleLocation(listing));
        setReturnLocation(vehicleLocation(listing));
      })
      .catch((requestError) => {
        if (active) setLoadError(requestError.response?.data?.message || 'Could not load checkout details.');
      });
    return () => { active = false; };
  }, [vehicleId, initialMode]);

  const elapsed = Date.parse(`${returnDate}Z`) - Date.parse(`${pickupDate}Z`);
  const days = elapsed > 0 ? Math.ceil(elapsed / dayMs) : 0;
  const requiresKyc = mode === SELF_DRIVE;
  const steps = ['Schedule', 'Trip details', ...(requiresKyc ? [kycStep] : []), termsStep, paymentStep];
  const currentStep = steps[step];
  const changeStep = (next) => { setError(''); setStep(next); };

  async function advance(event) {
    event.preventDefault();
    if (step === 0 || currentStep === paymentStep) {
      if (new Date(pickupDate) <= new Date() || !(elapsed > 0) || days > 30 || !pickupLocation.trim() || !returnLocation.trim()) {
        setStep(0);
        setError('Enter both locations and choose a future pickup and a later return within 30 days.');
        return;
      }
    }
    if (currentStep === kycStep && !kycComplete) return;
    if (currentStep !== paymentStep) {
      changeStep(step + 1);
      return;
    }
    if (!accepted || submitting || (requiresKyc && !kycComplete)) return;
    setSubmitting(true);
    setError('');
    try {
      const { data } = await bookingApi.create({
        vehicleId: Number(vehicleId), bookingType: mode, pickupDate, returnDate,
        pickupLocation: pickupLocation.trim(), returnLocation: returnLocation.trim(),
      });
      navigate('/customer/booking-success', { replace: true, state: { booking: data } });
    } catch (requestError) {
      setError(requestError.response?.data?.detail || requestError.response?.data?.message || 'Could not send your booking request. Try again.');
    } finally {
      setSubmitting(false);
    }
  }

  const back = <Link to={{ pathname: `/customer/vehicles/${vehicleId}`, search: new URLSearchParams({ mode, pickupDate: pickupDate.slice(0, 10), returnDate: returnDate.slice(0, 10) }).toString() }} className="mb-5 inline-flex items-center gap-2 text-sm font-semibold text-slate-600 hover:text-orange-700"><ArrowLeft size={16} />Vehicle details</Link>;
  if (loadError) return <>{back}<p role="alert" className={rentalCard}>{loadError}</p></>;
  if (!vehicle) return <p role="status" className="p-6 text-slate-600">Loading checkout…</p>;
  if (!mode || !canRequestRental(vehicle)) return <>{back}<p role="alert" className={rentalCard}>This vehicle is currently unavailable for booking.</p></>;

  const rate = rentalRate(vehicle, mode);
  const deposit = Number(vehicle.securitydeposit ?? vehicle.securityDeposit ?? 0);

  return <div className="mx-auto max-w-7xl">
    {back}
    <h1 className="text-3xl font-extrabold sm:text-4xl">Complete your booking</h1>
    <ol aria-label="Checkout progress" className={`mb-7 mt-6 grid gap-1 sm:gap-3 ${requiresKyc ? 'grid-cols-5' : 'grid-cols-4'}`}>
      {steps.map((label, index) => <li key={label} aria-current={step === index ? 'step' : undefined} className="flex min-w-0 flex-col items-center gap-2 text-center text-xs text-slate-600 sm:flex-row sm:text-left sm:text-sm">
        <span className={`grid h-8 w-8 shrink-0 place-items-center rounded-full border font-bold ${index < step ? 'border-green-600 bg-green-600 text-white' : index === step ? 'border-orange-600 bg-orange-600 text-white' : 'border-slate-200'}`}>{index < step ? <Check size={16} aria-label="Completed" /> : index + 1}</span>
        <span className={step === index ? 'font-bold text-slate-900' : ''}>{label}</span>
        {index < steps.length - 1 && <span aria-hidden="true" className="hidden flex-1 border-t border-slate-200 xl:block" />}
      </li>)}
    </ol>
    <div className="grid items-start gap-6 xl:grid-cols-[minmax(0,2fr)_minmax(270px,1fr)]">
      <section className={rentalCard}>
        {currentStep === kycStep && <CustomerKyc embedded onCompletionChange={setKycComplete} />}
        <form onSubmit={advance}>
          {step === 0 && <>
            <h2 className="text-lg font-bold">Booking schedule</h2>
            <div className="mt-5 grid gap-4 sm:grid-cols-2">
              <label className="text-sm font-semibold">Pickup date & time<input className={field} required type="datetime-local" min={localDateTime(new Date())} value={pickupDate} onChange={(event) => setPickupDate(event.target.value)} /></label>
              <label className="text-sm font-semibold">Return date & time<input className={field} required type="datetime-local" min={pickupDate} value={returnDate} onChange={(event) => setReturnDate(event.target.value)} /></label>
              <label className="text-sm font-semibold">Pickup location<input className={field} required maxLength={200} value={pickupLocation} onChange={(event) => setPickupLocation(event.target.value)} /></label>
              <label className="text-sm font-semibold">Return location<input className={field} required maxLength={200} value={returnLocation} onChange={(event) => setReturnLocation(event.target.value)} /></label>
            </div>
          </>}
          {step === 1 && <>
            <h2 className="text-lg font-bold">{mode === SELF_DRIVE ? 'Driver details (you)' : 'Passenger details'}</h2>
            <div className="mt-5 grid gap-4 sm:grid-cols-2">
              <label className="text-sm font-semibold">Full name<input readOnly className={field} value={profile.fullName || ''} /></label>
              <label className="text-sm font-semibold">Phone<input readOnly className={field} value={profile.phone || ''} placeholder="Add a phone number in your profile" /></label>
            </div>
            <p className="mt-4 text-sm text-slate-600">These details come from your <Link to="/customer/profile" target="_blank" rel="noopener" className="font-semibold text-orange-700 underline">customer profile (opens in a new tab)</Link>. <button type="button" onClick={async () => {
              try {
                const { data } = await customerApi.profile();
                setProfile(data);
                setError('');
              } catch {
                setError('Could not refresh your profile details.');
              }
            }} className="font-semibold text-orange-700 underline">Refresh details</button></p>
          </>}
          {currentStep === termsStep && <>
            <h2 className="text-lg font-bold">Rental terms</h2>
            <ul className="mt-4 list-disc space-y-2 pl-5 text-sm text-slate-600">
              <li>Rental is billed per day or part of a day.</li>
              <li>Your booking is subject to availability and approval before payment.</li>
              <li>You can cancel pending or confirmed unpaid bookings from My Bookings if there is no open payment order.</li>
              <li>Contact Support for cancellations with an open payment order or to request a refund for a paid booking.</li>
            </ul>
            <label className="mt-5 flex items-start gap-2 text-sm font-semibold"><input required type="checkbox" checked={accepted} onChange={(event) => setAccepted(event.target.checked)} className="mt-0.5 h-4 w-4 accent-orange-600" />I agree to the rental terms and cancellation policy.</label>
          </>}
          {currentStep === paymentStep && <>
            <h2 className="text-lg font-bold">Payment</h2>
            <p className="mt-3 text-sm leading-6 text-slate-600">Send your booking request to the Fleet Manager. Once the booking is approved for payment, open My Bookings to pay securely through Razorpay.</p>
            <dl className="mt-5 space-y-3 text-sm">
              <div><dt className="font-semibold">Pickup</dt><dd>{new Date(pickupDate).toLocaleString()} · {pickupLocation}</dd></div>
              <div><dt className="font-semibold">Return</dt><dd>{new Date(returnDate).toLocaleString()} · {returnLocation}</dd></div>
            </dl>
          </>}
          {error && <p role="alert" className="mt-4 rounded-xl bg-red-50 p-3 text-sm text-red-800">{error}</p>}
          <div className="mt-6 flex justify-between gap-3 border-t border-slate-200 pt-5">
            <button type="button" className={backButton} disabled={step === 0 || submitting} onClick={() => changeStep(step - 1)}>Back</button>
            <button type="submit" className={rentalButton} disabled={submitting || (currentStep === kycStep && !kycComplete) || (currentStep === termsStep && !accepted)}>{submitting ? 'Sending request…' : currentStep === paymentStep ? 'Send booking request' : 'Continue'}</button>
          </div>
        </form>
      </section>
      <aside className={rentalCard}>
        <RentalVehiclePhoto vehicle={vehicle} className="h-52" />
        <h2 className="mt-4 text-lg font-bold">{vehicleName(vehicle)}</h2>
        <p className="text-sm text-slate-600">{modes[mode]} · {days} {days === 1 ? 'day' : 'days'}</p>
        <dl className="mt-4 space-y-2 border-t border-slate-200 pt-4 text-sm">
          <div className="flex justify-between gap-3"><dt className="text-slate-600">Rent ({rentalMoney(rate)} × {days})</dt><dd>{rentalMoney(rate * days)}</dd></div>
          {deposit > 0 && <div className="flex justify-between gap-3 text-slate-600"><dt>Security deposit listed separately</dt><dd>{rentalMoney(deposit)}</dd></div>}
          <div className="flex justify-between gap-3 border-t border-slate-200 pt-3 font-bold"><dt>Estimated total (rent + security deposit)</dt><dd>{rentalMoney(rate * days + deposit)}</dd></div>
        </dl>
      </aside>
    </div>
  </div>;
}

function scheduleDate(value) {
  return value && /^\d{4}-\d{2}-\d{2}$/.test(value) ? `${value}T09:00` : null;
}

export default function Booking() {
  const { vehicleId } = useParams();
  const [params] = useSearchParams();
  const mode = params.get('mode');
  const initialPickup = scheduleDate(params.get('pickupDate'));
  const initialReturn = scheduleDate(params.get('returnDate'));
  return <Checkout key={`${vehicleId}/${params}`} vehicleId={vehicleId} initialMode={mode} initialPickup={initialPickup} initialReturn={initialReturn} />;
}
