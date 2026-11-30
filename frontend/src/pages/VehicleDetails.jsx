import { useEffect, useState } from 'react';
import { ArrowLeft, CarFront, Check, Fuel, Gauge, MapPin, Star, UserRound, Users } from 'lucide-react';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { customerApi } from '../api/customerApi';
import RentalVehiclePhoto from './customer/RentalVehiclePhoto';
import { canRequestRental, modes, rentalButton, rentalCard, rentalModes, rentalMoney, rentalRate, SELF_DRIVE, vehicleLocation, vehicleName } from './customer/rental';

export default function VehicleDetails() {
  const { vehicleId } = useParams();
  const [params] = useSearchParams();
  const [result, setResult] = useState(null);
  const [selected, setSelected] = useState(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    let active = true;
    customerApi.vehicle(vehicleId).then(({ data }) => {
      if (active) setResult({ vehicleId, attempt, vehicle: data });
    }).catch((error) => {
      if (active) setResult({ vehicleId, attempt, error: error.response?.data?.message || 'Vehicle details could not be loaded.' });
    });
    return () => { active = false; };
  }, [vehicleId, attempt]);

  const back = <Link to="/customer/vehicles" className="mb-5 inline-flex items-center gap-2 text-sm font-semibold text-slate-600 hover:text-orange-700"><ArrowLeft size={16} />Back to vehicles</Link>;
  if (result?.vehicleId !== vehicleId || result.attempt !== attempt) return <p role="status" className="p-6 text-slate-600">Loading vehicle details…</p>;
  if (result.error) return <>{back}<div role="alert" className={rentalCard}><p>{result.error}</p><button onClick={() => setAttempt(attempt + 1)} className="mt-3 font-semibold text-orange-700">Try again</button></div></>;

  const { vehicle } = result;
  const availableModes = rentalModes(vehicle);
  const preferredMode = selected ?? params.get('mode') ?? SELF_DRIVE;
  const mode = availableModes.includes(preferredMode) ? preferredMode : availableModes[0];
  const checkoutParams = new URLSearchParams(params);
  if (mode) checkoutParams.set('mode', mode);
  const deposit = Number(vehicle.securitydeposit ?? vehicle.securityDeposit ?? 0);
  const seats = vehicle.seatingcapacity ?? vehicle.seatingCapacity;
  const features = String(vehicle.features || '').split(/[,;\n]/).map((item) => item.trim()).filter(Boolean);
  const facts = [
    ['seats', Users, seats && `${seats} seats`],
    ['fuel', Fuel, vehicle.fueltype ?? vehicle.fuelType],
    ['transmission', Gauge, vehicle.transmission],
  ].filter(([, , value]) => value);

  return <div className="mx-auto max-w-7xl">
    {back}
    <div className="grid items-start gap-6 xl:grid-cols-[minmax(0,2fr)_minmax(280px,1fr)]">
      <div className="space-y-6">
        <RentalVehiclePhoto vehicle={vehicle} className="h-60 sm:h-96" />
        <header>
          <p className="text-sm text-slate-600">{[vehicle.brand, vehicle.category, vehicle.modelyear ?? vehicle.modelYear].filter(Boolean).join(' · ')}</p>
          <h1 className="mt-1 text-3xl font-extrabold sm:text-4xl">{vehicleName(vehicle)}</h1>
          <div className="mt-3 flex flex-wrap gap-x-5 gap-y-2 text-sm text-slate-600">
            {Number(vehicle.rating) > 0 && <span className="inline-flex items-center gap-2"><Star size={17} className="fill-amber-500 text-amber-500" />{Number(vehicle.rating).toFixed(1)}</span>}
            {vehicleLocation(vehicle) && <span className="inline-flex items-center gap-2"><MapPin size={17} />{vehicleLocation(vehicle)}</span>}
          </div>
        </header>
        {!!facts.length && <div className="grid grid-cols-2 gap-3 sm:grid-cols-3">{facts.map(([key, Icon, value]) => <div key={key} className="rounded-2xl border border-slate-200 bg-white p-4"><Icon size={21} className="mb-2 text-orange-600" /><p>{value}</p></div>)}</div>}
        {(vehicle.description || features.length > 0) && <section className={rentalCard}>
          <h2 className="text-lg font-bold">Features</h2>
          {vehicle.description && <p className="mt-3 whitespace-pre-line text-slate-600">{vehicle.description}</p>}
          {!!features.length && <ul className="mt-4 grid gap-3 sm:grid-cols-2">{[...new Set(features)].map((feature) => <li key={feature} className="flex items-center gap-2"><Check size={17} className="shrink-0 text-green-600" />{feature}</li>)}</ul>}
        </section>}
        <section className={rentalCard}>
          <h2 className="text-lg font-bold">Rental information</h2>
          <dl className="mt-4 space-y-3 text-sm">
            <div className="grid grid-cols-2 gap-2"><dt className="text-slate-600">Pickup location</dt><dd>{vehicleLocation(vehicle) || 'To be confirmed'}</dd></div>
            {deposit > 0 && <div className="grid grid-cols-2 gap-2"><dt className="text-slate-600">Security deposit listed</dt><dd>{rentalMoney(deposit)}</dd></div>}
            {vehicle.mileage && <div className="grid grid-cols-2 gap-2"><dt className="text-slate-600">Vehicle mileage</dt><dd>{vehicle.mileage}</dd></div>}
          </dl>
        </section>
      </div>
      <aside className={`${rentalCard} shadow-sm xl:sticky xl:top-24`}>
        {mode && <p className="text-3xl font-extrabold">{rentalMoney(rentalRate(vehicle, mode))} <span className="text-base font-normal text-slate-500">/ day</span></p>}
        {availableModes.length > 0 && <fieldset className="mt-6 space-y-2">
          <legend className="mb-2 font-semibold">Rental mode</legend>
          {availableModes.map((value) => {
            const Icon = value === SELF_DRIVE ? CarFront : UserRound;
            return <label key={value} className={`flex cursor-pointer items-center gap-3 rounded-2xl border p-4 focus-within:ring-2 focus-within:ring-orange-500 ${mode === value ? 'border-orange-500 bg-orange-50' : 'border-slate-200'}`}>
              <input className="sr-only" type="radio" name="rentalMode" checked={mode === value} onChange={() => setSelected(value)} />
              <Icon size={22} className="shrink-0 text-orange-600" />
              <span><strong className="block text-sm">{modes[value]}</strong><span className="text-sm text-slate-600">{rentalMoney(rentalRate(vehicle, value))} per day</span></span>
            </label>;
          })}
        </fieldset>}
        {mode && canRequestRental(vehicle)
          ? <><Link to={`/customer/checkout/${vehicleId}?${checkoutParams}`} className={`mt-6 w-full ${rentalButton}`}>Book now</Link><p className="mt-3 text-center text-sm text-slate-600">Pay after booking approval.</p></>
          : <p className="mt-5 rounded-xl bg-slate-100 p-3 text-sm text-slate-600">This vehicle is currently unavailable for booking.</p>}
      </aside>
    </div>
  </div>;
}
